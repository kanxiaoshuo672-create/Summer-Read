package com.dsh.watchreader.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.dsh.watchreader.Ui
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * TocView 内部的快滑覆盖层绘制与动画。
 *
 * 只做 Canvas 绘制和动画数值缓存；不注册触摸监听，不创建 Screen，不读取正文。
 * 所有 Path/Paint/RectF/Shader 都复用；标题布局只在预览项或尺寸变化时重建。
 */
internal class ChapterScrubOverlay(
    private val context: Context,
    private val state: ChapterScrubState,
) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val peakFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val peakStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val progressPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Ui.BODY_FACE
        try {
            fontFeatureSettings = "tnum"
        } catch (_: Exception) {
        }
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.TITLE_FACE
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Ui.LABEL_FACE
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPath = Path()
    private val peakPath = Path()
    private val sides = intArrayOf(
        ChapterScrubGeometry.SIDE_LEFT,
        ChapterScrubGeometry.SIDE_RIGHT,
    )

    private var gradient: RadialGradient? = null
    private var gradientWidth = -1
    private var gradientHeight = -1
    private var gradientBg = 0
    private var gradientRadius = 0f

    private var thetaVisual = state.thetaTarget
    private var speedVisual = 0f
    private var lastPhase = ChapterScrubPhase.LIST
    private var lastPreview = state.previewIndex
    private var openStart = -1L
    private var closeStart = -1L
    private var commitStart = -1L
    private var titleShiftStart = -1L
    private var titleShiftDirection = 0f
    private var pulseStart = -1L
    private var armedVisual = if (state.phase == ChapterScrubPhase.ARMED_CENTER) 1f else 0f
    private var lastFrame = 0L
    private var closeFinished = false

    private var titleLayout: StaticLayout? = null
    private var titleLayoutText: String = ""
    private var titleLayoutWidth = -1
    private var titleLayoutUnit = -1f
    private var progressText = ""
    private var progressIndex = -1
    private var progressPercent = -1
    private var hintText = ""
    private var hintArmed: Boolean? = null

    private fun smooth(t: Float): Float = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    private fun openProgress(now: Long): Float = when {
        openStart < 0L -> 1f
        else -> smooth((now - openStart) / 220f)
    }

    private fun closeProgress(now: Long): Float = when {
        closeStart < 0L -> 0f
        else -> smooth((now - closeStart) / 200f)
    }

    private fun commitProgress(now: Long): Float = when {
        commitStart < 0L -> 0f
        else -> smooth((now - commitStart) / 160f)
    }

    fun closeFinished(): Boolean = closeFinished

    /**
     * 绘制当前状态，返回是否还需要下一帧。
     * [title] 与 [percent] 都是 TocView 按当前 previewIndex 算好的只读展示值。
     */
    fun draw(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        title: String,
        percent: Int,
    ): Boolean {
        val now = SystemClock.uptimeMillis()
        val phase = state.phase
        handlePhaseChange(phase, now)

        val dt = if (lastFrame == 0L) 0L else (now - lastFrame).coerceIn(0L, 50L)
        lastFrame = now
        val targetSpeed = if (state.canConfirm) (state.angularSpeed / 0.03f).coerceIn(0f, 1f) else 0f
        speedVisual = if (dt == 0L) targetSpeed else speedVisual + (targetSpeed - speedVisual) * 0.25f
        val armedTarget = if (phase == ChapterScrubPhase.ARMED_CENTER) 1f else 0f
        armedVisual = if (dt == 0L) armedTarget else armedVisual + (armedTarget - armedVisual) * 0.3f

        if (phase != ChapterScrubPhase.LIST && phase != ChapterScrubPhase.CLOSING) {
            val diff = state.thetaTarget - thetaVisual
            if (abs(diff) < 0.03f) {
                thetaVisual = state.thetaTarget
            } else if (dt > 0L) {
                val k = 1f - kotlin.math.exp(-dt / 42f)
                thetaVisual += diff * k
            }
        }

        if (phase == ChapterScrubPhase.LIST) {
            drawGuide(canvas, m)
            lastFrame = now
            return false
        }

        val visibility = when (phase) {
            ChapterScrubPhase.COMMITTING -> 1f - commitProgress(now)
            ChapterScrubPhase.CLOSING -> 1f - closeProgress(now)
            else -> openProgress(now)
        }.coerceIn(0f, 1f)
        val colors = Ui.palette(context)
        if (visibility <= 0.005f) {
            if (phase == ChapterScrubPhase.CLOSING) closeFinished = true
            return false
        }

        drawHalo(canvas, m, colors, visibility)
        drawTracks(canvas, m, colors, visibility, phase)
        drawPeaks(canvas, m, colors, visibility, phase)
        drawCenter(canvas, m, colors, visibility, title, percent, now)

        val phaseAnimating = when (phase) {
            ChapterScrubPhase.COMMITTING -> commitProgress(now) < 1f
            ChapterScrubPhase.CLOSING -> closeProgress(now) < 1f
            else -> openProgress(now) < 1f
        }
        val animating = phaseAnimating ||
            abs(state.thetaTarget - thetaVisual) >= 0.03f ||
            abs(speedVisual - targetSpeed) > 0.01f ||
            abs(armedVisual - armedTarget) > 0.004f ||
            titleShiftStart > 0L && now - titleShiftStart < 110L ||
            pulseStart > 0L && now - pulseStart < 90L
        if (phase == ChapterScrubPhase.CLOSING) closeFinished = closeProgress(now) >= 1f
        return animating || phase == ChapterScrubPhase.CLOSING
    }

    private fun handlePhaseChange(phase: ChapterScrubPhase, now: Long) {
        if (phase == lastPhase) {
            if (lastPreview != state.previewIndex) {
                val direction = if (state.previewIndex > lastPreview) 1f else -1f
                titleShiftStart = now
                titleShiftDirection = direction
                pulseStart = now
                lastPreview = state.previewIndex
            }
            return
        }
        if (phase == ChapterScrubPhase.LIST) {
            openStart = -1L
            closeStart = -1L
            commitStart = -1L
            lastPreview = state.previewIndex
            thetaVisual = state.thetaTarget
            titleShiftStart = -1L
            pulseStart = -1L
            closeFinished = false
            speedVisual = 0f
        } else if (lastPhase == ChapterScrubPhase.LIST || lastPhase == ChapterScrubPhase.CLOSING) {
            openStart = now
            thetaVisual = state.thetaTarget
            lastPreview = state.previewIndex
            titleShiftStart = -1L
            pulseStart = -1L
            closeFinished = false
        }
        if (phase == ChapterScrubPhase.CLOSING) {
            closeStart = now
            closeFinished = false
        }
        if (phase == ChapterScrubPhase.COMMITTING) commitStart = now
        if (phase == ChapterScrubPhase.ARMED_CENTER) pulseStart = now
        lastPhase = phase
    }

    private fun ensureGradient(m: ChapterScrubGeometry.Metrics, bg: Int): RadialGradient {
        val cx = m.width / 2f
        val cy = m.height / 2f
        val radius = max(1f, ChapterScrubGeometry.radius(m))
        val existing = gradient
        if (existing != null && gradientWidth == m.width && gradientHeight == m.height &&
            gradientBg == bg && gradientRadius == radius
        ) return existing
        val next = RadialGradient(
            cx, cy, radius,
            intArrayOf(Ui.withAlpha(bg, 235), Ui.withAlpha(bg, 180)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        gradient = next
        gradientWidth = m.width
        gradientHeight = m.height
        gradientBg = bg
        gradientRadius = radius
        return next
    }

    private fun drawHalo(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
    ) {
        halo.shader = ensureGradient(m, colors[Ui.C_BG])
        halo.alpha = (255f * visibility).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, m.width.toFloat(), m.height.toFloat(), halo)
    }

    private fun buildArc(
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
    ) {
        arcPath.reset()
        val steps = 56
        for (i in 0..steps) {
            val angle = -ChapterScrubGeometry.ARC_HALF_DEG +
                ChapterScrubGeometry.ARC_SPAN_DEG * i / steps
            val p = ChapterScrubGeometry.pointAt(m, side, angle, radius)
            if (i == 0) arcPath.moveTo(p.x, p.y) else arcPath.lineTo(p.x, p.y)
        }
    }

    private fun drawGuide(canvas: Canvas, m: ChapterScrubGeometry.Metrics) {
        val colors = Ui.palette(context)
        val radius = ChapterScrubGeometry.trackRadius(m)
        if (radius <= 0f) return
        trackPaint.strokeWidth = max(1f, 1.15f * m.unit)
        trackPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 26)
        for (side in sides) {
            buildGuide(m, side, radius)
            canvas.drawPath(arcPath, trackPaint)
        }
    }

    /** 常态引导只画在真实空白带里，遇到章节卡片就断开，避免盖住卡片。 */
    private fun buildGuide(
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
    ) {
        arcPath.reset()
        val steps = 128
        var started = false
        for (i in 0..steps) {
            val angle = -ChapterScrubGeometry.ARC_HALF_DEG +
                ChapterScrubGeometry.ARC_SPAN_DEG * i / steps
            val p = ChapterScrubGeometry.pointAt(m, side, angle, radius)
            if (ChapterScrubGeometry.sideAt(m, p.x, p.y) == side) {
                if (started) arcPath.lineTo(p.x, p.y) else {
                    arcPath.moveTo(p.x, p.y)
                    started = true
                }
            } else {
                started = false
            }
        }
    }

    private fun drawTracks(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        phase: ChapterScrubPhase,
    ) {
        val radius = ChapterScrubGeometry.trackRadius(m)
        if (radius <= 0f) return
        val activeSide = state.side
        for (side in sides) {
            val main = activeSide == ChapterScrubGeometry.SIDE_NONE || activeSide == side
            val alpha = ((if (main) 190f else 90f) * visibility).toInt().coerceIn(0, 255)
            trackPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], alpha)
            trackPaint.strokeWidth = (if (main) 2.1f else 1.2f) * m.unit
            buildArc(m, side, radius)
            canvas.drawPath(arcPath, trackPaint)
            if (main) {
                trackPaint.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE], (alpha * 0.45f).toInt())
                trackPaint.strokeWidth = max(1f, 0.7f * m.unit)
                buildArc(m, side, radius)
                canvas.drawPath(arcPath, trackPaint)
            }
        }
    }

    private fun drawPeaks(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        phase: ChapterScrubPhase,
    ) {
        val radius = ChapterScrubGeometry.trackRadius(m)
        if (radius <= 0f) return
        val activeSide = state.side
        val mainAngle = thetaVisual
        val initialAngle = ChapterScrubGeometry.angleForIndex(state.initialIndex, state.itemCount)
        val baseHeight = 14f * m.unit * (1f + 0.22f * speedVisual)
        val mainHalf = 3.2f * (1f + 0.35f * speedVisual)
        val secondaryHeight = baseHeight * 0.4f
        val secondaryHalf = mainHalf * 0.62f
        val mainAlpha = (230f * visibility).toInt().coerceIn(0, 255)
        val secondaryAlpha = (150f * visibility).toInt().coerceIn(0, 255)
        for (side in sides) {
            val mirror = activeSide != ChapterScrubGeometry.SIDE_NONE && side != activeSide
            val fade = if (mirror) 0.45f else 1f
            val main = (mainAlpha * fade).toInt()
            val secondary = (secondaryAlpha * fade).toInt()
            val mainColor = Ui.withAlpha(colors[Ui.C_PRIMARY], main)
            val secondaryColor = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], secondary)
            val overlapped = abs(mainAngle - initialAngle) < mainHalf + secondaryHalf
            if (overlapped) {
                drawMergedPeak(
                    canvas, m, side, radius, mainAngle, mainHalf, baseHeight,
                    initialAngle, secondaryHalf, secondaryHeight, mainColor,
                )
            } else {
                drawPeak(
                    canvas, m, side, radius, mainAngle, mainHalf, baseHeight, mainColor,
                )
                if (abs(mainAngle - initialAngle) >= 0.05f || phase != ChapterScrubPhase.SCRUBBING) {
                    drawPeak(
                        canvas, m, side, radius, initialAngle, secondaryHalf, secondaryHeight,
                        secondaryColor,
                    )
                }
            }
        }
    }

    private fun drawPeak(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
        center: Float,
        halfWidth: Float,
        height: Float,
        color: Int,
    ) {
        peakPath.reset()
        val steps = 16
        for (i in 0..steps) {
            val angle = center - halfWidth + halfWidth * 2f * i / steps
            val t = 1f - abs(angle - center) / halfWidth
            val p = ChapterScrubGeometry.pointAt(m, side, angle, radius - height * max(0f, t))
            if (i == 0) peakPath.moveTo(p.x, p.y) else peakPath.lineTo(p.x, p.y)
        }
        val right = ChapterScrubGeometry.pointAt(m, side, center + halfWidth, radius)
        val left = ChapterScrubGeometry.pointAt(m, side, center - halfWidth, radius)
        peakPath.lineTo(right.x, right.y)
        peakPath.lineTo(left.x, left.y)
        peakPath.close()
        peakFill.color = Ui.withAlpha(color, ((color ushr 24) * 0.34f).toInt().coerceIn(0, 255))
        peakStroke.color = color
        peakStroke.strokeWidth = max(1f, 1.1f * m.unit)
        canvas.drawPath(peakPath, peakFill)
        canvas.drawPath(peakPath, peakStroke)
    }

    private fun drawMergedPeak(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
        mainCenter: Float,
        mainHalf: Float,
        mainHeight: Float,
        secondaryCenter: Float,
        secondaryHalf: Float,
        secondaryHeight: Float,
        color: Int,
    ) {
        val left = min(mainCenter - mainHalf, secondaryCenter - secondaryHalf)
        val right = max(mainCenter + mainHalf, secondaryCenter + secondaryHalf)
        peakPath.reset()
        val steps = 24
        for (i in 0..steps) {
            val angle = left + (right - left) * i / steps
            val main = mainHeight * max(0f, 1f - abs(angle - mainCenter) / mainHalf)
            val secondary = secondaryHeight * max(0f, 1f - abs(angle - secondaryCenter) / secondaryHalf)
            val p = ChapterScrubGeometry.pointAt(m, side, angle, radius - max(main, secondary))
            if (i == 0) peakPath.moveTo(p.x, p.y) else peakPath.lineTo(p.x, p.y)
        }
        val r = ChapterScrubGeometry.pointAt(m, side, right, radius)
        val l = ChapterScrubGeometry.pointAt(m, side, left, radius)
        peakPath.lineTo(r.x, r.y)
        peakPath.lineTo(l.x, l.y)
        peakPath.close()
        peakFill.color = Ui.withAlpha(color, ((color ushr 24) * 0.34f).toInt().coerceIn(0, 255))
        peakStroke.color = color
        peakStroke.strokeWidth = max(1f, 1.1f * m.unit)
        canvas.drawPath(peakPath, peakFill)
        canvas.drawPath(peakPath, peakStroke)
    }

    private fun drawCenter(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        title: String,
        percent: Int,
        now: Long,
    ) {
        val unit = m.unit
        val cx = m.width / 2f
        val cy = m.height / 2f
        val maxWidth = max(1f, m.width * 0.66f)

        if (progressIndex != state.previewIndex || progressPercent != percent) {
            progressIndex = state.previewIndex
            progressPercent = percent
            progressText = "$percent% · ${state.previewIndex + 1} / ${state.itemCount}"
        }
        if (titleLayoutText != title || titleLayoutWidth != maxWidth.toInt() || titleLayoutUnit != unit) {
            titleLayoutText = title
            titleLayoutWidth = maxWidth.toInt()
            titleLayoutUnit = unit
            titlePaint.textSize = 18f * unit
            val width = maxWidth.toInt().coerceAtLeast(1)
            titleLayout = try {
                StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(2)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .setIncludePad(false)
                    .build()
            } catch (_: Exception) {
                null
            }
        }

        val armed = armedVisual.coerceIn(0f, 1f)
        val titleProgress = if (titleShiftStart > 0L) {
            ((now - titleShiftStart) / 110f).coerceIn(0f, 1f)
        } else 1f
        val pulse = if (pulseStart > 0L) {
            ((now - pulseStart) / 90f).coerceIn(0f, 1f)
        } else 1f
        val titleOffset = titleShiftDirection * 6f * unit * (1f - titleProgress)
        val titleAlpha = (visibility * (0.35f + 0.65f * titleProgress)).coerceIn(0f, 1f)

        canvas.save()
        canvas.scale(1f + 0.06f * armed, 1f + 0.06f * armed, cx, cy)
        canvas.translate(0f, titleOffset)

        progressPaint.textSize = 10.5f * unit
        progressPaint.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], (visibility * 205f).toInt())
        canvas.drawText(
            progressText, cx,
            cy - 42f * unit,
            progressPaint,
        )

        titlePaint.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE], (titleAlpha * 255f).toInt())
        val layout = titleLayout
        if (layout != null) {
            canvas.save()
            canvas.translate(cx - maxWidth / 2f, cy - layout.height / 2f)
            layout.draw(canvas)
            canvas.restore()
        }

        val dashHalf = (10f + 4f * armed + 2f * (1f - pulse)) * unit
        dashPaint.color = Ui.withAlpha(
            colors[Ui.C_PRIMARY],
            (visibility * (150f + 90f * armed)).toInt().coerceIn(0, 255),
        )
        dashPaint.strokeWidth = max(1f, 2f * unit)
        val dashY = cy + 34f * unit
        canvas.drawLine(cx - dashHalf, dashY, cx + dashHalf, dashY, dashPaint)

        val armedHint = state.phase == ChapterScrubPhase.ARMED_CENTER
        if (hintArmed != armedHint) {
            hintArmed = armedHint
            hintText = if (armedHint) "松手跳转" else "双击跳转"
        }
        if (state.phase == ChapterScrubPhase.IDLE || state.phase == ChapterScrubPhase.ARMED_CENTER) {
            hintPaint.textSize = 10.5f * unit
            hintPaint.color = Ui.withAlpha(
                colors[Ui.C_ON_SURFACE_VARIANT],
                (visibility * 185f).toInt(),
            )
            canvas.drawText(hintText, cx, cy + 52f * unit, hintPaint)
        }
        canvas.restore()
    }
}
