package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import kotlin.math.max
import kotlin.math.min

/**
 * Creates Views using the official Expressive theme and the reader's selected palette.
 *
 * 开关不再直接暴露 MaterialSwitch：设置页和阅读菜单都通过 [toggle] 创建同一个
 * 自绘 M3E 指示开关，尺寸、右侧留白、状态图标和切换动画只有这一份实现。
 */
internal object M3eControls {
    /** 开关轨道距离宿主行右边缘的统一留白（设计单位）。 */
    const val SWITCH_END_INSET = 14f

    @JvmStatic
    fun context(host: ScreenHost): Context {
        val style = if (Ui.isDark(host.settings.current.theme)) {
            MaterialR.style.Theme_Material3Expressive_Dark_NoActionBar
        } else {
            MaterialR.style.Theme_Material3Expressive_Light_NoActionBar
        }
        return ContextThemeWrapper(host.appContext, style)
    }

    @JvmStatic
    fun button(host: ScreenHost, title: CharSequence, onClick: View.OnClickListener): MaterialButton {
        val colors = Ui.palette(host.appContext)
        return MaterialButton(context(host)).apply {
            text = title
            setAllCaps(false)
            // Material 默认圆角来自系统主题，和 Canvas 的胶囊/卡片圆角不是同一套。
            // 这里统一成设计令牌里的胶囊半径，并补上按压缩放与主题涟漪。
            cornerRadius = Ui.dp(host.appContext, Ui.R_PILL).roundToInt()
            insetTop = 0
            insetBottom = 0
            isSoundEffectsEnabled = false
            backgroundTintList = ColorStateList.valueOf(colors[Ui.C_PRIMARY])
            setTextColor(colors[Ui.C_ON_PRIMARY])
            rippleColor = ColorStateList.valueOf(Ui.withAlpha(colors[Ui.C_ON_PRIMARY], 40))
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        view.animate().cancel()
                        view.animate().scaleX(0.96f).scaleY(0.96f)
                            .setDuration(M3eMotion.PRESS_DOWN_MS).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.animate().cancel()
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(M3eMotion.PRESS_UP_MS).start()
                    }
                }
                false
            }
            setOnClickListener(onClick)
        }
    }

    /** 语义色版本：传书/蓝牙页面与服务页共用同一套 M3E 按钮外观。 */
    @JvmStatic
    fun button(
        host: ScreenHost,
        title: CharSequence,
        backgroundRole: Int,
        textRole: Int,
        onClick: View.OnClickListener,
    ): MaterialButton {
        val colors = Ui.palette(host.appContext)
        return button(host, title, onClick).apply {
            backgroundTintList = ColorStateList.valueOf(colors[backgroundRole])
            setTextColor(colors[textRole])
            rippleColor = ColorStateList.valueOf(Ui.withAlpha(colors[textRole], 40))
        }
    }

    /**
     * M3E 指示开关：设置页和阅读菜单共用同一个自绘开关，拇指内是状态图标
     * （选中勾、未选中叉，图标取轨道色，像从拇指上镂空出来），颜色跟随当前主题。
     */
    @JvmStatic
    fun toggle(
        host: ScreenHost,
        label: CharSequence,
        checked: Boolean,
        onClick: View.OnClickListener,
    ): M3eSwitchView = M3eSwitchView(host.appContext, label, checked, onClick)

    /**
     * 开关的测量矩形：宽度固定 52，高度至少 44（Material 触摸目标），
     * 右边缘距离 [right] 统一为 [SWITCH_END_INSET]。
     */
    @JvmStatic
    fun switchBounds(host: ScreenHost, right: Float, centerY: Float, d: Float): RectF {
        val width = Ui.switchWidth(host.appContext)
        val height = maxOf(Ui.switchHeight(host.appContext), 44 * d)
        val end = right - SWITCH_END_INSET * d
        return RectF(end - width, centerY - height / 2, end, centerY + height / 2)
    }

    /** 按 [switchBounds] 的结果测量并摆放开关，阅读菜单和设置页都走这里。 */
    @JvmStatic
    fun placeSwitch(view: View, bounds: RectF) {
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        val width = (bounds.right.roundToInt() - left).coerceAtLeast(1)
        val height = (bounds.bottom.roundToInt() - top).coerceAtLeast(1)
        view.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
        view.layout(left, top, left + width, top + height)
    }
}

/**
 * M3E 指示开关（自绘）。
 *
 * 轨道是完整的 32 高胶囊，按钮区域 52×44；轨道/拇指/状态图标在切换时一起过渡。
 * 之前阅读菜单把 MaterialSwitch 整体缩到 0.8 再贴到行尾，轨道端点和行卡/圆屏
 * 边缘挤在一起，左侧看起来像被遮住；这里按设计尺寸自绘，左右端点始终完整。
 */
internal class M3eSwitchView(
    context: Context,
    label: CharSequence,
    checked: Boolean,
    private val onClick: View.OnClickListener,
) : View(context) {
    var isChecked: Boolean = checked
        set(value) {
            if (field == value) return
            field = value
            animateTo(if (value) 1f else 0f)
            invalidate()
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val statePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val checkPath = Path()
    private val crossPath = Path()
    private var progress = if (checked) 1f else 0f
    private var animator: ValueAnimator? = null
    private var pressed = false

    init {
        contentDescription = label
        isClickable = true
        isSoundEffectsEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        polygon(checkPath, floatArrayOf(
            9.55f, 18f, 3.9f, 12.35f, 5.3f, 10.95f, 9.55f, 15.2f, 18.7f, 6.05f, 20.1f, 7.45f,
        ))
        polygon(crossPath, floatArrayOf(
            6.4f, 19f, 5f, 17.6f, 10.6f, 12f, 5f, 6.4f, 6.4f, 5f, 12f, 10.6f,
            17.6f, 5f, 19f, 6.4f, 13.4f, 12f, 19f, 17.6f, 17.6f, 19f, 12f, 13.4f,
        ))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = Ui.unit(context)
        setMeasuredDimension(
            resolveSize((52 * d).roundToInt(), widthMeasureSpec),
            resolveSize((44 * d).roundToInt(), heightMeasureSpec),
        )
    }

    private fun animateTo(target: Float) {
        if (!M3eMotion.enabled() || !isAttachedToWindow) {
            animator?.cancel()
            progress = target
            return
        }
        animator?.cancel()
        val from = progress
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = M3eMotion.EXPAND_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        val d = Ui.unit(context)
        val trackWidth = min(width.toFloat(), Ui.switchWidth(context))
        val trackHeight = min(height.toFloat(), Ui.switchHeight(context))
        if (trackWidth <= 0f || trackHeight <= 0f) return
        val left = (width - trackWidth) / 2f
        val top = (height - trackHeight) / 2f
        val radius = trackHeight / 2f

        val trackColor = blend(colors[Ui.C_SURFACE_HIGH], colors[Ui.C_PRIMARY], progress)
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = trackColor
        canvas.drawRoundRect(left, top, left + trackWidth, top + trackHeight, radius, radius, trackPaint)
        if (progress < 0.99f) {
            outlinePaint.strokeWidth = max(1f, d)
            // 关闭态描边在浅色主题仍要清晰，不再用 140/255 的半透明灰。
            outlinePaint.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 180)
            canvas.drawRoundRect(left, top, left + trackWidth, top + trackHeight, radius, radius, outlinePaint)
        }

        val thumbRadius = min(trackHeight / 2f - 3 * d, 12.5f * d)
        val inset = (trackHeight - 2 * thumbRadius) / 2f
        val cx = left + inset + thumbRadius + (trackWidth - 2 * inset - 2 * thumbRadius) * progress
        val cy = top + trackHeight / 2f

        if (pressed) {
            statePaint.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE], 34)
            canvas.drawCircle(cx, cy, thumbRadius + 4 * d, statePaint)
        }

        thumbPaint.color = blend(colors[Ui.C_OUTLINE], colors[Ui.C_ON_PRIMARY], progress)
        canvas.drawCircle(cx, cy, thumbRadius, thumbPaint)

        val icon = 13 * d
        val iconLeft = cx - icon / 2f
        val iconTop = cy - icon / 2f
        canvas.save()
        canvas.translate(iconLeft, iconTop)
        canvas.scale(icon / 24f, icon / 24f)
        if (progress < 1f) {
            iconPaint.color = Ui.withAlpha(colors[Ui.C_SURFACE_HIGH], (255 * (1f - progress)).roundToInt())
            canvas.drawPath(crossPath, iconPaint)
        }
        if (progress > 0f) {
            iconPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], (255 * progress).roundToInt())
            canvas.drawPath(checkPath, iconPaint)
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val inside = event.x >= 0 && event.y >= 0 && event.x <= width && event.y <= height
                if (pressed != inside) {
                    pressed = inside
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val wasPressed = pressed
                pressed = false
                invalidate()
                if (wasPressed) performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                invalidate()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        isChecked = !isChecked
        onClick.onClick(this)
        return true
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = isChecked
        info.isClickable = true
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun blend(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f).roundToInt(),
            (Color.red(from) + (Color.red(to) - Color.red(from)) * f).roundToInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * f).roundToInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).roundToInt(),
        )
    }

    private fun polygon(path: Path, points: FloatArray) {
        path.reset()
        path.moveTo(points[0], points[1])
        var index = 2
        while (index + 1 < points.size) {
            path.lineTo(points[index], points[index + 1])
            index += 2
        }
        path.close()
    }
}
