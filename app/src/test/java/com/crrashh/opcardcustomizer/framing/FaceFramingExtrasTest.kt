package com.crrashh.opcardcustomizer.framing

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** 滑块夹紧与自动吸附的单元测试 */
class FaceFramingExtrasTest {

    private val canvasW = 810f
    private val canvasH = 500f

    @Test
    fun `滑块拖过头时偏移被夹紧到铺满范围`() {
        // 正方形图铺满：水平刚好够，垂直溢出 310/2 = 155
        val clamped = FaceFraming.clampOffset(
            Framing(zoom = 1f, offsetX = 5f, offsetY = -5f),
            1000f, 1000f, canvasW, canvasH,
        )
        assertEquals(0f, clamped.offsetX, 0.0001f)
        assertEquals(-155f / canvasH, clamped.offsetY, 0.0001f)
    }

    @Test
    fun `最大偏移随缩放变化`() {
        assertEquals(0f, FaceFraming.maxOffsetX(1f, 1620f, 1000f, canvasW, canvasH), 0.0001f)
        // 放大 2 倍：宽 1620*... 见下：cover=0.5, scale=1.0 → 宽 1620，溢出 405
        assertEquals(405f / canvasW, FaceFraming.maxOffsetX(2f, 1620f, 1000f, canvasW, canvasH), 0.0001f)
        assertEquals(max(0f, (1000f - canvasH) / 2f) / canvasH, FaceFraming.maxOffsetY(2f, 1620f, 1000f, canvasW, canvasH), 0.0001f)
    }

    @Test
    fun `接近中心时自动吸附归零`() {
        val near = Framing(zoom = 2f, offsetX = 0.01f, offsetY = -0.015f)
        val snapped = FaceFraming.snapToCenter(near)
        assertEquals(0f, snapped.offsetX, 0.0001f)
        assertEquals(0f, snapped.offsetY, 0.0001f)

        val far = Framing(zoom = 2f, offsetX = 0.2f, offsetY = -0.3f)
        val kept = FaceFraming.snapToCenter(far)
        assert(abs(kept.offsetX - 0.2f) < 0.0001f && abs(kept.offsetY + 0.3f) < 0.0001f)
    }

    @Test
    fun `吸附阈值可调`() {
        val f = Framing(zoom = 2f, offsetX = 0.03f, offsetY = 0f)
        // 默认阈值 0.02 不吸附
        assertEquals(0.03f, FaceFraming.snapToCenter(f).offsetX, 0.0001f)
        // 放宽到 0.05 就吸附
        assertEquals(0f, FaceFraming.snapToCenter(f, threshold = 0.05f).offsetX, 0.0001f)
    }
}
