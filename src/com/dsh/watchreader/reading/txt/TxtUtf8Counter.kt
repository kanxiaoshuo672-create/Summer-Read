package com.dsh.watchreader.reading.txt

/** 按 UTF-8 编码计算字符占用的字节数；代理对作为一个 4 字节码点计算。 */
internal class TxtUtf8Counter {
    private var pendingHigh = false

    fun add(ch: Char): Int {
        if (pendingHigh) {
            pendingHigh = false
            if (ch.isLowSurrogate()) return 4
            return 3 + single(ch)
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
        return 3
    }

    val hasPending: Boolean get() = pendingHigh

    private fun single(ch: Char): Int = when {
        ch.code < 0x80 -> 1
        ch.code < 0x800 -> 2
        else -> 3
    }
}
