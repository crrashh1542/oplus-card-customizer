package com.crrashh.opcardcustomizer.framing

import kotlin.math.max

/**
 * 卡面取景的纯几何计算（与 Compose 无关，便于单元测试）。
 *
 * 坐标系约定：
 *  - `canvas`：卡面窗口的像素尺寸（钱包里卡面的显示区域）
 *  - `image` ：原图像素尺寸
 *  - [Framing.zoom]     ：相对「铺满窗口」的放大倍数，1 = 正好铺满
 *  - [Framing.offsetX]  ：水平平移量，按窗口宽度归一化（0.5 表示半个窗口宽）
 *  - [Framing.offsetY]  ：垂直平移量，按窗口高度归一化
 *
 * 所有平移都会被夹紧，保证图片始终盖满窗口（不会露出背景）。
 */
data class Framing(
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/** 原图像素坐标下的矩形（不用 android.graphics.Rect，方便 JVM 单测） */
data class FrameRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object FaceFraming {

    /** 最小放大倍数：1 = 铺满，不允许缩到露出背景 */
    const val MIN_ZOOM = 1f

    /** 最大放大倍数 */
    const val MAX_ZOOM = 5f

    /** 自动吸附：偏移小于这个比例（相对画布尺寸）时归零 */
    const val SNAP_THRESHOLD = 0.02f

    /** 图片绘制到画布上的位置与尺寸（画布像素） */
    data class Placement(
        val scale: Float,
        val width: Float,
        val height: Float,
        val dx: Float,
        val dy: Float,
    )

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    /** 让图片铺满画布所需的缩放倍率 */
    fun coverScale(imgW: Float, imgH: Float, canvasW: Float, canvasH: Float): Float {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) return 1f
        return max(canvasW / imgW, canvasH / imgH)
    }

    fun placement(
        framing: Framing,
        imgW: Float,
        imgH: Float,
        canvasW: Float,
        canvasH: Float,
    ): Placement {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) {
            return Placement(1f, 0f, 0f, 0f, 0f)
        }
        val scale = coverScale(imgW, imgH, canvasW, canvasH) * clampZoom(framing.zoom)
        val w = imgW * scale
        val h = imgH * scale
        val maxShiftX = max(0f, (w - canvasW) / 2f)
        val maxShiftY = max(0f, (h - canvasH) / 2f)
        val shiftX = (framing.offsetX * canvasW).coerceIn(-maxShiftX, maxShiftX)
        val shiftY = (framing.offsetY * canvasH).coerceIn(-maxShiftY, maxShiftY)
        return Placement(
            scale = scale,
            width = w,
            height = h,
            dx = (canvasW - w) / 2f + shiftX,
            dy = (canvasH - h) / 2f + shiftY,
        )
    }

    /**
     * 处理一次拖动 / 缩放手势。
     *
     * 缩放以 ([anchorX], [anchorY])（画布像素，一般传手势中心）为锚点：
     * 锚点下方的那个原图点保持不动，然后再叠加 [panX] / [panY] 的平移，
     * 最后把平移夹紧到「仍然盖满窗口」的范围内。
     */
    fun gesture(
        current: Framing,
        imgW: Float,
        imgH: Float,
        canvasW: Float,
        canvasH: Float,
        panX: Float,
        panY: Float,
        zoomFactor: Float,
        anchorX: Float,
        anchorY: Float,
    ): Framing {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) return current

        val before = placement(current, imgW, imgH, canvasW, canvasH)
        val newZoom = clampZoom(current.zoom * zoomFactor)
        val scale = coverScale(imgW, imgH, canvasW, canvasH) * newZoom

        // 锚点对应的原图位置在缩放前后保持不变
        val imgX = (anchorX - before.dx) / before.scale
        val imgY = (anchorY - before.dy) / before.scale

        val w = imgW * scale
        val h = imgH * scale
        val dx = anchorX - imgX * scale + panX
        val dy = anchorY - imgY * scale + panY

        val maxShiftX = max(0f, (w - canvasW) / 2f)
        val maxShiftY = max(0f, (h - canvasH) / 2f)
        val baseX = (canvasW - w) / 2f
        val baseY = (canvasH - h) / 2f
        val shiftX = (dx - baseX).coerceIn(-maxShiftX, maxShiftX)
        val shiftY = (dy - baseY).coerceIn(-maxShiftY, maxShiftY)
        return Framing(
            zoom = newZoom,
            offsetX = shiftX / canvasW,
            offsetY = shiftY / canvasH,
        )
    }

    /**
     * 把偏移夹紧到「仍然铺满画布」的范围内，缩放保持不变。
     * 滑块拖动后用它把状态纠正回合法值，避免滑块位置和画面不一致。
     */
    fun clampOffset(
        framing: Framing,
        imgW: Float,
        imgH: Float,
        canvasW: Float,
        canvasH: Float,
    ): Framing {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) return framing
        val maxShiftX = maxOffsetX(framing.zoom, imgW, imgH, canvasW, canvasH) * canvasW
        val maxShiftY = maxOffsetY(framing.zoom, imgW, imgH, canvasW, canvasH) * canvasH
        val shiftX = (framing.offsetX * canvasW).coerceIn(-maxShiftX, maxShiftX)
        val shiftY = (framing.offsetY * canvasH).coerceIn(-maxShiftY, maxShiftY)
        return Framing(
            zoom = clampZoom(framing.zoom),
            offsetX = if (canvasW > 0f) shiftX / canvasW else 0f,
            offsetY = if (canvasH > 0f) shiftY / canvasH else 0f,
        )
    }

    /** 水平方向允许的最大归一化偏移（0 表示这个缩放级别下无法左右移动） */
    fun maxOffsetX(zoom: Float, imgW: Float, imgH: Float, canvasW: Float, canvasH: Float): Float {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) return 0f
        val scale = coverScale(imgW, imgH, canvasW, canvasH) * clampZoom(zoom)
        return max(0f, (imgW * scale - canvasW) / 2f) / canvasW
    }

    /** 垂直方向允许的最大归一化偏移 */
    fun maxOffsetY(zoom: Float, imgW: Float, imgH: Float, canvasW: Float, canvasH: Float): Float {
        if (imgW <= 0f || imgH <= 0f || canvasW <= 0f || canvasH <= 0f) return 0f
        val scale = coverScale(imgW, imgH, canvasW, canvasH) * clampZoom(zoom)
        return max(0f, (imgH * scale - canvasH) / 2f) / canvasH
    }

    /**
     * 自动吸附：偏移已经接近中心线（< [threshold] 个画布尺寸）时直接归零。
     *
     * @param threshold 归一化阈值，默认 [SNAP_THRESHOLD]
     */
    fun snapToCenter(
        framing: Framing,
        threshold: Float = SNAP_THRESHOLD,
    ): Framing {
        val sx = if (kotlin.math.abs(framing.offsetX) <= threshold) 0f else framing.offsetX
        val sy = if (kotlin.math.abs(framing.offsetY) <= threshold) 0f else framing.offsetY
        return framing.copy(offsetX = sx, offsetY = sy)
    }

    /** 导出用：画布正好覆盖的那块原图矩形 */    fun sourceRect(
        framing: Framing,
        imgW: Float,
        imgH: Float,
        canvasW: Float,
        canvasH: Float,
    ): FrameRect {
        val p = placement(framing, imgW, imgH, canvasW, canvasH)
        if (p.scale <= 0f || p.width <= 0f || p.height <= 0f) {
            return FrameRect(0, 0, imgW.toInt(), imgH.toInt())
        }
        fun toX(screenX: Float): Int =
            ((screenX - p.dx) / p.scale).toInt().coerceIn(0, imgW.toInt().coerceAtLeast(1))
        fun toY(screenY: Float): Int =
            ((screenY - p.dy) / p.scale).toInt().coerceIn(0, imgH.toInt().coerceAtLeast(1))

        val maxRight = imgW.toInt().coerceAtLeast(1)
        val maxBottom = imgH.toInt().coerceAtLeast(1)
        val left = toX(0f).coerceIn(0, maxRight - 1)
        val top = toY(0f).coerceIn(0, maxBottom - 1)
        val right = toX(canvasW).coerceIn(left + 1, maxRight)
        val bottom = toY(canvasH).coerceIn(top + 1, maxBottom)
        return FrameRect(left, top, right, bottom)
    }
}
