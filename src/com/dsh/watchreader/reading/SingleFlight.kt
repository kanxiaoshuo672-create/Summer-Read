package com.dsh.watchreader.reading

import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * 同 key 的并发请求合并：第一个调用者执行 [run]，其余调用者等待并共享同一结果。
 *
 * 用于 EPUB 章节解析等“同一份不可变结果、解析昂贵”的场景。调用方负责自己的
 * 缓存；本类只保证 in-flight 阶段不重复执行。block 抛出的异常（含取消）会原样
 * 传播给所有等待者，然后清除该 key，下一次请求可以重试。
 */
internal class SingleFlight<K, V> {
    private val inFlight = HashMap<K, CompletableFuture<V>>()

    fun run(key: K, block: () -> V): V {
        val pair = synchronized(this) {
            val existing = inFlight[key]
            if (existing != null) {
                existing to false
            } else {
                CompletableFuture<V>().also { inFlight[key] = it } to true
            }
        }
        val future = pair.first
        if (!pair.second) return await(future)

        try {
            val value = block()
            future.complete(value)
            return value
        } catch (error: Throwable) {
            // 失败时先把 key 从表中移除，再唤醒等待者。否则等待者收到异常后立刻
            // 重试时，可能又拿到同一个已经失败的 future，形成无意义的自旋。
            synchronized(this) { if (inFlight[key] === future) inFlight.remove(key) }
            future.completeExceptionally(error)
            throw error
        } finally {
            synchronized(this) { if (inFlight[key] === future) inFlight.remove(key) }
        }
    }

    fun clear() {
        synchronized(this) {
            inFlight.values.forEach { it.completeExceptionally(CancellationException("single-flight cleared")) }
            inFlight.clear()
        }
    }

    private fun await(future: CompletableFuture<V>): V =
        try {
            future.get()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("single-flight wait cancelled")
        } catch (failure: ExecutionException) {
            when (val cause = failure.cause) {
                is CancellationException -> throw cause
                is RuntimeException -> throw cause
                is Error -> throw cause
                null -> throw IllegalStateException("single-flight failed")
                else -> throw IllegalStateException("single-flight failed", cause)
            }
        }
}
