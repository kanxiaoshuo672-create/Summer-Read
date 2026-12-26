package com.dsh.watchreader.repository

/**
 * 仓库层对页面暴露的只读模型。
 *
 * 这些类型只描述已持久化数据在界面上的投影，不持有文件、Store 或 Android
 * 生命周期；保留在仓库包内是为了不改动既有调用方与测试的包路径。
 */
internal data class ReadingProgress(
    val chapter: Int,
    val offset: Int,
    val percent: Int,
    val title: String,
    val lastRead: Long,
)

internal data class ShelfBook(
    val name: String,
    val pinned: Boolean,
    val progress: ReadingProgress,
    val seconds: Int,
)
