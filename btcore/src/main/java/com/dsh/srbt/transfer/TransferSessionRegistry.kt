package com.dsh.srbt.transfer

import java.util.concurrent.ConcurrentHashMap

/**
 * 发送/接收会话的唯一持有者。
 *
 * 状态只在这里增删，其他组件通过查询接口观察；所有 map 操作都是并发安全的。
 * 断线时由协调器统一清理，避免发送 worker、接收 handler 各删一半。
 */
internal class TransferSessionRegistry {
    private val sends = ConcurrentHashMap<String, SendSession>()
    private val receives = ConcurrentHashMap<String, ReceiveSession>()

    fun putSend(session: SendSession) {
        sends[session.taskId] = session
    }

    fun send(taskId: String): SendSession? = sends[taskId]

    fun removeSend(taskId: String): SendSession? = sends.remove(taskId)

    fun sendSessions(): Collection<SendSession> = sends.values

    fun putReceive(session: ReceiveSession) {
        receives[session.taskId] = session
    }

    fun receive(taskId: String): ReceiveSession? = receives[taskId]

    fun removeReceive(taskId: String): ReceiveSession? = receives.remove(taskId)

    fun receiveSessions(): Collection<ReceiveSession> = receives.values

    fun clearSends() = sends.clear()

    fun clearReceives() = receives.clear()

    fun hasActiveSessions(): Boolean = sends.isNotEmpty() || receives.isNotEmpty()
}
