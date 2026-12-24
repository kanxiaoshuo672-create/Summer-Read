package com.dsh.watchreader

import com.dsh.watchreader.ui.SettingsTouchController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTouchControllerTest {
    private class FakeHost : SettingsTouchController.Host {
        var scrollValue = 100
        var maxScrollValue = 300
        var target: Int? = 5
        val events = mutableListOf<String>()
        val pressedTypes = mutableListOf<Int?>()
        var invalidations = 0

        override fun touchSlop() = 10f
        override fun touchGain() = 1f
        override fun scroll() = scrollValue
        override fun setScroll(value: Int) { scrollValue = value }
        override fun maxScroll() = maxScrollValue
        override fun targetAt(x: Float, y: Float) = target
        override fun onScrollChanged() { events.add("scroll:$scrollValue") }
        override fun onPressedChanged(type: Int?) { pressedTypes.add(type) }
        override fun onCardTap(type: Int) { events.add("tap:$type") }
        override fun invalidate() { invalidations++ }
    }

    private fun touch(action: SettingsTouchController.Action, x: Float, y: Float) =
        SettingsTouchController.Touch(action, x, y)

    @Test
    fun tapOnTheSameCardDispatchesTheCardType() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.UP, 102f, 101f))
        assertEquals(listOf("tap:5"), host.events)
    }

    @Test
    fun movingBeyondSlopPreventsTheTapAndScrolls() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.MOVE, 100f, 70f))
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 70f))
        assertEquals(130, host.scrollValue)
        assertFalse(host.events.any { it.startsWith("tap:") })
        assertTrue(host.invalidations > 0)
    }

    @Test
    fun changingTargetBeforeUpDoesNotTap() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        host.target = 7
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 100f))
        assertTrue(host.events.isEmpty())
    }

    @Test
    fun childDragInterceptsAndContinuesScrolling() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        assertFalse(controller.intercept(touch(SettingsTouchController.Action.DOWN, 100f, 100f)))
        assertTrue(controller.intercept(touch(SettingsTouchController.Action.MOVE, 100f, 70f)))
        assertEquals(130, host.scrollValue)
        controller.touch(touch(SettingsTouchController.Action.MOVE, 100f, 50f))
        assertEquals(150, host.scrollValue)
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 50f))
    }

    @Test
    fun pointerAndCancelResetThePressedCard() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.OTHER, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 100f))
        assertTrue(host.events.isEmpty())
    }

    @Test
    fun downExposesThePressedCardAndUpClearsIt() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        assertEquals(listOf<Int?>(5), host.pressedTypes)
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 100f))
        assertEquals(listOf<Int?>(5, null), host.pressedTypes)
        assertEquals(listOf("tap:5"), host.events)
    }

    @Test
    fun draggingCancelsThePressHighlightImmediately() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.MOVE, 100f, 70f))
        assertEquals(listOf<Int?>(5, null), host.pressedTypes)
        assertTrue(host.pressedTypes.last() == null)
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 70f))
        assertFalse(host.events.any { it.startsWith("tap:") })
    }

    @Test
    fun childDragAndCancelAlsoClearThePressHighlight() {
        val host = FakeHost()
        val controller = SettingsTouchController(host)
        controller.intercept(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        assertTrue(controller.intercept(touch(SettingsTouchController.Action.MOVE, 100f, 70f)))
        assertEquals(listOf<Int?>(5, null), host.pressedTypes)
        controller.touch(touch(SettingsTouchController.Action.UP, 100f, 70f))

        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.CANCEL, 100f, 100f))
        assertEquals(5, host.pressedTypes[2])
        assertTrue(host.pressedTypes.last() == null)

        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.cancel()
        assertTrue(host.pressedTypes.last() == null)
    }

    @Test
    fun scrollIsClampedToThePageBounds() {
        val host = FakeHost().apply { scrollValue = 5 }
        val controller = SettingsTouchController(host)
        controller.touch(touch(SettingsTouchController.Action.DOWN, 100f, 100f))
        controller.touch(touch(SettingsTouchController.Action.MOVE, 100f, 200f))
        assertEquals(0, host.scrollValue)
    }
}
