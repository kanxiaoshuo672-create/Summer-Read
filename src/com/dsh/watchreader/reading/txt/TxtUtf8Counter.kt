package com.dsh.watchreader.reading.txt

/**
 * 按 UTF-8 编码计算字符占用的字节数；代理对作为一个 4 字节码点计算。
 *
 * 未配对代理项按 OutputStreamWriter(UTF-8) 的默认替换行为计 1 字节；这类输入
 * 不应来自受支持的解码器，但计数规则必须和实际写入保持一致，检查点才不会偏离
 * 规范化文件里的真实字节位置。
 */
internal class TxtUtf8Counter {
    private var pendingHigh = false

    fun add(ch: Char): Int {
        if (pendingHigh) {
            if (ch.isLowSurrogate()) {
                pendingHigh = false
                return 4
            }
            pendingHigh = false
            val replacedHigh = 1
            if (ch.isHighSurrogate()) {
                pendingHigh = true
                return replacedHigh
            }
            return replacedHigh + single(ch)
        }
        if (ch.isHighSurrogate()) {
            pendingHigh = true
            return 0
        }
        return single(ch)
    }

    fun finish(): Int {
        if (!pendingHigh) return 0
        pendingHigh = false
        return 1
    }

    val hasPending: Boolean get() = pendingHigh

    private fun single(ch: Char): Int = when {
        ch.code < 0x80 -> 1
        ch.code < 0x800 -> 2
        ch.isSurrogate() -> 1
        else -> 3
    }
}
