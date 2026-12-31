package com.dsh.srbt.transfer

/**
 * 本地传输原因代码。
 *
 * 只用于任务记录、界面提示和诊断事件，不会写入网络协议，也不会改变
 * PROTOCOL_VERSION、UUID 或消息格式。新增代码必须保持可空/可降级，旧版
 * TaskStore JSON 中没有该字段时按 null 处理。
 */
enum class TransferReasonCode {
    LOCAL_CANCEL,
    PEER_CANCEL,
    LOCAL_PAUSE,
    PEER_PAUSE,
    LINK_DISCONNECTED,
    ACK_TIMEOUT,
    RECEIVE_IO_ERROR,
    VERIFY_FAILED,
    OFFER_TIMEOUT,
    VERIFY_TIMEOUT,

    // 以下为补充的明确分类，避免常见失败落到 UNKNOWN。
    PEER_REJECTED,
    SOURCE_UNAVAILABLE,
    PREPARE_FAILED,
    STORAGE_IO_ERROR,
    PROTOCOL_ERROR,
    UNKNOWN;

    companion object {
        fun parse(value: String?): TransferReasonCode? =
            value?.let { name -> values().firstOrNull { it.name == name } }
    }
}

/** 发送/接收流程中带有明确原因的内部失败；不会发送到对端。 */
internal class TransferFailure(
    val reasonCode: TransferReasonCode,
    message: String,
) : Exception(message)
