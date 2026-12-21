package com.example.desktoppet.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.desktoppet.R
import com.example.desktoppet.SettingsStore
import com.example.desktoppet.sprite.SpriteLoader
import com.example.desktoppet.sprite.SpritePack
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

/**
 * Màn Test sprite: chọn clip, xem lặp, thử lật ngang / xoay,
 * và đặt hướng nhìn của walk, bên tường của climb (lưu ngay).
 */
class SpriteTestActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private lateinit var preview: PetView
    private lateinit var info: TextView
    private lateinit var spinner: Spinner
    private lateinit var flipSwitch: MaterialSwitch
    private lateinit var rotateButton: MaterialButton
    private lateinit var walkGroup: MaterialButtonToggleGroup
    private lateinit var climbGroup: MaterialButtonToggleGroup

    private val handler = Handler(Looper.getMainLooper())
    private var pack: SpritePack? = null
    private var clipName = "stand"
    private var frame = 0
    private var rotation = 0f

    private val player = object : Runnable {
        override fun run() {
            val c = pack?.clips?.get(clipName) ?: return
            frame = (frame + 1) % c.frames.size
            show()
            handler.postDelayed(this, frameDelayMs())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sprite_test)
        settings = SettingsStore(this)

        preview = findViewById(R.id.preview)
        info = findViewById(R.id.infoText)
        spinner = findViewById(R.id.clipSpinner)
        flipSwitch = findViewById(R.id.flipSwitch)
        rotateButton = findViewById(R.id.rotateButton)
        walkGroup = findViewById(R.id.walkGroup)
        climbGroup = findViewById(R.id.climbGroup)
        rotateButton.text = getString(R.string.test_rotate, 0)

        flipSwitch.setOnCheckedChangeListener { _, _ -> show() }
        rotateButton.setOnClickListener {
            rotation = (rotation + 90f) % 360f
            rotateButton.text = getString(R.string.test_rotate, rotation.toInt())
            show()
        }

        // Nạp ~20 MB bitmap ngoài luồng chính.
        val app = applicationContext
        Thread {
            var loaded: SpritePack? = null
            var error: String? = null
            try {
                loaded = SpriteLoader.loadFromAssets(app)
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            val l = loaded
            val er = error
            runOnUiThread { if (!isFinishing && !isDestroyed) onLoaded(l, er) }
        }.start()
    }

    private fun onLoaded(p: SpritePack?, error: String?) {
        if (p == null) {
            info.text = getString(R.string.toast_load_failed, error ?: "?")
            return
        }
        pack = p

        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, SpriteLoader.REQUIRED_CLIPS
        )
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                clipName = SpriteLoader.REQUIRED_CLIPS[position]
                frame = 0
                show()
                restartPlayer()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        walkGroup.check(
            if (settings.walkFacingRight(p.id, p.walkFacingRight)) R.id.walkRight else R.id.walkLeft
        )
        walkGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) settings.setWalkFacingRight(p.id, checkedId == R.id.walkRight)
        }
        climbGroup.check(
            if (settings.climbWallLeft(p.id, p.climbWallLeft)) R.id.climbLeft else R.id.climbRight
        )
        climbGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) settings.setClimbWallLeft(p.id, checkedId == R.id.climbLeft)
        }

        show()
        restartPlayer()
    }

    override fun onResume() {
        super.onResume()
        if (pack != null) restartPlayer()
    }

    override fun onPause() {
        handler.removeCallbacks(player)
        super.onPause()
    }

    private fun fpsOf(): Int = (pack?.fps?.get(clipName) ?: 12f).roundToInt().coerceAtLeast(1)

    private fun frameDelayMs(): Long = 1000L / fpsOf()

    private fun restartPlayer() {
        handler.removeCallbacks(player)
        handler.postDelayed(player, frameDelayMs())
    }

    private fun show() {
        val c = pack?.clips?.get(clipName) ?: return
        val i = frame.coerceIn(0, c.frames.size - 1)
        preview.setFrame(c.frames[i], flipSwitch.isChecked, rotation)
        info.text = getString(R.string.test_info, clipName, i + 1, c.frames.size, fpsOf())
    }
}
