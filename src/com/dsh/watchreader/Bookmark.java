package com.dsh.watchreader;

/** 一本书里的一个位置书签。 */
public class Bookmark {
    public final int chapter;
    public final int offset;
    public final int percent;
    public final String title;
    public final String snippet;
    public final long createdAt;

    public Bookmark(int chapter, int offset, int percent, String snippet, long createdAt) {
        this(chapter, offset, percent, "", snippet, createdAt);
    }

    public Bookmark(int chapter, int offset, int percent, String title, String snippet, long createdAt) {
        this.chapter = Math.max(0, chapter);
        this.offset = Math.max(0, offset);
        this.percent = Math.max(0, Math.min(100, percent));
        this.title = title == null ? "" : title;
        this.snippet = snippet == null ? "" : snippet;
        this.createdAt = createdAt;
    }
}
