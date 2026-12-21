package com.example.desktoppet

import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Màn hình chính (giai đoạn 1): chỉ hiện pet mẫu và xác nhận sprite đã nằm trong assets. */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        showPreview()
        showAssetStatus()
    }

    // Vẽ frame đầu của clip "stand", phóng to kiểu nearest-neighbor cho nét pixel.
    private fun showPreview() {
        try {
            assets.open("$PET_ROOT/stand/stand_00.png").use { input ->
                val bitmap = BitmapFactory.decodeStream(input) ?: return
                val drawable = BitmapDrawable(resources, bitmap)
                drawable.isFilterBitmap = false
                findViewById<ImageView>(R.id.petPreview).setImageDrawable(drawable)
            }
        } catch (e: Exception) {
            // Không có sprite thì bỏ qua, dòng trạng thái bên dưới sẽ báo.
        }
    }

    // Đếm số clip và frame trong assets/pets/default.
    private fun showAssetStatus() {
        val clips = assets.list(PET_ROOT).orEmpty()
        val frames = clips.sumOf { assets.list("$PET_ROOT/$it").orEmpty().size }
        val text = if (clips.isEmpty()) {
            getString(R.string.home_assets_missing)
        } else {
            getString(R.string.home_assets_ok, clips.size, frames)
        }
        findViewById<TextView>(R.id.assetsText).text = text
    }

    private companion object {
        const val PET_ROOT = "pets/default"
    }
}
