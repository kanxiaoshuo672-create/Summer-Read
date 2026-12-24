package com.dsh.watchreader.data.preferences

/**
 * 旧版 SharedPreferences 键名集中定义。
 *
 * 这些字符串是用户升级兼容性的一部分，不能被“更整洁”的命名替换。
 */
internal object ReadingPreferenceKeys {
    const val ONBOARDING_DONE = "onboardingDone"
    const val FONT_SIZE = "font"
    const val LINE_SPACING = "line"
    const val THEME = "theme"
    const val TAP_TO_PAGE = "tapPage"
    const val HAPTICS = "haptics"
    const val HAPTIC_STRENGTH = "hapticStrength"
    const val CLEAN_TEXT = "clean"
    const val PURE_READING = "pureReading"

    /** 书架把最近打开的书排到置顶之下第一位；9.6.1 起复用为「书架排序方式」开关。 */
    const val RECENT_ON_TOP = "recentOnTop"

    /** 书架排序方式下标：0 最近阅读 / 1 阅读进度 / 2 阅读时长 / 3 书名。 */
    const val SHELF_SORT_MODE = "shelfSortMode"
    const val FONT_FACE = "fontface"
    const val AUTO_SPEED = "autospeed"
    const val CROWN_SENSITIVITY = "crownSensitivity"
    const val CROWN_REVERSED = "crownDirectionReversed"
    const val TOUCH_SENSITIVITY = "touchSensitivity"
    const val TXT_CHAPTER_LIMIT = "txtChapterLimit"
    const val DPI = "dpi"
    const val LEGACY_UI_SCALE = "uiscale"
    const val BRIGHTNESS = "bright"

    const val LAST_BOOK = "lastbook"
    const val READING_ACTIVE = "reading"
    const val TOTAL_SECONDS = "sec_total"
    const val DAY_PREFIX = "d:"
    const val BOOK_SECONDS_PREFIX = "sec:"

    /** 每日 × 单书明细：键形如 dbs:2026-12-10|书名。 */
    const val DAY_BOOK_SECONDS_PREFIX = "dbs:"

    /** 每日 × 单书新增进度（百分点）：用来估算当天读了多少字。 */
    const val DAY_BOOK_PROGRESS_PREFIX = "dbp:"

    /** 单书最近一次结算时的百分比，用于计算下一次的进度增量。 */
    const val BOOK_LAST_PERCENT_PREFIX = "lp:"
    const val BOOKMARK_PREFIX = "bm:"
    /** 全量备份恢复时，书籍缺失/内容不匹配的书签暂存在这里，等书籍出现后再匹配。 */
    const val BOOKMARK_PENDING = "backup.bookmarks.pending.v1"
    const val PINNED_PREFIX = "pin:"
    const val LEGACY_OFFSET_PREFIX = "p:"
    const val CHAPTER_PREFIX = "ch:"
    const val OFFSET_PREFIX = "of:"
    const val PERCENT_PREFIX = "pc:"
    const val TITLE_PREFIX = "ct:"
    const val LAST_READ_PREFIX = "t:"
    const val PENDING_CHUNKS = "session.pending.v1"
    const val APPLIED_CHUNKS = "session.settled.v1"

    /** 日志达到保护阈值时置位；只提示容量压力，不删除任何未结算记录。 */
    const val PENDING_PROTECTION = "session.pending.protection.v1"

    /** 无法解析的旧日志原文，单独隔离，避免下一次写入覆盖证据。 */
    const val PENDING_CORRUPT = "session.pending.corrupt.v1"

    /** 新版幂等标记：键形如 session.settled.v2:<chunkId>。 */
    const val APPLIED_CHUNK_PREFIX = "session.settled.v2:"

    /** 旧版按书名统计的逐条迁移标记，保证迁移重跑不会重复累计。 */
    const val LEGACY_MIGRATED_PREFIX = "stats.legacy.migrated.v1:"

    /** 统计已完成 bookId 迁移；只有验证通过后才写入。 */
    const val STATS_IDENTITY_MIGRATION = "stats.id.migration.v1"

    /** 稳定书籍身份：当前文件名 -> bookId，供统计与阅读会话使用。 */
    const val BOOK_ID_BY_NAME_PREFIX = "bkid.n:"

    /** 展示标题（书名）；只用于展示，不承担统计身份。 */
    const val BOOK_ID_TITLE_PREFIX = "bkid.t:"

    /** 书籍内容指纹，用于重命名后恢复同一 bookId。 */
    const val BOOK_ID_FINGERPRINT_PREFIX = "bkid.f:"

    /** 新版按 bookId 的统计键。旧版 sec:/dbs:/dbp:/lp: 继续保留用于兼容。 */
    const val BOOK_ID_SECONDS_PREFIX = "bids:"
    const val BOOK_ID_DAY_SECONDS_PREFIX = "dbids:"
    const val BOOK_ID_DAY_PROGRESS_PREFIX = "dbip:"
    const val BOOK_ID_LAST_PERCENT_PREFIX = "lpi:"
    /** 旧版阅读数据 JSON（v2）恢复的待匹配进度；与书签待匹配分开。 */
    const val READING_PENDING = "backup.pending.v1"

    /** 手动合集与自动合并豁免；存在同一个 reader 文件里，随阅读数据一起恢复。 */
    const val COLLECTIONS = "collections.v1"
    const val AUTO_IGNORE = "autoignore.v1"
}
