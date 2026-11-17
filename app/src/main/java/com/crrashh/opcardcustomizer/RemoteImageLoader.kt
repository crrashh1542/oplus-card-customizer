package com.crrashh.opcardcustomizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 卡片原图加载器。
 *
 * 列表里如果不显示卡片当前的样子，用户根本认不出哪条 URL 对应哪张卡
 * （钱包的卡面文件名都是 UUID）。这里直接按地址下载缩略图，带内存 + 磁盘缓存。
 */
internal object RemoteImageLoader {

    private const val TAG = "OpCardCustomizer"
    private const val CACHE_DIR = "url_cache"
    private const val MAX_BYTES = 4 * 1024 * 1024

    /**
     * 内存缓存按「地址 + 解码尺寸」区分。
     *
     * 之前只按地址缓存，列表缩略图解码出来的 320px 小图会被预览页直接复用，
     * 再放大到接近整屏宽度就明显发糊。
     */
    private val memory = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > 24
    }

    fun load(context: Context, url: String, maxDim: Int = 320): Bitmap? {
        val key = "$url#$maxDim"
        synchronized(memory) { memory[key]?.let { return it } }

        val file = cacheFile(context, url)
        if (file.exists()) {
            BitmapUtils.decodeScaled(file.absolutePath, maxDim)?.let {
                synchronized(memory) { memory[key] = it }
                return it
            }
        }

        val bytes = download(url) ?: return null
        try {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        } catch (t: Throwable) {
            Log.w(TAG, "缓存图片失败: $t")
        }
        val bmp = decode(bytes, maxDim) ?: return null
        synchronized(memory) { memory[key] = bmp }
        return bmp
    }

    private fun decode(bytes: ByteArray, maxDim: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    } catch (t: Throwable) {
        null
    }

    private fun download(url: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 6000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16)")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "下载缩略图失败: $t")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun cacheFile(context: Context, url: String): File {
        val name = MessageDigest.getInstance("MD5").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, CACHE_DIR), "$name.img")
    }
}
