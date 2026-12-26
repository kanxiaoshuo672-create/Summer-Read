package com.dsh.watchreader.epub

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.io.StringReader
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.xmlpull.v1.XmlPullParser

/**
 * Small, dependency-free SVG renderer for EPUB images.
 *
 * It supports the common static subset (path/rect/circle/ellipse/line/polyline/polygon
 * plus fill/stroke/opacity/transform/viewBox). Scripts, foreignObject, external URLs,
 * <use>, gradients and text are deliberately not executed. All limits are enforced on
 * the actual parse, and a rejected drawing returns null so the reader shows the normal
 * image placeholder rather than failing the chapter or the whole book.
 */
internal object EpubSvgRenderer {
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_NODES = 4096
    private const val MAX_DEPTH = 32
    private const val MAX_OUTPUT_PIXELS = 1024 * 1024
    private val POINT_SEPARATORS = Regex("[\\s,]+")
    private val TRANSFORM_SEPARATORS = Regex("[\\s,]+")

    fun render(
        archive: EpubArchive,
        path: String,
        targetWidth: Int,
        targetHeight: Int,
        maxPixels: Int,
    ): Bitmap? {
        val size = archive.size(path)
        if (size <= 0L || size > MAX_BYTES) return null
        val bytes = try {
            archive.read(path, MAX_BYTES.toLong()) ?: return null
        } catch (_: Exception) {
            return null
        }
        val xml = try {
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        return renderXml(xml, targetWidth, targetHeight, maxPixels)
    }

    fun renderInline(xml: String, targetWidth: Int, targetHeight: Int, maxPixels: Int): Bitmap? {
        if (xml.length > MAX_BYTES) return null
        return renderXml(xml, targetWidth, targetHeight, maxPixels)
    }

    private fun renderXml(xml: String, targetWidth: Int, targetHeight: Int, maxPixels: Int): Bitmap? {
        val cleaned = stripDoctype(xml) ?: return null
        if (cleaned.length > MAX_BYTES) return null
        val parser = EpubXml.parser()
        return try {
            parser.setInput(StringReader(cleaned))
            var event = parser.next()
            while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) event = parser.next()
            if (event != XmlPullParser.START_TAG || EpubXml.lowerLocal(parser.name) != "svg") return null
            val rootWidth = attr(parser, "width")
            val rootHeight = attr(parser, "height")
            val viewBox = parseViewBox(attr(parser, "viewBox"))
            val preserve = attr(parser, "preserveAspectRatio").lowercase().ifEmpty { "xmidymid meet" }
            val naturalWidth = parseLength(rootWidth, targetWidth.coerceAtLeast(1).toFloat())
            val naturalHeight = parseLength(rootHeight, targetHeight.coerceAtLeast(1).toFloat())
            val ratio = when {
                viewBox != null && preserve != "none" -> viewBox[2] / viewBox[3]
                naturalWidth != null && naturalHeight != null && naturalHeight > 0f -> naturalWidth / naturalHeight
                viewBox != null -> viewBox[2] / viewBox[3]
                else -> 300f / 150f
            }.takeIf { it.isFinite() && it > 0f } ?: (300f / 150f)
            val targetW = targetWidth.coerceAtLeast(1)
            val targetH = targetHeight.coerceAtLeast(1)
            var outW = targetW
            var outH = (outW / ratio).roundToInt().coerceAtLeast(1)
            if (outH > targetH) {
                outH = targetH
                outW = (outH * ratio).roundToInt().coerceAtLeast(1)
            }
            val pixelCap = maxPixels.coerceIn(1, MAX_OUTPUT_PIXELS)
            if (outW.toLong() * outH.toLong() > pixelCap) {
                val factor = sqrt(pixelCap.toDouble() / (outW.toDouble() * outH.toDouble()))
                outW = (outW * factor).roundToInt().coerceAtLeast(1)
                outH = (outH * factor).roundToInt().coerceAtLeast(1)
            }
            val bitmap = try {
                Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return null
            }
            try {
                val canvas = Canvas(bitmap)
                val vb = viewBox
                if (vb != null) {
                    val sx = outW / vb[2]
                    val sy = outH / vb[3]
                    if (preserve == "none") {
                        canvas.scale(sx, sy)
                        canvas.translate(-vb[0], -vb[1])
                    } else {
                        val scale = min(sx, sy)
                        canvas.translate((outW - vb[2] * scale) / 2f, (outH - vb[3] * scale) / 2f)
                        canvas.scale(scale, scale)
                        canvas.translate(-vb[0], -vb[1])
                    }
                } else {
                    val iw = naturalWidth ?: 300f
                    val ih = naturalHeight ?: 150f
                    canvas.scale(outW / iw, outH / ih)
                }
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
                val renderer = Drawer(canvas, fillPaint, strokePaint)
                var current = SvgStyle.DEFAULT
                val styleStack = ArrayList<SvgStyle>(16)
                var skipDepth = 0
                var defsDepth = 0
                var depth = 0
                var nodes = 0
                var drawn = 0
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            nodes++
                            if (nodes > MAX_NODES) throw SvgAbort()
                            depth++
                            if (depth > MAX_DEPTH) throw SvgAbort()
                            val tag = EpubXml.lowerLocal(parser.name)
                            val style = readStyle(parser, current)
                            styleStack.add(current)
                            current = style
                            canvas.save()
                            applyTransform(canvas, attr(parser, "transform"))
                            if (skipDepth > 0) {
                                skipDepth++
                            } else if (tag in SKIP_TAGS) {
                                skipDepth = 1
                            }
                            if (defsDepth > 0) {
                                defsDepth++
                            } else if (tag in DEFS_TAGS) {
                                defsDepth = 1
                            }
                            if (skipDepth == 0 && defsDepth == 0 && style.visible) {
                                if (renderer.shape(tag, parser, style)) drawn++
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            if (depth <= 0) throw SvgAbort()
                            if (skipDepth > 0) skipDepth--
                            if (defsDepth > 0) defsDepth--
                            canvas.restore()
                            if (styleStack.isNotEmpty()) current = styleStack.removeAt(styleStack.lastIndex)
                            depth--
                        }
                    }
                    event = parser.next()
                }
                if (drawn == 0 || depth != 0) {
                    bitmap.recycle()
                    return null
                }
                return bitmap
            } catch (_: OutOfMemoryError) {
                bitmap.recycle()
                return null
            } catch (_: Exception) {
                bitmap.recycle()
                return null
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * XML DOCTYPE declarations are unnecessary for the supported static subset and
     * would bring entity/DTD expansion without any benefit. Remove only that declaration.
     */
    private fun stripDoctype(xml: String): String? {
        var text = xml
        while (true) {
            val start = text.indexOf("<!DOCTYPE", ignoreCase = true)
            if (start < 0) break
            var index = start + 9
            var brackets = 0
            var end = -1
            while (index < text.length) {
                when (text[index]) {
                    '[' -> brackets++
                    ']' -> if (brackets > 0) brackets--
                    '>' -> if (brackets == 0) {
                        end = index
                        break
                    }
                }
                index++
            }
            if (end < 0) return null
            text = text.substring(0, start) + text.substring(end + 1)
        }
        if (text.contains("<!ENTITY", ignoreCase = true)) return null
        return text
    }

    private fun attr(parser: XmlPullParser, name: String): String {
        for (index in 0 until parser.attributeCount) {
            if (EpubXml.local(parser.getAttributeName(index)).equals(name, ignoreCase = true)) {
                return parser.getAttributeValue(index).orEmpty()
            }
        }
        return ""
    }

    private fun parseViewBox(value: String): FloatArray? {
        if (value.isBlank()) return null
        val parts = value.trim().split(POINT_SEPARATORS)
        if (parts.size != 4) return null
        val values = FloatArray(4)
        for (index in 0 until 4) values[index] = parts[index].toFloatOrNull() ?: return null
        if (values.any { !it.isFinite() } || values[2] <= 0f || values[3] <= 0f) return null
        return values
    }

    private fun parseLength(value: String, reference: Float): Float? {
        if (value.isBlank()) return null
        val text = value.trim().lowercase()
        val multiplier: Float
        val number: String
        when {
            text.endsWith("%") -> {
                number = text.dropLast(1)
                multiplier = reference / 100f
            }
            text.endsWith("px") -> {
                number = text.dropLast(2)
                multiplier = 1f
            }
            text.endsWith("pt") -> {
                number = text.dropLast(2)
                multiplier = 4f / 3f
            }
            text.endsWith("pc") -> {
                number = text.dropLast(2)
                multiplier = 16f
            }
            text.endsWith("mm") -> {
                number = text.dropLast(2)
                multiplier = 96f / 25.4f
            }
            text.endsWith("cm") -> {
                number = text.dropLast(2)
                multiplier = 96f / 2.54f
            }
            text.endsWith("in") -> {
                number = text.dropLast(2)
                multiplier = 96f
            }
            else -> {
                number = text
                multiplier = 1f
            }
        }
        val numeric = number.toFloatOrNull() ?: return null
        val result = numeric * multiplier
        return result.takeIf { it.isFinite() && it > 0f }
    }

    private fun parseFloats(value: String): FloatArray {
        if (value.isBlank()) return FloatArray(0)
        val parts = value.trim().split(TRANSFORM_SEPARATORS)
        return FloatArray(parts.size) { parts[it].toFloatOrNull() ?: Float.NaN }
    }

    private fun applyTransform(canvas: Canvas, value: String) {
        if (value.isBlank()) return
        var index = 0
        while (index < value.length) {
            while (index < value.length && (value[index].isWhitespace() || value[index] == ',')) index++
            val nameStart = index
            while (index < value.length && value[index].isLetter()) index++
            if (index == nameStart) break
            val name = value.substring(nameStart, index).lowercase()
            while (index < value.length && value[index].isWhitespace()) index++
            if (index >= value.length || value[index] != '(') break
            val close = value.indexOf(')', index + 1)
            if (close < 0) break
            val args = parseFloats(value.substring(index + 1, close))
            index = close + 1
            if (args.any { !it.isFinite() }) continue
            when (name) {
                "matrix" -> if (args.size == 6) {
                    val matrix = Matrix()
                    matrix.setValues(
                        floatArrayOf(
                            args[0], args[2], args[4],
                            args[1], args[3], args[5],
                            0f, 0f, 1f,
                        ),
                    )
                    canvas.concat(matrix)
                }
                "translate" -> if (args.size >= 1) canvas.translate(args[0], args.getOrElse(1) { 0f })
                "scale" -> if (args.size >= 1) canvas.scale(args[0], args.getOrElse(1) { args[0] })
                "rotate" -> when (args.size) {
                    1 -> canvas.rotate(args[0])
                    3 -> {
                        canvas.translate(args[1], args[2])
                        canvas.rotate(args[0])
                        canvas.translate(-args[1], -args[2])
                    }
                }
                "skewx" -> if (args.size == 1) {
                    val matrix = Matrix()
                    matrix.setSkew(args[0].toFloat(), 0f)
                    canvas.concat(matrix)
                }
                "skewy" -> if (args.size == 1) {
                    val matrix = Matrix()
                    matrix.setSkew(0f, args[0].toFloat())
                    canvas.concat(matrix)
                }
            }
        }
    }

    private fun readStyle(parser: XmlPullParser, parent: SvgStyle): SvgStyle {
        val inline = parseStyle(attr(parser, "style"))
        fun value(name: String): String? = inline[name] ?: attr(parser, name).takeIf { it.isNotEmpty() }
        val colorText = value("color")
        val currentColor = colorText?.let { parseColor(it, parent.currentColor) }
        val fillText = value("fill")
        val strokeText = value("stroke")
        var fill = when {
            fillText == null || fillText.equals("inherit", true) -> parent.fill
            fillText.equals("currentcolor", true) -> currentColor ?: parent.currentColor
            else -> parseColor(fillText, currentColor ?: parent.currentColor) ?: parent.fill
        }
        var stroke = when {
            strokeText == null || strokeText.equals("inherit", true) -> parent.stroke
            strokeText.equals("currentcolor", true) -> currentColor ?: parent.currentColor
            else -> parseColor(strokeText, currentColor ?: parent.currentColor) ?: parent.stroke
        }
        val opacity = parseAlpha(value("opacity"))
        if (opacity != null) {
            fill = withAlpha(fill, opacity)
            stroke = withAlpha(stroke, opacity)
        }
        val fillOpacity = parseAlpha(value("fill-opacity"))
        if (fillOpacity != null) fill = withAlpha(fill, fillOpacity)
        val strokeOpacity = parseAlpha(value("stroke-opacity"))
        if (strokeOpacity != null) stroke = withAlpha(stroke, strokeOpacity)
        val strokeWidth = value("stroke-width")?.toFloatOrNull() ?: parent.strokeWidth
        val display = value("display")?.lowercase()
        val visibility = value("visibility")?.lowercase()
        return SvgStyle(
            fill = fill,
            stroke = stroke,
            strokeWidth = strokeWidth.takeIf { it.isFinite() && it >= 0f } ?: parent.strokeWidth,
            fillType = if (value("fill-rule").equals("evenodd", true)) Path.FillType.EVEN_ODD else parent.fillType,
            currentColor = currentColor ?: parent.currentColor,
            visible = parent.visible && display != "none" && visibility != "hidden",
        )
    }

    private fun parseStyle(value: String): Map<String, String> {
        if (value.isBlank()) return emptyMap()
        val result = HashMap<String, String>(8)
        for (entry in value.split(';')) {
            val colon = entry.indexOf(':')
            if (colon <= 0) continue
            val property = entry.substring(0, colon).trim().lowercase()
            val valueText = entry.substring(colon + 1).trim()
            if (property.isNotEmpty() && valueText.isNotEmpty()) result[property] = valueText
        }
        return result
    }

    private fun parseColor(value: String, currentColor: Int): Int? {
        val text = value.trim().lowercase()
        if (text.isEmpty() || text == "none") return 0
        if (text == "transparent") return 0
        if (text == "currentcolor") return currentColor
        if (text.startsWith("url(")) return 0 // gradients are not executed
        if (text.startsWith("#")) {
            val hex = text.substring(1)
            return try {
                when (hex.length) {
                    3 -> Color.rgb(hex[0].digit() * 17, hex[1].digit() * 17, hex[2].digit() * 17)
                    4 -> Color.argb(hex[3].digit() * 17, hex[0].digit() * 17, hex[1].digit() * 17, hex[2].digit() * 17)
                    6 -> Color.rgb(
                        hex.substring(0, 2).toInt(16),
                        hex.substring(2, 4).toInt(16),
                        hex.substring(4, 6).toInt(16),
                    )
                    8 -> Color.argb(
                        hex.substring(6, 8).toInt(16),
                        hex.substring(0, 2).toInt(16),
                        hex.substring(2, 4).toInt(16),
                        hex.substring(4, 6).toInt(16),
                    )
                    else -> return null
                }
            } catch (_: Exception) {
                null
            }
        }
        if (text.startsWith("rgb(") || text.startsWith("rgba(")) {
            val closing = text.indexOf(')')
            if (closing < 0) return null
            val parts = text.substring(text.indexOf('(') + 1, closing).split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            if (parts.size !in 3..4) return null
            fun component(part: String): Int? {
                return if (part.endsWith("%")) {
                    val value = part.dropLast(1).toFloatOrNull() ?: return null
                    (value * 2.55f).roundToInt().coerceIn(0, 255)
                } else {
                    val value = part.toFloatOrNull() ?: return null
                    value.roundToInt().coerceIn(0, 255)
                }
            }
            val red = component(parts[0]) ?: return null
            val green = component(parts[1]) ?: return null
            val blue = component(parts[2]) ?: return null
            val alpha = if (parts.size == 4) {
                val raw = parts[3]
                val alphaValue = if (raw.endsWith("%")) {
                    (raw.dropLast(1).toFloatOrNull() ?: return null) / 100f
                } else {
                    raw.toFloatOrNull() ?: return null
                }
                (alphaValue.coerceIn(0f, 1f) * 255f).roundToInt()
            } else {
                255
            }
            return Color.argb(alpha, red, green, blue)
        }
        return try {
            Color.parseColor(text)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAlpha(value: String?): Float? {
        if (value.isNullOrBlank()) return null
        val text = value.trim().lowercase()
        val result = if (text.endsWith("%")) {
            text.dropLast(1).toFloatOrNull()?.div(100f)
        } else {
            text.toFloatOrNull()
        }
        return result?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    }

    private fun withAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun Char.digit(): Int = when (this) {
        in '0'..'9' -> this - '0'
        in 'a'..'f' -> this - 'a' + 10
        in 'A'..'F' -> this - 'A' + 10
        else -> 0
    }

    private class Drawer(
        private val canvas: Canvas,
        private val fillPaint: Paint,
        private val strokePaint: Paint,
    ) {
        fun shape(tag: String, parser: XmlPullParser, style: SvgStyle): Boolean {
            val path = when (tag) {
                "path" -> Path().also {
                    it.fillType = style.fillType
                    SvgPathParser(attr(parser, "d"), it).parse()
                }
                "rect" -> {
                    val x = number(attr(parser, "x"))
                    val y = number(attr(parser, "y"))
                    val w = number(attr(parser, "width"))
                    val h = number(attr(parser, "height"))
                    if (w <= 0f || h <= 0f) return false
                    val rx = number(attr(parser, "rx")).coerceIn(0f, w / 2f)
                    val ry = number(attr(parser, "ry")).coerceIn(0f, h / 2f)
                    Path().also { target ->
                        if (rx > 0f || ry > 0f) {
                            target.addRoundRect(RectF(x, y, x + w, y + h), rx, ry, Path.Direction.CW)
                        } else {
                            target.addRect(RectF(x, y, x + w, y + h), Path.Direction.CW)
                        }
                    }
                }
                "circle" -> {
                    val radius = number(attr(parser, "r"))
                    if (radius <= 0f) return false
                    Path().also {
                        val cx = number(attr(parser, "cx"))
                        val cy = number(attr(parser, "cy"))
                        it.addOval(RectF(cx - radius, cy - radius, cx + radius, cy + radius), Path.Direction.CW)
                    }
                }
                "ellipse" -> {
                    val rx = number(attr(parser, "rx"))
                    val ry = number(attr(parser, "ry"))
                    if (rx <= 0f || ry <= 0f) return false
                    Path().also {
                        val cx = number(attr(parser, "cx"))
                        val cy = number(attr(parser, "cy"))
                        it.addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW)
                    }
                }
                "line" -> Path().also {
                    it.moveTo(number(attr(parser, "x1")), number(attr(parser, "y1")))
                    it.lineTo(number(attr(parser, "x2")), number(attr(parser, "y2")))
                }
                "polyline", "polygon" -> {
                    val points = attr(parser, "points").trim()
                    if (points.isEmpty()) return false
                    val values = points.split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                    if (values.size < 4) return false
                    Path().also {
                        it.moveTo(values[0], values[1])
                        var index = 2
                        while (index + 1 < values.size) {
                            it.lineTo(values[index], values[index + 1])
                            index += 2
                        }
                        if (tag == "polygon") it.close()
                    }
                }
                else -> return false
            }
            draw(path, style)
            return true
        }

        private fun draw(path: Path, style: SvgStyle) {
            if (Color.alpha(style.fill) > 0) {
                fillPaint.color = style.fill
                fillPaint.style = Paint.Style.FILL
                canvas.drawPath(path, fillPaint)
            }
            if (Color.alpha(style.stroke) > 0 && style.strokeWidth > 0f) {
                strokePaint.color = style.stroke
                strokePaint.style = Paint.Style.STROKE
                strokePaint.strokeWidth = style.strokeWidth
                canvas.drawPath(path, strokePaint)
            }
        }

        private fun attr(parser: XmlPullParser, name: String): String {
            for (index in 0 until parser.attributeCount) {
                if (EpubXml.local(parser.getAttributeName(index)).equals(name, ignoreCase = true)) {
                    return parser.getAttributeValue(index).orEmpty()
                }
            }
            return ""
        }

        private fun number(value: String): Float {
            if (value.isBlank()) return 0f
            return value.trim().lowercase().let { text ->
                when {
                    text.endsWith("px") -> text.dropLast(2)
                    text.endsWith("pt") -> text.dropLast(2)
                    text.endsWith("mm") -> text.dropLast(2)
                    text.endsWith("cm") -> text.dropLast(2)
                    text.endsWith("in") -> text.dropLast(2)
                    else -> text
                }.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
            }
        }
    }

    private data class SvgStyle(
        val fill: Int,
        val stroke: Int,
        val strokeWidth: Float,
        val fillType: Path.FillType,
        val currentColor: Int,
        val visible: Boolean,
    ) {
        companion object {
            val DEFAULT = SvgStyle(
                fill = Color.BLACK,
                stroke = Color.TRANSPARENT,
                strokeWidth = 1f,
                fillType = Path.FillType.WINDING,
                currentColor = Color.BLACK,
                visible = true,
            )
        }
    }

    private class SvgAbort : RuntimeException()

    private val SKIP_TAGS = setOf("script", "foreignobject", "iframe", "audio", "video", "canvas", "use")
    private val DEFS_TAGS = setOf(
        "defs", "symbol", "clippath", "mask", "pattern", "marker", "lineargradient", "radialgradient",
    )

    /**
     * Minimal SVG path-data parser. It intentionally only builds geometry; it cannot
     * execute anything. Unsupported or malformed tokens stop the remaining path.
     */
    private class SvgPathParser(private val data: String, private val path: Path) {
        private var index = 0
        private var x = 0f
        private var y = 0f
        private var startX = 0f
        private var startY = 0f
        private var lastCubicX = 0f
        private var lastCubicY = 0f
        private var lastQuadX = 0f
        private var lastQuadY = 0f

        fun parse() {
            var command = '\u0000'
            var previous = '\u0000'
            while (true) {
                skipSeparators()
                if (index >= data.length) break
                val ch = data[index]
                if (isCommand(ch)) {
                    command = ch
                    index++
                    if (command == 'Z' || command == 'z') {
                        path.close()
                        x = startX
                        y = startY
                        previous = command
                        command = '\u0000'
                        continue
                    }
                } else if (command == '\u0000' || !numberAhead()) {
                    break
                }
                if (!execute(command, previous)) break
                previous = command
                if (command == 'M') command = 'L'
                if (command == 'm') command = 'l'
            }
        }

        private fun execute(command: Char, previous: Char): Boolean {
            val relative = command.isLowerCase()
            return when (command) {
                'M', 'm' -> {
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.moveTo(ax, ay)
                    x = ax
                    y = ay
                    startX = ax
                    startY = ay
                    lastCubicX = ax
                    lastCubicY = ay
                    lastQuadX = ax
                    lastQuadY = ay
                    true
                }
                'L', 'l' -> {
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.lineTo(ax, ay)
                    resetControls(ax, ay)
                    true
                }
                'H', 'h' -> {
                    val nx = readNumber() ?: return false
                    x = if (relative) x + nx else nx
                    path.lineTo(x, y)
                    resetControls(x, y)
                    true
                }
                'V', 'v' -> {
                    val ny = readNumber() ?: return false
                    y = if (relative) y + ny else ny
                    path.lineTo(x, y)
                    resetControls(x, y)
                    true
                }
                'C', 'c' -> {
                    val x1 = readNumber() ?: return false
                    val y1 = readNumber() ?: return false
                    val x2 = readNumber() ?: return false
                    val y2 = readNumber() ?: return false
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax1 = if (relative) x + x1 else x1
                    val ay1 = if (relative) y + y1 else y1
                    val ax2 = if (relative) x + x2 else x2
                    val ay2 = if (relative) y + y2 else y2
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCubicX = ax2
                    lastCubicY = ay2
                    x = ax
                    y = ay
                    true
                }
                'S', 's' -> {
                    val x2 = readNumber() ?: return false
                    val y2 = readNumber() ?: return false
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax1 = if (previous == 'C' || previous == 'c' || previous == 'S' || previous == 's') {
                        2f * x - lastCubicX
                    } else {
                        x
                    }
                    val ay1 = if (previous == 'C' || previous == 'c' || previous == 'S' || previous == 's') {
                        2f * y - lastCubicY
                    } else {
                        y
                    }
                    val ax2 = if (relative) x + x2 else x2
                    val ay2 = if (relative) y + y2 else y2
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCubicX = ax2
                    lastCubicY = ay2
                    x = ax
                    y = ay
                    true
                }
                'Q', 'q' -> {
                    val x1 = readNumber() ?: return false
                    val y1 = readNumber() ?: return false
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax1 = if (relative) x + x1 else x1
                    val ay1 = if (relative) y + y1 else y1
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.quadTo(ax1, ay1, ax, ay)
                    lastQuadX = ax1
                    lastQuadY = ay1
                    x = ax
                    y = ay
                    true
                }
                'T', 't' -> {
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax1 = if (previous == 'Q' || previous == 'q' || previous == 'T' || previous == 't') {
                        2f * x - lastQuadX
                    } else {
                        x
                    }
                    val ay1 = if (previous == 'Q' || previous == 'q' || previous == 'T' || previous == 't') {
                        2f * y - lastQuadY
                    } else {
                        y
                    }
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    path.quadTo(ax1, ay1, ax, ay)
                    lastQuadX = ax1
                    lastQuadY = ay1
                    x = ax
                    y = ay
                    true
                }
                'A', 'a' -> {
                    val rx = readNumber() ?: return false
                    val ry = readNumber() ?: return false
                    val rotation = readNumber() ?: return false
                    val large = readNumber() ?: return false
                    val sweep = readNumber() ?: return false
                    val nx = readNumber() ?: return false
                    val ny = readNumber() ?: return false
                    val ax = if (relative) x + nx else nx
                    val ay = if (relative) y + ny else ny
                    arcTo(x, y, abs(rx), abs(ry), rotation, large != 0f, sweep != 0f, ax, ay)
                    resetControls(ax, ay)
                    true
                }
                else -> false
            }
        }

        private fun resetControls(nx: Float, ny: Float) {
            x = nx
            y = ny
            lastCubicX = nx
            lastCubicY = ny
            lastQuadX = nx
            lastQuadY = ny
        }

        private fun arcTo(
            x1: Float, y1: Float, rxIn: Float, ryIn: Float, rotationDegrees: Float,
            largeArc: Boolean, sweep: Boolean, x2: Float, y2: Float,
        ) {
            var rx = rxIn
            var ry = ryIn
            if (rx <= 0f || ry <= 0f || (x1 == x2 && y1 == y2)) {
                path.lineTo(x2, y2)
                x = x2
                y = y2
                return
            }
            val phi = Math.toRadians(rotationDegrees.toDouble())
            val cosPhi = cos(phi)
            val sinPhi = sin(phi)
            val dx = (x1 - x2) / 2.0
            val dy = (y1 - y2) / 2.0
            val x1p = cosPhi * dx + sinPhi * dy
            val y1p = -sinPhi * dx + cosPhi * dy
            val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
            if (lambda > 1.0) {
                val scale = sqrt(lambda)
                rx = (rx * scale).toFloat()
                ry = (ry * scale).toFloat()
            }
            val rxD = rx.toDouble()
            val ryD = ry.toDouble()
            val numerator = rxD * rxD * ryD * ryD - rxD * rxD * y1p * y1p - ryD * ryD * x1p * x1p
            val denominator = rxD * rxD * y1p * y1p + ryD * ryD * x1p * x1p
            var coefficient = if (denominator == 0.0) 0.0 else sqrt(max(0.0, numerator / denominator))
            if (largeArc == sweep) coefficient = -coefficient
            val cxp = coefficient * rxD * y1p / ryD
            val cyp = -coefficient * ryD * x1p / rxD
            val cx = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0
            val cy = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0
            val ux = (x1p - cxp) / rxD
            val uy = (y1p - cyp) / ryD
            val vx = (-x1p - cxp) / rxD
            val vy = (-y1p - cyp) / ryD
            var start = atan2(uy, ux)
            var delta = atan2(ux * vy - uy * vx, ux * vx + uy * vy)
            if (!sweep && delta > 0) delta -= Math.PI * 2
            if (sweep && delta < 0) delta += Math.PI * 2
            val segments = ceil(abs(delta) / (Math.PI / 2)).toInt().coerceAtLeast(1)
            val step = delta / segments
            val tangent = 4.0 / 3.0 * tan(step / 4.0)
            var angle = start
            for (segment in 0 until segments) {
                val a1 = angle
                val a2 = angle + step
                val cos1 = cos(a1)
                val sin1 = sin(a1)
                val cos2 = cos(a2)
                val sin2 = sin(a2)
                val c1x = mapX(rxD * (cos1 - tangent * sin1), ryD * (sin1 + tangent * cos1), cx, cy, cosPhi, sinPhi)
                val c1y = mapY(rxD * (cos1 - tangent * sin1), ryD * (sin1 + tangent * cos1), cx, cy, cosPhi, sinPhi)
                val c2x = mapX(rxD * (cos2 + tangent * sin2), ryD * (sin2 - tangent * cos2), cx, cy, cosPhi, sinPhi)
                val c2y = mapY(rxD * (cos2 + tangent * sin2), ryD * (sin2 - tangent * cos2), cx, cy, cosPhi, sinPhi)
                val ex = mapX(rxD * cos2, ryD * sin2, cx, cy, cosPhi, sinPhi)
                val ey = mapY(rxD * cos2, ryD * sin2, cx, cy, cosPhi, sinPhi)
                path.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                angle = a2
            }
            x = x2
            y = y2
        }

        private fun mapX(rx: Double, ry: Double, cx: Double, cy: Double, cosPhi: Double, sinPhi: Double): Float =
            (cx + cosPhi * rx - sinPhi * ry).toFloat()

        private fun mapY(rx: Double, ry: Double, cx: Double, cy: Double, cosPhi: Double, sinPhi: Double): Float =
            (cy + sinPhi * rx + cosPhi * ry).toFloat()

        private fun skipSeparators() {
            while (index < data.length) {
                val ch = data[index]
                if (ch == ',' || ch.isWhitespace()) index++ else break
            }
        }

        private fun numberAhead(): Boolean {
            if (index >= data.length) return false
            val ch = data[index]
            return ch.isDigit() || ch == '+' || ch == '-' || ch == '.'
        }

        private fun readNumber(): Float? {
            skipSeparators()
            if (index >= data.length) return null
            val start = index
            if (data[index] == '+' || data[index] == '-') index++
            var digits = false
            while (index < data.length && data[index].isDigit()) {
                index++
                digits = true
            }
            if (index < data.length && data[index] == '.') {
                index++
                while (index < data.length && data[index].isDigit()) {
                    index++
                    digits = true
                }
            }
            if (!digits) return null
            if (index < data.length && (data[index] == 'e' || data[index] == 'E')) {
                val save = index
                index++
                if (index < data.length && (data[index] == '+' || data[index] == '-')) index++
                var exponentDigits = false
                while (index < data.length && data[index].isDigit()) {
                    index++
                    exponentDigits = true
                }
                if (!exponentDigits) index = save
            }
            return data.substring(start, index).toFloatOrNull()?.takeIf { it.isFinite() }
        }

        private fun isCommand(ch: Char): Boolean = ch in "MmZzLlHhVvCcSsQqTtAa"
    }
}
