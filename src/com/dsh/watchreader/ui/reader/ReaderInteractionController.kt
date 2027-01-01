package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.Block
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.epub.EpubFootnote
import com.dsh.watchreader.epub.EpubLinkKind
import com.dsh.watchreader.epub.EpubLinkSpan
import com.dsh.watchreader.ui.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 阅读页的点击命中、翻页和链接/脚注跳转。
 *
 * 从 ReaderView 拆出后，ReaderView 只保留生命周期、排版调度和绘制接线；
 * 这里仍读写同一个 ReaderView 状态，不复制滚动、章节或偏好设置。
 */
internal class ReaderInteractionController(private val view: ReaderView) {
    private var linkToken = 0
    private var footnoteToken = 0

    private fun navTargetAt(x: Float, y: Float): ReaderGestureHandler.NavTarget {
        val layout = view.chapterLayout ?: return ReaderGestureHandler.NavTarget.NONE
        if (x < view.padX || x > view.padX + view.contentW) return ReaderGestureHandler.NavTarget.NONE
        val contentY = y - view.padTop + view.state.scrollY()
        val index = layout.findFirst(contentY)
        if (index < 0 || index >= layout.blocks.size) return ReaderGestureHandler.NavTarget.NONE
        val block = layout.blocks[index]
        val blockTop = layout.top(index).toFloat()
        if (contentY < blockTop || contentY > blockTop + block.height) {
            return ReaderGestureHandler.NavTarget.NONE
        }
        return when (block.type) {
            Block.NAV_PREV -> ReaderGestureHandler.NavTarget.PREV
            Block.NAV_NEXT -> ReaderGestureHandler.NavTarget.NEXT
            else -> ReaderGestureHandler.NavTarget.NONE
        }
    }

    private fun blockedNavOrEndAt(y: Float): Boolean {
        val layout = view.chapterLayout ?: return false
        val contentY = y - view.padTop + view.state.scrollY()
        val index = layout.findFirst(contentY)
        if (index < 0 || index >= layout.blocks.size) return false
        val type = layout.blocks[index].type
        return ReaderGestureHandler.blocksPageTap(type)
    }

    fun onTap(x: Float, y: Float) {
        // Link hit-testing must happen before page/nav gestures so a small hyperlink
        // does not also turn the page. Coordinates here are relative to the content.
        val link = view.chapterLayout?.linkAt(x - view.padX, y - view.padTop + view.state.scrollY())
        if (link != null) {
            openLink(link)
            return
        }
        val nav = navTargetAt(x, y)
        val action = ReaderGestureHandler.tap(
            view.state.layoutFailed(), view.chapterLayout != null, nav,
            view.model.preferences.tapToPage, blockedNavOrEndAt(y),
            y > view.height / 2f,
        )
        when (action) {
            ReaderGestureHandler.TapAction.RETRY -> view.requestChapter()
            ReaderGestureHandler.TapAction.PREV_CHAPTER -> {
                view.stopAuto()
                Haptics.click(view.context)
                view.prevChapter()
            }
            ReaderGestureHandler.TapAction.NEXT_CHAPTER -> {
                view.stopAuto()
                Haptics.click(view.context)
                view.nextChapter()
            }
            ReaderGestureHandler.TapAction.PAGE_FORWARD -> pageStep(view.height - 1f)
            ReaderGestureHandler.TapAction.PAGE_BACK -> pageStep(0f)
            else -> Unit
        }
    }

    private fun openLink(link: EpubLinkSpan) {
        when (link.kind) {
            EpubLinkKind.EXTERNAL -> {
                val href = link.href.trim()
                val lower = href.lowercase(java.util.Locale.US)
                if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                    view.host.showMessage("暂不支持此链接")
                    return
                }
                view.stopAuto()
                Haptics.click(view.context)
                view.saveNow()
                view.host.openUrl(href)
            }
            EpubLinkKind.FOOTNOTE -> openFootnote(link)
            EpubLinkKind.SAME_CHAPTER, EpubLinkKind.INTERNAL -> openInternalLink(link)
            else -> view.host.showMessage("暂不支持此链接")
        }
    }

    private fun openInternalLink(link: EpubLinkSpan) {
        val target = link.targetChapter
        if (target !in 0 until view.book.chapterCount()) {
            view.host.showMessage("链接目标不可用")
            return
        }
        val fragment = link.targetFragment
        if (target == view.chapterIndex() && fragment.isNullOrEmpty()) return
        if (fragment.isNullOrEmpty()) {
            view.stopAuto()
            Haptics.click(view.context)
            view.goToChapter(target, 0)
            return
        }
        val epub = view.book as? EpubBook
        if (epub == null) {
            view.stopAuto()
            Haptics.click(view.context)
            view.goToChapter(target, 0)
            return
        }
        view.stopAuto()
        Haptics.click(view.context)
        val returnChapter = view.chapterIndex()
        val returnOffset = view.charOffset()
        view.saveNow()
        val token = ++linkToken
        view.launchReaderTask {
            val resolved: Pair<Int, EpubFootnote?> = withContext(Dispatchers.IO) {
                try {
                    val chapter = epub.chapter(target)
                    val note = chapter.footnotes[fragment]
                    val offset = chapter.anchors[fragment] ?: 0
                    Pair(offset, note)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Pair(0, null)
                } catch (_: OutOfMemoryError) {
                    Pair(0, null)
                }
            }
            view.post {
                if (token != linkToken || !view.host.isCurrent(view)) return@post
                val note = resolved.second
                if (note != null) {
                    showFootnote(note, returnChapter, returnOffset)
                } else {
                    view.goToChapter(target, resolved.first)
                }
            }
        }
    }

    private fun openFootnote(link: EpubLinkSpan) {
        val target = link.targetChapter
        val id = link.footnoteTarget
        val epub = view.book as? EpubBook
        if (epub == null || target !in 0 until view.book.chapterCount() || id.isNullOrEmpty()) {
            view.host.showMessage("脚注内容不可用")
            return
        }
        view.stopAuto()
        Haptics.click(view.context)
        val returnChapter = view.chapterIndex()
        val returnOffset = view.charOffset()
        view.saveNow()
        val token = ++footnoteToken
        view.launchReaderTask {
            val note = withContext(Dispatchers.IO) {
                try {
                    epub.chapter(target).footnotes[id]
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
            view.post {
                if (token != footnoteToken || !view.host.isCurrent(view)) return@post
                if (note == null) {
                    view.host.showMessage("脚注内容不可用")
                } else {
                    showFootnote(note, returnChapter, returnOffset)
                }
            }
        }
    }

    private fun showFootnote(note: EpubFootnote, returnChapter: Int, returnOffset: Int) {
        view.host.setScreen(
            ReaderFootnoteView(
                view.host, view,
                note.copy(returnChapter = returnChapter, returnOffset = returnOffset),
            ),
        )
    }

    fun pageStep(y: Float) {
        val layout = view.chapterLayout ?: return
        view.originHint.hide()
        view.stopAuto()
        view.scroller.forceFinished(true)
        val forward = y > view.height / 2f
        val scrollY = view.state.scrollY()
        val maxScroll = view.state.maxScroll()
        val distance = layout.pageDistance(scrollY, forward)
        if (forward) {
            if (scrollY >= maxScroll) {
                view.nextChapter()
            } else {
                view.scroller.startScroll(0, scrollY.toInt(), 0, distance, 220)
                view.invalidate()
            }
        } else {
            if (scrollY <= 0) {
                view.prevChapter()
            } else {
                view.scroller.startScroll(0, scrollY.toInt(), 0, distance, 220)
                view.invalidate()
            }
        }
        Haptics.tick(view.context)
        view.save()
    }
}
