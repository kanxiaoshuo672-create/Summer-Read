package com.dsh.watchreader.data

import java.util.Locale

/** Shared file, network, and user-data limits. */
class Limits private constructor() {
    companion object {
        const val TXT_BYTES = 32L * 1024L * 1024L
        const val WEB_BYTES = 50L * 1024L * 1024L
        const val SAF_BYTES = 200L * 1024L * 1024L
        const val TRANSFER_SOCKET_TIMEOUT_MS = 30_000
        const val TRANSFER_HEADER_TIMEOUT_MS = 15_000
        const val TRANSFER_REQUEST_TIMEOUT_MS = 180_000
        const val TRANSFER_MAX_CLIENTS = 16
        const val TRANSFER_WORKERS = 4
        const val TRANSFER_QUEUE = 8
        const val TRANSFER_UPLOAD_LOCK_MS = 2_000

        // 统一阅读数据备份（format 2）的边界。旧 format 1 共用字节/天数/书籍上限。
        const val MAX_READING_BACKUP_BYTES = 2L * 1024L * 1024L
        const val MAX_READING_BACKUP_DAYS = 10000
        const val MAX_READING_BACKUP_BOOKS = 10000
        const val MAX_READING_BACKUP_DAY_BOOKS = 20000
        const val MAX_READING_BACKUP_DAY_PROGRESS = 10000
        const val MAX_READING_BACKUP_DAY_SECONDS = 366 * 24 * 3600
        const val MAX_READING_PENDING = 1000
        const val MAX_READING_BOOK_NAME = 512
        const val MAX_READING_CHAPTER_TITLE = 200
        const val MAX_READING_CHAPTER_INDEX = 1_000_000
        const val MAX_READING_CHAPTER_OFFSET = 100_000_000
        const val MAX_READING_FINGERPRINT = 64
        const val MAX_COLLECTIONS = 200
        const val MAX_COLLECTION_BOOKS = 10000
        const val MAX_COLLECTION_NAME = 40

        const val MAX_STATS_DAYS = MAX_READING_BACKUP_DAYS
        const val MAX_STATS_BOOKS = MAX_READING_BACKUP_BOOKS
        const val MAX_STATS_DAY_SECONDS = MAX_READING_BACKUP_DAY_SECONDS
        @JvmField val TRANSFER_PORTS = intArrayOf(8888, 8080, 8989, 9090, 8889, 0)
        const val MAX_IMPORT_FILES = 500
        const val MAX_IMPORT_DEPTH = 6
        const val MAX_BOOKMARK_TITLE = 120
        const val MAX_BOOKMARK_SNIPPET = 80
        const val MAX_BOOKMARKS = 50
        const val MAX_STATS_BACKUP_BYTES = MAX_READING_BACKUP_BYTES

        // 全量备份（ZIP）边界。数据 JSON 与书籍文件分开限制，避免一份超大 JSON
        // 或压缩炸弹在解析阶段耗尽手表内存。
        const val MAX_FULL_BACKUP_ARCHIVE_BYTES = 4L * 1024L * 1024L * 1024L
        const val MAX_FULL_BACKUP_TOTAL_BYTES = 8L * 1024L * 1024L * 1024L
        const val MAX_FULL_BACKUP_ENTRY_BYTES = SAF_BYTES
        const val MAX_FULL_BACKUP_ENTRIES = 10032
        const val MAX_FULL_BACKUP_DATA_BYTES = 16L * 1024L * 1024L
        const val MAX_FULL_BACKUP_MANIFEST_BYTES = 1024L * 1024L
        const val MAX_FULL_BACKUP_COMPRESSION_RATIO = 200L
        const val MAX_FULL_BACKUP_BOOK_COMPRESSION_RATIO = 500L
        const val MAX_FULL_BACKUP_TOTAL_COMPRESSION_RATIO = 500L
        const val MAX_FULL_BACKUP_SETTINGS = 128
        const val MAX_BOOKMARK_PENDING = 1000
        const val MAX_BOOKMARK_PENDING_BOOKS = 1000

        /** 单章解析/排版的硬上限。EPUB 解析和 TXT 分块共用，避免异常章节把整机拖入 OOM。 */
        const val MAX_CHAPTER_CHARS = 2_000_000
        const val MAX_CHAPTER_BLOCKS = 20_000

        /** 设置页中的 TXT 单章截断阈值；2,000,000 字符仍是底层绝对保护。 */
        const val TXT_CHAPTER_CHARS_MIN = 1_000
        const val TXT_CHAPTER_CHARS_MAX = 8_000
        const val TXT_CHAPTER_CHARS_DEFAULT = 8_000
        const val TXT_CHAPTER_CHARS_STEP = 500

        @JvmStatic fun bookBytesFor(filename: String, inputLimit: Long): Long =
            if (filename.lowercase(Locale.ROOT).endsWith(".txt")) minOf(TXT_BYTES, inputLimit) else inputLimit

        @JvmStatic fun sizeLabel(bytes: Long): String = "${bytes / (1024L * 1024L)}MB"
    }
}
