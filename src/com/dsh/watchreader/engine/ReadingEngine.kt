package com.dsh.watchreader.engine

import android.text.TextPaint
import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.epub.EpubReadingHint
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.txt.TxtReadingHint
import java.io.File
import kotlinx.coroutines.CancellationException

internal object ReadingEngine {
    fun open(
        file: File,
        chapterCharLimit: () -> Int = { Limits.TXT_CHAPTER_CHARS_DEFAULT },
    ): Book = if (file.name.endsWith(".epub", ignoreCase = true)) {
        EpubBook(file)
    } else {
        StreamingTxtBook(file, chapterCharLimit = chapterCharLimit)
    }

    /** Runs on the book's IO path. The result is owned by a single layout request. */
    fun readChapter(
        book: Book,
        index: Int,
        width: Int,
        height: Int,
        loadImages: Boolean = true,
    ): Chapter {
        checkInterrupted()
        // 搜索也通过 Book.chapter() 读取章节，只有排版路径能确定“当前阅读章节”。
        (book as? TxtReadingHint)?.onReadingChapter(index)
        (book as? EpubReadingHint)?.onReadingChapter(index)
        val source = try {
            book.chapter(index)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            checkInterrupted()
            Chapter().apply {
                title = book.chapterTitle(index)
                this.error = "本章内容无法解析"
            }
        }
        val imageBudget = (book as? EpubBook)?.let { epub ->
            epub.imagePixelBudget(source.blocks.count { it.type == Block.IMAGE })
        }
        return Chapter().apply {
            title = source.title
            chars = source.chars
            weight = source.weight
            error = source.error
            links.addAll(source.links)
            footnotes.putAll(source.footnotes)
            anchors.putAll(source.anchors)
            for (block in source.blocks) {
                checkInterrupted()
                blocks.add(block.copyForLayout().apply {
                    val path = image
                    if (type == Block.IMAGE && loadImages) {
                        bitmap = when {
                            inlineSvg != null && book is EpubBook && imageBudget != null -> {
                                book.inlineImage(
                                    inlineSvg!!, svgBaseDir.orEmpty(), width, height * 2, imageBudget,
                                )
                            }
                            path != null && book is EpubBook && imageBudget != null -> {
                                book.image(path, width, height * 2, imageBudget)
                            }
                            path != null -> book.image(path, width)
                            else -> null
                        }
                    }
                })
            }
        }
    }

    fun layout(
        book: Book, chapter: Chapter, index: Int, width: Int, height: Int, unit: Float, highlightColor: Int,
        body: TextPaint, headings: Array<TextPaint>, lineSpacing: Int, clean: Boolean,
        searchOffset: Int, searchLength: Int, checkCancelled: () -> Unit,
    ) = ReaderChapterLayout(unit, highlightColor, book, chapter, index, width, height,
        body, headings, lineSpacing, clean, searchOffset, searchLength, checkCancelled)

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Chapter read cancelled")
    }
}
