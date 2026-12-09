package com.dsh.watchreader.lifecycle

import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 页面或对话框附着期间持有的协程作用域。
 *
 * - [start] 总是先取消上一份作用域，因此重复 attach/show 不会并发跑两份收集；
 * - [cancel] 幂等，detach/dismiss 后不再接受新任务；
 * - 未 attach 时 [launch] 返回 false，调用方不需要再判断 lateinit 是否初始化。
 *
 * 所有调用都在主线程发生；加锁只是为了允许测试和防御性跨线程调用。
 */
internal class LifecycleScope(
    private val name: String,
    private val factory: () -> CoroutineScope = {
        CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
                AppLog.e("Lifecycle", "$name collector failed ${AppLog.errorClass(error)}")
            },
        )
    },
) {
    private var scope: CoroutineScope? = null
    private var started = 0

    fun start() {
        val previous = synchronized(this) {
            val old = scope
            scope = factory()
            started++
            old
        }
        previous?.cancel()
    }

    fun cancel() {
        val current = synchronized(this) {
            val old = scope
            scope = null
            old
        }
        current?.cancel()
    }

    fun isActive(): Boolean = synchronized(this) { scope != null }

    /** @return false 表示当前没有附着（未 attach 或已 detach）。 */
    fun launch(action: suspend () -> Unit): Boolean {
        val current = synchronized(this) { scope } ?: return false
        current.launch { action() }
        return true
    }

    /** 仅供测试确认没有重复创建作用域。 */
    internal fun startCount(): Int = synchronized(this) { started }

    override fun toString(): String = "LifecycleScope($name, active=${isActive()})"
}
