package com.example.desktoppet

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.desktoppet.service.PetService
import com.example.desktoppet.ui.SpriteTestActivity
import com.google.android.material.button.MaterialButton

/** Màn hình chính: một nút bật/tắt pet, một nút mở màn Test sprite. */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var mainButton: MaterialButton

    // Xin quyền thông báo xong (dù được hay không) vẫn bật pet.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startPet() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        mainButton = findViewById(R.id.mainButton)

        showPreview()
        mainButton.setOnClickListener { onMainButton() }
        findViewById<View>(R.id.testButton).setOnClickListener {
            startActivity(Intent(this, SpriteTestActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun onMainButton() {
        when {
            !Settings.canDrawOverlays(this) -> {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
            PetService.running -> {
                stopService(Intent(this, PetService::class.java))
                mainButton.postDelayed({ refreshUi() }, 300)
            }
            else -> askNotificationThenStart()
        }
    }

    private fun askNotificationThenStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startPet()
        }
    }

    private fun startPet() {
        val intent = Intent(this, PetService::class.java).setAction(PetService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
        mainButton.postDelayed({ refreshUi() }, 300)
    }

    private fun refreshUi() {
        when {
            !Settings.canDrawOverlays(this) -> {
                statusText.setText(R.string.home_status_need_permission)
                mainButton.setText(R.string.btn_grant)
            }
            PetService.running -> {
                statusText.setText(R.string.home_status_running)
                mainButton.setText(R.string.btn_stop)
            }
            else -> {
                statusText.setText(R.string.home_status_stopped)
                mainButton.setText(R.string.btn_start)
            }
        }
    }

    // Hiện frame đầu của clip "stand", phóng to nearest-neighbor cho nét pixel.
    private fun showPreview() {
        try {
            assets.open("pets/default/stand/stand_00.png").use { input ->
                val bitmap = BitmapFactory.decodeStream(input) ?: return
                val drawable = BitmapDrawable(resources, bitmap)
                drawable.isFilterBitmap = false
                findViewById<ImageView>(R.id.petPreview).setImageDrawable(drawable)
            }
        } catch (e: Exception) {
            // không có sprite thì để trống
        }
    }
}
