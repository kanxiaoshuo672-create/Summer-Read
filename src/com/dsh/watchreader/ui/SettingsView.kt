package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Toast
import com.dsh.watchreader.ui.settings.SettingsCardBuilder
import com.dsh.watchreader.ui.settings.SettingsCardLayout
import com.dsh.watchreader.ui.settings.SettingsCardPage
import com.dsh.watchreader.ui.settings.SettingsCardSpec
import com.dsh.watchreader.ui.settings.SettingsCardText
import com.dsh.watchreader.viewmodel.SettingsViewModel.Step
import com.dsh.watchreader.viewmodel.SettingsViewModel.Toggle
import github.summer_moon.dsh.R

/** 设置页：ViewModel 绑定、Material 控件创建和设置写回；几何/绘制/触摸已分离。 */
internal class SettingsView(host: ScreenHost, private val onDone: Runnable) : Screen(host) {
    private val model = screenModel { host.settingsModel() }
    private val current get() = model.current
    private var page = SettingsCardPage(emptyList(), 0f, 0f, 0f, 0f, 0f)
    private var previewLayout: StaticLayout? = null
    private var scroll = 0
    private var pressedType: Int? = null
    private var pendingScrollRatio = -1f
    /** 几何变化后控件需要重建；用 post 保证不在 layout 里 addView。 */
    private var controlsStale = true

    private val appVersion: String = try {
        host.appVersion()
    } catch (_: PackageManager.NameNotFoundException) {
        "未知"
    }
    private val material = SettingsMaterialControls(this, host)
    private val renderer = SettingsCardRenderer(host.appContext)
    private val preview = TextPaint()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    internal constructor(host: ScreenHost, done: Runnable, ratio: Float) : this(host, done) {
        pendingScrollRatio = ratio
    }

    private val touch = SettingsTouchController(object : SettingsTouchController.Host {
        override fun touchSlop() = this@SettingsView.touchSlop
        override fun touchGain() = current.touchGain
        override fun scroll() = this@SettingsView.scroll
        override fun setScroll(value: Int) { this@SettingsView.scroll = value }
        override fun maxScroll() = this@SettingsView.maxScroll()
        override fun targetAt(x: Float, y: Float): Int? {
            if (y < settingsHeaderBottom()) return null
            return page.cards.firstOrNull { it.bounds.contains(x, y + this@SettingsView.scroll) }?.type
        }
        override fun onScrollChanged() {
            material.scrollTo(this@SettingsView.scroll)
        }
        override fun onPressedChanged(type: Int?) {
            if (pressedType == type) return
            pressedType = type
            invalidate()
        }
        override fun onCardTap(type: Int) = handle(type)
        override fun invalidate() = this@SettingsView.invalidate()
    })

    internal fun scrollRatio(): Float {
        val max = maxScroll()
        return if (max > 0) scroll / max.toFloat() else 0f
    }

    private fun recreate() {
        host.setScreen(SettingsView(host, onDone, scrollRatio()))
    }

    private fun isStep(type: Int): Boolean = SettingsCardSpec.isStep(type)

    private fun isToggle(type: Int): Boolean = SettingsCardSpec.isToggle(type)

    private fun isChecked(type: Int): Boolean = when (type) {
        T_TAP -> current.tapToPage
        T_CLEAN -> current.cleanText
        T_PURE_READING -> current.pureReading
        T_RECENT_ON_TOP -> current.recentOnTop
        T_HAPTIC -> current.hapticsEnabled
        T_CROWN_REVERSE -> current.crownDirectionReversed
        else -> false
    }

    private fun preparePreview(width: Int): StaticLayout {
        preview.textSize = Ui.sp(context, current.fontSize.toFloat())
        preview.typeface = Ui.readingFace(context)
        preview.color = Ui.palette(context)[Ui.C_ON_SURFACE]
        return StaticLayout.Builder.obtain(PREVIEW_TEXT, 0, PREVIEW_TEXT.length, preview, width)
            .setLineSpacing(0f, maxOf(1.1f, current.lineSpacing / 100f))
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .build()
    }

    private fun buildCards() {
        val w = width
        if (w <= 0) return
        val d = Ui.unit(context)
        val cardW = SettingsCardBuilder.cardWidth(w, d)
        val layout = preparePreview(maxOf(1, (cardW - 28 * d).toInt()))
        previewLayout = layout
        page = SettingsCardBuilder.build(w, height, d, Ui.switchWidth(context), layout.height.toFloat())
        if (pendingScrollRatio >= 0f) {
            scroll = (pendingScrollRatio.coerceIn(0f, 1f) * maxScroll()).toInt()
            pendingScrollRatio = -1f
        } else {
            scroll = scroll.coerceIn(0, maxScroll())
        }
    }

    /**
     * 控件必须等 layout 结束再挂上去：在 onSizeChanged 里 addView 会让新控件参与不了
     * 这一轮测量，出现“卡片和文字在、按钮不在”、点一次才回来的现象。
     */
    private fun scheduleControls() {
        controlsStale = true
        if (width <= 0 || height <= 0) return
        post {
            if (!controlsStale || width <= 0 || height <= 0) return@post
            rebuildControls()
        }
    }

    private fun rebuildControls() {
        controlsStale = false
        buildMaterialControls(Ui.unit(context))
        invalidate()
    }

    private fun buildMaterialControls(d: Float) {
        val controls = material
        controls.clear()
        for (spec in page.cards) {
            val type = spec.type
            when {
                type == T_BACK -> controls.button(type, 0, spec.bounds.toRectF(), "返回", "返回", true, 16f, onDone)
                isStep(type) -> {
                    controls.button(type, 0, checkNotNull(spec.minus).toRectF(), "−", "减少", false, 18f) { step(type, -1) }
                    controls.button(type, 1, checkNotNull(spec.plus).toRectF(), "+", "增加", false, 18f) { step(type, 1) }
                    spec.test?.let { bounds ->
                        controls.button(type, 2, bounds.toRectF(), "测试震动", "测试震动", false, 11f) {
                            if (Haptics.available(context)) Haptics.test(context)
                            else Toast.makeText(context, "此设备不支持震动", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                type == T_MODES -> {
                    val brightness = current.brightness
                    for ((index, bounds) in spec.segments.withIndex()) {
                        val label = MODE_LABELS[index]
                        controls.button(type, index, bounds.toRectF(), label, label, brightness == MODES[index], Ui.T_LABEL) {
                            model.setBrightness(MODES[index])
                            host.applyBrightness()
                            Haptics.tick(context)
                            controls.setSelected(T_MODES, index)
                            invalidate()
                        }
                    }
                }
                isToggle(type) -> {
                    val label = if (type == T_HAPTIC) {
                        context.getString(R.string.haptic_feedback)
                    } else {
                        SettingsCardText.toggleTitle(type)
                    }
                    val y = if (spec.stackedSwitch) spec.bounds.top + 82 * d else spec.bounds.centerY
                    // 与阅读菜单共用同一套开关几何（52×44，右侧 14 留白）。
                    val bounds = M3eControls.switchBounds(host, spec.bounds.right, y, d)
                    controls.toggle(type, bounds, label, isChecked(type)) { handle(type) }
                }
            }
        }
        controls.scrollTo(scroll)
    }

    private fun maxScroll() = maxOf(0f, page.contentH - height).toInt()

    private fun settingsHeaderBottom(): Float = 46 * Ui.unit(context)

    protected override fun dispatchDraw(canvas: Canvas) {
        val top = settingsHeaderBottom()
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), height.toFloat())
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    /**
     * 字号/行距只影响预览卡高度：重算卡片几何并平移现有 Material 控件，
     * 不调用 clear()/rebuildControls()，因此按钮按压态和子控件层不会被销毁。
     */
    private fun refreshTypography() {
        val w = width
        if (w <= 0 || height <= 0) {
            buildCards()
            return
        }
        val d = Ui.unit(context)
        val cardW = SettingsCardBuilder.cardWidth(w, d)
        val layout = preparePreview(maxOf(1, (cardW - 28 * d).toInt()))
        previewLayout = layout
        page = SettingsCardBuilder.build(w, height, d, Ui.switchWidth(context), layout.height.toFloat())
        scroll = scroll.coerceIn(0, maxScroll())
        if (!material.reposition(page, d)) rebuildControls() else {
            material.scrollTo(scroll)
            invalidate()
        }
    }

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        buildCards()
        scheduleControls()
    }

    override fun onShown() {
        scheduleControls()
    }

    protected override fun onDraw(c: Canvas) {
        renderer.draw(c, page, current, previewLayout, appVersion, scroll, width, height, pressedType)
    }

    private fun SettingsCardLayout.Bounds.toRectF(): RectF = RectF(left, top, right, bottom)

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (touch.intercept(event.toSettingsTouch())) return true
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        touch.touch(event.toSettingsTouch())
        return true
    }

    private fun MotionEvent.toSettingsTouch(): SettingsTouchController.Touch {
        val action = when (actionMasked) {
            MotionEvent.ACTION_DOWN -> SettingsTouchController.Action.DOWN
            MotionEvent.ACTION_MOVE -> SettingsTouchController.Action.MOVE
            MotionEvent.ACTION_UP -> SettingsTouchController.Action.UP
            MotionEvent.ACTION_CANCEL -> SettingsTouchController.Action.CANCEL
            else -> SettingsTouchController.Action.OTHER
        }
        return SettingsTouchController.Touch(action, x, y)
    }

    private fun handle(type: Int) {
        when (type) {
            T_THEME -> {
                Haptics.click(context)
                model.cycleTheme()
                host.applyThemeBackground()
                recreate()
            }
            T_TAP, T_CLEAN, T_PURE_READING, T_RECENT_ON_TOP, T_HAPTIC, T_CROWN_REVERSE -> {
                val toggle = when (type) {
                    T_TAP -> Toggle.TAP
                    T_CLEAN -> Toggle.CLEAN
                    T_PURE_READING -> Toggle.PURE_READING
                    T_RECENT_ON_TOP -> Toggle.RECENT_ON_TOP
                    T_HAPTIC -> Toggle.HAPTICS
                    else -> Toggle.REVERSE_CROWN
                }
                val enabled = model.toggle(toggle)
                if (type != T_HAPTIC) Haptics.tick(context)
                else if (enabled) Haptics.click(context)
                // 只同步开关状态并重绘文案，避免每次点按都重建整页 Material 控件。
                material.setToggleChecked(type, enabled)
                invalidate()
            }
            T_SHELF_SORT_MODE -> {
                Haptics.click(context)
                model.cycleShelfSortMode()
                invalidate()
            }
            T_FONT -> {
                model.cycleFont()
                Haptics.tick(context)
                refreshTypography()
            }
            T_BACK -> onDone.run()
            T_BACKUP -> host.setScreen(BackupView(host, Runnable { recreate() }))
            T_GUIDE -> host.setScreen(OnboardingView(host, Runnable { recreate() }, revisit = true))
            T_ABOUT -> openRepository()
        }
    }

    /**
     * 设置页「Summer Read」卡片：点按直接打开 GitHub 仓库。
     * 手表没有浏览器时退回 Toast 显示地址，至少能手动抄走。
     */
    private fun openRepository() {
        Haptics.click(context)
        try {
            host.openUrl(Links.REPOSITORY_URL)
        } catch (_: Exception) {
            Toast.makeText(context, Links.REPOSITORY_URL, Toast.LENGTH_LONG).show()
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
            T_TXT_CHAPTER_LIMIT -> Step.TXT_CHAPTER_LIMIT
            else -> return
        }
        model.step(setting, dir)
        if (setting == Step.DPI) {
            recreate()
            return
        }
        if (setting == Step.BRIGHTNESS) host.applyBrightness()
        Haptics.tick(context)
        when (setting) {
            Step.FONT_SIZE, Step.LINE_SPACING -> refreshTypography()
            Step.BRIGHTNESS -> material.setSelected(T_MODES, MODES.indexOf(current.brightness))
            else -> Unit
        }
        invalidate()
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
        material.scrollTo(scroll)
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var value = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        val step = Ui.dp(context, crownScroll.stepDp(current.crownScrollDp(value), e.eventTime))
        scroll = (scroll - step).coerceIn(0f, maxScroll().toFloat()).toInt()
        material.scrollTo(scroll)
        invalidate()
        return true
    }

    override fun onBack(): Boolean {
        onDone.run()
        return true
    }

    private companion object {
        const val T_THEME = SettingsCardSpec.T_THEME
        const val T_TAP = SettingsCardSpec.T_TAP
        const val T_CLEAN = SettingsCardSpec.T_CLEAN
        const val T_PURE_READING = SettingsCardSpec.T_PURE_READING
        const val T_RECENT_ON_TOP = SettingsCardSpec.T_RECENT_ON_TOP
        const val T_SHELF_SORT_MODE = SettingsCardSpec.T_SHELF_SORT_MODE
        const val T_FONT = SettingsCardSpec.T_FONT
        const val T_SIZE = SettingsCardSpec.T_SIZE
        const val T_BRIGHT = SettingsCardSpec.T_BRIGHT
        const val T_LINE = SettingsCardSpec.T_LINE
        const val T_UI = SettingsCardSpec.T_UI
        const val T_MODES = SettingsCardSpec.T_MODES
        const val T_BACK = SettingsCardSpec.T_BACK
        const val T_BACKUP = SettingsCardSpec.T_BACKUP
        const val T_ABOUT = SettingsCardSpec.T_ABOUT
        const val T_PREVIEW = SettingsCardSpec.T_PREVIEW
        const val T_HAPTIC = SettingsCardSpec.T_HAPTIC
        const val T_HAPTIC_STRENGTH = SettingsCardSpec.T_HAPTIC_STRENGTH
        const val T_GUIDE = SettingsCardSpec.T_GUIDE
        const val T_CROWN = SettingsCardSpec.T_CROWN
        const val T_TOUCH = SettingsCardSpec.T_TOUCH
        const val T_CROWN_REVERSE = SettingsCardSpec.T_CROWN_REVERSE
        const val T_TXT_CHAPTER_LIMIT = SettingsCardSpec.T_TXT_CHAPTER_LIMIT
        const val PREVIEW_TEXT = "春江潮水连海平\n海上明月共潮生\n滟滟随波千万里"
        val MODES = intArrayOf(-1, 30, 70, 100)
        val MODE_LABELS = arrayOf("系统", "30%", "70%", "100%")
    }
}
