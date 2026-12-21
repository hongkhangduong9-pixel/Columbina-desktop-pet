package com.example.desktoppet.sprite

import android.graphics.Bitmap
import com.example.desktoppet.engine.ClipCatalog

class Clip(val name: String, val frames: Array<Bitmap>)

/** Một gói sprite đã nạp vào bộ nhớ. */
class SpritePack(
    val id: String,
    val name: String,
    val clips: Map<String, Clip>,
    val frameW: Int,
    val frameH: Int,
    val walkFacingRight: Boolean,
    val climbWallLeft: Boolean,
    val fps: Map<String, Float>,
    /** Viền trong suốt (px sprite) giữa thân pet và mép khung khi bám tường/trần. */
    val wallPadPx: Int,
    /** Viền trong suốt (px sprite) phía dưới chân pet. */
    val floorPadPx: Int
) : ClipCatalog {

    override fun frameCount(clip: String): Int = clips[clip]?.frames?.size ?: 0

    companion object {
        const val DEFAULT_ID = "default"
    }
}
