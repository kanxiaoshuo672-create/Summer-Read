package com.dsh.watchreader.lifecycle

import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Screen/Dialog 生命周期作用域的纯 JVM 测试。
 *
 * 页面和对话框本身依赖 Android View，无法在普通单元测试里实例化；这里覆盖它们
 * 共用的附着/脱离语义：重复 attach 不叠加收集、detach 取消收集、重新 attach 恢复。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LifecycleScopeTest {
    private fun scope() = LifecycleScope("test") {
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @Test
    fun detachCancelsCollectorAndReattachResumes() = runBlocking {
        val updates = AtomicInteger()
        val state = MutableStateFlow(0)
        val lifecycle = scope()

        lifecycle.start()
        assertTrue(lifecycle.launch { state.collect { updates.incrementAndGet() } })
        state.value = 1
        assertEquals("initial value + one emission", 2, updates.get())

        lifecycle.cancel()
        state.value = 2
        assertEquals("detached collector must not update UI", 2, updates.get())
        assertFalse(lifecycle.isActive())

        lifecycle.start()
        assertTrue(lifecycle.launch { state.collect { updates.incrementAndGet() } })
        assertEquals("reattached collector receives the current value", 3, updates.get())
        lifecycle.cancel()
    }

    @Test
    fun startCancelsPreviousScopeSoDuplicateAttachDoesNotDoubleCollect() = runBlocking {
        val updates = AtomicInteger()
        val state = MutableStateFlow(0)
        val lifecycle = scope()

        lifecycle.start()
        lifecycle.launch { state.collect { updates.incrementAndGet() } }
        lifecycle.start() // defensive duplicate attach
        lifecycle.launch { state.collect { updates.incrementAndGet() } }

        state.value = 1
        // 两次 attach 各收到一次当前值，但只有最新作用域会收到后续 emission。
        assertEquals("exactly one live collector after duplicate attach", 3, updates.get())
        lifecycle.cancel()
    }

    @Test
    fun collectorFailureIsLoggedWithoutEscapingTheScope() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val messages = mutableListOf<String>()
        AppLog.sink = { _, tag, message, _ -> messages.add("$tag:$message") }
        try {
            val lifecycle = LifecycleScope("test")
            lifecycle.start()
            lifecycle.launch { throw IllegalStateException("collector boom") }
            assertTrue(messages.any { it.contains("test collector failed") })
            assertTrue(lifecycle.isActive())
            lifecycle.cancel()
        } finally {
            AppLog.sink = null
            Dispatchers.resetMain()
        }
    }

    @Test
    fun launchBeforeStartAndAfterCancelIsIgnored() = runBlocking {
        val lifecycle = scope()
        var ran = 0
        assertFalse(lifecycle.launch { ran++ })
        assertEquals(0, ran)

        lifecycle.start()
        assertTrue(lifecycle.launch { ran++ })
        assertEquals(1, ran)

        lifecycle.cancel()
        assertFalse(lifecycle.launch { ran++ })
        assertEquals(1, ran)
    }
}
