package com.dsh.watchreader

import android.graphics.Bitmap
import com.dsh.watchreader.locator.LocatorResolution
import com.dsh.watchreader.locator.ReadingLocator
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

    /**
     * 当前章节是否是一个卷分组标题。
     *
     * 卷标题仍保留在章节序列里，作为可读的卷首页和目录分组入口；它不会改变
     * [chapterCount] 或阅读坐标。EPUB 与未分卷的 TXT 返回 false。
     */
    fun isVolumeHeader(index: Int): Boolean = false

    /** 章节所属卷序号；-1 表示不在任何卷内。 */
    fun chapterVolumeIndex(index: Int): Int = -1

    /** 卷分组数量，用于目录和阅读菜单的“卷 · 章”统计。 */
    fun volumeCount(): Int = 0

    @Throws(IOException::class)
    fun chapter(index: Int): Chapter

    /**
     * 当前展示用的章节数、标题、读取入口可能把一个物理章节拆成多段（TXT 长章分段）。
     * 阅读进度和书签仍只保存“规范坐标”：不拆章时的章节下标，以及相对于整章的
     * 可见字符偏移。默认实现与展示坐标一一对应（EPUB 即如此）。
     */
    fun canonicalChapterCount(): Int = chapterCount()

    fun canonicalChapterTitle(index: Int): String = chapterTitle(index)

    /** 规范章节的可见字符总数；校验旧进度/书签偏移时使用。 */
    fun canonicalChapterChars(index: Int): Int = chapter(index).chars

    /** 展示章节内的偏移 -> 规范章节与章内偏移。 */
    fun toCanonicalPosition(chapter: Int, offset: Int): Pair<Int, Int> = chapter to offset

    /** 按指定分段阈值换算；旧阈值在设置变更时用于找回当前阅读位置。 */
    fun toCanonicalPosition(chapter: Int, offset: Int, chapterLimit: Int): Pair<Int, Int> =
        toCanonicalPosition(chapter, offset)

    /** 规范章节与章内偏移 -> 当前展示章节与段内偏移。 */
    fun toDisplayPosition(chapter: Int, offset: Int): Pair<Int, Int> = chapter to offset

    /** 按指定分段阈值换算；设置刚刚变更时用新阈值定位同一段内容。 */
    fun toDisplayPosition(chapter: Int, offset: Int, chapterLimit: Int): Pair<Int, Int> =
        toDisplayPosition(chapter, offset)

    /** 解码图片；path 由解析器给出，无法解码时返回 null。 */
    fun image(path: String?, targetWidth: Int): Bitmap?

    /** 章节内字符偏移 → 整书百分比。 */
    fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int

    /** 全书正文字符数（空白不计）。首次统计可能较慢，不要在界面线程调用。 */
    fun charCount(): Long

    fun close()
}

/**
 * 可选的定位能力；不实现本接口的 [Book] 仍然只使用 canonical chapter + offset。
 *
 * 实现方可以执行章节读取等 I/O，调用方必须放在 IO 路径；生成或恢复失败时返回
 * null / [LocatorResolution.Failed]，绝不能抛出异常导致原有进度保存或打开失败。
 * 恢复结果始终是规范章节与 UTF-16 可见正文偏移，再交给 Book 的现有展示段换算。
 */
interface BookLocator {
    /** 生成当前章节位置的定位信息；该章节或该格式不支持时返回 null。 */
    fun createLocator(chapter: Int, offset: Int): ReadingLocator?

    /** 恢复定位；数据失效、格式不支持或目标不存在时返回失败而不是猜测。 */
    fun resolveLocator(locator: ReadingLocator): LocatorResolution
}
