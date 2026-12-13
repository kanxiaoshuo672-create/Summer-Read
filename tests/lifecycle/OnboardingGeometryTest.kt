package com.dsh.watchreader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingGeometryTest {
    @Test
    fun panelActionsAndProgressStayInsideTheRoundScreen() {
        for (size in listOf(466f, 400f, 360f, 320f, 280f)) {
            val frame = OnboardingGeometry.frameFor(size, size)
            val cx = size / 2f
            val cy = size / 2f
            val radius = size / 2f

            assertInside(frame.panel, cx, cy, radius, "panel@$size")
            assertInside(frame.skip, cx, cy, radius, "skip@$size")
            assertInside(frame.next, cx, cy, radius, "next@$size")
            assertTrue("标题应在面板上方", frame.titleCenterY < frame.subtitleCenterY)
            assertTrue("副标题应完整落在面板上方", frame.subtitleCenterY < frame.panel.top)
            assertTrue("面板不能压住操作按钮", frame.panel.bottom < frame.skip.top)
            assertTrue("跳过与继续之间要有间隔", frame.skip.right < frame.next.left)
            assertTrue("进度点应在按钮下方", frame.progressY > frame.skip.bottom)
            assertTrue("进度点不能越过屏幕底边", frame.progressY + 3 * (size / 233f) < size)
            assertTrue("标题可绘制宽度必须为正", frame.titleMaxWidth > 0f && frame.titleMaxHeight > 0f)
            assertTrue("副标题可绘制宽度必须为正", frame.subtitleMaxWidth > 0f && frame.subtitleMaxHeight > 0f)
        }
    }

    @Test
    fun titleWidthUsesTheChordAtTheTitleBand() {
        val frame = OnboardingGeometry.frameFor(466f, 466f)
        val radius = frame.radius
        val halfChordAtTitleTop = kotlin.math.sqrt(
            (radius * radius - (frame.titleCenterY - frame.titleMaxHeight / 2f - frame.height / 2f) *
                (frame.titleCenterY - frame.titleMaxHeight / 2f - frame.height / 2f)).coerceAtLeast(0f),
        )
        assertTrue(
            "标题半宽应小于标题上沿的圆弦半宽",
            frame.titleMaxWidth / 2f < halfChordAtTitleTop,
        )
    }

    private fun assertInside(
        bounds: OnboardingBounds,
        cx: Float,
        cy: Float,
        radius: Float,
        label: String,
    ) {
        val epsilon = 0.01f
        for (x in listOf(bounds.left, bounds.right)) {
            for (y in listOf(bounds.top, bounds.bottom)) {
                val dx = x - cx
                val dy = y - cy
                assertTrue(
                    "$label corner ($x,$y) outside round screen",
                    dx * dx + dy * dy <= radius * radius + epsilon,
                )
            }
        }
    }

    @Test
    fun zeroSizeDoesNotProduceNegativeGeometry() {
        val frame = OnboardingGeometry.frameFor(0f, 0f)
        assertEquals(0f, frame.radius, 0f)
        assertTrue(frame.panel.width >= 0f)
        assertTrue(frame.panel.height >= 0f)
    }
}
