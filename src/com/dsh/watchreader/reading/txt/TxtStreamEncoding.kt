package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.data.Limits
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.CancellationException

internal data class TxtEncodingChoice(
    val charset: Charset,
    val label: String,
    val skipBytes: Int,
)

/**
 * 流式编码探测：BOM → 无 BOM UTF-16 样本 → 全文 UTF-8 合法性扫描 → GB18030。
 *
 * 比旧实现多的一步只用于识别编码，不在内存里保留正文；判定规则与旧
 * [com.dsh.watchreader.reading.TxtEncoding] 保持一致，避免迁移时改判。
 */
internal object TxtStreamEncoding {
    private const val SAMPLE_BYTES = 8 * 1024
    private const val UTF16_SAMPLE_BYTES = 8 * 1024
    private const val MIN_UTF16_ZERO_PERCENT = 1
    private const val MIN_UTF16_SCORE = 80

    @Throws(IOException::class)
    fun detect(file: File): TxtEncodingChoice {
        val declared = file.length()
        if (declared > Limits.TXT_BYTES) {
            throw IOException("TXT 文件超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
        }
        if (declared <= 0L) return TxtEncodingChoice(Charsets.UTF_8, "UTF-8", 0)
        val sample = readSample(file)
        if (sample.isEmpty()) return TxtEncodingChoice(Charsets.UTF_8, "UTF-8", 0)
        bomChoice(sample)?.let { return it }
        detectUtf16NoBom(sample)?.let { (charset, label) ->
            return TxtEncodingChoice(charset, label, 0)
        }
        val scan = scanFile(file, declared)
        return if (scan.invalid == 0 || (scan.validNonAscii >= 1 && scan.invalid <= maxOf(2, scan.validNonAscii / 100))) {
            TxtEncodingChoice(Charsets.UTF_8, "UTF-8", 0)
        } else {
            TxtEncodingChoice(Charset.forName("GB18030"), "GB18030", 0)
        }
    }

    private fun bomChoice(sample: ByteArray): TxtEncodingChoice? {
        fun byteAt(index: Int) = sample[index].toInt() and 0xff
        if (sample.size >= 3 && byteAt(0) == 0xef && byteAt(1) == 0xbb && byteAt(2) == 0xbf) {
            return TxtEncodingChoice(Charsets.UTF_8, "UTF-8", 3)
        }
        if (sample.size >= 2 && byteAt(0) == 0xff && byteAt(1) == 0xfe) {
            return TxtEncodingChoice(Charsets.UTF_16LE, "UTF-16LE", 2)
        }
        if (sample.size >= 2 && byteAt(0) == 0xfe && byteAt(1) == 0xff) {
            return TxtEncodingChoice(Charsets.UTF_16BE, "UTF-16BE", 2)
        }
        return null
    }

    private fun readSample(file: File): ByteArray {
        FileInputStream(file).use { input ->
            val buffer = ByteArray(minOf(SAMPLE_BYTES, maxOf(16, file.length().toInt())))
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            return if (offset == buffer.size) buffer else buffer.copyOf(offset)
        }
    }

    private fun scanFile(file: File, declared: Long): Utf8Scan {
        val scan = Utf8Scan()
        val validator = Utf8StreamScanner(scan)
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("TXT encoding scan cancelled")
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > Limits.TXT_BYTES) {
                    throw IOException("TXT 文件在打开期间变大，超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
                }
                validator.feed(buffer, read)
            }
        }
        validator.finish()
        if (total != declared) throw IOException("TXT 文件在打开期间发生变化")
        return scan
    }

    private fun detectUtf16NoBom(data: ByteArray): Pair<Charset, String>? {
        if (data.size < 32) return null
        val le = utf16Score(data, littleEndian = true)
        val be = utf16Score(data, littleEndian = false)
        val best = maxOf(le, be)
        if (best < MIN_UTF16_SCORE) return null
        if (le == be) return null
        return if (le > be) Charsets.UTF_16LE to "UTF-16LE?" else Charsets.UTF_16BE to "UTF-16BE?"
    }

    private fun utf16Score(data: ByteArray, littleEndian: Boolean): Int {
        val sample = minOf(data.size, UTF16_SAMPLE_BYTES) and 1.inv()
        val units = sample / 2
        if (units < 8) return 0
        var zeroHigh = 0
        for (unit in 0 until units) {
            val high = data[unit * 2 + if (littleEndian) 1 else 0].toInt() and 0xff
            if (high == 0) zeroHigh++
        }
        val zeroScore = zeroHigh * 100 / units
        if (zeroScore < MIN_UTF16_ZERO_PERCENT) return 0
        val charset = if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE
        val text = String(data, 0, sample, charset)
        var controls = 0
        var printable = 0
        for (ch in text) {
            if (ch == '\n' || ch == '\r' || ch == '\t') {
                printable++
            } else if (ch.isISOControl() || ch == '\uFFFD') {
                controls++
            } else {
                printable++
            }
        }
        if (controls * 100 > text.length * 2) return 0
        val printableScore = if (text.isEmpty()) 0 else printable * 100 / text.length
        if (printableScore < 80) return 0
        return zeroScore + printableScore
    }

    private class Utf8Scan {
        var invalid = 0
        var validNonAscii = 0
    }

    /** 跨缓冲保持状态的 UTF-8 扫描器，不会把多字节字符边界当成坏字节。 */
    private class Utf8StreamScanner(private val scan: Utf8Scan) {
        private var remaining = 0
        private var first = 0
        private var secondSeen = false

        fun feed(data: ByteArray, length: Int) {
            var index = 0
            while (index < length) {
                val value = data[index].toInt() and 0xff
                if (remaining == 0) {
                    when {
                        value < 0x80 -> Unit
                        value in 0xC2..0xDF -> {
                            first = value
                            remaining = 1
                            secondSeen = false
                        }
                        value in 0xE0..0xEF -> {
                            first = value
                            remaining = 2
                            secondSeen = false
                        }
                        value in 0xF0..0xF4 -> {
                            first = value
                            remaining = 3
                            secondSeen = false
                        }
                        else -> scan.invalid++
                    }
                    index++
                    continue
                }
                if ((value and 0xC0) != 0x80) {
                    scan.invalid++
                    remaining = 0
                    continue
                }
                if (!secondSeen) {
                    val validSecond = when (first) {
                        0xE0 -> value >= 0xA0
                        0xED -> value <= 0x9F
                        0xF0 -> value >= 0x90
                        0xF4 -> value <= 0x8F
                        else -> true
                    }
                    if (!validSecond) {
                        scan.invalid++
                        remaining = 0
                        index++
                        continue
                    }
                    secondSeen = true
                }
                remaining--
                if (remaining == 0) scan.validNonAscii++
                index++
            }
        }

        fun finish() {
            if (remaining > 0) {
                scan.invalid++
                remaining = 0
            }
        }
    }
}
