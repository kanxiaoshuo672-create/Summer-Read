package com.dsh.watchreader

import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Toast
import com.dsh.watchreader.viewmodel.SettingsViewModel
import com.dsh.watchreader.viewmodel.SettingsViewModel.Step
import com.dsh.watchreader.viewmodel.SettingsViewModel.Toggle
import github.summer_moon.dsh.R
import kotlin.math.abs

/** Connected settings groups, with controls below labels on narrow watch displays. */
class SettingsView(a: MainActivity, private val onDone: Runnable) : Screen(a) {
    private class Card(val type: Int) {
        val rect = RectF()
        var minus: RectF? = null
        var plus: RectF? = null
        var test: RectF? = null
        var segments: List<RectF> = emptyList()
        var first = false
        var last = false
        var stackedSwitch = false
    }

    private val model = screenModel { SettingsViewModel(a.settings) }
    private val current get() = model.current
    private val cards = mutableListOf<Card>()
    private val section = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, 12f)
        typeface = Ui.LABEL_FACE
    }
    private val cardTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, Ui.T_CARD)
        typeface = Ui.TITLE_FACE
    }
    private val cardSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, Ui.T_LABEL)
        typeface = Ui.BODY_FACE
    }
    private val control = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, 18f)
        typeface = Ui.LABEL_FACE
    }
    private val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.headlineSize(a)
        typeface = Ui.TITLE_FACE
    }
    private val preview = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)

    private var pad = 24 * Ui.unit(a)
    private var contentH = 0f
    private var prefLabelY = 0f
    private var showLabelY = 0f
    private var dataLabelY = 0f
    private var pendingScrollRatio = -1f
    private var previewLayout: StaticLayout? = null
    private var scroll = 0
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0
    private var downTarget: Card? = null
    private var dragged = false
    private var scrolling = false
    private var touching = false
    private val touchSlop = ViewConfiguration.get(a).scaledTouchSlop

    private val appVersion = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        "未知"
    }
    private val material = SettingsMaterialControls(this, a)
    private var childDownX = 0f
    private var childDownY = 0f
    private var childDrag = false

    internal constructor(a: MainActivity, done: Runnable, ratio: Float) : this(a, done) {
        pendingScrollRatio = ratio
    }

    internal fun scrollRatio(): Float {
        val max = maxScroll()
        return if (max > 0) scroll / max.toFloat() else 0f
    }

    private fun recreate() {
        act.setScreen(SettingsView(act, onDone, scrollRatio()))
    }

    private fun isStep(type: Int): Boolean = when (type) {
        T_SIZE, T_BRIGHT, T_LINE, T_UI, T_HAPTIC_STRENGTH, T_CROWN, T_TOUCH -> true
        else -> false
    }

    private fun isToggle(type: Int): Boolean = when (type) {
        T_TAP, T_CLEAN, T_HAPTIC, T_CROWN_REVERSE -> true
        else -> false
    }

    private fun isChecked(type: Int): Boolean = when (type) {
        T_TAP -> current.tapToPage
        T_CLEAN -> current.cleanText
        T_HAPTIC -> current.hapticsEnabled
        T_CROWN_REVERSE -> current.crownDirectionReversed
        else -> false
    }

    private fun segmentColumns(cardW: Float, d: Float): Int {
        // Allow for the selected checkmark, label and horizontal button padding.
        return if (cardW - 28 * d >= 2 * 64 * d + 8 * d) 2 else 1
    }

    private fun needsStackedSwitch(cardW: Float, d: Float) =
        cardW - 28 * d - Ui.switchWidth(act) - 10 * d < 76 * d

    private fun addGroupRow(
        type: Int, top: Float, cardH: Float, cardW: Float, d: Float,
        first: Boolean = false, last: Boolean = false,
    ) {
        val item = Card(type)
        item.rect.set(pad, top, pad + cardW, top + cardH)
        item.first = first
        item.last = last
        val left = pad + 14 * d
        val right = pad + cardW - 14 * d
        if (isStep(type)) {
            val middle = (left + right) / 2f
            if (type == T_HAPTIC_STRENGTH) {
                item.test = RectF(left, top + 58 * d, right, top + 92 * d)
                item.minus = RectF(left, top + 98 * d, middle - 3 * d, top + 140 * d)
                item.plus = RectF(middle + 3 * d, top + 98 * d, right, top + 140 * d)
            } else {
                item.minus = RectF(left, top + 62 * d, middle - 3 * d, top + 104 * d)
                item.plus = RectF(middle + 3 * d, top + 62 * d, right, top + 104 * d)
            }
        } else if (type == T_MODES) {
            val gap = 6 * d
            val columns = segmentColumns(cardW, d)
            val segmentWidth = (right - left - (columns - 1) * gap) / columns
            item.segments = List(MODE_LABELS.size) { index ->
                val x = left + (index % columns) * (segmentWidth + gap)
                val y = top + (62 + (index / columns) * 48) * d
                RectF(x, y, x + segmentWidth, y + 42 * d)
            }
        }
        item.stackedSwitch = isToggle(type) && needsStackedSwitch(cardW, d)
        cards.add(item)
    }

    private fun preparePreview(width: Int): StaticLayout {
        preview.textSize = Ui.sp(act, current.fontSize.toFloat())
        preview.typeface = Ui.readingFace(act)
        preview.color = Ui.palette(act)[Ui.C_ON_SURFACE]
        return StaticLayout.Builder.obtain(PREVIEW_TEXT, 0, PREVIEW_TEXT.length, preview, width)
            .setLineSpacing(0f, maxOf(1.1f, current.lineSpacing / 100f))
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .build()
    }

    private fun buildCards() {
        cards.clear()
        val w = width
        if (w <= 0) return
        val d = Ui.unit(act)
        // Keep active content clear of the edge-back zones and the circular rim.
        pad = maxOf(w * .10f, 12 * d)
        val cardW = w - 2 * pad
        val headerH = 50 * d
        val rowH = 72 * d
        val stepH = 116 * d
        val hapticH = 148 * d
        val toggleH = if (needsStackedSwitch(cardW, d)) 110 * d else rowH
        val columns = segmentColumns(cardW, d)
        val modesH = (116 + 48 * (4 / columns - 1)) * d
        val layout = preparePreview(maxOf(1, (cardW - 28 * d).toInt()))
        previewLayout = layout
        val previewH = 64 * d + layout.height + 16 * d
        var y = 20 * d + headerH

        fun row(
            type: Int, rowHeight: Float, first: Boolean = false, last: Boolean = false,
            gapBelow: Float = 0f,
        ) {
            addGroupRow(type, y, rowHeight, cardW, d, first, last)
            y += rowHeight + gapBelow
        }

        prefLabelY = y + 11 * d
        y += 22 * d
        row(T_THEME, rowH, first = true)
        row(T_TAP, toggleH)
        row(T_CLEAN, toggleH)
        row(T_HAPTIC, toggleH)
        row(T_HAPTIC_STRENGTH, hapticH)
        row(T_CROWN, stepH)
        row(T_CROWN_REVERSE, toggleH)
        row(T_TOUCH, stepH)
        row(T_FONT, rowH, last = true, gapBelow = 18 * d)

        showLabelY = y + 11 * d
        y += 22 * d
        row(T_SIZE, stepH, first = true)
        row(T_BRIGHT, stepH)
        row(T_LINE, stepH)
        row(T_PREVIEW, previewH)
        row(T_UI, stepH)
        row(T_MODES, modesH, last = true, gapBelow = 18 * d)

        dataLabelY = y + 11 * d
        y += 22 * d
        row(T_BACKUP, rowH, first = true)
        row(T_GUIDE, rowH)
        row(T_ABOUT, rowH, last = true, gapBelow = 12 * d)
        row(T_BACK, 48 * d, first = true, last = true)
        // The final row can rest across the widest part of the round display.
        contentH = y + maxOf(0f, (height - 48 * d) / 2f)
        if (pendingScrollRatio >= 0f) {
            scroll = (pendingScrollRatio.coerceIn(0f, 1f) * maxScroll()).toInt()
            pendingScrollRatio = -1f
        } else {
            scroll = scroll.coerceIn(0, maxScroll())
        }
        buildMaterialControls(d)
    }

    private fun buildMaterialControls(d: Float) {
        val controls = material
        controls.clear()
        for (item in cards) {
            val type = item.type
            when {
                type == T_BACK -> controls.button(item.rect, "返回", "返回", true, 16f, onDone)
                isStep(type) -> {
                    controls.button(checkNotNull(item.minus), "−", "减少", false, 18f) { step(type, -1) }
                    controls.button(checkNotNull(item.plus), "+", "增加", false, 18f) { step(type, 1) }
                    item.test?.let { bounds ->
                        controls.button(bounds, "测试震动", "测试震动", false, 11f) {
                            if (Haptics.available(act)) Haptics.test(act)
                            else Toast.makeText(act, "此设备不支持震动", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                type == T_MODES -> {
                    val brightness = current.brightness
                    for ((index, bounds) in item.segments.withIndex()) {
                        val label = MODE_LABELS[index]
                        controls.button(bounds, label, label, brightness == MODES[index], Ui.T_LABEL) {
                            model.setBrightness(MODES[index])
                            act.applyBrightness()
                            Haptics.tick(act)
                            buildMaterialControls(Ui.unit(act))
                            invalidate()
                        }
                    }
                }
                isToggle(type) -> {
                    val label = when (type) {
                        T_TAP -> "点按翻页"
                        T_CLEAN -> "排版净化"
                        T_HAPTIC -> act.getString(R.string.haptic_feedback)
                        else -> "反转表冠方向"
                    }
                    val x = item.rect.right - 14 * d
                    val y = if (item.stackedSwitch) item.rect.top + 82 * d else item.rect.centerY()
                    val h = maxOf(Ui.switchHeight(act), 44 * d)
                    controls.toggle(
                        RectF(x - Ui.switchWidth(act), y - h / 2, x, y + h / 2),
                        label, isChecked(type),
                    ) { handle(type) }
                }
            }
        }
        controls.scrollTo(scroll)
    }

    private fun maxScroll() = maxOf(0f, contentH - height).toInt()

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        buildCards()
    }

    protected override fun onDraw(c: Canvas) {
        val t = Ui.palette(act)
        c.drawColor(t[0])
        val d = Ui.unit(act)
        val off = -scroll.toFloat()

        section.color = Ui.sectionColor(act, t)
        heading.color = t[Ui.C_ON_SURFACE]
        val title = act.getString(R.string.settings)
        val titleX = (width - heading.measureText(title)) / 2f
        c.drawText(title, titleX, off + 44 * d, heading)
        c.drawText(act.getString(R.string.preferences), pad + 4 * d, off + prefLabelY, section)
        c.drawText(act.getString(R.string.display), pad + 4 * d, off + showLabelY, section)
        c.drawText(act.getString(R.string.data_section), pad + 4 * d, off + dataLabelY, section)

        for (item in cards) {
            val top = item.rect.top + off
            if (top + item.rect.height() < 0 || top > height) continue
            drawCard(c, t, d, item, top)
        }
        Ui.drawScrollBlur(
            c, 0f, 0f, width.toFloat(), height.toFloat(), t[0],
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(act),
        )
    }

    private fun drawCard(c: Canvas, t: IntArray, d: Float, item: Card, top: Float) {
        val type = item.type
        val left = item.rect.left
        val right = item.rect.right
        val h = item.rect.height()
        card.color = if (type == T_PREVIEW) Ui.cardHighColor(act, t) else Ui.cardColor(act, t)
        Ui.drawSurface(act, c, RectF(left, top, right, top + h), card, item.first, item.last)
        if (!item.last) {
            Ui.drawDivider(
                act, c, left + 14 * d, top + h - maxOf(1f, 0.5f * d) / 2f,
                right - 14 * d, Ui.withAlpha(t[Ui.C_OUTLINE], 55),
            )
        }
        c.save()
        c.clipRect(left, top, right, top + h)

        cardTitle.color = t[Ui.C_ON_SURFACE]
        cardSub.color = t[Ui.C_ON_SURFACE_VARIANT]
        val (title, value) = when (type) {
            T_THEME -> act.getString(R.string.theme) to Ui.themeName(current.theme)
            T_TAP -> "点按翻页" to "上下半屏翻页"
            T_CLEAN -> "排版净化" to "缩进与空行"
            T_HAPTIC -> act.getString(R.string.haptic_feedback) to "轻触反馈"
            T_HAPTIC_STRENGTH -> act.getString(R.string.haptic_strength) to "${current.hapticStrength}%"
            T_CROWN -> act.getString(R.string.crown_sensitivity) to "${current.crownSensitivity}%"
            T_CROWN_REVERSE -> "反转表冠方向" to if (current.crownDirectionReversed) "已开启" else "已关闭"
            T_TOUCH -> act.getString(R.string.touch_sensitivity) to "${current.touchSensitivity}%"
            T_FONT -> act.getString(R.string.font) to Prefs.fontName(current.fontFace)
            T_SIZE -> act.getString(R.string.font_size) to "${current.fontSize} pt"
            T_BRIGHT -> act.getString(R.string.brightness) to
                if (current.brightness < 0) "跟随系统" else "${current.brightness}%"
            T_LINE -> act.getString(R.string.line_spacing) to String.format("%.1f 倍", current.lineSpacing / 100f)
            T_PREVIEW -> "预览" to "字号 ${current.fontSize} · 行距 ${String.format("%.1f", current.lineSpacing / 100f)}"
            T_UI -> "DPI" to "${current.dpi} dpi"
            T_MODES -> {
                val brightness = current.brightness
                "亮度模式" to if (brightness < 0) "跟随系统" else "当前 $brightness%"
            }
            T_BACKUP -> "数据备份" to "进度与时长 JSON"
            T_GUIDE -> act.getString(R.string.guide) to "重新查看操作说明"
            T_ABOUT -> "Summer Read" to "v$appVersion · M3E"
            else -> {
                c.restore()
                return
            }
        }
        val textLeft = left + 16 * d
        val textRight = when {
            type == T_THEME -> right - 48 * d
            type == T_FONT || type == T_BACKUP || type == T_ABOUT || type == T_GUIDE -> right - 38 * d
            isToggle(type) && !item.stackedSwitch -> right - 18 * d - Ui.switchWidth(act) - 10 * d
            else -> right - 16 * d
        }
        val textW = maxOf(0f, textRight - textLeft)
        c.drawText(Ui.ellipsis(cardTitle, title, textW), textLeft, top + 28 * d, cardTitle)
        c.drawText(Ui.ellipsis(cardSub, value, textW), textLeft, top + 50 * d, cardSub)

        when {
            type == T_PREVIEW -> drawPreview(c, d, left, top)
            type == T_THEME || type == T_FONT || type == T_BACKUP || type == T_ABOUT || type == T_GUIDE -> {
                if (type == T_THEME) {
                    accent.color = t[Ui.C_PRIMARY]
                    c.drawCircle(right - 38 * d, top + h / 2f, 6 * d, accent)
                }
                control.color = t[Ui.C_ON_SURFACE_VARIANT]
                control.textSize = Ui.sp(act, 16f)
                c.drawText("›", right - 22 * d, top + h / 2f + 5 * d, control)
                control.textSize = Ui.sp(act, 18f)
            }
        }
        c.restore()
    }

    private fun drawPreview(c: Canvas, d: Float, left: Float, top: Float) {
        val layout = previewLayout ?: return
        c.save()
        c.translate(left + 14 * d, top + 64 * d)
        layout.draw(c)
        c.restore()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                childDownX = event.x
                childDownY = event.y
                childDrag = false
                downScroll = scroll
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - childDownY
                if (abs(dy) > touchSlop && abs(dy) >= abs(event.x - childDownX)) {
                    childDrag = true
                    moveScroll(downScroll - dy * current.touchGain)
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    private fun moveScroll(position: Float) {
        scroll = Math.round(position.coerceIn(0f, maxScroll().toFloat()))
        material.scrollTo(scroll)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (childDrag) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                moveScroll(downScroll - (event.y - childDownY) * current.touchGain)
            } else {
                childDrag = false
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downScroll = scroll
                downTarget = targetAt(downX, downY + scroll)
                dragged = false
                scrolling = false
                touching = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touching) return true
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragged = true
                    scrolling = abs(dy) >= abs(dx)
                }
                if (scrolling) moveScroll(downScroll - dy * current.touchGain)
            }
            MotionEvent.ACTION_UP -> {
                if (!touching) return true
                touching = false
                val target = downTarget
                if (!dragged && abs(event.x - downX) <= touchSlop && abs(event.y - downY) <= touchSlop &&
                    target != null && target === targetAt(event.x, event.y + scroll)
                ) {
                    handle(target.type)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                downTarget = null
                touching = false
                dragged = true
            }
        }
        return true
    }

    private fun targetAt(x: Float, y: Float): Card? = cards.firstOrNull { it.rect.contains(x, y) }

    private fun handle(type: Int) {
        when (type) {
            T_THEME -> {
                Haptics.click(act)
                model.cycleTheme()
                act.applyThemeBackground()
                recreate()
            }
            T_TAP, T_CLEAN, T_HAPTIC, T_CROWN_REVERSE -> {
                val toggle = when (type) {
                    T_TAP -> Toggle.TAP
                    T_CLEAN -> Toggle.CLEAN
                    T_HAPTIC -> Toggle.HAPTICS
                    else -> Toggle.REVERSE_CROWN
                }
                val enabled = model.toggle(toggle)
                if (type != T_HAPTIC) Haptics.tick(act)
                else if (enabled) Haptics.click(act)
                buildMaterialControls(Ui.unit(act))
                invalidate()
            }
            T_FONT -> {
                model.cycleFont()
                Haptics.tick(act)
                buildCards()
                invalidate()
            }
            T_BACK -> onDone.run()
            T_BACKUP -> act.setScreen(BackupView(act, Runnable { recreate() }))
            T_GUIDE -> act.setScreen(OnboardingView(act, Runnable { recreate() }))
            T_ABOUT -> Toast.makeText(act, "Summer Read v$appVersion · ${act.packageName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun step(type: Int, dir: Int) {
        val setting = when (type) {
            T_SIZE -> Step.FONT_SIZE
            T_BRIGHT -> Step.BRIGHTNESS
            T_LINE -> Step.LINE_SPACING
            T_UI -> Step.DPI
            T_HAPTIC_STRENGTH -> Step.HAPTIC_STRENGTH
            T_CROWN -> Step.CROWN
            T_TOUCH -> Step.TOUCH
            else -> return
        }
        model.step(setting, dir)
        if (setting == Step.DPI) {
            recreate()
            return
        }
        if (setting == Step.BRIGHTNESS) act.applyBrightness()
        Haptics.tick(act)
        when (setting) {
            Step.FONT_SIZE, Step.LINE_SPACING -> buildCards()
            Step.BRIGHTNESS -> buildMaterialControls(Ui.unit(act))
            else -> Unit
        }
        invalidate()
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var value = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        val step = Ui.dp(act, current.crownScrollDp(value))
        moveScroll(scroll - step)
        return true
    }

    override fun onBack(): Boolean {
        onDone.run()
        return true
    }

    private companion object {
        const val T_THEME = 0
        const val T_TAP = 1
        const val T_CLEAN = 2
        const val T_FONT = 3
        const val T_SIZE = 4
        const val T_BRIGHT = 5
        const val T_LINE = 6
        const val T_UI = 7
        const val T_MODES = 8
        const val T_BACK = 9
        const val T_BACKUP = 11
        const val T_ABOUT = 12
        const val T_PREVIEW = 13
        const val T_HAPTIC = 14
        const val T_HAPTIC_STRENGTH = 15
        const val T_GUIDE = 16
        const val T_CROWN = 17
        const val T_TOUCH = 18
        const val T_CROWN_REVERSE = 19
        const val PREVIEW_TEXT = "春江潮水连海平\n海上明月共潮生\n滟滟随波千万里"
        val MODES = intArrayOf(-1, 30, 70, 100)
        val MODE_LABELS = arrayOf("系统", "30%", "70%", "100%")
    }
}
