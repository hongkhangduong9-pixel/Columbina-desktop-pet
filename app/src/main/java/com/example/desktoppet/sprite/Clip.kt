package com.example.desktoppet.sprite

import android.graphics.Bitmap

/** Một clip sprite gồm danh sách frame Bitmap (ARGB_8888) theo thứ tự 00..N-1. */
class Clip(
    val name: String,
    val frames: Array<Bitmap>,
    val fpsOverride: Float? = null
) {
    val frameCount: Int get() = frames.size

    fun frameAt(index: Int): Bitmap {
        val safe = if (frames.isEmpty()) return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        else index.coerceIn(0, frames.size - 1)
        return frames[safe]
    }

    fun recycle() {
        for (bmp in frames) {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}
