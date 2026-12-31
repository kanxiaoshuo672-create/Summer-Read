package com.dsh.srbt.model

import com.dsh.srbt.security.PeerIdentityKeys
import android.content.Context
import android.os.Build
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** Stable protocol identity, independent of the Bluetooth MAC (which is randomised on many phones). */
class BtIdentity(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("srbt_identity", Context.MODE_PRIVATE)
    private val authKeys = PeerIdentityKeys.loadOrCreate(prefs)

    val deviceId: String = prefs.getString("deviceId", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("deviceId", it).apply() }

    /** 长期身份公钥（Base64 X.509）；只用于证明身份，不是秘密。 */
    val publicKey: String get() = authKeys.publicKey

    internal fun signAuth(data: ByteArray): String = authKeys.sign(data)

    var displayName: String
        get() = prefs.getString("displayName", null)?.takeIf { it.isNotBlank() } ?: defaultName()
        set(value) {
            val clean = value.replace('\n', ' ').replace('\r', ' ').trim().take(48)
            prefs.edit().putString("displayName", clean.ifEmpty { defaultName() }).apply()
        }

    val model: String get() = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(96)

    private fun defaultName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

    companion object {
        fun isProbablyWatch(context: Context): Boolean {
            val pm = context.packageManager
            return pm.hasSystemFeature("android.hardware.type.watch") ||
                context.resources.configuration.smallestScreenWidthDp <= 240
        }
    }
}

data class BtDeviceInfo(
    val address: String,
    val name: String?,
    val bonded: Boolean,
    val rssi: Int? = null,
    /** LE L2CAP PSM for an authenticated channel, 0/absent when not advertised. */
    val securePsm: Int? = null,
    /** LE L2CAP PSM for an unauthenticated channel, 0/absent when not advertised. */
    val insecurePsm: Int? = null,
    val ble: Boolean = false,
    /** Advertised channel capabilities; see link 包的 LinkCaps. */
    val supportsL2cap: Boolean = true,
    val supportsGatt: Boolean = false,
    val supportsRfcomm: Boolean = false,
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: address

    /** Short description used by the device row, e.g. "BLE L2CAP+GATT". */
    val channelHint: String
        get() {
            val parts = mutableListOf<String>()
            if (ble) {
                if (supportsL2cap) parts += "BLE"
                if (supportsGatt) parts += "GATT"
            }
            if (bonded) parts += "RFCOMM"
            return parts.joinToString("+")
        }
}

data class BtPeer(
    val deviceId: String,
    val name: String,
    val model: String,
    val app: String,
    val address: String,
)

enum class TaskDirection { SEND, RECEIVE }

enum class TaskState {
    PREPARING,
    QUEUED,
    WAITING_ACCEPT,
    TRANSFERRING,
    PAUSED,
    INTERRUPTED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val terminal: Boolean get() = this == COMPLETED || this == CANCELLED
}

data class TransferTask(
    val id: String,
    val direction: TaskDirection,
    val peerId: String,
    val peerName: String,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val chunkSize: Int = BtConstants.CHUNK_SIZE,
    val mime: String = "application/octet-stream",
    val state: TaskState = TaskState.QUEUED,
    val confirmedOffset: Long = 0L,
    val localPath: String? = null,
    val sourceUri: String? = null,
    val savedName: String? = null,
    val error: String? = null,
    val startedAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** 终态完成时间；0 表示尚未完成。 */
    val finishedAt: Long = 0L,
    /** 本地原因代码（[com.dsh.srbt.transfer.TransferReasonCode] 名称）；旧版记录为 null。 */
    val reasonCode: String? = null,
    /** 最近一次实际传输尝试的单调耗时；未测量为 null，不能用 0 代替。 */
    val lastAttemptDurationMs: Long? = null,
    /** 跨续传尝试累计的实际传输耗时；未测量为 null。 */
    val totalDurationMs: Long? = null,
) {
    val progress: Float
        get() = if (size <= 0L) 0f else (confirmedOffset.toDouble() / size).coerceIn(0.0, 1.0).toFloat()

    val displayName: String get() = savedName ?: fileName
}

/** 接收策略：只有用户确认过身份的设备才可能自动接收。 */
object TransferAcceptPolicy {
    fun canAutoAccept(trusted: Boolean, autoAccept: Boolean, resumable: Boolean): Boolean =
        trusted && (autoAccept || resumable)

    /**
     * 手动接受必须同时满足：任务仍是“等待确认”、是接收任务，且任务来自当前连接。
     *
     * ACCEPT 是按 taskId 执行的，而任务的生命周期比一条蓝牙连接长；只信任“当前连接”
     * 会把旧通知/旧任务列表里的接收动作算到新设备头上。
     */
    fun canAccept(task: TransferTask, connectionPeerId: String?): Boolean =
        task.direction == TaskDirection.RECEIVE &&
            task.state == TaskState.WAITING_ACCEPT &&
            connectionPeerId != null &&
            connectionPeerId == task.peerId

    /**
     * 自动续传必须是加密会话。legacy 明文连接不算“用户授权降级”：用户当初发起
     * 传输时并不是在明文连接上同意的，重连后自动续传等于静默降级。
     */
    fun canAutoResumeSend(encrypted: Boolean): Boolean = encrypted
}

object BtUtil {
    fun sha256(file: File): String = file.inputStream().use(::sha256)

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return hex(digest.digest())
    }

    fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            out.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
        }
        return out.toString()
    }

    /**
     * Produces a single safe file name. Path separators are removed rather than escaped so a
     * peer can never address a directory outside the receive folder.
     */
    fun sanitizeFileName(raw: String): String? = sanitizeName(raw, allowBackup = false)

    /** 蓝牙任务文件名：书籍之外，还允许 Summer Read 的备份 ZIP。 */
    fun sanitizeTransferFileName(raw: String): String? = sanitizeName(raw, allowBackup = true)

    private fun sanitizeName(raw: String, allowBackup: Boolean): String? {
        val leaf = raw.replace('\\', '/').substringAfterLast('/')
        val stripped = java.text.Normalizer.normalize(
            buildString {
                for (ch in leaf) {
                    when {
                        ch == '\u0000' || ch == '\r' || ch == '\n' || ch == '\t' -> continue
                        ch < ' ' -> continue
                        ch in "\\/:*?\"<>|" -> append('_')
                        else -> append(ch)
                    }
                }
            },
            java.text.Normalizer.Form.NFC,
        ).trim().trim('.')
        if (stripped.isEmpty() || stripped == "." || stripped == "..") return null
        val lower = stripped.lowercase(Locale.ROOT)
        val book = lower.endsWith(".txt") || lower.endsWith(".epub")
        if (!book && !(allowBackup && isBackupArchive(stripped))) return null
        if (stripped.length <= 160) return stripped
        val dot = stripped.lastIndexOf('.')
        val ext = if (dot > 0) stripped.substring(dot) else ""
        return stripped.substring(0, (160 - ext.length).coerceAtLeast(1)) + ext
    }

    fun supportedBook(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".txt") || lower.endsWith(".epub")
    }

    /** Summer Read 全量/单项备份 ZIP；文件名前缀避免把普通 ZIP 当作备份接收。 */
    fun isBackupArchive(name: String): Boolean {
        val leaf = name.replace('\\', '/').substringAfterLast('/')
        if (leaf.length <= BACKUP_PREFIX.length + 4) return false
        return leaf.startsWith(BACKUP_PREFIX, ignoreCase = true) &&
            leaf.endsWith(".zip", ignoreCase = true)
    }

    fun supportedTransfer(name: String): Boolean = supportedBook(name) || isBackupArchive(name)

    private const val BACKUP_PREFIX = "SummerRead-"

    fun freeBytes(context: Context): Long = try {
        android.os.StatFs(context.filesDir.absolutePath).availableBytes
    } catch (_: Exception) {
        0L
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB")
        var value = bytes / 1024.0
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return if (value >= 100) String.format(Locale.ROOT, "%.0f %s", value, units[index])
        else String.format(Locale.ROOT, "%.1f %s", value, units[index])
    }

    fun formatDuration(millis: Long): String {
        val seconds = (millis / 1000).coerceAtLeast(0)
        return if (seconds < 60) "${seconds}秒" else "${seconds / 60}分${seconds % 60}秒"
    }

    private const val HEX = "0123456789abcdef"
}

/** Pure resume decisions, unit-tested without Android. */
object ResumePolicy {
    /**
     * Only a prefix that was already forced to disk and recorded may be kept. A temp file
     * shorter than the recorded offset means the durable guarantee is gone, so restart at zero.
     */
    fun safeOffset(confirmedOffset: Long, tempLength: Long, totalSize: Long, chunkSize: Int): Long {
        if (chunkSize <= 0 || totalSize <= 0L || tempLength <= 0L || confirmedOffset <= 0L) return 0L
        if (tempLength < confirmedOffset) return 0L
        var offset = minOf(confirmedOffset, tempLength, totalSize)
        if (offset < totalSize && offset % chunkSize != 0L) {
            offset = (offset / chunkSize) * chunkSize
        }
        return offset.coerceAtLeast(0L)
    }

    /** Sender-side alignment: preserve EOF, otherwise fall back to the previous chunk boundary. */
    fun alignResumeOffset(acceptedOffset: Long, totalSize: Long, chunkSize: Int): Long {
        if (totalSize <= 0L) return 0L
        if (acceptedOffset >= totalSize) return totalSize
        if (acceptedOffset <= 0L) return 0L
        if (chunkSize <= 0) return acceptedOffset
        return (acceptedOffset / chunkSize) * chunkSize
    }

    fun sameFingerprint(
        taskSha: String,
        taskSize: Long,
        offeredSha: String,
        offeredSize: Long,
    ): Boolean = taskSize == offeredSize && taskSha.equals(offeredSha, ignoreCase = true)
}

/** Deterministic duplicate-connection choice, identical on both ends. */
data class ConnectionKey(val initiatorId: String, val responderId: String) : Comparable<ConnectionKey> {
    val value: String get() = "$initiatorId|$responderId"
    override fun compareTo(other: ConnectionKey): Int = value.compareTo(other.value)
}

object DuplicateResolver {
    /** Returns the index of the preferred candidate, or -1 for an empty list. */
    fun choose(keys: List<ConnectionKey>): Int {
        if (keys.isEmpty()) return -1
        var best = 0
        for (index in 1 until keys.size) {
            if (keys[index] < keys[best]) best = index
        }
        return best
    }
}
