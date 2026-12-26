package com.dsh.watchreader.epub

/** One table cell after whitespace/line-break normalization. */
internal data class EpubTableCell(
    val text: String,
    val header: Boolean = false,
    val colSpan: Int = 1,
    val rowSpan: Int = 1,
)

internal class EpubTableRow(val cells: MutableList<EpubTableCell> = ArrayList())

/**
 * EPUB table structure, independent of Android layout.
 *
 * The plain text is the reading-progress/search baseline: table text must count like
 * visible body text, but the visual grid remains a separate block.
 */
internal class EpubTable(val rows: List<EpubTableRow>) {
    val columnCount: Int = (rows.maxOfOrNull { row ->
        row.cells.sumOf { it.colSpan.coerceIn(1, MAX_COLSPAN) }
    } ?: 0).coerceAtMost(MAX_COLUMNS)

    val cellCount: Int = rows.sumOf { it.cells.size }

    val plainText: String = buildString {
        for ((rowIndex, row) in rows.withIndex()) {
            if (rowIndex > 0) append('\n')
            for ((cellIndex, cell) in row.cells.withIndex()) {
                if (cellIndex > 0) append('\n')
                append(cell.text)
            }
        }
    }

    val isEmpty: Boolean
        get() = rows.isEmpty() || rows.all { row -> row.cells.all { it.text.isBlank() } }

    companion object {
        const val MAX_COLSPAN = 64
        const val MAX_COLUMNS = 32
        const val MAX_ROWS = 512
        const val MAX_CELLS = 4096
        const val MAX_CELL_TEXT = 4096
        const val MAX_TABLE_TEXT = 64 * 1024
    }
}

/**
 * Collects one EPUB table while the streaming XHTML parser walks its rows/cells.
 * Kept outside EpubContentParser so table structure rules stay with the table model.
 */
internal class EpubTableBuilder {
    var nestedTables = 0
    var ignoreDepth = 0
    private val rows = ArrayList<EpubTableRow>()
    private var row: EpubTableRow? = null
    private var cell: CellBuilder? = null
    private var cellCount = 0
    private var totalChars = 0

    fun startRow() {
        if (nestedTables > 0) return
        endCell()
        row = null
        if (rows.size >= EpubTable.MAX_ROWS) return
        val created = EpubTableRow()
        rows.add(created)
        row = created
    }

    fun startCell(header: Boolean, colSpan: Int, rowSpan: Int) {
        if (nestedTables > 0) return
        endCell()
        var target = row
        if (target == null) {
            startRow()
            target = row
        }
        if (target == null || cellCount >= EpubTable.MAX_CELLS) return
        cellCount++
        cell = CellBuilder(header, colSpan.coerceIn(1, EpubTable.MAX_COLSPAN), rowSpan.coerceIn(1, 64))
    }

    fun appendText(raw: String?) {
        if (ignoreDepth > 0) return
        val current = cell ?: return
        val text = collapse(raw)
        if (text.isEmpty() || totalChars >= EpubTable.MAX_TABLE_TEXT) return
        val allowed = (EpubTable.MAX_TABLE_TEXT - totalChars).coerceAtLeast(0)
        val before = current.length
        current.append(text, allowed)
        totalChars += (current.length - before)
    }

    fun paragraphBreak() {
        if (ignoreDepth > 0) return
        val current = cell ?: return
        if (current.breakParagraph() && totalChars < EpubTable.MAX_TABLE_TEXT) totalChars++
    }

    fun endCell() {
        val current = cell ?: return
        cell = null
        row?.cells?.add(EpubTableCell(current.finish(), current.header, current.colSpan, current.rowSpan))
    }

    fun endRow() {
        endCell()
        row = null
    }

    fun finish(): EpubTable? {
        endRow()
        if (rows.isEmpty()) return null
        return EpubTable(rows)
    }

    private class CellBuilder(val header: Boolean, val colSpan: Int, val rowSpan: Int) {
        private val text = StringBuilder()
        val length: Int get() = text.length

        fun append(value: String, allowed: Int) {
            if (value.isEmpty() || allowed <= 0) return
            var start = 0
            if (text.isNotEmpty() && (text.last() == ' ' || text.last() == '\n') && value[0] == ' ') start = 1
            if (start >= value.length) return
            val count = minOf(value.length - start, allowed)
            if (count > 0) text.append(value, start, start + count)
        }

        fun breakParagraph(): Boolean {
            if (text.isEmpty() || text.last() == '\n') return false
            text.append('\n')
            return true
        }

        fun finish(): String = text.toString().trim { it <= ' ' }
    }

    private companion object {
        fun collapse(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            var index = 0
            while (index < raw.length) {
                val ch = raw[index]
                if (isHtmlSpace(ch) && (ch != ' ' || (index > 0 && isHtmlSpace(raw[index - 1])))) break
                index++
            }
            if (index == raw.length) return raw
            val out = StringBuilder(raw.length)
            var pendingSpace = false
            for (ch in raw) {
                if (isHtmlSpace(ch)) {
                    if (!pendingSpace) {
                        out.append(' ')
                        pendingSpace = true
                    }
                } else {
                    out.append(ch)
                    pendingSpace = false
                }
            }
            return out.toString()
        }

        fun isHtmlSpace(ch: Char): Boolean =
            ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000c'
    }
}
