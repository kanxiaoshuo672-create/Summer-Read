package com.dsh.watchreader.data.preferences

import android.content.Context

/**
 * 阅读数据 Store 的组合根。
 *
 * 同一个 reader 文件的所有 Store 共享 [PreferenceAccess]，因此统计结算、备份
 * 恢复和进度写入天然串行。测试可以传入内存 SharedPreferences。
 */
internal class ReaderStores private constructor(val access: PreferenceAccess) {
    val settings = SettingsDataStore(access)
    val progress = ReadingProgressStore(access)
    val identities = BookIdentityStore(access)
    val statistics = ReadingStatisticsStore(access, identities)
    val sessions = ReadingSessionStore(access)
    val bookmarks = BookmarkDataStore(access)
    val shelf = ShelfDataStore(access)
    val collections = ReadingCollectionsStore(access)
    val shelfMetadata = ShelfMetadataStore(access, identities)

    constructor(context: Context) : this(PreferenceFiles.reader(context))

    companion object {
        fun withAccess(access: PreferenceAccess): ReaderStores = ReaderStores(access)
    }
}

/** 非阅读主文件的数据入口，仍通过 PreferenceFiles 获取同一把文件锁。 */
internal class AuxiliaryStores(context: Context) {
    val wordCounts = WordCountDataStore(
        PreferenceFiles.access(context, WordCountDataStore.FILE_NAME),
    )
    val shelfView = PreferenceFiles.access(context, "library_view_options")
}
