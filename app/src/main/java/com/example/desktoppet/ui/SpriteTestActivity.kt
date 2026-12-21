package com.example.desktoppet.ui

import android.content.Intent
import android.os.Bundle
import android.view.Choreographer
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.desktoppet.R
import com.example.desktoppet.SettingsStore
import com.example.desktoppet.engine.BehaviorScriptParser
import com.example.desktoppet.service.PetService
import com.example.desktoppet.sprite.SpritePack
import com.example.desktoppet.sprite.SpritePackLoader
import com.google.android.material.button.MaterialButton

/** Màn hình kiểm tra từng clip sprite, thử lật/xoay và lưu walkFacing/climbWall. */
class SpriteTestActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private var spritePack: SpritePack? = null

    private lateinit var previewView: PetView
    private lateinit var txtFrameInfo: TextView
    private lateinit var txtPackInfo: TextView
    private lateinit var btnPlayPause: MaterialButton
    private lateinit var radioWalkFacing: RadioGroup
    private lateinit var radioClimbWall: RadioGroup

    private var selectedClip = "stand"
    private var frameIdx = 0
    private var playing = true
    private var flipX = false
    private var rotationDeg = 0f
    private var lastFrameNanos = 0L
    private var accumSec = 0f

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!playing) return
            if (lastFrameNanos == 0L) lastFrameNanos = frameTimeNanos
            val dt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
            lastFrameNanos = frameTimeNanos

            val clip = spritePack?.clip(selectedClip)
            if (clip != null && clip.frameCount > 0) {
                accumSec += dt
                val interval = 1f / 12f
                var changed = false
                while (accumSec >= interval) {
                    accumSec -= interval
                    frameIdx = (frameIdx + 1) % clip.frameCount
                    changed = true
                }
                if (changed) drawPreview()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sprite_test)
        settings = SettingsStore(this)

        val container = findViewById<android.widget.FrameLayout>(R.id.previewContainer)
        previewView = PetView(this)
        container.addView(previewView)

        txtFrameInfo = findViewById(R.id.txtFrameInfo)
        txtPackInfo = findViewById(R.id.txtPackInfo)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        radioWalkFacing = findViewById(R.id.radioWalkFacing)
        radioClimbWall = findViewById(R.id.radioClimbWall)

        findViewById<MaterialButton>(R.id.btnTestBack).setOnClickListener { finish() }

        val pack = SpritePackLoader.loadActiveOrDefault(this, settings.activePackId)
        spritePack = pack
        txtPackInfo.text = "Gói: ${pack.manifest.name} (${pack.frameWidth}×${pack.frameHeight} px)"

        val spinner = findViewById<Spinner>(R.id.spinnerClip)
        val clipList = BehaviorScriptParser.REQUIRED_CLIPS
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, clipList)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedClip = clipList[position]
                frameIdx = 0
                accumSec = 0f
                drawPreview()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        btnPlayPause.setOnClickListener {
            playing = !playing
            btnPlayPause.text = if (playing) "Tạm dừng" else "Phát tiếp"
            lastFrameNanos = 0L
            if (playing) Choreographer.getInstance().postFrameCallback(frameCallback)
        }

        findViewById<MaterialButton>(R.id.btnFlipH).setOnClickListener {
            flipX = !flipX
            drawPreview()
        }
        findViewById<MaterialButton>(R.id.btnRotate90).setOnClickListener {
            rotationDeg = (rotationDeg + 90f) % 360f
            drawPreview()
        }
        findViewById<MaterialButton>(R.id.btnPrevFrame).setOnClickListener {
            val count = spritePack?.frameCount(selectedClip) ?: 1
            frameIdx = (frameIdx - 1 + count) % count
            drawPreview()
        }
        findViewById<MaterialButton>(R.id.btnNextFrame).setOnClickListener {
            val count = spritePack?.frameCount(selectedClip) ?: 1
            frameIdx = (frameIdx + 1) % count
            drawPreview()
        }

        syncOrientationRadios(pack)

        findViewById<MaterialButton>(R.id.btnSaveOrientation).setOnClickListener {
            val walk = if (radioWalkFacing.checkedRadioButtonId == R.id.rbWalkRight) "right" else "left"
            val climb = if (radioClimbWall.checkedRadioButtonId == R.id.rbClimbRight) "right" else "left"
            settings.walkFacingOverride = walk
            settings.climbWallOverride = climb
            notifyServiceConfigChanged()
            Toast.makeText(this, "Đã lưu: walkFacing=$walk, climbWall=$climb", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btnResetOrientation).setOnClickListener {
            settings.clearOrientationOverrides()
            syncOrientationRadios(pack)
            notifyServiceConfigChanged()
            Toast.makeText(this, "Đã khôi phục theo manifest của gói", Toast.LENGTH_SHORT).show()
        }

        drawPreview()
    }

    private fun syncOrientationRadios(pack: SpritePack) {
        val walk = settings.getEffectiveWalkFacing(pack.manifest)
        val climb = settings.getEffectiveClimbWall(pack.manifest)
        findViewById<RadioButton>(if (walk == "right") R.id.rbWalkRight else R.id.rbWalkLeft).isChecked = true
        findViewById<RadioButton>(if (climb == "right") R.id.rbClimbRight else R.id.rbClimbLeft).isChecked = true
    }

    private fun drawPreview() {
        val clip = spritePack?.clip(selectedClip) ?: return
        val total = clip.frameCount
        val safeIdx = frameIdx.coerceIn(0, (total - 1).coerceAtLeast(0))
        previewView.updateFrame(clip.frameAt(safeIdx), rotationDeg, flipX)
        txtFrameInfo.text = "Clip: $selectedClip · Frame ${safeIdx + 1}/$total · Xoay ${rotationDeg.toInt()}° · Lật: ${if (flipX) "Có" else "Không"}"
    }

    private fun notifyServiceConfigChanged() {
        val intent = Intent(this, PetService::class.java).apply {
            action = PetService.ACTION_RELOAD_SETTINGS
        }
        try {
            startService(intent)
        } catch (_: Exception) {
            // Service chưa chạy thì bỏ qua; lần bật sau sẽ đọc giá trị mới.
        }
    }

    override fun onResume() {
        super.onResume()
        if (playing) {
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    override fun onPause() {
        super.onPause()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        spritePack?.recycle()
        spritePack = null
    }
}
