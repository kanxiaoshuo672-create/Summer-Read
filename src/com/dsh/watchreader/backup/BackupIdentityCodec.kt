package com.dsh.watchreader.backup

import org.json.JSONObject
import java.util.Locale
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.validateBookName
import com.dsh.watchreader.backup.BackupJson.validateFormat
import com.dsh.watchreader.backup.BackupJson.requireLong
import com.dsh.watchreader.backup.BackupJson.optionalString
import com.dsh.watchreader.backup.BackupJson.SHA

/** 书籍身份（name + format + size + sha + 内容指纹）的 JSON 编解码。 */
internal object BackupIdentityCodec {
    fun encodeIdentity(identity: BackupBookIdentity): JSONObject = JSONObject().apply {
        put("name", identity.name)
        put("format", identity.format)
        put("sizeBytes", identity.sizeBytes)
        put("sha256", identity.sha256)
        identity.contentFingerprint?.let { put("contentFingerprint", it) }
    }

    fun parseIdentity(
        item: JSONObject,
        label: String,
        allowEmptySha: Boolean = false,
    ): BackupBookIdentity {
        val name = requireString(item, "name", "$label 书名", Limits.MAX_READING_BOOK_NAME)
        validateBookName(name, label)
        val format = requireString(item, "format", "$label 格式", 16)
        validateFormat(format)
        val size = requireLong(item, "sizeBytes", 0L, Limits.MAX_FULL_BACKUP_ENTRY_BYTES, "$label 大小")
        val rawSha = requireString(item, "sha256", "$label SHA-256", 64).lowercase(Locale.ROOT)
        if (rawSha.isEmpty() && !allowEmptySha) throw BackupFormatException("$label SHA-256 无效")
        if (rawSha.isNotEmpty() && !SHA.matches(rawSha)) throw BackupFormatException("$label SHA-256 无效")
        val sha = rawSha
        val fingerprint = optionalString(item, "contentFingerprint", "$label 内容指纹", Limits.MAX_READING_FINGERPRINT)
        if (fingerprint != null && !Regex("[0-9a-fA-F]{64}").matches(fingerprint)) {
            throw BackupFormatException("$label 内容指纹无效")
        }
        return BackupBookIdentity(name, format, size, sha, fingerprint?.lowercase(Locale.ROOT))
    }
}
