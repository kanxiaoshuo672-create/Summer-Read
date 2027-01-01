package com.dsh.watchreader.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import com.dsh.watchreader.Ui
import com.dsh.watchreader.engine.ReaderChapterLayout

/**
 * Caches viewport-sized slices of the static chapter body as ARGB_8888 bitmaps.
 *
 * Tiles are rendered on the main thread (StaticLayout/span caches are not safe to
 * touch concurrently), so the first frame that enters a tile pays the normal draw
 * cost, while subsequent scroll/fade frames only blit it. The cache is bounded by
 * tile count and bytes, evicts in LRU order, and falls back to direct drawing on OOM.
 */
internal class ReaderBodyBitmapCache {
    private data class Key(
        val layout: ReaderChapterLayout,
        val viewWidth: Int,
        val contentW: Int,
        val contentH: Int,
        val padX: Int,
        val padTop: Int,
        val unit: Float,
        val theme: Int,
    )

    private data class TileKey(val key: Key, val index: Int)
    private data class Tile(val bitmap: Bitmap, val bytes: Long)

    private val tiles = LinkedHashMap<TileKey, Tile>(8, 0.75f, true)
    private var bytes = 0L
    private var disabledLayout: ReaderChapterLayout? = null

    fun draw(view: ReaderView, canvas: Canvas, colors: IntArray): Boolean {
        val layout = view.chapterLayout ?: return false
        if (disabledLayout === layout) return false
        val contentH = view.contentH
        val contentW = view.contentW
        if (contentH <= 0 || contentW <= 0 || view.width <= 0) return false
        val key = Key(
            layout, view.width, contentW, contentH,
            view.padX, view.padTop, view.unit, view.themeIndex,
        )
        val scroll = view.state.scrollY()
        val fade = view.state.fadeAlpha()
        val layer = if (fade < 0.999f) {
            canvas.saveLayerAlpha(0f, 0f, view.width.toFloat(), view.height.toFloat(), (fade * 255).toInt())
        } else {
            -1
        }
        canvas.save()
        canvas.clipRect(view.padX, view.padTop, view.padX + contentW, view.padTop + contentH)
        val first = (scroll / contentH).toInt()
        var index = first
        var ok = true
        while (index * contentH < scroll + contentH) {
            if (tile(view, key, index, colors) == null) {
                ok = false
                break
            }
            index++
        }
        if (ok) {
            index = first
            while (index * contentH < scroll + contentH) {
                val tile = tiles[TileKey(key, index)]
                if (tile == null) {
                    ok = false
                    break
                }
                canvas.drawBitmap(tile.bitmap, 0f, view.padTop + index * contentH - scroll, null)
                index++
            }
        }
        if (ok) {
            view.renderer.drawEdgeFade(
                canvas, colors[Ui.C_BG], view.unit, view.padX, view.padTop,
                contentW, contentH, scroll, view.state.maxScroll(),
            )
        }
        canvas.restore()
        if (layer >= 0) canvas.restoreToCount(layer)
        return ok
    }

    fun clear() {
        for (tile in tiles.values) tile.bitmap.recycle()
        tiles.clear()
        bytes = 0L
        disabledLayout = null
    }

    private fun tile(view: ReaderView, key: Key, index: Int, colors: IntArray): Tile? {
        val tileKey = TileKey(key, index)
        tiles[tileKey]?.let { return it }
        val bitmap = try {
            Bitmap.createBitmap(view.width, key.contentH, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            disable(key.layout)
            return null
        } catch (_: Exception) {
            disable(key.layout)
            return null
        }
        try {
            val canvas = Canvas(bitmap)
            view.renderer.drawTileBody(
                view, canvas, colors, view.unit, key.padX,
                key.contentW, key.contentH, index * key.contentH, key.layout,
                view.small, view.label, view.panelPaint,
            )
        } catch (_: OutOfMemoryError) {
            bitmap.recycle()
            disable(key.layout)
            return null
        } catch (_: Exception) {
            bitmap.recycle()
            disable(key.layout)
            return null
        }
        val size = bitmap.byteCount.toLong()
        if (size > MAX_BYTES) {
            bitmap.recycle()
            disable(key.layout)
            return null
        }
        val tile = Tile(bitmap, size)
        put(tileKey, tile)
        return tile
    }

    private fun put(key: TileKey, tile: Tile) {
        tiles.remove(key)?.let { old ->
            bytes -= old.bytes
            old.bitmap.recycle()
        }
        tiles[key] = tile
        bytes += tile.bytes
        val iterator = tiles.entries.iterator()
        while ((tiles.size > MAX_TILES || bytes > MAX_BYTES) && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key == key) continue
            iterator.remove()
            bytes -= entry.value.bytes
            entry.value.bitmap.recycle()
        }
    }

    private fun disable(layout: ReaderChapterLayout) {
        for (tile in tiles.values) tile.bitmap.recycle()
        tiles.clear()
        bytes = 0L
        disabledLayout = layout
    }

    private companion object {
        const val MAX_TILES = 3
        const val MAX_BYTES = 4L * 1024L * 1024L
    }
}
