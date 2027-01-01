package com.dsh.watchreader.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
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
import com.dsh.watchreader.ui.M3eMotion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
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
        // 居中交给 StaticLayout，文本绘制本身必须左对齐，避免双重居中把长标题推出屏幕。
        textAlign = Paint.Align.LEFT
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
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val waveCrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wavePath = Path()
    private val waveCrestPath = Path()
    private val fillMatrix = Matrix()
    private val sides = intArrayOf(
        ChapterScrubGeometry.SIDE_LEFT,
        ChapterScrubGeometry.SIDE_RIGHT,
    )

    private var gradient: RadialGradient? = null
    private var gradientWidth = -1
    private var gradientHeight = -1
    private var gradientBg = 0
    private var gradientRadius = 0f

    private var guideShader: LinearGradient? = null
    private var guideShaderH = -1
    private var guideShaderPrimary = 0
    private var guideShaderAccent = 0
    private val guideMatrix = Matrix()

    private var trackFadeShader: LinearGradient? = null
    private var trackFadeH = -1
    private var trackFadeColor = 0

    private var fillShader: LinearGradient? = null
    private var fillShaderH = -1
    private var fillShaderBg = 0
    private var fillShaderPrimary = 0
    private var fillShaderContainer = 0
    private var fillShaderTertiary = 0

    private var thetaVisual = state.thetaTarget
    private var speedVisual = 0f
    private var lastPhase = ChapterScrubPhase.LIST
    private var lastPreview = state.previewIndex
    private var openStart = -1L
    private var closeStart = -1L
    private var titleShiftStart = -1L
    private var titleShiftDirection = 0f
    private var pulseStart = -1L
    private var armedVisual = if (state.phase == ChapterScrubPhase.ARMED_CENTER) 1f else 0f
    private var lastFrame = 0L
    private var closeFinished = false
    private var idleStart = -1L
    private var waveAnimating = false

    private val titleLayouts = LinkedHashMap<String, StaticLayout>()
    private var titleCacheWidth = -1
    private var titleCacheUnit = -1f
    private var progressText = ""
    private var progressIndex = -1
    private var progressPercent = -1
    private var hintText = ""
    private var hintMode = -1

    private fun eased(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return if (M3eMotion.enabled()) {
            M3eMotion.EMPHASIZED_INTERPOLATOR.getInterpolation(clamped)
        } else {
            1f
        }
    }

    private fun openProgress(now: Long): Float = when {
        openStart < 0L -> 1f
        else -> eased((now - openStart) / M3eMotion.EXPAND_MS.toFloat())
    }

    private fun closeProgress(now: Long): Float = when {
        closeStart < 0L -> 0f
        else -> eased((now - closeStart) / M3eMotion.STATE_TRANSITION_MS.toFloat())
    }

    private fun pulseEnergy(now: Long, animations: Boolean): Float = when {
        !animations || pulseStart < 0L -> 0f
        else -> 1f - ((now - pulseStart) / 90f).coerceIn(0f, 1f)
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

        val animations = M3eMotion.enabled()
        val dt = if (lastFrame == 0L) 0L else (now - lastFrame).coerceIn(0L, 50L)
        lastFrame = now
        val targetSpeed = if (state.canConfirm) (state.angularSpeed / 0.03f).coerceIn(0f, 1f) else 0f
        speedVisual = if (dt == 0L || !animations) {
            targetSpeed
        } else {
            speedVisual + (targetSpeed - speedVisual) * 0.25f
        }
        val armedTarget = if (phase == ChapterScrubPhase.ARMED_CENTER) 1f else 0f
        armedVisual = if (dt == 0L || !animations) {
            armedTarget
        } else {
            armedVisual + (armedTarget - armedVisual) * 0.30f
        }

        if (phase != ChapterScrubPhase.LIST) {
            val diff = state.thetaTarget - thetaVisual
            if (!animations || abs(diff) < 0.03f) {
                thetaVisual = state.thetaTarget
            } else if (dt > 0L) {
                val k = 1f - exp(-dt / 42f)
                thetaVisual += diff * k
            }
        }

        if (phase == ChapterScrubPhase.LIST) {
            waveAnimating = false
            drawGuide(canvas, m, now)
            return M3eMotion.enabled()
        }

        val visibility = when (phase) {
            // 锚点解析可能异步：确认后保持覆盖层可见并显示定位提示，避免目录看起来卡死。
            ChapterScrubPhase.COMMITTING -> 1f
            ChapterScrubPhase.CLOSING -> 1f - closeProgress(now)
            else -> openProgress(now)
        }.coerceIn(0f, 1f)
        if (visibility <= 0.005f) {
            waveAnimating = false
            return when (phase) {
                ChapterScrubPhase.CLOSING -> {
                    closeFinished = true
                    false
                }
                ChapterScrubPhase.COMMITTING -> false
                else -> openProgress(now) < 1f
            }
        }

        val colors = Ui.palette(context)
        val pulse = pulseEnergy(now, animations)
        drawHalo(canvas, m, colors, visibility)
        val fillProgress = ((thetaVisual + ChapterScrubGeometry.ARC_HALF_DEG) /
            ChapterScrubGeometry.ARC_SPAN_DEG).coerceIn(0f, 1f)
        drawProgressFill(canvas, m, colors, visibility, fillProgress, pulse, now, animations)
        drawTracks(canvas, m, colors, visibility, pulse)
        drawCenter(canvas, m, colors, visibility, title, percent, now, pulse)

        val phaseAnimating = when (phase) {
            ChapterScrubPhase.COMMITTING -> false
            ChapterScrubPhase.CLOSING -> closeProgress(now) < 1f
            else -> openProgress(now) < 1f
        }
        val titleAnimating = animations && titleShiftStart > 0L && now - titleShiftStart < 110L
        val pulseAnimating = animations && pulseStart > 0L && now - pulseStart < 90L
        val animating = phaseAnimating ||
            abs(state.thetaTarget - thetaVisual) >= 0.03f ||
            abs(speedVisual - targetSpeed) > 0.01f ||
            abs(armedVisual - armedTarget) > 0.004f ||
            titleAnimating || pulseAnimating || waveAnimating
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
        idleStart = if (phase == ChapterScrubPhase.IDLE) now else -1L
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

    private fun ensureFillShader(
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
    ): LinearGradient {
        val bg = colors[Ui.C_BG]
        val primary = colors[Ui.C_PRIMARY]
        val container = colors[Ui.C_PRIMARY_CONTAINER]
        val tertiary = colors[Ui.C_TERTIARY]
        val existing = fillShader
        if (existing != null && fillShaderH == m.height &&
            fillShaderBg == bg && fillShaderPrimary == primary &&
            fillShaderContainer == container && fillShaderTertiary == tertiary
        ) return existing
        val h = m.height.toFloat()
        val crest = M3eMotion.blendColor(primary, tertiary, 0.25f)
        val body = M3eMotion.blendColor(bg, container, 0.72f)
        val deep = M3eMotion.blendColor(body, primary, 0.26f)
        val next = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Ui.withAlpha(crest, 76),
                Ui.withAlpha(body, 142),
                Ui.withAlpha(deep, 198),
            ),
            floatArrayOf(0f, 0.22f, 1f),
            Shader.TileMode.CLAMP,
        )
        fillShader = next
        fillShaderH = m.height
        fillShaderBg = bg
        fillShaderPrimary = primary
        fillShaderContainer = container
        fillShaderTertiary = tertiary
        return next
    }

    /**
     * 随 [thetaVisual] 从底边向上涨的水波填充层。
     *
     * 填充与波峰 Path、Paint、Matrix 全部复用；只有 shader 在高度或主题色变化时重建。
     * [waveAnimating] 只标记水波自身是否还需要下一帧，避免 IDLE/CLOSING 续期满帧。
     */
    private fun drawProgressFill(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        progress: Float,
        pulse: Float,
        now: Long,
        animations: Boolean,
    ) {
        if (progress <= 0f) {
            waveAnimating = false
            return
        }
        val unit = m.unit
        val h = m.height.toFloat()
        val edgeTaper = (min(progress, 1f - progress) / WAVE_EDGE_TAPER).coerceIn(0f, 1f)
        val idleFade = if (state.phase == ChapterScrubPhase.IDLE && idleStart >= 0L) {
            (1f - eased((now - idleStart) / WAVE_IDLE_DECAY_MS)).coerceIn(0f, 1f)
        } else {
            1f
        }
        val speed = speedVisual.coerceIn(0f, 1f)
        val amplitude = if (animations) {
            (WAVE_BASE_DP + WAVE_SPEED_DP * speed + WAVE_PULSE_DP * pulse) *
                unit * edgeTaper * idleFade
        } else {
            0f
        }
        val travel = h + 2f * amplitude + FILL_CREST_PAD_DP * unit
        val surface = h + amplitude - progress * travel

        val shader = ensureFillShader(m, colors)
        fillMatrix.setScale(1f, ((h - surface).coerceAtLeast(1f)) / h)
        fillMatrix.postTranslate(0f, surface)
        shader.setLocalMatrix(fillMatrix)
        fillPaint.shader = shader
        fillPaint.alpha = (255f * visibility).toInt().coerceIn(0, 255)

        val time = now.toDouble()
        wavePath.reset()
        waveCrestPath.reset()
        for (i in 0..WAVE_SEGMENTS) {
            val nx = i / WAVE_SEGMENTS.toFloat()
            val x = m.width * nx
            val y = surface + amplitude * (
                0.68f * sin(2.0 * PI * 1.15 * nx + 0.0024 * time).toFloat() +
                    0.32f * sin(2.0 * PI * 2.10 * nx - 0.0038 * time).toFloat()
                )
            if (i == 0) {
                wavePath.moveTo(x, y)
                waveCrestPath.moveTo(x, y)
            } else {
                wavePath.lineTo(x, y)
                waveCrestPath.lineTo(x, y)
            }
        }
        wavePath.lineTo(m.width.toFloat(), h + 1f)
        wavePath.lineTo(0f, h + 1f)
        wavePath.close()
        canvas.drawPath(wavePath, fillPaint)

        waveCrestPaint.strokeWidth = (1.5f + 0.8f * speed) * unit
        val crestAlpha = (visibility * edgeTaper *
            (105f + 45f * armedVisual.coerceIn(0f, 1f) + 40f * pulse))
            .toInt().coerceIn(0, 255)
        waveCrestPaint.color = Ui.withAlpha(
            M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_TERTIARY], 0.30f),
            crestAlpha,
        )
        canvas.drawPath(waveCrestPath, waveCrestPaint)

        val atEdge = progress <= 0.002f || progress >= 0.998f
        waveAnimating = animations && !atEdge && when (state.phase) {
            ChapterScrubPhase.SCRUBBING, ChapterScrubPhase.ARMED_CENTER -> true
            ChapterScrubPhase.IDLE -> idleFade > 0f
            else -> false
        }
    }

    /** 把 [startDeg]..[endDeg] 的弧段追加进指定 Path，逐点算三角函数，避免 Point 分配。 */
    private fun appendArc(
        path: Path,
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
        startDeg: Float,
        endDeg: Float,
        steps: Int,
    ) {
        val cx = m.width / 2f
        val cy = m.height / 2f
        val direction = if (side == ChapterScrubGeometry.SIDE_LEFT) -1f else 1f
        val count = max(2, steps)
        for (i in 0..count) {
            val angle = startDeg + (endDeg - startDeg) * i / count
            val radians = Math.toRadians(angle.toDouble())
            val x = cx + direction * radius * cos(radians).toFloat()
            val y = cy + radius * sin(radians).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }

    private fun ensureGuideShader(
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
    ): LinearGradient {
        val primary = colors[Ui.C_PRIMARY]
        val accent = colors[Ui.C_TERTIARY]
        val existing = guideShader
        if (existing != null && guideShaderH == m.height &&
            guideShaderPrimary == primary && guideShaderAccent == accent
        ) return existing
        val h = m.height.toFloat()
        val mid = M3eMotion.blendColor(primary, accent, 0.45f)
        val next = LinearGradient(
            0f, h * 0.14f, 0f, h * 0.86f,
            intArrayOf(
                Ui.withAlpha(primary, 0),
                Ui.withAlpha(primary, 175),
                Ui.withAlpha(mid, 245),
                Ui.withAlpha(primary, 175),
                Ui.withAlpha(primary, 0),
            ),
            floatArrayOf(0f, 0.28f, 0.50f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
        guideShader = next
        guideShaderH = m.height
        guideShaderPrimary = primary
        guideShaderAccent = accent
        return next
    }

    private fun ensureTrackFadeShader(
        m: ChapterScrubGeometry.Metrics,
        color: Int,
    ): LinearGradient {
        val existing = trackFadeShader
        if (existing != null && trackFadeH == m.height && trackFadeColor == color) return existing
        val h = m.height.toFloat()
        val next = LinearGradient(
            0f, h * 0.08f, 0f, h * 0.92f,
            intArrayOf(
                Ui.withAlpha(color, 0),
                Ui.withAlpha(color, 95),
                Ui.withAlpha(color, 120),
                Ui.withAlpha(color, 95),
                Ui.withAlpha(color, 0),
            ),
            floatArrayOf(0f, 0.20f, 0.50f, 0.80f, 1f),
            Shader.TileMode.CLAMP,
        )
        trackFadeShader = next
        trackFadeH = m.height
        trackFadeColor = color
        return next
    }

    private fun gaussian(distDeg: Float, sigmaDeg: Float): Float {
        val x = distDeg / sigmaDeg
        return exp(-0.5f * x * x)
    }

    /** 一整根连续高斯凸起弧线：直接在轨道半径上减去高斯高度，绝不 close()。 */
    private fun buildGaussianArc(
        m: ChapterScrubGeometry.Metrics,
        side: Int,
        radius: Float,
        fromDeg: Float,
        toDeg: Float,
        mainAngle: Float,
        sigmaDeg: Float,
        mainHeight: Float,
    ) {
        arcPath.reset()
        val cx = m.width / 2f
        val cy = m.height / 2f
        val direction = if (side == ChapterScrubGeometry.SIDE_LEFT) -1f else 1f
        val span = abs(toDeg - fromDeg)
        if (span < 0.05f) return
        val steps = max(24, (span / 1.5f).toInt())
        for (i in 0..steps) {
            val angle = fromDeg + (toDeg - fromDeg) * i / steps
            val r = radius - mainHeight * gaussian(angle - mainAngle, sigmaDeg)
            val rad = Math.toRadians(angle.toDouble())
            val x = cx + direction * r * cos(rad).toFloat()
            val y = cy + r * sin(rad).toFloat()
            if (i == 0) arcPath.moveTo(x, y) else arcPath.lineTo(x, y)
        }
    }

    /**
     * LIST 态双侧不对称呼吸流光：引导弧直接贴近圆屏外沿，不切碎、不占用卡片区域。
     * 左右使用不同角度、呼吸周期、相位与漂移方向，共用一条纵向羽化渐变。
     */
    private fun drawGuide(canvas: Canvas, m: ChapterScrubGeometry.Metrics, now: Long) {
        val colors = Ui.palette(context)
        val radius = ChapterScrubGeometry.radius(m) - ChapterScrubGeometry.GUIDE_INSET_DP * m.unit
        if (radius <= 0f) return
        val shader = ensureGuideShader(m, colors)
        val t = if (M3eMotion.enabled()) now else 0L
        for (side in sides) {
            val left = side == ChapterScrubGeometry.SIDE_LEFT
            val fromDeg = if (left) -40f else -44f
            val toDeg = if (left) 44f else 40f
            val period = if (left) 3400f else 4300f
            val phase = if (left) 0f else 2.1f
            val base = if (left) 0.48f else 0.56f
            val range = if (left) 0.46f else 0.44f
            val waveAngle = (2.0 * PI * t / period + phase).toFloat()
            val wave = 0.5f + 0.5f * sin(waveAngle)
            val breath = base + range * wave
            val driftPeriod = if (left) 4600f else 5800f
            val driftSign = if (left) 1f else -1f
            val driftAngle = (2.0 * PI * t / driftPeriod).toFloat()
            val shiftY = driftSign * m.height * 0.14f * sin(driftAngle)

            guideMatrix.setTranslate(0f, shiftY)
            shader.setLocalMatrix(guideMatrix)
            trackPaint.shader = shader
            arcPath.reset()
            appendArc(
                arcPath, m, side, radius, fromDeg, toDeg,
                max(24, ((toDeg - fromDeg) / 1.5f).toInt()),
            )
            trackPaint.strokeWidth = 4.8f * m.unit
            trackPaint.alpha = (90f * breath).toInt().coerceIn(0, 255)
            canvas.drawPath(arcPath, trackPaint)
            trackPaint.strokeWidth = 1.6f * m.unit
            trackPaint.alpha = (215f * breath).toInt().coerceIn(0, 255)
            canvas.drawPath(arcPath, trackPaint)
        }
        guideMatrix.reset()
        shader.setLocalMatrix(guideMatrix)
        trackPaint.shader = null
        trackPaint.alpha = 255
    }

    /**
     * 快滑活动态：首尾羽化压细底轨、已滑柔光、异色原点光段和峰顶白亮芯
     * 共用同一条高斯凸起曲线；主侧全亮，对侧镜像按 fade 退让。
     */
    private fun drawTracks(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        pulse: Float,
    ) {
        val radius = ChapterScrubGeometry.trackRadius(m)
        if (radius <= 0f) return
        val activeSide = state.side
        val mainAngle = thetaVisual.coerceIn(
            -ChapterScrubGeometry.ARC_HALF_DEG,
            ChapterScrubGeometry.ARC_HALF_DEG,
        )
        val sigmaDeg = 6.5f - 0.9f * speedVisual
        val mainHeight = (14f + 3.5f * speedVisual + 2.0f * pulse) * m.unit
        val armed = armedVisual.coerceIn(0f, 1f)
        val originAngle = ChapterScrubGeometry.angleForIndex(state.initialIndex, state.itemCount)
        val originFrom = max(-ChapterScrubGeometry.ARC_HALF_DEG, originAngle - 3.8f)
        val originTo = min(ChapterScrubGeometry.ARC_HALF_DEG, originAngle + 3.8f)
        val coreFrom = max(-ChapterScrubGeometry.ARC_HALF_DEG, mainAngle - 24f)
        val coreTo = min(ChapterScrubGeometry.ARC_HALF_DEG, mainAngle + 24f)
        val originColor = colors[Ui.C_TERTIARY]
        val coreColor = M3eMotion.blendColor(
            colors[Ui.C_PRIMARY], 0xFFFFFFFF.toInt(), 0.42f + 0.18f * armed,
        )
        val featheredColor = colors[Ui.C_ON_SURFACE_VARIANT]
        val progressStart = -ChapterScrubGeometry.ARC_HALF_DEG

        for (side in sides) {
            val main = activeSide == ChapterScrubGeometry.SIDE_NONE || activeSide == side
            val fade = if (main) 1f else 0.42f
            val mirrorDim = if (main) 1f else 0.35f

            val feather = ensureTrackFadeShader(m, featheredColor)
            trackPaint.shader = feather
            trackPaint.alpha = (255f * visibility * (if (main) 1f else 0.45f))
                .toInt().coerceIn(0, 255)
            trackPaint.strokeWidth = (if (main) 1.6f else 1.1f) * m.unit
            buildGaussianArc(
                m, side, radius, progressStart, ChapterScrubGeometry.ARC_HALF_DEG,
                mainAngle, sigmaDeg, if (main) mainHeight else mainHeight * 0.28f,
            )
            canvas.drawPath(arcPath, trackPaint)
            trackPaint.shader = null
            trackPaint.alpha = 255

            if (mainAngle - progressStart > 0.05f) {
                trackPaint.strokeWidth = (if (main) 6.5f else 3.2f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    colors[Ui.C_PRIMARY],
                    ((28f + 16f * armed) * fade * visibility).toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, progressStart, mainAngle,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)

                trackPaint.strokeWidth = (if (main) 2.2f else 1.1f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    colors[Ui.C_PRIMARY],
                    ((165f + 40f * armed) * fade * visibility).toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, progressStart, mainAngle,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)
            }

            if (originTo - originFrom > 0.05f) {
                trackPaint.strokeWidth = (if (main) 6.2f else 3.4f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    originColor,
                    (52f * fade * visibility).toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, originFrom, originTo,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)

                trackPaint.strokeWidth = (if (main) 3.4f else 2.0f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    originColor,
                    (235f * fade * visibility).toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, originFrom, originTo,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)
            }

            if (coreTo - coreFrom > 0.05f) {
                trackPaint.strokeWidth = (if (main) 8.0f else 4.0f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    coreColor,
                    ((42f + 22f * armed + 22f * pulse) * fade * visibility * mirrorDim)
                        .toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, coreFrom, coreTo,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)

                trackPaint.strokeWidth = (if (main) 2.2f else 1.2f) * m.unit
                trackPaint.color = Ui.withAlpha(
                    coreColor,
                    ((225f + 30f * pulse) * fade * visibility * mirrorDim)
                        .toInt().coerceIn(0, 255),
                )
                buildGaussianArc(
                    m, side, radius, coreFrom, coreTo,
                    mainAngle, sigmaDeg, mainHeight,
                )
                canvas.drawPath(arcPath, trackPaint)
            }
        }
        trackPaint.shader = null
        trackPaint.alpha = 255
    }

    private fun buildTitleLayout(title: String, width: Int): StaticLayout? = try {
        StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    } catch (_: Exception) {
        null
    }

    private fun drawCenter(
        canvas: Canvas,
        m: ChapterScrubGeometry.Metrics,
        colors: IntArray,
        visibility: Float,
        title: String,
        percent: Int,
        now: Long,
        pulse: Float,
    ) {
        val unit = m.unit
        val cx = m.width / 2f
        val cy = m.height / 2f
        val maxWidth = max(1f, m.width * 0.62f)

        if (progressIndex != state.previewIndex || progressPercent != percent) {
            progressIndex = state.previewIndex
            progressPercent = percent
            progressText = "$percent% · ${state.previewIndex + 1} / ${state.itemCount}"
        }
        val titleWidth = maxWidth.toInt().coerceAtLeast(1)
        if (titleCacheWidth != titleWidth || titleCacheUnit != unit) {
            titleLayouts.clear()
            titleCacheWidth = titleWidth
            titleCacheUnit = unit
        }
        titlePaint.textSize = 18f * unit
        var layout = titleLayouts[title]
        if (layout == null) {
            layout = buildTitleLayout(title, titleWidth)
            if (layout != null) {
                titleLayouts[title] = layout
                while (titleLayouts.size > TITLE_CACHE_SIZE) {
                    titleLayouts.remove(titleLayouts.keys.first())
                }
            }
        }

        val armed = armedVisual.coerceIn(0f, 1f)
        val layoutH = layout?.height?.toFloat() ?: (20f * unit)
        val titleTop = cy - layoutH / 2f
        val titleBottom = cy + layoutH / 2f
        val progressY = titleTop - 16f * unit
        val dashY = titleBottom + 15f * unit
        val hintY = dashY + 18f * unit
        val titleProgress = if (titleShiftStart > 0L && M3eMotion.enabled()) {
            ((now - titleShiftStart) / 110f).coerceIn(0f, 1f)
        } else {
            1f
        }
        val titleOffset = titleShiftDirection * 6.5f * unit * (1f - titleProgress)
        val titleAlpha = (visibility * (0.35f + 0.65f * titleProgress)).coerceIn(0f, 1f)

        canvas.save()
        canvas.scale(1f + 0.06f * armed, 1f + 0.06f * armed, cx, cy)

        progressPaint.textSize = 10.5f * unit
        progressPaint.color = Ui.withAlpha(
            colors[Ui.C_ON_SURFACE_VARIANT],
            (visibility * 205f).toInt().coerceIn(0, 255),
        )
        canvas.drawText(progressText, cx, progressY, progressPaint)

        titlePaint.color = Ui.withAlpha(
            colors[Ui.C_ON_SURFACE],
            (titleAlpha * 255f).toInt().coerceIn(0, 255),
        )
        if (layout != null) {
            canvas.save()
            canvas.translate(0f, titleOffset)
            canvas.translate(cx - maxWidth / 2f, titleTop)
            layout.draw(canvas)
            canvas.restore()
        }

        val dashHalf = (10f + 4f * armed + 2f * pulse) * unit
        dashPaint.color = Ui.withAlpha(
            colors[Ui.C_PRIMARY],
            (visibility * (150f + 90f * armed)).toInt().coerceIn(0, 255),
        )
        dashPaint.strokeWidth = max(1f, 2f * unit)
        canvas.drawLine(cx - dashHalf, dashY, cx + dashHalf, dashY, dashPaint)

        val mode = when (state.phase) {
            ChapterScrubPhase.ARMED_CENTER -> 1
            ChapterScrubPhase.IDLE -> 2
            ChapterScrubPhase.COMMITTING -> 3
            else -> 0
        }
        if (hintMode != mode) {
            hintMode = mode
            hintText = when (mode) {
                1 -> "松手跳转"
                2 -> "双击跳转"
                3 -> "正在定位… 返回取消"
                else -> ""
            }
        }
        if (mode != 0) {
            hintPaint.textSize = 10.5f * unit
            hintPaint.color = Ui.withAlpha(
                colors[Ui.C_ON_SURFACE_VARIANT],
                (visibility * 185f).toInt().coerceIn(0, 255),
            )
            canvas.drawText(hintText, cx, hintY, hintPaint)
        }
        canvas.restore()
    }

    private companion object {
        /** 快滑来回经过相邻章节时避免重复 StaticLayout 构建。 */
        const val TITLE_CACHE_SIZE = 8
        /** 水平方向均匀采样数；顶点数为 WAVE_SEGMENTS + 1。 */
        const val WAVE_SEGMENTS = 32
        const val WAVE_EDGE_TAPER = 0.08f
        const val WAVE_BASE_DP = 2.4f
        const val WAVE_SPEED_DP = 4.8f
        const val WAVE_PULSE_DP = 2.2f
        const val FILL_CREST_PAD_DP = 4f
        const val WAVE_IDLE_DECAY_MS = 250f
    }
}
