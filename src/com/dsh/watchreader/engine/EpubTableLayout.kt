package com.dsh.watchreader.engine

import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import com.dsh.watchreader.epub.EpubTable

/**
 * Canvas-ready table geometry. It uses the reader's body paint and width, so a table
 * block never changes the layout of surrounding paragraphs.
 *
 * Watch readability policy: up to [MAX_GRID_COLUMNS] columns keep their grid; wider
 * tables degrade to one full-width row per source row. The source [EpubTable] still
 * retains every row/cell, so parsing never loses data.
 */
internal class EpubTableLayout(
    val width: Int,
    val height: Int,
    val cells: List<Cell>,
    val degraded: Boolean,
) {
    internal class Cell(
        val layout: StaticLayout,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val header: Boolean,
        val row: Int,
        val column: Int,
        val colSpan: Int,
        val paddingX: Int,
        val paddingY: Int,
    )

    companion object {
        const val MAX_GRID_COLUMNS = 6

        fun measure(
            table: EpubTable,
            bodyPaint: TextPaint,
            width: Int,
            unit: Float,
            lineMultiplier: Float,
            checkCancelled: () -> Unit,
        ): EpubTableLayout {
            if (table.isEmpty || width <= 0) return EpubTableLayout(width, 0, emptyList(), false)
            val columns = table.columnCount.coerceAtLeast(1)
            val degraded = columns > MAX_GRID_COLUMNS
            val result = ArrayList<Cell>(table.cellCount.coerceAtMost(128))
            val padY = maxOf(2, Math.round(unit * 2.5f))
            if (degraded) {
                var y = 0
                for ((rowIndex, row) in table.rows.withIndex()) {
                    checkCancelled()
                    val text = row.cells.joinToString(" ｜ ") { it.text }.trim()
                    if (text.isEmpty()) continue
                    val cellPaint = paintFor(bodyPaint, row.cells.any { it.header })
                    val padX = maxOf(2, Math.round(unit * 4f))
                    val textWidth = maxOf(1, width - padX * 2)
                    val layout = build(cellPaint, text, textWidth, lineMultiplier, checkCancelled)
                    val height = maxOf(layout.height + padY * 2, Math.round(cellPaint.textSize * 1.2f) + padY * 2)
                    result.add(
                        Cell(
                            layout = layout,
                            x = 0,
                            y = y,
                            width = width,
                            height = height,
                            header = row.cells.any { it.header },
                            row = rowIndex,
                            column = 0,
                            colSpan = columns,
                            paddingX = padX,
                            paddingY = padY,
                        ),
                    )
                    y += height
                }
                return EpubTableLayout(width, y, result, true)
            }

            val cellWidth = maxOf(1, width / columns)
            var y = 0
            for ((rowIndex, row) in table.rows.withIndex()) {
                checkCancelled()
                val rowCells = ArrayList<Cell>(row.cells.size)
                var column = 0
                var rowHeight = maxOf(2, Math.round(bodyPaint.textSize * 1.2f) + padY * 2)
                for (cell in row.cells) {
                    if (column >= columns) break
                    val span = cell.colSpan.coerceIn(1, columns - column).coerceAtLeast(1)
                    val cellX = column * cellWidth
                    val wantedWidth = cellWidth * span
                    val padX = maxOf(2, minOf(Math.round(unit * 4f), wantedWidth / 4))
                    val textWidth = maxOf(1, wantedWidth - padX * 2)
                    val cellPaint = paintFor(bodyPaint, cell.header)
                    val layout = build(cellPaint, cell.text, textWidth, lineMultiplier, checkCancelled)
                    val height = maxOf(
                        layout.height + padY * 2,
                        Math.round(cellPaint.textSize * 1.2f) + padY * 2,
                    )
                    rowCells.add(
                        Cell(
                            layout = layout,
                            x = cellX,
                            y = y,
                            width = wantedWidth,
                            height = height,
                            header = cell.header,
                            row = rowIndex,
                            column = column,
                            colSpan = span,
                            paddingX = padX,
                            paddingY = padY,
                        ),
                    )
                    rowHeight = maxOf(rowHeight, height)
                    column += span
                }
                if (rowCells.isEmpty()) continue
                for (cell in rowCells) {
                    // The shared row height is not known until every cell was measured.
                    result.add(
                        Cell(
                            layout = cell.layout,
                            x = cell.x,
                            y = y,
                            width = cell.width,
                            height = rowHeight,
                            header = cell.header,
                            row = cell.row,
                            column = cell.column,
                            colSpan = cell.colSpan,
                            paddingX = cell.paddingX,
                            paddingY = cell.paddingY,
                        ),
                    )
                }
                y += rowHeight
            }
            return EpubTableLayout(width, y, result, false)
        }

        private fun paintFor(base: TextPaint, header: Boolean): TextPaint {
            val paint = TextPaint(base)
            if (header) {
                paint.typeface = Typeface.create(base.typeface, Typeface.BOLD)
                paint.isFakeBoldText = true
            }
            return paint
        }

        private fun build(
            paint: TextPaint,
            text: String,
            width: Int,
            lineMultiplier: Float,
            checkCancelled: () -> Unit,
        ): StaticLayout {
            val safe = text.replace("\r\n", "\n").replace('\r', '\n')
            // EpubTableCell.text stays immutable; punctuation is display-only and uses the
            // same shared rules as paragraphs and headings. `width` is the cell text width.
            val display = SpannableStringBuilder(safe)
            ChineseTypography.apply(display, paint, maxOf(1, width), checkCancelled)
            return StaticLayout.Builder.obtain(display, 0, display.length, paint, width)
                .setLineSpacing(0f, lineMultiplier)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
        }
    }
}
