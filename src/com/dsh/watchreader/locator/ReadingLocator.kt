package com.dsh.watchreader.locator

/**
 * 统一定位数据模型：版本 + 类型 + 该类型自己的定位值。
 *
 * 它只是现有 canonical chapter + UTF-16 可见正文偏移之外的“更精确描述”，
 * 不替换 [com.dsh.watchreader.Book] 的章节/偏移坐标。EPUB 在 [locatorValue]
 * 中保存 CFI，TXT 保存规范章节偏移数据；上层只依赖本模型与
 * [com.dsh.watchreader.BookLocator]。
 */
data class ReadingLocator(
    val locatorVersion: Int,
    val locatorType: LocatorType,
    val locatorValue: String,
) {
    companion object {
        /** 当前唯一支持的版本；不认识的版本必须拒绝，不能按新版本猜内容。 */
        const val CURRENT_VERSION: Int = 1

        /** 定位值按 UTF-16 code unit 计长度，与阅读偏移和 String.length 一致。 */
        const val MAX_LOCATOR_VALUE_CHARS: Int = 4 * 1024

        /** 生成当前版本的定位；值不合法或过长时返回 null，保存方保留旧坐标即可。 */
        fun create(type: LocatorType, value: String): ReadingLocator? =
            ReadingLocator(CURRENT_VERSION, type, value)
                .takeIf { LocatorValidator.validate(it) is LocatorValidator.Result.Valid }
    }
}

/** 定位失败原因；只描述类别，不携带可能很长的原始定位串。 */
enum class LocatorFailure {
    /** 没有定位字段。 */
    MISSING,
    /** 序列化内容不是合法对象或缺少必要字段。 */
    MALFORMED,
    /** 版本不受支持。 */
    UNSUPPORTED_VERSION,
    /** 类型标识不认识。 */
    UNSUPPORTED_TYPE,
    /** 值超过长度上限。 */
    TOO_LONG,
    /** 值包含控制字符、未配对代理项或为空。 */
    INVALID_VALUE,
    /** 语法属于本版本明确不支持的扩展。 */
    UNSUPPORTED,
    /** 结构合法但目标节点/资源不存在，或上下文已不匹配。 */
    NOT_FOUND,
}

/** 定位恢复结果；成功时一定使用规范章节与章内 UTF-16 可见正文偏移。 */
sealed interface LocatorResolution {
    data class Located(val chapter: Int, val offset: Int) : LocatorResolution

    data class Failed(val reason: LocatorFailure) : LocatorResolution
}
