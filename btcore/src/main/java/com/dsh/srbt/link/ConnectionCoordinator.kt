package com.dsh.srbt.link

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.LinkState
import com.dsh.srbt.model.LinkStateMachine
import com.dsh.srbt.model.MessageType
import java.util.concurrent.atomic.AtomicInteger

/**
 * 连接协调层：唯一拥有“活动连接、候选连接、连接代数、连接生命周期”的地方。
 *
 * 设计约束：
 * - 状态迁移在 [lock] 内完成，`host.onPhase` 等外部回调一律在锁外发布，避免在持锁
 *   时回调 UI 造成死锁（与 9.2 的行为一致）；
 * - 只有字典序最小、或同 key 下通道 rank 更小的候选可以替换活动连接，保证两端
 *   同时拨号时收敛到同一条；
 * - 读线程只负责 PING/PONG 与向上转发帧，不在这里做文件协议。
 */
internal class ConnectionCoordinator(
    private val host: LinkManager.Host,
    private val listening: () -> Boolean,
    private val accepting: () -> Boolean,
    private val log: (String) -> Unit = {},
    /** 并发候选的收敛等待；测试注入 0，生产使用 [BtConstants.SETTLE_MS]。 */
    private val settleMillis: Long = BtConstants.SETTLE_MS,
) {
    private val lock = Any()
    private val pending = mutableListOf<PeerConnection>()
    private val generation = AtomicInteger(0)
    private val machine = LinkStateMachine(log)

    @Volatile private var activeConnection: PeerConnection? = null
    @Volatile private var connecting = false
    @Volatile private var lastPhase: ConnectionPhase = ConnectionPhase.IDLE

    val active: PeerConnection? get() = activeConnection
    val state: LinkState get() = machine.state
    val phase: ConnectionPhase get() = phaseFor(machine.state)
    val currentGeneration: Int get() = generation.get()

    /** 开始一次主动连接：推进代数、进入 CONNECTING，返回本次连接的代数值。 */
    fun beginConnect(): Int {
        val next: Int
        synchronized(lock) {
            connecting = true
            next = generation.incrementAndGet()
            machine.moveTo(LinkState.CONNECTING)
        }
        publishPhase(force = true)
        return next
    }

    fun isCurrent(generation: Int): Boolean = generation == this.generation.get()

    fun addCandidate(connection: PeerConnection, generation: Int?): Boolean {
        var changed = false
        synchronized(lock) {
            if (!accepting() || (generation != null && generation != this.generation.get())) {
                connection.close()
                return false
            }
            pending.add(connection)
            if (activeConnection == null) changed = machine.moveTo(LinkState.AUTHENTICATING)
        }
        if (changed) publishPhase()
        try {
            Thread.sleep(settleMillis)
        } catch (_: InterruptedException) {
            // Fall through and let settle decide.
        }
        settlePending()
        return synchronized(lock) { activeConnection === connection }
    }

    private fun settlePending() {
        var winner: PeerConnection? = null
        val losers = mutableListOf<PeerConnection>()
        var empty = false
        var settled = false
        synchronized(lock) {
            if (pending.isEmpty()) {
                empty = true
            } else {
                val index = chooseBest(pending)
                val pick = pending[index]
                val rest = pending.filterIndexed { i, _ -> i != index }
                pending.clear()
                val current = activeConnection
                if (current == null) {
                    activeConnection = pick
                    pick.markGeneration(generation.get())
                    winner = pick
                    losers += rest
                    settled = true
                } else if (current.isOpen && (!host.canReplaceActive() || !prefersNew(pick, current))) {
                    losers += rest
                    losers += pick
                } else {
                    activeConnection = null
                    current.closeLocally()
                    activeConnection = pick
                    pick.markGeneration(generation.get())
                    winner = pick
                    losers += rest
                    settled = true
                }
            }
            if (settled) machine.moveTo(LinkState.CONNECTED)
        }
        losers.forEach {
            it.sendBusy("已有连接")
            it.close()
        }
        val selected = winner
        if (empty || selected == null || !selected.isOpen) {
            publishPhase()
            return
        }
        publishPhase(force = true)
        host.onConnected(selected)
        startReader(selected)
    }

    private fun chooseBest(list: List<PeerConnection>): Int {
        var best = 0
        for (index in 1 until list.size) {
            val candidate = list[index]
            val current = list[best]
            val compare = candidate.key.compareTo(current.key)
            if (compare < 0 || (compare == 0 && candidate.channel.rank < current.channel.rank)) best = index
        }
        return best
    }

    private fun prefersNew(candidate: PeerConnection, current: PeerConnection): Boolean {
        val compare = candidate.key.compareTo(current.key)
        return compare < 0 || (compare == 0 && candidate.channel.rank < current.channel.rank)
    }

    private fun startReader(connection: PeerConnection) {
        connection.startReader(
            { frame ->
                when (frame.type) {
                    MessageType.PING -> connection.send(MessageType.PONG, ByteArray(0))
                    MessageType.PONG -> Unit
                    else -> host.onFrame(connection, frame)
                }
            },
            { error ->
                val detail = connection.closeInfo(error)
                val wasActive = synchronized(lock) {
                    if (activeConnection === connection) {
                        activeConnection = null
                        machine.moveTo(LinkState.DISCONNECTED)
                        true
                    } else {
                        pending.remove(connection)
                        false
                    }
                }
                if (wasActive) {
                    publishPhase(force = true)
                    host.onDisconnected(describeClose(detail), detail)
                }
            },
        )
    }

    /** 断开当前连接；返回之前是否存在活动连接。 */
    fun disconnect(reason: String): Boolean {
        generation.incrementAndGet()
        val old: PeerConnection?
        val oldPending: List<PeerConnection>
        synchronized(lock) {
            old = activeConnection
            activeConnection = null
            oldPending = pending.toList()
            pending.clear()
            connecting = false
            machine.moveTo(LinkState.CLOSING)
            machine.moveTo(LinkState.DISCONNECTED)
        }
        old?.closeLocally()
        oldPending.forEach {
            it.sendBusy("连接已断开")
            it.close()
        }
        publishPhase(force = true)
        if (old != null) host.onDisconnected(reason, LinkCloseInfo.local(reason, old))
        return old != null
    }

    /** 停止监听时关闭尚未收敛的候选连接，不影响活动连接。 */
    fun closePending(reason: String) {
        val waiting: List<PeerConnection>
        synchronized(lock) {
            waiting = pending.toList()
            pending.clear()
        }
        waiting.forEach {
            it.sendBusy(reason)
            it.close()
        }
        publishPhase()
    }

    /**
     * 拨号梯子结束：没有成功候选就回到空闲，有活动连接则保持 CONNECTED。
     * 代数已变化说明这次拨号已被新的连接/断开取代，不能再改状态。
     */
    fun finishConnect(generation: Int) {
        synchronized(lock) {
            if (generation != this.generation.get()) return
            connecting = false
            when {
                activeConnection != null -> machine.moveTo(LinkState.CONNECTED)
                pending.isNotEmpty() -> machine.moveTo(LinkState.AUTHENTICATING)
                else -> machine.moveTo(LinkState.DISCONNECTED)
            }
        }
        publishPhase(force = true)
    }

    /** 监听状态变化时刷新对外 phase（LISTENING / IDLE）。 */
    fun refreshPhase() {
        publishPhase(force = true)
    }

    fun markScanning(scanning: Boolean) {
        synchronized(lock) {
            if (scanning) {
                if (machine.state == LinkState.DISCONNECTED) machine.moveTo(LinkState.SCANNING)
            } else if (machine.state == LinkState.SCANNING) {
                machine.moveTo(LinkState.DISCONNECTED)
            }
        }
        publishPhase()
    }

    fun markTransferActive(active: Boolean) {
        val changed = synchronized(lock) {
            when {
                active && machine.state == LinkState.CONNECTED -> machine.moveTo(LinkState.TRANSFERRING)
                !active && machine.state == LinkState.TRANSFERRING -> machine.moveTo(LinkState.CONNECTED)
                else -> false
            }
        }
        if (changed) publishPhase()
    }

    fun markReconnecting(reconnecting: Boolean) {
        synchronized(lock) {
            if (reconnecting) {
                if (machine.state == LinkState.DISCONNECTED || machine.state == LinkState.SCANNING) {
                    machine.moveTo(LinkState.RECONNECTING)
                }
            } else if (machine.state == LinkState.RECONNECTING) {
                machine.moveTo(LinkState.DISCONNECTED)
            }
        }
        publishPhase()
    }

    fun phaseFor(state: LinkState): ConnectionPhase = when (state) {
        LinkState.CONNECTED, LinkState.TRANSFERRING -> ConnectionPhase.CONNECTED
        LinkState.CONNECTING -> ConnectionPhase.CONNECTING
        LinkState.AUTHENTICATING -> ConnectionPhase.HANDSHAKING
        // 这些状态不改变用户可见的连接阶段：监听时仍显示监听，空闲时仍显示空闲。
        LinkState.DISCONNECTED, LinkState.SCANNING, LinkState.RECONNECTING, LinkState.CLOSING, LinkState.FAILED ->
            if (listening()) ConnectionPhase.LISTENING else ConnectionPhase.IDLE
    }

    /** 把真实关闭原因转成用户可读文本，同时保留结构化 [LinkCloseInfo] 给上层诊断。 */
    private fun describeClose(info: LinkCloseInfo): String {
        val channel = info.channel ?: "连接"
        val detail = info.message?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        return when (info.category) {
            LinkCloseCategory.LOCAL_DISCONNECT -> info.message ?: "已断开连接"
            LinkCloseCategory.PEER_CLOSED -> "$channel：对端已关闭或连接丢失"
            LinkCloseCategory.SOCKET_IO -> "$channel：Socket IO 异常$detail"
            LinkCloseCategory.READ_ERROR -> "$channel：读取异常$detail"
            LinkCloseCategory.SEND_ERROR -> "$channel：发送异常$detail"
            LinkCloseCategory.UNKNOWN -> "$channel：未知连接异常$detail"
        }
    }

    private fun publishPhase(force: Boolean = false) {
        val next = phaseFor(machine.state)
        val peer = activeConnection?.peer
        if (!force && next == lastPhase) return
        lastPhase = next
        host.onPhase(next, peer)
    }
}
