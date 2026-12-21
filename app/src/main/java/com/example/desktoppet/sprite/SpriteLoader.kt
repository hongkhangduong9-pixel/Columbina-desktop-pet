package com.example.desktoppet.sprite

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** Nạp gói sprite từ assets: mỗi clip là một thư mục, frame đặt tên <clip>_00.png, <clip>_01.png… */
object SpriteLoader {

    val REQUIRED_CLIPS = listOf(
        "stand", "stand_climb", "walk", "xoay_nguoi", "xoay_lai",
        "climb", "start_climb", "push", "fall", "dap_dat_climb",
        "start_eat", "eatting", "done_eatting",
        "start_thinking", "thinking", "end_thinking",
        "nhat_len", "lo_lung", "tiep_dat_nhat"
    )

    // Clip nào dùng để đo viền khi bám tường/trần và khi đứng trên sàn.
    private val WALL_CLIPS = listOf("climb", "start_climb", "stand_climb")
    private val FLOOR_CLIPS = listOf("stand", "walk")
    private const val ALPHA_MIN = 16

    fun loadFromAssets(
        context: Context,
        basePath: String = "pets/default",
        id: String = SpritePack.DEFAULT_ID
    ): SpritePack {
        val am = context.assets

        val missing = REQUIRED_CLIPS.filter { am.list("$basePath/$it").isNullOrEmpty() }
        if (missing.isNotEmpty()) {
            throw IllegalStateException("Gói pet thiếu clip: ${missing.joinToString()}")
        }

        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val clips = HashMap<String, Clip>()
        var fw = 0
        var fh = 0
        for (name in REQUIRED_CLIPS) {
            val files = (am.list("$basePath/$name") ?: emptyArray<String>())
                .filter { it.endsWith(".png") }
                .sorted()
            for (i in files.indices) {
                val expect = String.format(Locale.ROOT, "%s_%02d.png", name, i)
                if (files[i] != expect) {
                    throw IllegalStateException("Clip $name: frame không liên tục, cần $expect nhưng gặp ${files[i]}")
                }
            }
            val frames = Array(files.size) { i ->
                val bmp = am.open("$basePath/$name/${files[i]}").use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: throw IllegalStateException("Không đọc được $name/${files[i]}")
                if (fw == 0) {
                    fw = bmp.width
                    fh = bmp.height
                } else if (bmp.width != fw || bmp.height != fh) {
                    throw IllegalStateException("Frame $name/${files[i]} khác kích thước ($fw×$fh)")
                }
                bmp
            }
            clips[name] = Clip(name, frames)
        }

        // manifest.json là tuỳ chọn
        var packName = id
        var walkRight = true
        var climbLeft = true
        val fps = HashMap<String, Float>()
        try {
            val text = am.open("$basePath/manifest.json").bufferedReader().use { it.readText() }
            val m = JSONObject(text)
            packName = m.optString("name", id)
            walkRight = m.optString("walkFacing", "right") != "left"
            climbLeft = m.optString("climbWall", "left") != "right"
            val f = m.optJSONObject("fps")
            if (f != null) {
                val keys = f.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = f.optDouble(k, 0.0)
                    if (v >= 1.0) fps[k] = v.toFloat()
                }
            }
        } catch (e: IOException) {
            // không có manifest thì dùng mặc định
        } catch (e: org.json.JSONException) {
            // manifest hỏng thì bỏ qua
        }

        val pads = measurePads(clips, fw, fh)
        return SpritePack(id, packName, clips, fw, fh, walkRight, climbLeft, fps, pads[0], pads[1])
    }

    /** Trả về [viền bên khi bám tường (nhỏ nhất của trái/phải), viền dưới chân]. */
    private fun measurePads(clips: Map<String, Clip>, w: Int, h: Int): IntArray {
        var wall = w / 2
        var floor = h / 4
        val buf = IntArray(w * h)

        for (name in WALL_CLIPS) {
            val c = clips[name] ?: continue
            for (bmp in c.frames) {
                bmp.getPixels(buf, 0, w, 0, 0, w, h)
                var minX = w
                var maxX = -1
                for (yy in 0 until h) {
                    for (xx in 0 until w) {
                        if ((buf[yy * w + xx] ushr 24) > ALPHA_MIN) {
                            if (xx < minX) minX = xx
                            if (xx > maxX) maxX = xx
                        }
                    }
                }
                if (maxX >= 0) wall = minOf(wall, minX, w - 1 - maxX)
            }
        }

        for (name in FLOOR_CLIPS) {
            val c = clips[name] ?: continue
            for (bmp in c.frames) {
                bmp.getPixels(buf, 0, w, 0, 0, w, h)
                var maxY = -1
                for (yy in h - 1 downTo 0) {
                    var hit = false
                    for (xx in 0 until w) {
                        if ((buf[yy * w + xx] ushr 24) > ALPHA_MIN) {
                            hit = true
                            break
                        }
                    }
                    if (hit) {
                        maxY = yy
                        break
                    }
                }
                if (maxY >= 0) floor = minOf(floor, h - 1 - maxY)
            }
        }
        return intArrayOf(wall, floor)
    }
}
