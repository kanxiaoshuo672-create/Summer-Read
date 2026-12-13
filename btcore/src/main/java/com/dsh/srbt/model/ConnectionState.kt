package com.dsh.srbt.model

import com.dsh.srbt.link.ConnectionPhase
/**
 * 连接生命周期的显式状态。
 *
 * - [SCANNING] 只在“没有连接、也没有在监听”时代表发现阶段；监听与扫描可以同时
 *   存在，因此扫描不覆盖监听态（对外仍由 `ConnectionPhase.LISTENING` 表示）。
 * - [TRANSFERRING] 与 [RECONNECTING] 不改写对外的 [ConnectionPhase]，只用于内部
 *   可观测性与日志，避免为了内部状态改动用户可见文案。
 */
internal enum class LinkState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    AUTHENTICATING,
    CONNECTED,
    TRANSFERRING,
    RECONNECTING,
    CLOSING,
    FAILED,
}

/**
 * 只做状态与合法迁移判断，不回调外部代码：调用方在锁内迁移、锁外发布 phase，
 * 避免在持锁时回调 UI 造成死锁。
 */
internal class LinkStateMachine(private val log: (String) -> Unit = {}) {
    @Volatile
    var state: LinkState = LinkState.DISCONNECTED
        private set

    /** 返回是否真的发生了迁移。 */
    fun moveTo(next: LinkState): Boolean {
        val current = state
        if (current == next) return false
        if (!allowed(current, next)) log("link state ${current.name} -> ${next.name} (unexpected)")
        state = next
        return true
    }

    private fun allowed(from: LinkState, to: LinkState): Boolean = when (from) {
        LinkState.DISCONNECTED -> to in setOf(LinkState.SCANNING, LinkState.CONNECTING, LinkState.FAILED)
        LinkState.SCANNING -> to in setOf(LinkState.DISCONNECTED, LinkState.CONNECTING, LinkState.FAILED)
        LinkState.CONNECTING -> to in setOf(
            LinkState.AUTHENTICATING, LinkState.CONNECTED, LinkState.CLOSING,
            LinkState.DISCONNECTED, LinkState.FAILED,
        )
        LinkState.AUTHENTICATING -> to in setOf(
            LinkState.CONNECTED, LinkState.CLOSING, LinkState.DISCONNECTED, LinkState.FAILED,
        )
        LinkState.CONNECTED -> to in setOf(
            LinkState.TRANSFERRING, LinkState.RECONNECTING, LinkState.CLOSING,
            LinkState.DISCONNECTED, LinkState.FAILED,
        )
        LinkState.TRANSFERRING -> to in setOf(
            LinkState.CONNECTED, LinkState.CLOSING, LinkState.DISCONNECTED, LinkState.FAILED,
        )
        LinkState.RECONNECTING -> to in setOf(
            LinkState.CONNECTING, LinkState.AUTHENTICATING, LinkState.CONNECTED,
            LinkState.CLOSING, LinkState.DISCONNECTED, LinkState.FAILED,
        )
        LinkState.CLOSING -> to in setOf(LinkState.DISCONNECTED, LinkState.FAILED)
        LinkState.FAILED -> to in setOf(LinkState.DISCONNECTED, LinkState.CONNECTING, LinkState.SCANNING)
    }
}
