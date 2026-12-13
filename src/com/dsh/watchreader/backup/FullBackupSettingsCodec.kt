package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.requireArray
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.integral
import org.json.JSONArray
import org.json.JSONObject

/** 设置项（key/type/value）的编解码。 */
internal object FullBackupSettingsCodec {
    // ---------------------------------------------------------------- settings

    fun encodeSettings(settings: SettingsBackup): String = JSONObject().apply {
        put("entries", JSONArray().apply {
            for (entry in settings.entries) {
                put(JSONObject().put("key", entry.key).put("type", entry.type).put("value", entry.value))
            }
        })
    }.toString(2)

    fun parseSettings(text: String): SettingsBackup {
        val root = parseObject(text)
        val array = requireArray(root, "entries", Limits.MAX_FULL_BACKUP_SETTINGS, "设置项")
        val result = ArrayList<SettingBackupEntry>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
                ?: throw BackupFormatException("设置项第 ${index + 1} 项不是对象")
            val key = requireString(item, "key", "设置键", 64)
            if (!Regex("[A-Za-z][A-Za-z0-9_]{0,63}").matches(key)) {
                throw BackupFormatException("设置键无效：$key")
            }
            if (!seen.add(key)) throw BackupFormatException("设置项重复：$key")
            val type = requireString(item, "type", "设置类型", 16)
            val raw = item.opt("value")
            val value: Any = when (type) {
                "int" -> {
                    val number = integral(raw) ?: throw BackupFormatException("设置 $key 不是整数")
                    if (number < Int.MIN_VALUE || number > Int.MAX_VALUE) {
                        throw BackupFormatException("设置 $key 超出整数范围")
                    }
                    number.toInt()
                }
                "long" -> integral(raw) ?: throw BackupFormatException("设置 $key 不是整数")
                "bool" -> raw as? Boolean ?: throw BackupFormatException("设置 $key 不是布尔值")
                "string" -> raw as? String ?: throw BackupFormatException("设置 $key 不是文本")
                // 未来版本可能新增类型；保留原值文本，让当前 DataStore 选择忽略，
                // 而不是因为一个不认识的字段拒绝整份恢复。
                else -> raw?.toString() ?: ""
            }
            result.add(SettingBackupEntry(key, type, value))
        }
        return SettingsBackup(result)
    }

}
