package com.dsh.watchreader

import android.graphics.Bitmap
import java.io.File
import java.io.IOException

/** TXT / EPUB 的统一接口。 */
interface Book {
    fun title(): String

    fun author(): String

    fun format(): String

    fun file(): File

    fun chapterCount(): Int

    fun chapterTitle(index: Int): String

    @Throws(IOException::class)
    fun chapter(index: Int): Chapter

    /** 解码图片；path 由解析器给出，无法解码时返回 null。 */
    fun image(path: String?, targetWidth: Int): Bitmap?

    /** 章节内字符偏移 → 整书百分比。 */
    fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int

    /** 全书正文字符数（空白不计）。首次统计可能较慢，不要在界面线程调用。 */
    fun charCount(): Long

    fun close()
}
