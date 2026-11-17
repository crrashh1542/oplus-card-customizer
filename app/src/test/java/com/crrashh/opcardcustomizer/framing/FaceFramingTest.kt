package com.crrashh.opcardcustomizer.framing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 卡面取景几何的单元测试（画布按钱包卡面 1.62:1 取 810x500） */
class FaceFramingTest {

    private val canvasW = 810f
    private val canvasH = 500f

    private fun assertNear(expected: Float, actual: Float, eps: Float = 0.01f) {
        assertTrue("expected $expected but was $actual", abs(expected - actual) <= eps)
    }

    @Test
    fun `正方形图片按铺满适配`() {
        val p = FaceFraming.placement(Framing(), 1000f, 1000f, canvasW, canvasH)
        // cover = max(810/1000, 500/1000) = 0.81
        assertNear(0.81f, p.scale)
        assertNear(810f, p.width)
        assertNear(810f, p.height)
        // 水平刚好铺满，垂直溢出 310 并居中
        assertNear(0f, p.dx)
        assertNear((canvasH - 810f) / 2f, p.dy)
    }

    @Test
    fun `比例相同的图片不做任何裁切`() {
        val p = FaceFraming.placement(Framing(), 1620f, 1000f, canvasW, canvasH)
        assertNear(0.5f, p.scale)
        assertNear(0f, p.dx)
        assertNear(0f, p.dy)
        val rect = FaceFraming.sourceRect(Framing(), 1620f, 1000f, canvasW, canvasH)
        assertEquals(0, rect.left)
        assertEquals(0, rect.top)
        assertEquals(1620, rect.right)
        assertEquals(1000, rect.bottom)
    }

    @Test
    fun `没有溢出时平移被夹紧为零`() {
        // 比例与画布一致的图片在 zoom=1 时没有可移动空间
        val f = Framing(zoom = 1f, offsetX = 0.4f, offsetY = 0.4f)
        val p = FaceFraming.placement(f, 1620f, 1000f, canvasW, canvasH)
        assertNear(0f, p.dx)
        assertNear(0f, p.dy)
    }

    @Test
    fun `平移在溢出范围内生效`() {
        val f = Framing(zoom = 2f, offsetX = 0.25f, offsetY = 0f)
        val p = FaceFraming.placement(f, 1620f, 1000f, canvasW, canvasH)
        // scale = 0.5 * 2 = 1.0 → 宽 1620，溢出 (1620-810)/2 = 405
        assertNear(1.0f, p.scale)
        assertNear(-405f + 0.25f * 810f, p.dx)
        assertNear((canvasH - 1000f) / 2f, p.dy)
    }

    @Test
    fun `缩放以手势中心为锚点`() {
        // 先在中心放一张正方形图并放大 2 倍
        val start = Framing(zoom = 2f)
        val anchorX = canvasW / 2f
        val anchorY = canvasH / 2f
        val before = FaceFraming.placement(start, 1000f, 1000f, canvasW, canvasH)
        val imgX = (anchorX - before.dx) / before.scale
        val imgY = (anchorY - before.dy) / before.scale

        val after = FaceFraming.gesture(
            current = start,
            imgW = 1000f,
            imgH = 1000f,
            canvasW = canvasW,
            canvasH = canvasH,
            panX = 0f,
            panY = 0f,
            zoomFactor = 1.5f,
            anchorX = anchorX,
            anchorY = anchorY,
        )
        assertEquals(3f, after.zoom, 0.001f)

        val p = FaceFraming.placement(after, 1000f, 1000f, canvasW, canvasH)
        // 同一个原图点仍然落在锚点下
        assertNear(anchorX, p.dx + imgX * p.scale)
        assertNear(anchorY, p.dy + imgY * p.scale)
    }

    @Test
    fun `缩放与拖动同时生效且不越界`() {
        val after = FaceFraming.gesture(
            current = Framing(),
            imgW = 1000f,
            imgH = 1000f,
            canvasW = canvasW,
            canvasH = canvasH,
            panX = 5000f,
            panY = -5000f,
            zoomFactor = 2f,
            anchorX = canvasW / 2f,
            anchorY = canvasH / 2f,
        )
        assertEquals(2f, after.zoom, 0.001f)
        // 夹紧后仍然盖满画布
        val p = FaceFraming.placement(after, 1000f, 1000f, canvasW, canvasH)
        assertTrue(p.dx <= 0f && p.dx + p.width >= canvasW)
        assertTrue(p.dy <= 0f && p.dy + p.height >= canvasH)
        // 水平溢出 (1620-810)/2 = 405 → 0.5 个画布宽；垂直溢出 (1620-500)/2 = 560 → 560/500
        assertNear(0.5f, after.offsetX, 0.001f)
        assertNear(-560f / canvasH, after.offsetY, 0.001f)
    }

    @Test
    fun `缩放倍数被限制在允许区间`() {
        assertEquals(
            FaceFraming.MAX_ZOOM,
            FaceFraming.gesture(Framing(), 1000f, 1000f, canvasW, canvasH, 0f, 0f, 99f, 0f, 0f).zoom,
            0.001f,
        )
        assertEquals(
            FaceFraming.MIN_ZOOM,
            FaceFraming.gesture(
                Framing(zoom = 2f), 1000f, 1000f, canvasW, canvasH, 0f, 0f, 0.01f, 0f, 0f,
            ).zoom,
            0.001f,
        )
    }

    @Test
    fun `导出矩形与画布一致`() {
        // 正方形图铺满 1.62:1 画布：取中间 500/810 高度的一条
        val rect = FaceFraming.sourceRect(Framing(), 1000f, 1000f, canvasW, canvasH)
        assertNear(1000f, rect.width.toFloat())
        assertNear(617f, rect.height.toFloat(), 2f)
        assertEquals(0, rect.left)
        assertEquals(1000, rect.right)
        // 图片垂直居中，所以裁剪从 191 开始（不是 0）
        assertEquals(191, rect.top)
    }
}
