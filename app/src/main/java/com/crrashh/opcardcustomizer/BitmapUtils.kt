package com.crrashh.opcardcustomizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

object BitmapUtils {

    /** 按最大边长抽样解码，避免大图 OOM */
    fun decodeSampled(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (t: Throwable) {
            null
        }
    }

    fun decodeScaled(path: String, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (t: Throwable) {
            null
        }
    }

    /** 从文件路径按最大边长抽样解码（调试入口用） */
    fun decodeSampled(path: String, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * 居中裁剪到指定宽高比（调试入口用，不做交互式裁剪）。
     *
     * @param ratio 宽/高
     */
    fun centerCropToRatio(src: Bitmap, ratio: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val targetW: Int
        val targetH: Int
        if (w.toFloat() / h > ratio) {
            targetH = h
            targetW = (h * ratio).roundToInt().coerceAtMost(w)
        } else {
            targetW = w
            targetH = (w / ratio).roundToInt().coerceAtMost(h)
        }
        val left = (w - targetW) / 2
        val top = (h - targetH) / 2
        return cropAndScale(src, Rect(left, top, left + targetW, top + targetH), CardStore.OUTPUT_WIDTH)
            ?: src
    }

    /**
     * 按原图坐标裁剪，并缩放到 [outputWidth] 宽。
     *
     * 放大倍数较大时裁剪区域可能小于 [outputWidth]，这里会**放大**到目标宽度：
     * 宁可让输出尺寸统一（钱包按 ~960px 显示），也不要导出几百像素的小图。
     *
     * @param cropRect 原图像素坐标
     */
    fun cropAndScale(src: Bitmap, cropRect: Rect, outputWidth: Int): Bitmap? {
        val x = cropRect.left.coerceIn(0, src.width - 1)
        val y = cropRect.top.coerceIn(0, src.height - 1)
        val w = minOf(cropRect.width(), src.width - x)
        val h = minOf(cropRect.height(), src.height - y)
        if (w <= 0 || h <= 0) return null

        val cropped = Bitmap.createBitmap(src, x, y, w, h)
        val s = outputWidth.toFloat() / cropped.width
        return if (kotlin.math.abs(s - 1f) < 0.01f) {
            cropped
        } else {
            Bitmap.createScaledBitmap(
                cropped,
                max(1, (cropped.width * s).roundToInt()),
                max(1, (cropped.height * s).roundToInt()),
                true
            )
        }
    }

    fun saveJpeg(bitmap: Bitmap, file: File, quality: Int = 88): Boolean = try {
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
        true
    } catch (t: Throwable) {
        false
    }
}
