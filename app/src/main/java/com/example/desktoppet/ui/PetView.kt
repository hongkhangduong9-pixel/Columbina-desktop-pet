package com.example.desktoppet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

interface PetTouchListener {
    fun onPetTouchDown(rawX: Float, rawY: Float, eventTimeMs: Long): Boolean
    fun onPetTouchMove(rawX: Float, rawY: Float, eventTimeMs: Long)
    fun onPetTouchUp(rawX: Float, rawY: Float, eventTimeMs: Long)
    fun onPetTouchCancel(eventTimeMs: Long)
}

/**
 * View thuần vẽ sprite pixel art bằng Canvas (nearest-neighbor, không cấp phát trong onDraw).
 * Có HUD nhỏ hiển thị FPS và RAM khi người dùng bật trong cài đặt.
 */
class PetView(context: Context) : View(context) {

    var touchListener: PetTouchListener? = null

    private var currentBitmap: Bitmap? = null
    private var rotationDeg: Float = 0f
    private var flipX: Boolean = false
    private var showHud: Boolean = false
    private var hudText: String = ""

    private val spritePaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 20, 24, 36)
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10f * resources.displayMetrics.density
        textAlign = Paint.Align.CENTER
    }

    private val drawMatrix = Matrix()
    private val hudRect = RectF()
    private val hudPadH = 5f * resources.displayMetrics.density
    private val hudPadV = 2f * resources.displayMetrics.density

    fun updateFrame(bitmap: Bitmap?, rotationDeg: Float, flipX: Boolean) {
        this.currentBitmap = bitmap
        this.rotationDeg = rotationDeg
        this.flipX = flipX
        invalidate()
    }

    fun updateHud(enabled: Boolean, text: String) {
        val changed = (this.showHud != enabled) || (enabled && this.hudText != text)
        this.showHud = enabled
        this.hudText = text
        if (changed) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (bmp != null && !bmp.isRecycled && vw > 0f && vh > 0f) {
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val scale = minOf(vw / bw, vh / bh)

            drawMatrix.reset()
            drawMatrix.postTranslate(-bw * 0.5f, -bh * 0.5f)
            drawMatrix.postScale(if (flipX) -scale else scale, scale)
            drawMatrix.postRotate(rotationDeg)
            drawMatrix.postTranslate(vw * 0.5f, vh * 0.5f)

            canvas.drawBitmap(bmp, drawMatrix, spritePaint)
        }

        if (showHud && hudText.isNotEmpty()) {
            val textW = hudTextPaint.measureText(hudText)
            val fm = hudTextPaint.fontMetrics
            val textH = fm.descent - fm.ascent
            val boxW = (textW + hudPadH * 2f).coerceAtMost(vw)
            val boxH = textH + hudPadV * 2f
            val left = (vw - boxW) * 0.5f
            val top = 2f * resources.displayMetrics.density
            hudRect.set(left, top, left + boxW, top + boxH)
            canvas.drawRoundRect(hudRect, boxH * 0.5f, boxH * 0.5f, hudBgPaint)
            val baseline = hudRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(hudText, hudRect.centerX(), baseline, hudTextPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val listener = touchListener ?: return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> listener.onPetTouchDown(event.rawX, event.rawY, event.eventTime)
            MotionEvent.ACTION_MOVE -> {
                listener.onPetTouchMove(event.rawX, event.rawY, event.eventTime)
                true
            }
            MotionEvent.ACTION_UP -> {
                listener.onPetTouchUp(event.rawX, event.rawY, event.eventTime)
                performClick()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                listener.onPetTouchCancel(event.eventTime)
                true
            }
            else -> super.onTouchEvent(event)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
