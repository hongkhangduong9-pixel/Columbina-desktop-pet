package com.example.desktoppet.sprite

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.desktoppet.engine.BehaviorScriptParser
import org.json.JSONObject
import java.io.File
import java.io.InputStream

data class PackManifest(
    val name: String,
    val walkFacing: String,
    val climbWall: String,
    val fps: Map<String, Float>
) {
    companion object {
        fun defaultManifest(): PackManifest = PackManifest(
            name = "B2 pixel",
            walkFacing = "left",
            climbWall = "right",
            fps = emptyMap()
        )

        fun parseJson(jsonText: String?): PackManifest {
            if (jsonText.isNullOrBlank()) return defaultManifest()
            return try {
                val obj = JSONObject(jsonText)
                val name = obj.optString("name", "Gói tuỳ chỉnh").ifBlank { "Gói tuỳ chỉnh" }
                val walkRaw = obj.optString("walkFacing", "right").lowercase()
                val walkFacing = if (walkRaw == "left" || walkRaw == "right") walkRaw else "right"
                val climbRaw = obj.optString("climbWall", "left").lowercase()
                val climbWall = if (climbRaw == "left" || climbRaw == "right") climbRaw else "left"
                val fpsMap = HashMap<String, Float>()
                val fpsObj = obj.optJSONObject("fps")
                if (fpsObj != null) {
                    val keys = fpsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = fpsObj.optDouble(k, -1.0)
                        if (v >= 1.0 && v <= 60.0) {
                            fpsMap[k] = v.toFloat()
                        }
                    }
                }
                PackManifest(name, walkFacing, climbWall, fpsMap)
            } catch (_: Exception) {
                defaultManifest()
            }
        }
    }
}

/** Bộ sprite đầy đủ gồm 19 clip được nạp sẵn một lần vào RAM. */
class SpritePack(
    val id: String,
    val manifest: PackManifest,
    val clips: Map<String, Clip>,
    val frameWidth: Int,
    val frameHeight: Int
) {
    fun clip(name: String): Clip? = clips[name] ?: clips["stand"]

    fun frameCount(name: String): Int = clips[name]?.frameCount ?: 1

    fun clipNames(): Set<String> = clips.keys

    fun recycle() {
        for (c in clips.values) {
            c.recycle()
        }
    }
}

data class PackValidationResult(
    val valid: Boolean,
    val errors: List<String>,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val totalFrames: Int = 0
)

/** Nạp và kiểm tra tính hợp lệ của gói sprite từ assets hoặc thư mục ngoài. */
object SpritePackLoader {
    const val DEFAULT_PACK_ID = "default"
    private const val DEFAULT_ASSET_ROOT = "pets/default"

    private val decodeOpts = BitmapFactory.Options().apply {
        inScaled = false
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inMutable = false
    }

    private val boundsOpts = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }

    fun loadActiveOrDefault(context: Context, packId: String): SpritePack {
        if (packId != DEFAULT_PACK_ID) {
            val dir = File(File(context.filesDir, "pets"), packId)
            if (dir.isDirectory) {
                val res = loadFromDirectory(dir, packId)
                if (res.isSuccess) return res.getOrThrow()
            }
        }
        return loadDefault(context)
    }

    fun loadDefault(context: Context): SpritePack {
        val assets = context.assets
        val manifestText = try {
            assets.open("$DEFAULT_ASSET_ROOT/manifest.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
        val manifest = PackManifest.parseJson(manifestText)
        val clips = LinkedHashMap<String, Clip>()
        var fw = 0
        var fh = 0

        for (clipName in BehaviorScriptParser.REQUIRED_CLIPS) {
            val clipDir = "$DEFAULT_ASSET_ROOT/$clipName"
            val files = listSortedClipFrames(assets, clipDir, clipName)
            val frames = ArrayList<Bitmap>(files.size)
            for (fname in files) {
                val bmp = assets.open("$clipDir/$fname").use { stream ->
                    decodeBitmap(stream)
                } ?: throw IllegalStateException("Không đọc được frame $clipDir/$fname")
                if (fw == 0) {
                    fw = bmp.width
                    fh = bmp.height
                }
                frames.add(bmp)
            }
            clips[clipName] = Clip(clipName, frames.toTypedArray(), manifest.fps[clipName])
        }

        return SpritePack(
            id = DEFAULT_PACK_ID,
            manifest = manifest,
            clips = clips,
            frameWidth = fw,
            frameHeight = fh
        )
    }

    fun validateDirectory(dir: File): PackValidationResult {
        val errors = ArrayList<String>()
        if (!dir.isDirectory) {
            return PackValidationResult(false, listOf("Thư mục gói pet không tồn tại"))
        }

        var expectedW = -1
        var expectedH = -1
        var totalFrames = 0

        for (clipName in BehaviorScriptParser.REQUIRED_CLIPS) {
            val clipDir = File(dir, clipName)
            if (!clipDir.isDirectory) {
                errors.add("Thiếu thư mục clip '$clipName'")
                continue
            }
            val pngs = clipDir.listFiles { f -> f.isFile && f.name.endsWith(".png", ignoreCase = true) }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()

            if (pngs.isEmpty()) {
                errors.add("Clip '$clipName' không có file PNG nào")
                continue
            }

            val pattern = Regex("^${Regex.escape(clipName)}_(\\d+)\\.png$")
            val indexed = ArrayList<Pair<Int, String>>(pngs.size)
            var badNameFound = false
            for (fname in pngs) {
                val m = pattern.matchEntire(fname)
                if (m == null) {
                    errors.add("Clip '$clipName': tên file sai định dạng '$fname' (cần ${clipName}_NN.png)")
                    badNameFound = true
                } else {
                    indexed.add(m.groupValues[1].toInt() to fname)
                }
            }
            if (badNameFound) continue

            indexed.sortBy { it.first }
            for (i in indexed.indices) {
                if (indexed[i].first != i) {
                    errors.add("Clip '$clipName': thiếu hoặc nhảy số frame tại chỉ số ${i.toString().padStart(2, '0')}")
                    break
                }
            }

            for ((_, fname) in indexed) {
                val f = File(clipDir, fname)
                synchronized(boundsOpts) {
                    boundsOpts.outWidth = 0
                    boundsOpts.outHeight = 0
                    BitmapFactory.decodeFile(f.absolutePath, boundsOpts)
                    val w = boundsOpts.outWidth
                    val h = boundsOpts.outHeight
                    if (w <= 0 || h <= 0) {
                        errors.add("Clip '$clipName': file ảnh lỗi '$fname'")
                    } else if (expectedW < 0) {
                        expectedW = w
                        expectedH = h
                    } else if (w != expectedW || h != expectedH) {
                        errors.add("Clip '$clipName'/'$fname': kích thước ${w}×${h} khác với ${expectedW}×${expectedH}")
                    }
                    Unit
                }
            }
            totalFrames += indexed.size
        }

        val manifestFile = File(dir, "manifest.json")
        if (manifestFile.isFile) {
            try {
                JSONObject(manifestFile.readText())
            } catch (e: Exception) {
                errors.add("manifest.json sai cú pháp: ${e.message}")
            }
        }

        return PackValidationResult(
            valid = errors.isEmpty(),
            errors = errors,
            frameWidth = expectedW.coerceAtLeast(0),
            frameHeight = expectedH.coerceAtLeast(0),
            totalFrames = totalFrames
        )
    }

    fun loadFromDirectory(dir: File, id: String): Result<SpritePack> {
        val check = validateDirectory(dir)
        if (!check.valid) {
            return Result.failure(IllegalArgumentException(check.errors.joinToString("\n")))
        }
        return try {
            val manifestFile = File(dir, "manifest.json")
            val manifestText = if (manifestFile.isFile) manifestFile.readText() else null
            val manifest = PackManifest.parseJson(manifestText)

            val clips = LinkedHashMap<String, Clip>()
            var fw = 0
            var fh = 0
            for (clipName in BehaviorScriptParser.REQUIRED_CLIPS) {
                val clipDir = File(dir, clipName)
                val pattern = Regex("^${Regex.escape(clipName)}_(\\d+)\\.png$")
                val files = clipDir.listFiles { f -> f.isFile && pattern.matches(f.name) }
                    ?.sortedBy { pattern.matchEntire(it.name)!!.groupValues[1].toInt() }
                    .orEmpty()
                val frames = ArrayList<Bitmap>(files.size)
                for (file in files) {
                    val bmp = file.inputStream().use { decodeBitmap(it) }
                        ?: throw IllegalStateException("Không đọc được ${clipName}/${file.name}")
                    if (fw == 0) {
                        fw = bmp.width
                        fh = bmp.height
                    }
                    frames.add(bmp)
                }
                clips[clipName] = Clip(clipName, frames.toTypedArray(), manifest.fps[clipName])
            }
            Result.success(SpritePack(id, manifest, clips, fw, fh))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun readManifestOnly(context: Context, packId: String): PackManifest {
        if (packId != DEFAULT_PACK_ID) {
            val f = File(File(File(context.filesDir, "pets"), packId), "manifest.json")
            if (f.isFile) return PackManifest.parseJson(f.readText())
        }
        val text = try {
            context.assets.open("$DEFAULT_ASSET_ROOT/manifest.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
        return PackManifest.parseJson(text)
    }

    private fun listSortedClipFrames(assets: AssetManager, path: String, clipName: String): List<String> {
        val pattern = Regex("^${Regex.escape(clipName)}_(\\d+)\\.png$")
        return (assets.list(path) ?: emptyArray())
            .filter { pattern.matches(it) }
            .sortedBy { pattern.matchEntire(it)!!.groupValues[1].toInt() }
    }

    private fun decodeBitmap(stream: InputStream): Bitmap? {
        return synchronized(decodeOpts) {
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }
}
