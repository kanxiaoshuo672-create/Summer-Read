package com.dsh.srbt.link

/** 连接关闭/读取失败的分类。不得把所有原因都归成“disconnected”。 */
enum class LinkCloseCategory {
    /** 本地主动断开、停止监听或替换连接。 */
    LOCAL_DISCONNECT,
    /** 对端正常关闭或连接丢失（读到 EOF）。 */
    PEER_CLOSED,
    /** Socket/链路 IO 异常。 */
    SOCKET_IO,
    /** 读取帧时发现协议/CRC/长度等异常。 */
    READ_ERROR,
    /** 发送失败并因此关闭连接。 */
    SEND_ERROR,
    UNKNOWN,
}

/**
 * 一次连接关闭的真实原因。
 *
 * 只保存排障所需元数据，不包含文件正文、密钥或认证 Token。
 */
data class LinkCloseInfo(
    val category: LinkCloseCategory,
    val exceptionType: String? = null,
    val message: String? = null,
    val channel: String? = null,
    val peerDeviceId: String? = null,
    val peerAddress: String? = null,
    val generation: Int = 0,
    val closedLocally: Boolean = false,
) {
    companion object {
        fun local(reason: String, connection: PeerConnection): LinkCloseInfo = LinkCloseInfo(
            category = LinkCloseCategory.LOCAL_DISCONNECT,
            message = reason,
            channel = connection.channel.label,
            peerDeviceId = connection.peer.deviceId,
            peerAddress = connection.peer.address,
            generation = connection.generation,
            closedLocally = true,
        )
    }
}

/** 发送失败时保留的上下文，避免只留下一个 false。 */
data class SendFailure(
    val exceptionType: String,
    val message: String,
    val channel: String,
    val messageType: Int,
    val peerDeviceId: String,
    val closed: Boolean,
)
