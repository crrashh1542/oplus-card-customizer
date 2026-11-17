package com.crrashh.opcardcustomizer.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.crrashh.opcardcustomizer.framing.Framing
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 卡面的导入 / 导出（ZIP）。
 *
 * 导出结构（写入 `Download/OpCardCustomizer/` 下的 zip 文件）：
 *
 * ```
 * xxx.zip
 * ├── face.jpg     # 按当前取景渲染出来的卡面（1080 宽）
 * ├── source.jpg   # 编辑用的原始图片，导入后可以继续调缩放/位置
 * └── meta.json    # 卡名 + 取景参数（zoom / offsetX / offsetY）
 * ```
 *
 * 导入时优先用 `source.jpg` 恢复可编辑状态；只有 `face.jpg` 的旧包就当成一张普通图片。
 */
internal object FaceArchive {

    private const val TAG = "OpCardCustomizer"
    private const val EXPORT_DIR = "OpCardCustomizer"

    private const val ENTRY_FACE = "face.jpg"
    private const val ENTRY_SOURCE = "source.jpg"
    private const val ENTRY_META = "meta.json"

    data class Loaded(val bitmap: Bitmap, val framing: Framing)

    /**
     * 导出 ZIP。
     *
     * @param rendered 已按取景渲染好的卡面 JPEG 字节
     * @param source   编辑用的原始图片
     * @return 导出后的位置描述（用于提示），失败返回 null
     */
    fun export(
        context: Context,
        rendered: ByteArray,
        source: Bitmap,
        framing: Framing,
        cardName: String?,
    ): String? {
        val meta = JSONObject().apply {
            put("version", 1)
            put("card", cardName.orEmpty())
            put("zoom", framing.zoom.toDouble())
            put("offsetX", framing.offsetX.toDouble())
            put("offsetY", framing.offsetY.toDouble())
            put("exportedAt", System.currentTimeMillis())
        }
        val fileName = "opcard_" + System.currentTimeMillis() + ".zip"
        return try {
            val out = openExportStream(context, fileName) ?: return null
            out.stream.use { raw ->
                ZipOutputStream(raw).use { zip ->
                    zip.putNextEntry(ZipEntry(ENTRY_FACE))
                    zip.write(rendered)
                    zip.closeEntry()

                    val src = ByteArrayOutputStream().also {
                        source.compress(Bitmap.CompressFormat.JPEG, 92, it)
                    }.toByteArray()
                    zip.putNextEntry(ZipEntry(ENTRY_SOURCE))
                    zip.write(src)
                    zip.closeEntry()

                    zip.putNextEntry(ZipEntry(ENTRY_META))
                    zip.write(meta.toString().toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            out.finish?.invoke()
            out.describe
        } catch (t: Throwable) {
            Log.e(TAG, "导出卡面失败: $t")
            null
        }
    }

    /** 导入 ZIP；失败返回 null */
    fun import(context: Context, uri: Uri): Loaded? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                var face: ByteArray? = null
                var source: ByteArray? = null
                var metaJson: JSONObject? = null
                ZipInputStream(raw).use { zip ->
                    var entry: ZipEntry? = zip.nextEntry
                    while (entry != null) {
                        val bytes = zip.readBytes()
                        when (entry.name.substringAfterLast('/')) {
                            ENTRY_FACE -> face = bytes
                            ENTRY_SOURCE -> source = bytes
                            ENTRY_META -> metaJson = runCatching {
                                JSONObject(String(bytes, Charsets.UTF_8))
                            }.getOrNull()
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                val bitmap = decode(source) ?: decode(face) ?: return null
                val framing = framingOf(metaJson)
                Loaded(bitmap, framing)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "导入卡面失败: $t")
            null
        }
    }

    private fun framingOf(meta: JSONObject?): Framing {
        if (meta == null) return Framing()
        return Framing(
            zoom = meta.optDouble("zoom", 1.0).toFloat().coerceIn(1f, 5f),
            offsetX = meta.optDouble("offsetX", 0.0).toFloat(),
            offsetY = meta.optDouble("offsetY", 0.0).toFloat(),
        )
    }

    private fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        } catch (t: Throwable) {
            null
        }
    }

    // ---------------------------------------------------------------------

    private class ExportTarget(
        val stream: java.io.OutputStream,
        val describe: String,
        val finish: (() -> Unit)?,
    )

    /** API 29+ 走 MediaStore 写公共下载目录；更老的版本退回应用专属目录（无权限要求） */
    private fun openExportStream(context: Context, fileName: String): ExportTarget? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_DIR,
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                val stream = resolver.openOutputStream(uri) ?: return null
                ExportTarget(
                    stream = stream,
                    describe = "Download/$EXPORT_DIR/$fileName",
                    finish = {
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    },
                )
            } else {
                val dir = File(
                    context.getExternalFilesDir(null) ?: context.filesDir,
                    EXPORT_DIR,
                )
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                ExportTarget(
                    stream = file.outputStream(),
                    describe = file.absolutePath,
                    finish = null,
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "打开导出目录失败: $t")
            null
        }
    }
}
