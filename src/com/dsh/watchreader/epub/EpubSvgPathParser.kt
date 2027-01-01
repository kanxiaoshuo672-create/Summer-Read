package com.dsh.watchreader.epub

import android.graphics.Path
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Minimal SVG path-data parser. It intentionally only builds geometry; it cannot
 * execute anything. Unsupported or malformed tokens stop the remaining path.
 */
internal class SvgPathParser(private val data: String, private val path: Path) {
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
        var steps = 0
        while (true) {
            skipSeparators()
            if (index >= data.length) break
            // 512 KiB of path data must not be able to allocate millions of segments.
            if (++steps > MAX_PATH_STEPS) break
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
            'M', 'm' -> moveTo(relative)
            'L', 'l' -> lineTo(relative)
            'H', 'h' -> horizontalTo(relative)
            'V', 'v' -> verticalTo(relative)
            'C', 'c' -> cubicTo(relative)
            'S', 's' -> smoothCubicTo(relative, previous)
            'Q', 'q' -> quadraticTo(relative)
            'T', 't' -> smoothQuadraticTo(relative, previous)
            'A', 'a' -> arc(relative)
            else -> false
        }
    }

    private fun moveTo(relative: Boolean): Boolean {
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
        return true
    }

    private fun lineTo(relative: Boolean): Boolean {
        val nx = readNumber() ?: return false
        val ny = readNumber() ?: return false
        val ax = if (relative) x + nx else nx
        val ay = if (relative) y + ny else ny
        path.lineTo(ax, ay)
        resetControls(ax, ay)
        return true
    }

    private fun horizontalTo(relative: Boolean): Boolean {
        val nx = readNumber() ?: return false
        x = if (relative) x + nx else nx
        path.lineTo(x, y)
        resetControls(x, y)
        return true
    }

    private fun verticalTo(relative: Boolean): Boolean {
        val ny = readNumber() ?: return false
        y = if (relative) y + ny else ny
        path.lineTo(x, y)
        resetControls(x, y)
        return true
    }

    private fun cubicTo(relative: Boolean): Boolean {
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
        return true
    }

    private fun smoothCubicTo(relative: Boolean, previous: Char): Boolean {
        val x2 = readNumber() ?: return false
        val y2 = readNumber() ?: return false
        val nx = readNumber() ?: return false
        val ny = readNumber() ?: return false
        val reflectsCubic = previous == 'C' || previous == 'c' || previous == 'S' || previous == 's'
        val ax1 = if (reflectsCubic) 2f * x - lastCubicX else x
        val ay1 = if (reflectsCubic) 2f * y - lastCubicY else y
        val ax2 = if (relative) x + x2 else x2
        val ay2 = if (relative) y + y2 else y2
        val ax = if (relative) x + nx else nx
        val ay = if (relative) y + ny else ny
        path.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
        lastCubicX = ax2
        lastCubicY = ay2
        x = ax
        y = ay
        return true
    }

    private fun quadraticTo(relative: Boolean): Boolean {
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
        return true
    }

    private fun smoothQuadraticTo(relative: Boolean, previous: Char): Boolean {
        val nx = readNumber() ?: return false
        val ny = readNumber() ?: return false
        val reflectsQuad = previous == 'Q' || previous == 'q' || previous == 'T' || previous == 't'
        val ax1 = if (reflectsQuad) 2f * x - lastQuadX else x
        val ay1 = if (reflectsQuad) 2f * y - lastQuadY else y
        val ax = if (relative) x + nx else nx
        val ay = if (relative) y + ny else ny
        path.quadTo(ax1, ay1, ax, ay)
        lastQuadX = ax1
        lastQuadY = ay1
        x = ax
        y = ay
        return true
    }

    private fun arc(relative: Boolean): Boolean {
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
        return true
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

    private companion object {
        const val MAX_PATH_STEPS = 32_768
    }
}
