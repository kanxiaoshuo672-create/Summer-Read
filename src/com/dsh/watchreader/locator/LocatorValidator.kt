package com.dsh.watchreader.locator

/** 通用结构校验；各格式的语法校验由对应解析器负责，避免把 CFI/TXT 算法混在一起。 */
internal object LocatorValidator {
    internal sealed interface Result {
        data object Valid : Result

        data class Invalid(val reason: LocatorFailure) : Result
    }

    fun validate(locator: ReadingLocator?): Result {
        if (locator == null) return Result.Invalid(LocatorFailure.MISSING)
        if (locator.locatorVersion != ReadingLocator.CURRENT_VERSION) {
            return Result.Invalid(LocatorFailure.UNSUPPORTED_VERSION)
        }
        val value = locator.locatorValue
        if (value.isBlank()) return Result.Invalid(LocatorFailure.INVALID_VALUE)
        if (value.length > ReadingLocator.MAX_LOCATOR_VALUE_CHARS) {
            return Result.Invalid(LocatorFailure.TOO_LONG)
        }
        if (value.any { it < ' ' || it == '\u007f' } || hasUnpairedSurrogate(value)) {
            return Result.Invalid(LocatorFailure.INVALID_VALUE)
        }
        return Result.Valid
    }

    /** 代理对算一个完整 Unicode 字符，但长度仍按两个 UTF-16 code unit 计。 */
    private fun hasUnpairedSurrogate(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char.isHighSurrogate() -> {
                    if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return true
                    index += 2
                }
                char.isLowSurrogate() -> return true
                else -> index += 1
            }
        }
        return false
    }
}
