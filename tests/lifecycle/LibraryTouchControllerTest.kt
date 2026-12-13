package com.dsh.watchreader

import com.dsh.watchreader.ui.LibraryTouchController
import com.dsh.watchreader.ui.library.LibraryLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTouchControllerTest {
    private class FakeScheduler : LibraryTouchController.Scheduler {
        val tasks = mutableListOf<Pair<Runnable, Long>>()
        override fun postDelayed(task: Runnable, delayMs: Long) {
            tasks.add(task to delayMs)
        }
        override fun remove(task: Runnable) {
            tasks.removeAll { it.first === task }
        }
        fun runAll() {
            val copy = tasks.map { it.first }
            tasks.clear()
            copy.forEach { it.run() }
        }
    }

    private class FakeHost : LibraryTouchController.Host {
        var scrollValue = 50
        var maxScrollValue = 100
        var tab = 0f
        var tabMax = 40f
        var tabIndex = 1
        var tabLeftValue = 0f
        var tabRightValue = 100f
        var emptyVisible = false
        var emptyContains = false
        var bounds: LibraryLayout.ActionBounds? = LibraryLayout.ActionBounds(
            pinLeft = 0f, pinTop = 0f, pinRight = 40f, pinBottom = 40f,
            deleteLeft = 60f, deleteTop = 0f, deleteRight = 100f, deleteBottom = 40f,
        )
        val events = mutableListOf<String>()
        var invalidations = 0

        override fun unit() = 1f
        override fun listTop() = 0f
        override fun listBottom() = 100f
        override fun rowHeight() = 50f
        override fun scroll() = scrollValue
        override fun setScroll(value: Int) { scrollValue = value }
        override fun maxScroll() = maxScrollValue
        override fun touchGain() = 1f
        override fun indexAt(y: Float) = if (y in 0f..100f) 0 else -1
        override fun actionBounds(index: Int) = bounds
        override fun tabScroll() = tab
        override fun setTabScroll(value: Float) { tab = value.coerceIn(0f, tabMax) }
        override fun tabIndexAt(x: Float, y: Float) = tabIndex
        override fun tabLeft() = tabLeftValue
        override fun tabRight() = tabRightValue
        override fun emptyButtonVisible() = emptyVisible
        override fun emptyRectContains(x: Float, y: Float) = emptyContains
        override fun onLongPress(index: Int) { events.add("long:$index") }
        override fun onOpenBook(index: Int) { events.add("open:$index") }
        override fun onTogglePin(index: Int) { events.add("pin:$index") }
        override fun onDelete(index: Int) { events.add("delete:$index") }
        override fun onTab(index: Int) { events.add("tab:$index") }
        override fun onPressCancelled() { events.add("cancel") }
        override fun saveScrollAnchor() { events.add("anchor") }
        override fun invalidate() { invalidations++ }
    }

    private fun controller(host: FakeHost, scheduler: FakeScheduler) =
        LibraryTouchController(host, scheduler)

    private fun touch(action: LibraryTouchController.Action, x: Float, y: Float) =
        LibraryTouchController.Touch(action, x, y)

    @Test
    fun tapOnPinDeleteAndRowDispatchTheExpectedAction() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.touch(touch(LibraryTouchController.Action.UP, 50f, 10f))
        assertEquals(listOf("open:0"), host.events)

        host.events.clear()
        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.touch(touch(LibraryTouchController.Action.UP, 80f, 10f))
        assertEquals(listOf("delete:0"), host.events)

        host.events.clear()
        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.touch(touch(LibraryTouchController.Action.UP, 5f, 5f))
        assertEquals(listOf("pin:0"), host.events)
    }

    @Test
    fun longPressIsCancelledByUpAndRunsOnlyAfterTheDelay() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        assertEquals(1, scheduler.tasks.size)
        controller.touch(touch(LibraryTouchController.Action.UP, 10f, 10f))
        assertTrue(scheduler.tasks.isEmpty())
        host.events.clear()

        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        scheduler.runAll()
        assertEquals(listOf("long:0"), host.events)
    }

    @Test
    fun verticalDragChangesScrollAndSavesTheAnchor() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.touch(touch(LibraryTouchController.Action.MOVE, 10f, 30f))
        assertEquals(30, host.scrollValue)
        assertTrue(host.events.contains("anchor"))
        assertTrue(host.invalidations > 0)
    }

    @Test
    fun horizontalTabDragUpdatesTheTabScrollWithoutScrollingRows() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)
        host.tab = 40f

        controller.touch(touch(LibraryTouchController.Action.DOWN, 50f, -5f))
        controller.touch(touch(LibraryTouchController.Action.MOVE, 70f, -5f))
        assertEquals(20f, host.tab, 0.01f)
        assertEquals(50, host.scrollValue)
    }

    @Test
    fun tabTapDispatchesTheTabIndex() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        controller.touch(touch(LibraryTouchController.Action.DOWN, 50f, -5f))
        controller.touch(touch(LibraryTouchController.Action.UP, 50f, -5f))
        assertEquals(listOf("tab:1"), host.events)
    }

    @Test
    fun emptyButtonGestureConsumesAnOutsideReleaseButNotANormalTap() {
        val host = FakeHost().apply {
            emptyVisible = true
            emptyContains = true
        }
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        assertFalse(controller.intercept(touch(LibraryTouchController.Action.DOWN, 10f, 10f)))
        assertFalse(controller.intercept(touch(LibraryTouchController.Action.UP, 10f, 10f)))

        assertFalse(controller.intercept(touch(LibraryTouchController.Action.DOWN, 10f, 10f)))
        host.emptyContains = false
        assertTrue(controller.intercept(touch(LibraryTouchController.Action.MOVE, 10f, 30f)))
    }

    @Test
    fun cancelPressClearsStateAndNotifiesTheHost() {
        val host = FakeHost()
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)
        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.cancelPress()
        assertTrue(scheduler.tasks.isEmpty())
        assertEquals(listOf("cancel"), host.events)
    }

    @Test
    fun tapOnRowWithoutActionBoundsOpensTheBook() {
        val host = FakeHost().apply { bounds = null }
        val scheduler = FakeScheduler()
        val controller = controller(host, scheduler)

        controller.touch(touch(LibraryTouchController.Action.DOWN, 10f, 10f))
        controller.touch(touch(LibraryTouchController.Action.UP, 10f, 10f))
        assertEquals(listOf("open:0"), host.events)
    }
}
