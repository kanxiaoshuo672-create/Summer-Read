package com.dsh.watchreader;

import android.graphics.Bitmap;

import java.io.File;
import java.io.IOException;

/** TXT / EPUB 的统一接口。 */
public interface Book {

    String title();

    String author();

    String format();

    File file();

    int chapterCount();

    String chapterTitle(int index);

    Chapter chapter(int index) throws IOException;

    /** 解码图片；path 由解析器给出，无法解码时返回 null。 */
    Bitmap image(String path, int targetWidth);

    /** 章节内字符偏移 → 整书百分比。 */
    int percent(int chapterIndex, int charOffset, int chapterChars);

    void close();
}
