package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook

/** 书架/合集/统计测试共用的最小书籍，只填业务相关字段。 */
internal fun book(
    name: String,
    seconds: Int = 0,
    percent: Int = 0,
    pinned: Boolean = false,
): ShelfBook = ShelfBook(
    name = name,
    pinned = pinned,
    progress = ReadingProgress(0, 0, percent, "", 0L),
    seconds = seconds,
)
