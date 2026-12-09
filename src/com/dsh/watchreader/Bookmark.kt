package com.dsh.watchreader

/** 一本书里的一个位置书签。 */
open class Bookmark(
    chapter: Int,
    offset: Int,
    percent: Int,
    title: String?,
    snippet: String?,
    @JvmField val createdAt: Long
) {
    @JvmField val chapter: Int = chapter.coerceAtLeast(0)
    @JvmField val offset: Int = offset.coerceAtLeast(0)
    @JvmField val percent: Int = percent.coerceIn(0, 100)
    @JvmField val title: String = title.orEmpty()
    @JvmField val snippet: String = snippet.orEmpty()

    constructor(chapter: Int, offset: Int, percent: Int, snippet: String?, createdAt: Long) :
        this(chapter, offset, percent, "", snippet, createdAt)
}
