package com.dsh.srbt.transfer

import com.dsh.srbt.model.TaskState

/**
 * 传输任务状态转换规则。
 *
 * 只判断“这次请求的状态是否可信”，不读写存储、不回调监听器；实际写入由
 * [TaskStore] 在同一把锁里完成，避免检查与写入分离。
 *
 * 规则要点：
 * - 已完成的任务不会被迟到的 REJECT/ACK/断连回调改写；
 * - 已取消的任务不能回到排队/等待/传输，也不能变成 FAILED/INTERRUPTED；
 * - 唯一例外是收到最终 VERIFIED 成功证据：接收端已经校验并发布文件时，以实际
 *   完成证据为准，把取消与完成竞态收敛为 COMPLETED；
 * - 旧连接的回调即使绕过连接代数检查，也无法把 PAUSED 覆盖成过期状态。
 */
internal object TaskStateRules {
    enum class Evidence {
        NONE,

        /** 接收端已完成 SHA-256 并发布文件，或发送端收到 ok=true 的 VERIFIED。 */
        VERIFIED_SUCCESS,
    }

    fun resolve(from: TaskState, requested: TaskState, evidence: Evidence): TaskState {
        if (from == requested) return from
        if (from == TaskState.COMPLETED) return from
        if (requested == TaskState.COMPLETED) {
            if (from == TaskState.CANCELLED) {
                return if (evidence == Evidence.VERIFIED_SUCCESS) TaskState.COMPLETED else from
            }
            return TaskState.COMPLETED
        }
        if (from == TaskState.CANCELLED) return from
        val allowed = when (from) {
            TaskState.PREPARING ->
                requested == TaskState.QUEUED || requested == TaskState.FAILED || requested == TaskState.CANCELLED
            TaskState.QUEUED ->
                requested == TaskState.WAITING_ACCEPT || requested == TaskState.INTERRUPTED ||
                    requested == TaskState.FAILED || requested == TaskState.CANCELLED
            TaskState.WAITING_ACCEPT ->
                requested == TaskState.TRANSFERRING || requested == TaskState.PAUSED ||
                    requested == TaskState.INTERRUPTED || requested == TaskState.FAILED ||
                    requested == TaskState.CANCELLED
            TaskState.TRANSFERRING ->
                requested == TaskState.PAUSED || requested == TaskState.INTERRUPTED ||
                    requested == TaskState.FAILED || requested == TaskState.CANCELLED
            TaskState.PAUSED ->
                requested == TaskState.QUEUED || requested == TaskState.WAITING_ACCEPT ||
                    requested == TaskState.FAILED || requested == TaskState.CANCELLED
            TaskState.INTERRUPTED ->
                requested == TaskState.QUEUED || requested == TaskState.WAITING_ACCEPT ||
                    requested == TaskState.FAILED || requested == TaskState.CANCELLED
            TaskState.FAILED ->
                requested == TaskState.QUEUED || requested == TaskState.WAITING_ACCEPT ||
                    requested == TaskState.INTERRUPTED || requested == TaskState.CANCELLED
            TaskState.COMPLETED, TaskState.CANCELLED -> false
        }
        return if (allowed) requested else from
    }
}
