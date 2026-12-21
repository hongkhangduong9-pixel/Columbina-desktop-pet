package com.example.desktoppet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Vẽ một frame sprite ở giữa view, cao bằng cạnh ngắn của view, phóng to nearest-neighbor.
 * Có thể lật ngang và xoay quanh tâm. Chỉ vẽ lại khi frame hoặc phép biến đổi đổi.
 */
class PetView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private var flipX = false
    private var angle = 0f

    private val paint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private val dst = RectF()

    fun setFrame(bmp: Bitmap?, flip: Boolean, rotation: Float) {
        if (bmp === bitmap && flip == flipX && rotation == angle) return
        bitmap = bmp
        flipX = flip
        angle = rotation
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        val size = minOf(width, height).toFloat()
        val dh = size
        val dw = size * bmp.width / bmp.height
        dst.set(-dw / 2f, -dh / 2f, dw / 2f, dh / 2f)

        val saved = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.rotate(angle)
        if (flipX) canvas.scale(-1f, 1f)
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restoreToCount(saved)
    }
}
