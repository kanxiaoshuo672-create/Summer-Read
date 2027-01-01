package com.dsh.watchreader.reading.txt

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32

/** 源文件身份：大小、修改时间、文件系统 inode 与首中尾样本摘要。 */
internal data class TxtSourceStamp(
    val size: Long,
    val modified: Long,
    val fileKey: String?,
    val sample: ByteArray,
    /** Optional full SHA-256; present for caches built by 9.6.2 and later. */
    val contentHash: ByteArray? = null,
) {
    fun sameContent(other: TxtSourceStamp): Boolean =
        size == other.size && modified == other.modified && fileKey == other.fileKey &&
            sample.contentEquals(other.sample) &&
            (contentHash == null || other.contentHash == null || contentHash.contentEquals(other.contentHash))
}

internal data class TxtCharCheckpoint(val charOffset: Int, val byteOffset: Long)

internal data class TxtChapterMeta(
    val title: String,
    val byteStart: Long,
    val byteEnd: Long,
    val charStart: Int,
    val charEnd: Int,
    val sourceCharStart: Int,
    val sourceCharEnd: Int,
    val visibleChars: Int,
    /** 卷序号；-1 表示不隶属于任何卷。 */
    val volumeIndex: Int = -1,
    /** 当前物理章节是否作为卷分组标题显示。 */
    val volumeHeader: Boolean = false,
)

/**
 * 规范化 UTF-8 正文与章节索引的内存视图。
 *
 * 字符坐标均为 UTF-16 code unit；字节坐标指向规范化文件（LF、无 BOM）。
 * [checkpoints] 是每 64K 字符的字符到字节映射，供超长章节按字符范围分块读取。
 */
internal class TxtChapterIndex(
    val source: TxtSourceStamp,
    val chapters: List<TxtChapterMeta>,
    val normalizedBytes: Long,
    val normalizedChars: Int,
    val totalSourceChars: Int,
    val totalCharCount: Long,
    val charsetLabel: String,
    val author: String,
    val checkpoints: List<TxtCharCheckpoint>,
    val bodySample: ByteArray,
    /** Pairing id shared by the generation-named body/index files. */
    val generation: Long = 0,
)

internal class TxtCacheException(message: String) : IOException(message)

internal object TxtChapterIndexCodec {
    private const val MAGIC = 0x53545843 // STXC
    // v4：章节标题规则与卷/章层级；旧索引需要重建。
    private const val CURRENT_VERSION = 4
    private const val MIN_VERSION = 4
    private const val HEADER_BYTES = 16
    private const val MAX_PAYLOAD_BYTES = 8 * 1024 * 1024
    private const val MAX_CHAPTERS = 20_000
    private const val MAX_CHECKPOINTS = 1_000_000
    private const val MAX_TITLE_CHARS = 256
    private const val MAX_AUTHOR_CHARS = 1_000

    fun write(file: File, index: TxtChapterIndex) {
        val payload = ByteArrayOutputStream(64 * 1024)
        DataOutputStream(payload).use { out -> writePayload(out, index) }
        val bytes = payload.toByteArray()
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            throw IOException("TXT 章节索引超过上限")
        }
        val crc = CRC32().apply { update(bytes) }.value.toInt()
        FileOutputStream(file).use { raw ->
            val data = DataOutputStream(BufferedOutputStream(raw, 64 * 1024))
            data.writeInt(MAGIC)
            data.writeInt(CURRENT_VERSION)
            data.writeInt(bytes.size)
            data.writeInt(crc)
            data.write(bytes)
            data.flush()
            raw.fd.sync()
            data.close()
        }
    }

    fun read(file: File): TxtChapterIndex {
        if (!file.isFile) throw TxtCacheException("TXT 章节索引不存在")
        if (file.length() < HEADER_BYTES || file.length() > HEADER_BYTES + MAX_PAYLOAD_BYTES) {
            throw TxtCacheException("TXT 章节索引长度异常")
        }
        val raw = DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024))
        try {
            if (raw.readInt() != MAGIC) throw TxtCacheException("TXT 章节索引标识错误")
            val version = raw.readInt()
            if (version !in MIN_VERSION..CURRENT_VERSION) throw TxtCacheException("TXT 章节索引版本不匹配")
            val length = raw.readInt()
            val expectedCrc = raw.readInt()
            if (length <= 0 || length > MAX_PAYLOAD_BYTES) {
                throw TxtCacheException("TXT 章节索引内容长度异常")
            }
            val bytes = ByteArray(length)
            raw.readFully(bytes)
            val actualCrc = CRC32().apply { update(bytes) }.value.toInt()
            if (actualCrc != expectedCrc) throw TxtCacheException("TXT 章节索引校验失败")
            return readPayload(bytes, version)
        } catch (error: TxtCacheException) {
            throw error
        } catch (error: EOFException) {
            throw TxtCacheException("TXT 章节索引被截断")
        } finally {
            runCatching { raw.close() }
        }
    }

    private fun writePayload(out: DataOutputStream, index: TxtChapterIndex) {
        out.writeLong(index.generation)
        out.writeLong(index.normalizedBytes)
        out.writeInt(index.normalizedChars)
        out.writeInt(index.totalSourceChars)
        out.writeLong(index.totalCharCount)
        out.writeUTF(index.charsetLabel.take(64))
        out.writeUTF(index.author.take(MAX_AUTHOR_CHARS))
        out.writeInt(index.bodySample.size)
        out.write(index.bodySample)
        writeSource(out, index.source)
        out.writeInt(index.chapters.size)
        for (chapter in index.chapters) {
            out.writeUTF(chapter.title.take(MAX_TITLE_CHARS))
            out.writeLong(chapter.byteStart)
            out.writeLong(chapter.byteEnd)
            out.writeInt(chapter.charStart)
            out.writeInt(chapter.charEnd)
            out.writeInt(chapter.sourceCharStart)
            out.writeInt(chapter.sourceCharEnd)
            out.writeInt(chapter.visibleChars)
            out.writeInt(chapter.volumeIndex)
            out.writeBoolean(chapter.volumeHeader)
        }
        out.writeInt(index.checkpoints.size)
        for (checkpoint in index.checkpoints) {
            out.writeInt(checkpoint.charOffset)
            out.writeLong(checkpoint.byteOffset)
        }
    }

    private fun writeSource(out: DataOutputStream, source: TxtSourceStamp) {
        out.writeLong(source.size)
        out.writeLong(source.modified)
        out.writeUTF(source.fileKey?.take(512) ?: "")
        out.writeInt(source.sample.size)
        out.write(source.sample)
        val hash = source.contentHash
        out.writeInt(hash?.size ?: 0)
        if (hash != null) out.write(hash)
    }

    private fun readPayload(bytes: ByteArray, version: Int): TxtChapterIndex {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val generation = if (version >= 2) input.readLong() else 0L
        val normalizedBytes = input.readLong()
        val normalizedChars = input.readInt()
        val totalSourceChars = input.readInt()
        val totalCharCount = input.readLong()
        val charsetLabel = input.readUTF()
        if (charsetLabel.length > 64) throw TxtCacheException("TXT 编码标签过长")
        val author = input.readUTF()
        if (author.length > MAX_AUTHOR_CHARS) throw TxtCacheException("TXT 作者字段过长")
        val bodySample = readBytes(input, 256, "正文摘要")
        val source = readSource(input, version)
        val chapterCount = input.readInt()
        if (chapterCount !in 1..MAX_CHAPTERS) throw TxtCacheException("TXT 章节数量异常")
        if (normalizedBytes < 0 || normalizedChars < 0 || totalSourceChars < 0 || totalCharCount < 0) {
            throw TxtCacheException("TXT 索引计数异常")
        }
        val chapters = ArrayList<TxtChapterMeta>(chapterCount)
        var previousChar = -1
        var previousByte = -1L
        for (order in 0 until chapterCount) {
            val title = input.readUTF()
            if (title.length > MAX_TITLE_CHARS) throw TxtCacheException("TXT 章节标题过长")
            val chapter = TxtChapterMeta(
                title = title,
                byteStart = input.readLong(),
                byteEnd = input.readLong(),
                charStart = input.readInt(),
                charEnd = input.readInt(),
                sourceCharStart = input.readInt(),
                sourceCharEnd = input.readInt(),
                visibleChars = input.readInt(),
                volumeIndex = input.readInt(),
                volumeHeader = input.readBoolean(),
            )
            validateChapter(chapter, normalizedBytes, normalizedChars, totalSourceChars, previousChar)
            if (chapter.byteEnd < chapter.byteStart || chapter.byteStart < previousByte) {
                throw TxtCacheException("TXT 章节字节范围错乱")
            }
            previousChar = chapter.charEnd
            previousByte = chapter.byteEnd
            chapters.add(chapter)
        }
        val checkpoints = readCheckpoints(input, normalizedBytes, normalizedChars)
        return TxtChapterIndex(
            source, chapters, normalizedBytes, normalizedChars, totalSourceChars, totalCharCount,
            charsetLabel, author, checkpoints, bodySample, generation,
        )
    }

    private fun validateChapter(
        chapter: TxtChapterMeta, bytes: Long, chars: Int, sourceChars: Int, previousChar: Int,
    ) {
        if (chapter.charStart < 0 || chapter.charStart < previousChar ||
            chapter.charEnd < chapter.charStart || chapter.charEnd > chars
        ) {
            throw TxtCacheException("TXT 章节字符范围错乱")
        }
        if (chapter.byteStart < 0 || chapter.byteEnd < chapter.byteStart || chapter.byteEnd > bytes) {
            throw TxtCacheException("TXT 章节字节范围越界")
        }
        if (chapter.sourceCharStart < 0 || chapter.sourceCharEnd < chapter.sourceCharStart ||
            chapter.sourceCharEnd > sourceChars
        ) {
            throw TxtCacheException("TXT 章节源字符范围错乱")
        }
        if (chapter.visibleChars < 0) throw TxtCacheException("TXT 章节可见字数异常")
        if (chapter.volumeIndex < -1) throw TxtCacheException("TXT 卷序号异常")
        if (chapter.volumeHeader && chapter.volumeIndex < 0) throw TxtCacheException("TXT 卷标题缺少卷序号")
    }

    private fun readSource(input: DataInputStream, version: Int): TxtSourceStamp {
        val size = input.readLong()
        val modified = input.readLong()
        val fileKey = input.readUTF().takeIf { it.isNotEmpty() }
        val sample = readBytes(input, 64, "源文件摘要")
        val hash = if (version >= 2) {
            readBytes(input, 64, "源文件哈希").takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (size < 0) throw TxtCacheException("TXT 源文件大小异常")
        if (hash != null && hash.size != 32) throw TxtCacheException("TXT 源文件哈希长度异常")
        return TxtSourceStamp(size, modified, fileKey, sample, hash)
    }

    private fun readCheckpoints(
        input: DataInputStream, bytes: Long, chars: Int,
    ): List<TxtCharCheckpoint> {
        val count = input.readInt()
        if (count !in 1..MAX_CHECKPOINTS) throw TxtCacheException("TXT 字符检查点数量异常")
        val checkpoints = ArrayList<TxtCharCheckpoint>(count)
        var previousChar = -1
        var previousByte = -1L
        for (order in 0 until count) {
            val checkpoint = TxtCharCheckpoint(input.readInt(), input.readLong())
            if (checkpoint.charOffset < previousChar || checkpoint.charOffset > chars ||
                checkpoint.byteOffset < previousByte || checkpoint.byteOffset > bytes
            ) {
                throw TxtCacheException("TXT 字符检查点错乱")
            }
            if (order == 0 && (checkpoint.charOffset != 0 || checkpoint.byteOffset != 0L)) {
                throw TxtCacheException("TXT 字符检查点缺少起点")
            }
            previousChar = checkpoint.charOffset
            previousByte = checkpoint.byteOffset
            checkpoints.add(checkpoint)
        }
        return checkpoints
    }

    private fun readBytes(input: DataInputStream, limit: Int, label: String): ByteArray {
        val length = input.readInt()
        if (length !in 0..limit) throw TxtCacheException("TXT $label 长度异常")
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return bytes
    }
}
