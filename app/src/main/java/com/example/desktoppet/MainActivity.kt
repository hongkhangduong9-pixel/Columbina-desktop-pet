package com.example.desktoppet

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.engine.ScriptParseResult
import com.example.desktoppet.service.PetService
import com.example.desktoppet.sprite.PackImportResult
import com.example.desktoppet.sprite.PackImporter
import com.example.desktoppet.sprite.SpritePackLoader
import com.example.desktoppet.ui.SpriteTestActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import java.util.concurrent.Executors

/** Màn hình chính quản lý quyền, kích thước, tốc độ, gói pet và script hành vi JSON. */
class MainActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private val importExecutor = Executors.newSingleThreadExecutor()

    private lateinit var txtOverlayStatus: TextView
    private lateinit var btnOverlayPerm: MaterialButton
    private lateinit var txtNotifStatus: TextView
    private lateinit var btnNotifPerm: MaterialButton
    private lateinit var switchPetEnabled: MaterialSwitch
    private lateinit var sliderSize: Slider
    private lateinit var txtSizeValue: TextView
    private lateinit var switchHud: MaterialSwitch
    private lateinit var txtCurrentPack: TextView
    private lateinit var txtPackStatus: TextView
    private lateinit var editScript: TextInputEditText
    private lateinit var txtScriptStatus: TextView

    private val requestNotifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissionsUi()
        }

    private val openPackZipLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importSpritePack(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = SettingsStore(this)

        txtOverlayStatus = findViewById(R.id.txtOverlayStatus)
        btnOverlayPerm = findViewById(R.id.btnGrantOverlay)
        txtNotifStatus = findViewById(R.id.txtNotifStatus)
        btnNotifPerm = findViewById(R.id.btnGrantNotif)
        switchPetEnabled = findViewById(R.id.switchPetEnabled)
        sliderSize = findViewById(R.id.sliderPetSize)
        txtSizeValue = findViewById(R.id.txtPetSizeValue)
        switchHud = findViewById(R.id.switchShowHud)
        txtCurrentPack = findViewById(R.id.txtCurrentPack)
        txtPackStatus = findViewById(R.id.txtPackStatus)
        editScript = findViewById(R.id.editBehaviorScript)
        txtScriptStatus = findViewById(R.id.txtScriptStatus)

        btnOverlayPerm.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnNotifPerm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        findViewById<MaterialButton>(R.id.btnOpenSpriteTest).setOnClickListener {
            startActivity(Intent(this, SpriteTestActivity::class.java))
        }

        switchPetEnabled.isChecked = settings.petEnabled
        switchPetEnabled.setOnCheckedChangeListener { _, checked ->
            settings.petEnabled = checked
            if (checked && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Vui lòng cấp quyền hiển thị trên ứng dụng khác trước.", Toast.LENGTH_LONG).show()
                switchPetEnabled.isChecked = false
                settings.petEnabled = false
                return@setOnCheckedChangeListener
            }
            if (checked) {
                PetService.startOrUpdate(this, PetService.ACTION_SET_ENABLED, enabled = true)
            } else {
                sendServiceActionIfRunning(PetService.ACTION_SET_ENABLED) {
                    putExtra(PetService.EXTRA_ENABLED, false)
                }
            }
        }

        val initialSize = ((settings.petSizeDp + 5) / 10) * 10
        sliderSize.value = initialSize.coerceIn(60, 200).toFloat()
        txtSizeValue.text = "${sliderSize.value.toInt()} dp"
        sliderSize.addOnChangeListener { _, value, _ ->
            val dp = value.toInt()
            txtSizeValue.text = "$dp dp"
            settings.petSizeDp = dp
            sendServiceActionIfRunning(PetService.ACTION_RELOAD_SETTINGS)
        }

        switchHud.isChecked = settings.showHud
        switchHud.setOnCheckedChangeListener { _, checked ->
            settings.showHud = checked
            sendServiceActionIfRunning(PetService.ACTION_RELOAD_SETTINGS)
        }

        bindSpeedSliders()

        findViewById<MaterialButton>(R.id.btnImportPack).setOnClickListener {
            openPackZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
        }

        findViewById<MaterialButton>(R.id.btnResetPack).setOnClickListener {
            val prevId = settings.activePackId
            settings.resetPackToDefault()
            if (prevId != SpritePackLoader.DEFAULT_PACK_ID) {
                PackImporter.deleteImportedPack(this, prevId)
            }
            refreshPackUi()
            showPackStatus("Đã quay về gói mặc định (B2 pixel).", isError = false)
            sendServiceActionIfRunning(PetService.ACTION_RELOAD_PACK)
        }

        editScript.setText(settings.getEffectiveBehaviorJson())

        findViewById<MaterialButton>(R.id.btnValidateScript).setOnClickListener {
            val text = editScript.text?.toString().orEmpty()
            val res = BehaviorScriptParser.parse(text, BehaviorScriptParser.REQUIRED_CLIP_SET)
            if (res is ScriptParseResult.Success) {
                showScriptStatus("Hợp lệ! Tên script: '${res.script.name}' (v${res.script.version}).", isError = false)
            } else if (res is ScriptParseResult.Failure) {
                showScriptStatus("Lỗi script:\n${res.formattedMessage()}", isError = true)
            }
        }

        findViewById<MaterialButton>(R.id.btnApplyScript).setOnClickListener {
            val text = editScript.text?.toString().orEmpty()
            val res = BehaviorScriptParser.parse(text, BehaviorScriptParser.REQUIRED_CLIP_SET)
            if (res is ScriptParseResult.Success) {
                settings.behaviorScriptJson = text
                showScriptStatus("Đã áp dụng script '${res.script.name}'.", isError = false)
                sendServiceActionIfRunning(PetService.ACTION_RELOAD_SCRIPT)
            } else if (res is ScriptParseResult.Failure) {
                showScriptStatus("Không thể áp dụng, vẫn giữ bộ cũ:\n${res.formattedMessage()}", isError = true)
            }
        }

        findViewById<MaterialButton>(R.id.btnResetScript).setOnClickListener {
            settings.behaviorScriptJson = null
            val def = settings.loadDefaultBehaviorJson()
            editScript.setText(def)
            showScriptStatus("Đã khôi phục script mặc định.", isError = false)
            sendServiceActionIfRunning(PetService.ACTION_RELOAD_SCRIPT)
        }

        findViewById<MaterialButton>(R.id.btnCopyScript).setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            val text = settings.getEffectiveBehaviorJson()
            cm.setPrimaryClip(ClipData.newPlainText("DesktopPet Behavior Script", text))
            Toast.makeText(this, "Đã sao chép script hiện tại", Toast.LENGTH_SHORT).show()
        }

        refreshPermissionsUi()
        refreshPackUi()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsUi()
        refreshPackUi()
        syncSwitchesAndSpeeds()
    }

    private fun refreshPermissionsUi() {
        val hasOverlay = Settings.canDrawOverlays(this)
        txtOverlayStatus.text = if (hasOverlay) "Quyền nổi: Đã cấp" else "Quyền nổi: Chưa cấp"
        txtOverlayStatus.setTextColor(
            ContextCompat.getColor(this, if (hasOverlay) R.color.status_ok else R.color.status_error)
        )
        btnOverlayPerm.visibility = if (hasOverlay) View.GONE else View.VISIBLE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            txtNotifStatus.text = if (hasNotif) "Quyền thông báo: Đã cấp" else "Quyền thông báo: Chưa cấp"
            txtNotifStatus.setTextColor(
                ContextCompat.getColor(this, if (hasNotif) R.color.status_ok else R.color.status_error)
            )
            btnNotifPerm.visibility = if (hasNotif) View.GONE else View.VISIBLE
        } else {
            txtNotifStatus.text = "Quyền thông báo: Tự động (Android < 13)"
            txtNotifStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            btnNotifPerm.visibility = View.GONE
        }
    }

    private fun refreshPackUi() {
        val packId = settings.activePackId
        val manifest = SpritePackLoader.readManifestOnly(this, packId)
        val walk = settings.getEffectiveWalkFacing(manifest)
        val climb = settings.getEffectiveClimbWall(manifest)
        val label = if (packId == SpritePackLoader.DEFAULT_PACK_ID) "Mặc định" else packId
        txtCurrentPack.text = "Đang dùng: ${manifest.name} [$label]\nwalkFacing=$walk · climbWall=$climb"
    }

    private fun syncSwitchesAndSpeeds() {
        switchPetEnabled.setOnCheckedChangeListener(null)
        switchPetEnabled.isChecked = settings.petEnabled
        switchPetEnabled.setOnCheckedChangeListener { _, checked ->
            settings.petEnabled = checked
            if (checked && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Vui lòng cấp quyền hiển thị trên ứng dụng khác trước.", Toast.LENGTH_LONG).show()
                switchPetEnabled.isChecked = false
                settings.petEnabled = false
                return@setOnCheckedChangeListener
            }
            if (checked) {
                PetService.startOrUpdate(this, PetService.ACTION_SET_ENABLED, enabled = true)
            } else {
                sendServiceActionIfRunning(PetService.ACTION_SET_ENABLED) {
                    putExtra(PetService.EXTRA_ENABLED, false)
                }
            }
        }

        val mapping = speedSliderMapping()
        for ((group, sliderId, txtId) in mapping) {
            val slider = findViewById<Slider>(sliderId)
            val txt = findViewById<TextView>(txtId)
            val pct = (settings.getSpeedMultiplier(group) * 100f).toInt().coerceIn(50, 200)
            val snapped = ((pct + 5) / 10) * 10
            slider.value = snapped.toFloat()
            txt.text = formatGroupLabel(group, snapped / 100f)
        }
    }

    private fun bindSpeedSliders() {
        for ((group, sliderId, txtId) in speedSliderMapping()) {
            val slider = findViewById<Slider>(sliderId)
            val txt = findViewById<TextView>(txtId)
            val pct = (settings.getSpeedMultiplier(group) * 100f).toInt().coerceIn(50, 200)
            val snapped = ((pct + 5) / 10) * 10
            slider.value = snapped.toFloat()
            txt.text = formatGroupLabel(group, snapped / 100f)
            slider.addOnChangeListener { _, value, _ ->
                val mul = value / 100f
                txt.text = formatGroupLabel(group, mul)
                settings.setSpeedMultiplier(group, mul)
                sendServiceActionIfRunning(PetService.ACTION_RELOAD_SETTINGS)
            }
        }
    }

    private fun speedSliderMapping() = listOf(
        Triple("stand", R.id.sliderMainStand, R.id.txtMainStand),
        Triple("walk", R.id.sliderMainWalk, R.id.txtMainWalk),
        Triple("climb", R.id.sliderMainClimb, R.id.txtMainClimb),
        Triple("eat", R.id.sliderMainEat, R.id.txtMainEat),
        Triple("interact", R.id.sliderMainInteract, R.id.txtMainInteract)
    )

    private fun formatGroupLabel(group: String, mul: Float): String {
        val label = when (group) {
            "stand" -> "Đứng"
            "walk" -> "Đi"
            "climb" -> "Leo"
            "eat" -> "Ăn"
            "interact" -> "Tương tác"
            else -> group
        }
        return "$label: ${String.format("%.1f", mul)}×"
    }

    private fun importSpritePack(uri: Uri) {
        showPackStatus("Đang giải nén và kiểm tra gói pet...", isError = false)
        val oldPackId = settings.activePackId
        importExecutor.execute {
            val res = PackImporter.importZip(applicationContext, uri)
            runOnUiThread {
                when (res) {
                    is PackImportResult.Success -> {
                        settings.activePackId = res.packId
                        settings.clearOrientationOverrides()
                        if (oldPackId != SpritePackLoader.DEFAULT_PACK_ID && oldPackId != res.packId) {
                            PackImporter.deleteImportedPack(applicationContext, oldPackId)
                        }
                        refreshPackUi()
                        showPackStatus(
                            "Đã kích hoạt gói '${res.manifest.name}' (${res.totalFrames} frame).",
                            isError = false
                        )
                        sendServiceActionIfRunning(PetService.ACTION_RELOAD_PACK)
                    }
                    is PackImportResult.Failure -> {
                        showPackStatus(res.message, isError = true)
                    }
                }
            }
        }
    }

    private fun showPackStatus(msg: String, isError: Boolean) {
        txtPackStatus.visibility = View.VISIBLE
        txtPackStatus.text = msg
        txtPackStatus.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.status_error else R.color.status_ok)
        )
    }

    private fun showScriptStatus(msg: String, isError: Boolean) {
        txtScriptStatus.visibility = View.VISIBLE
        txtScriptStatus.text = msg
        txtScriptStatus.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.status_error else R.color.status_ok)
        )
    }

    private fun sendServiceActionIfRunning(action: String, extras: (Intent.() -> Unit)? = null) {
        val intent = Intent(this, PetService::class.java).apply {
            this.action = action
            extras?.invoke(this)
        }
        try {
            startService(intent)
        } catch (_: Exception) {
            // Service chưa chạy thì bỏ qua; lần bật sau sẽ đọc cài đặt mới.
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        importExecutor.shutdownNow()
    }
}
