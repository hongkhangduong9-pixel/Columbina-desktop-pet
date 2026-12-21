package com.example.desktoppet.sprite

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

sealed class PackImportResult {
    data class Success(val packId: String, val manifest: PackManifest, val totalFrames: Int) : PackImportResult()
    data class Failure(val message: String) : PackImportResult()
}

/** Nhập gói pet từ file zip qua SAF, có chặn zip-slip và kiểm tra đủ 19 clip trước khi kích hoạt. */
object PackImporter {
    private const val MAX_ENTRIES = 2000
    private const val MAX_TOTAL_BYTES = 64L * 1024L * 1024L // 64 MB giải nén tối đa

    fun importZip(context: Context, uri: Uri): PackImportResult {
        val petsRoot = File(context.filesDir, "pets")
        if (!petsRoot.exists() && !petsRoot.mkdirs()) {
            return PackImportResult.Failure("Không tạo được thư mục lưu gói pet.")
        }

        val timestamp = System.currentTimeMillis()
        val stagingDir = File(petsRoot, "_staging_$timestamp")
        stagingDir.mkdirs()

        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return failAndCleanup(stagingDir, "Không mở được file zip đã chọn.")

            val stagingCanonical = stagingDir.canonicalPath + File.separator
            var entryCount = 0
            var totalBytes = 0L
            val buffer = ByteArray(8192)

            stream.use { input ->
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        entryCount++
                        if (entryCount > MAX_ENTRIES) {
                            return failAndCleanup(stagingDir, "File zip có quá nhiều mục (> $MAX_ENTRIES).")
                        }

                        val rawName = entry.name.replace('\\', '/')
                        if (rawName.startsWith("/") || rawName.contains("..")) {
                            return failAndCleanup(stagingDir, "Phát hiện đường dẫn không an toàn trong zip: $rawName")
                        }

                        val outFile = File(stagingDir, rawName)
                        val outCanonical = outFile.canonicalPath
                        if (!outCanonical.startsWith(stagingCanonical) && outCanonical + File.separator != stagingCanonical) {
                            return failAndCleanup(stagingDir, "Bị chặn zip-slip: $rawName")
                        }

                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val read = zis.read(buffer)
                                    if (read <= 0) break
                                    totalBytes += read
                                    if (totalBytes > MAX_TOTAL_BYTES) {
                                        return failAndCleanup(stagingDir, "Dung lượng giải nén vượt quá 64 MB.")
                                    }
                                    fos.write(buffer, 0, read)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            // Hỗ trợ cả zip có 1 thư mục bao ngoài (vd: B2_pixel/stand/...) lẫn đặt trực tiếp <clip>/...
            val contentRoot = resolvePackRoot(stagingDir)
            val validation = SpritePackLoader.validateDirectory(contentRoot)
            if (!validation.valid) {
                val preview = validation.errors.take(12).joinToString("\n")
                val extra = if (validation.errors.size > 12) "\n...và ${validation.errors.size - 12} lỗi khác." else ""
                return failAndCleanup(stagingDir, "Gói pet không hợp lệ:\n$preview$extra")
            }

            val packId = "pack_$timestamp"
            val targetDir = File(petsRoot, packId)
            val moved = if (contentRoot == stagingDir) {
                stagingDir.renameTo(targetDir)
            } else {
                val ok = contentRoot.renameTo(targetDir)
                stagingDir.deleteRecursively()
                ok
            }
            if (!moved) {
                stagingDir.deleteRecursively()
                return PackImportResult.Failure("Không thể di chuyển gói pet vào thư mục ứng dụng.")
            }

            val manifestFile = File(targetDir, "manifest.json")
            val manifest = PackManifest.parseJson(if (manifestFile.isFile) manifestFile.readText() else null)
            return PackImportResult.Success(packId, manifest, validation.totalFrames)
        } catch (e: Exception) {
            return failAndCleanup(stagingDir, "Lỗi khi nhập gói pet: ${e.message ?: "không xác định"}")
        }
    }

    private fun resolvePackRoot(stagingDir: File): File {
        val children = stagingDir.listFiles()?.filter { it.name != "__MACOSX" }.orEmpty()
        val hasDirectClip = children.any { it.isDirectory && it.name == "stand" }
        if (hasDirectClip) return stagingDir
        val subDirs = children.filter { it.isDirectory }
        if (subDirs.size == 1) return subDirs[0]
        return stagingDir
    }

    private fun failAndCleanup(stagingDir: File, message: String): PackImportResult.Failure {
        stagingDir.deleteRecursively()
        return PackImportResult.Failure(message)
    }

    fun deleteImportedPack(context: Context, packId: String) {
        if (packId == SpritePackLoader.DEFAULT_PACK_ID) return
        val dir = File(File(context.filesDir, "pets"), packId)
        if (dir.exists()) dir.deleteRecursively()
    }
}
