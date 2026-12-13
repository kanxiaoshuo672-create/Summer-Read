package com.dsh.srbt.transfer

/**
 * 文件分块的纯规则：接收端如何判定一个 CHUNK、窗口里在途多少块。
 *
 * 抽成纯函数是为了让“越界/重复/缺口/正常”这些边界可以 JVM 直测，同时避免这些
 * 判断散落在 FileTransferManager 的收包回调里。
 */
internal object TransferChunkPolicy {
    enum class Decision {
        /** 序号与偏移都连续，可以落盘并推进 ACK。 */
        APPLY,

        /** 重复或缺口：只回 ACK，让发送端按已确认偏移重传。 */
        ACK_ONLY,

        /** 大小/偏移越界：必须失败关闭接收会话。 */
        REJECT,
    }

    fun decide(
        seq: Int,
        offset: Long,
        dataSize: Int,
        taskSize: Long,
        chunkSize: Int,
        expectedSeq: Int,
        sessionOffset: Long,
    ): Decision {
        if (dataSize > chunkSize || offset > taskSize || offset + dataSize > taskSize) {
            return Decision.REJECT
        }
        if (seq < expectedSeq || offset < sessionOffset) return Decision.ACK_ONLY
        if (seq != expectedSeq || offset != sessionOffset) return Decision.ACK_ONLY
        return Decision.APPLY
    }

    /** 在途块数按向上取整，和旧实现一致；末块不足一块也算一块。 */
    fun chunksInFlight(nextOffset: Long, ackedOffset: Long, chunkSize: Int): Int {
        if (nextOffset <= ackedOffset || chunkSize <= 0) return 0
        val diff = nextOffset - ackedOffset
        return ((diff + chunkSize - 1) / chunkSize).toInt()
    }
}
