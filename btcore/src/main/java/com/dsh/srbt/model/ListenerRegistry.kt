package com.dsh.srbt.model

import com.dsh.srbt.BtEngine
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 监听器注册表：按对象去重、移除幂等、回调异常隔离。
 *
 * BtEngine 的活动页面、前台服务和测试替身都通过这里订阅；注册/移除必须成对，
 * 重复 add 不会产生重复事件，回调期间增删也不会影响本轮快照。
 */
internal class ListenerRegistry<T> {
    private val listeners = CopyOnWriteArrayList<T>()

    fun add(listener: T): Boolean = listeners.addIfAbsent(listener)

    fun remove(listener: T): Boolean = listeners.remove(listener)

    fun clear() = listeners.clear()

    fun isEmpty(): Boolean = listeners.isEmpty()

    fun size(): Int = listeners.size

    fun snapshot(): List<T> = listeners.toList()

    fun forEach(block: (T) -> Unit) {
        listeners.forEach { listener ->
            runCatching { block(listener) }
        }
    }
}
