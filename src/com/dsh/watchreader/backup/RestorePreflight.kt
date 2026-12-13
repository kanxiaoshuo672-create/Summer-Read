package com.dsh.watchreader.backup

import java.util.UUID
import java.io.File

/** 恢复前空间/可写性检查结果。 */
internal data class RestoreSpaceCheck(
    val ok: Boolean,
    val requiredBytes: Long,
    val availableBytes: Long,
    val message: String,
)

/** 文件系统探测接口；测试可以注入低空间/只读目录，不需要真的填满磁盘。 */
internal interface RestoreStorageProbe {
    fun usableBytes(directory: File): Long
    fun canWrite(directory: File): Boolean
}

internal object AndroidRestoreStorageProbe : RestoreStorageProbe {
    override fun usableBytes(directory: File): Long = try {
        directory.usableSpace.coerceAtLeast(0L)
    } catch (_: Exception) {
        0L
    }

    override fun canWrite(directory: File): Boolean {
        if (!directory.isDirectory) return false
        val probe = File(directory, ".summer-write-test-${UUID.randomUUID()}.tmp")
        return try {
            if (!probe.createNewFile()) return false
            probe.writeBytes(byteArrayOf(1))
            probe.delete()
        } catch (_: Exception) {
            probe.delete()
            false
        }
    }
}

/**
 * 在修改任何用户数据之前统计书籍字节数、事务快照和日志所需空间，并检查
 * 书籍目录与日志目录可写。安全余量按 10% 计算，至少 8 MiB、最多 64 MiB。
 */
internal object RestorePreflight {
    private const val MIN_MARGIN = 8L * 1024L * 1024L
    private const val MAX_MARGIN = 64L * 1024L * 1024L

    fun check(
        bookDirectory: File,
        journalDirectory: File,
        bookBytes: Long,
        snapshotBytes: Long,
        probe: RestoreStorageProbe = AndroidRestoreStorageProbe,
    ): RestoreSpaceCheck {
        if (bookBytes < 0 || snapshotBytes < 0) {
            return RestoreSpaceCheck(false, 0, 0, "恢复数据大小无效")
        }
        if (!bookDirectory.isDirectory) {
            return RestoreSpaceCheck(false, 0, 0, "书籍目录不可用")
        }
        if (!probe.canWrite(bookDirectory)) {
            return RestoreSpaceCheck(false, 0, 0, "书籍目录不可写，已停止恢复")
        }
        if (!journalDirectory.isDirectory && !journalDirectory.mkdirs()) {
            return RestoreSpaceCheck(false, 0, 0, "恢复日志目录不可用，已停止恢复")
        }
        if (!probe.canWrite(journalDirectory)) {
            return RestoreSpaceCheck(false, 0, 0, "恢复日志目录不可写，已停止恢复")
        }
        val base = saturatedAdd(bookBytes, snapshotBytes)
        val margin = (base / 10).coerceIn(MIN_MARGIN, MAX_MARGIN)
        val required = saturatedAdd(base, margin)
        val available = minOf(probe.usableBytes(bookDirectory), probe.usableBytes(journalDirectory))
        if (available < required) {
            return RestoreSpaceCheck(
                ok = false,
                requiredBytes = required,
                availableBytes = available,
                message = "存储空间不足：恢复约需 ${bytes(required)}，可用 ${bytes(available)}",
            )
        }
        return RestoreSpaceCheck(true, required, available, "空间检查通过")
    }

    private fun saturatedAdd(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right

    private fun bytes(value: Long): String = when {
        value >= 1024L * 1024L * 1024L -> String.format("%.1f GB", value / 1073741824.0)
        value >= 1024L * 1024L -> String.format("%.1f MB", value / 1048576.0)
        value >= 1024L -> String.format("%.1f KB", value / 1024.0)
        else -> "$value B"
    }
}
