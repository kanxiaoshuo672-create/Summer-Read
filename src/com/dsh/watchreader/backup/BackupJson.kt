package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * 全量备份 JSON 的公共校验原语：字段类型、范围、日期、路径与书名。
 *
 * 这里只做“不可信 JSON → 受控类型”的校验，不携带业务语义；各数据类别自己的
 * 编解码在 FullBackup*Codec 中，互相之间不直接依赖。
 */
internal object BackupJson {
    val SHA = Regex("[0-9a-f]{64}")
    val BACKUP_ID = Regex("[A-Za-z0-9._-]{1,64}")
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE
    private val MIN_DATE: LocalDate = LocalDate.of(2000, 1, 1)
    const val CLOCK_SKEW_MS = 5 * 60 * 1000L
    const val CLOCK_SKEW_DAYS = 1L
    private const val MAX_JSON_DEPTH = 64

    fun validateBookName(raw: String, label: String) {
        if (raw.isBlank()) throw BackupFormatException("$label 文件名为空")
        if (raw.length > Limits.MAX_READING_BOOK_NAME) throw BackupFormatException("$label 文件名过长")
        if (raw.any { it < ' ' || it == '/' || it == '\\' }) {
            throw BackupFormatException("$label 文件名包含非法字符")
        }
        if (raw == "." || raw == "..") throw BackupFormatException("$label 文件名无效")
        val lower = raw.lowercase(Locale.ROOT)
        if (!lower.endsWith(".txt") && !lower.endsWith(".epub")) {
            throw BackupFormatException("$label 不是 TXT / EPUB 文件")
        }
    }

    fun negotiateFormat(raw: String): String = when (raw.uppercase(Locale.ROOT)) {
        "TXT" -> "TXT"
        "EPUB" -> "EPUB"
        else -> throw BackupFormatException("书籍格式无效：$raw")
    }

    fun safePath(path: String): Boolean {
        if (path.isEmpty() || path.length > 1024) return false
        if (path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) return false
        if (path.endsWith("/") || path != path.trim()) return false
        if (path.any { it.isISOControl() }) return false
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
        return true
    }

    fun validateFormat(raw: String) {
        negotiateFormat(raw)
    }

    fun parseDate(raw: String, today: LocalDate, label: String): String {
        if (!DATE.matches(raw)) throw BackupFormatException("$label 日期格式无效：$raw")
        val parsed = try {
            LocalDate.parse(raw, ISO_DATE)
        } catch (_: DateTimeParseException) {
            throw BackupFormatException("$label 日期无效：$raw")
        }
        if (parsed.isBefore(MIN_DATE) || parsed.isAfter(today)) {
            throw BackupFormatException("$label 日期超出范围：$raw")
        }
        return raw
    }

    fun parseObject(text: String): JSONObject = try {
        checkDepth(text)
        val tokenizer = JSONTokener(text)
        val value = tokenizer.nextValue()
        if (value !is JSONObject) throw BackupFormatException("JSON 格式损坏")
        if (tokenizer.nextClean() != 0.toChar()) throw BackupFormatException("JSON 末尾有多余内容")
        value
    } catch (error: BackupFormatException) {
        throw error
    } catch (_: JSONException) {
        throw BackupFormatException("JSON 格式损坏")
    } catch (_: StackOverflowError) {
        throw BackupFormatException("JSON 嵌套过深")
    } catch (_: OutOfMemoryError) {
        throw BackupFormatException("JSON 数据过大或内存不足")
    }

    /** Rejects deeply nested JSON before the recursive org.json parser can overflow the stack. */
    private fun checkDepth(text: String) {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    if (depth > MAX_JSON_DEPTH) throw BackupFormatException("JSON 嵌套过深")
                }
                '}', ']' -> if (depth > 0) depth--
            }
        }
    }

    fun requireArray(root: JSONObject, key: String, max: Int, label: String): JSONArray {
        val value = root.opt(key)
        if (value !is JSONArray) throw BackupFormatException("$label 字段缺失或不是数组")
        if (value.length() > max) throw BackupFormatException("$label 数据过多")
        return value
    }

    fun optionalArray(root: JSONObject, key: String, max: Int, label: String): JSONArray? {
        if (!root.has(key) || root.isNull(key)) return null
        val value = root.opt(key)
        if (value !is JSONArray) throw BackupFormatException("$label 字段不是数组")
        if (value.length() > max) throw BackupFormatException("$label 数据过多")
        return value
    }

    fun requireString(item: JSONObject, key: String, label: String, max: Int): String {
        val value = item.opt(key)
        if (value !is String) throw BackupFormatException("$label 字段缺失或不是文本")
        if (value.length > max) throw BackupFormatException("$label 过长")
        return value
    }

    fun optionalString(item: JSONObject, key: String, label: String, max: Int): String? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = item.opt(key)
        if (value !is String) throw BackupFormatException("$label 字段不是文本")
        if (value.length > max) throw BackupFormatException("$label 过长")
        return value
    }

    fun requireInt(item: JSONObject, key: String, min: Int, max: Int, label: String): Int {
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value.toInt()
    }

    fun requireLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long {
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value
    }

    fun optionalLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value
    }

    fun optionalBool(item: JSONObject, key: String, label: String): Boolean? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = item.opt(key)
        if (value !is Boolean) throw BackupFormatException("$label 字段不是布尔值")
        return value
    }

    fun integral(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }
}

internal class BackupFormatException(message: String) : Exception(message)
