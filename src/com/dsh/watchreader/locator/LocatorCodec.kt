package com.dsh.watchreader.locator

import org.json.JSONObject

/**
 * 定位数据在偏好文件、书签和备份中的唯一 JSON 形式。
 *
 * 编码失败返回 null（或拒绝解码），不抛异常：定位只是额外信息，不能因为
 * 它损坏而让原有阅读进度保存、页面打开或整份备份导入失败。
 */
internal object LocatorCodec {
    /** 包含 JSON 外壳、转义和字段名在内的序列化上限，按 UTF-16 code unit 计。 */
    const val MAX_ENCODED_CHARS: Int = 8 * 1024

    internal sealed interface DecodeResult {
        data class Decoded(val locator: ReadingLocator) : DecodeResult

        data class Rejected(val reason: LocatorFailure) : DecodeResult
    }

    fun encode(locator: ReadingLocator?): String? {
        if (LocatorValidator.validate(locator) !is LocatorValidator.Result.Valid) return null
        val value = requireNotNull(locator)
        val raw = JSONObject()
            .put("locatorVersion", value.locatorVersion)
            .put("locatorType", value.locatorType.wireName)
            .put("locatorValue", value.locatorValue)
            .toString()
        return raw.takeIf { it.length <= MAX_ENCODED_CHARS }
    }

    fun decode(raw: String?): ReadingLocator? {
        val result = decodeResult(raw)
        return (result as? DecodeResult.Decoded)?.locator
    }

    fun decodeResult(raw: String?): DecodeResult {
        if (raw.isNullOrBlank()) return DecodeResult.Rejected(LocatorFailure.MISSING)
        if (raw.length > MAX_ENCODED_CHARS) {
            return DecodeResult.Rejected(LocatorFailure.TOO_LONG)
        }
        val root = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return DecodeResult.Rejected(LocatorFailure.MALFORMED)
        }

        val version = integer(root.opt("locatorVersion"))
            ?: return DecodeResult.Rejected(LocatorFailure.MALFORMED)
        if (version != ReadingLocator.CURRENT_VERSION) {
            return DecodeResult.Rejected(LocatorFailure.UNSUPPORTED_VERSION)
        }
        val typeName = root.opt("locatorType") as? String
            ?: return DecodeResult.Rejected(LocatorFailure.MALFORMED)
        val type = LocatorType.fromWireName(typeName)
            ?: return DecodeResult.Rejected(LocatorFailure.UNSUPPORTED_TYPE)
        val value = root.opt("locatorValue") as? String
            ?: return DecodeResult.Rejected(LocatorFailure.MALFORMED)

        val locator = ReadingLocator(version, type, value)
        return when (val validation = LocatorValidator.validate(locator)) {
            LocatorValidator.Result.Valid -> DecodeResult.Decoded(locator)
            is LocatorValidator.Result.Invalid -> DecodeResult.Rejected(validation.reason)
        }
    }

    /** JSON 数字必须是精确整数；字符串 "1"、1.5 和越界值都不算版本号。 */
    private fun integer(value: Any?): Int? {
        val number = value as? Number ?: return null
        val asDouble = number.toDouble()
        if (!asDouble.isFinite() || asDouble > Int.MAX_VALUE || asDouble < Int.MIN_VALUE) return null
        val asInt = asDouble.toInt()
        return asInt.takeIf { asDouble == it.toDouble() }
    }
}
