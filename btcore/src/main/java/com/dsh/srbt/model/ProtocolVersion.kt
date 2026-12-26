package com.dsh.srbt.model

/**
 * 协议版本协商的唯一判定点。
 *
 * 帧头版本、HELLO 版本和握手后的兼容性检查必须使用同一判定，避免手机端与
 * 手表端各自维护一套“可接受版本”。当前版本保持 1，旧版 legacy 明文互通不变。
 */
object BtProtocolVersion {
    const val CURRENT = BtConstants.PROTOCOL_VERSION

    fun isCompatible(remote: Int): Boolean = remote == CURRENT

    fun requireCompatible(remote: Int) {
        if (!isCompatible(remote)) {
            throw BtProtocolException("协议版本不一致：本机 $CURRENT，对方 $remote")
        }
    }
}
