package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import com.dsh.watchreader.data.preferences.readingFontName
import com.dsh.watchreader.repository.ReadingSettings
import com.dsh.watchreader.ui.settings.SettingsCardPage
import com.dsh.watchreader.ui.settings.SettingsCardSpec
import com.dsh.watchreader.ui.settings.SettingsCardText
import github.summer_moon.dsh.R

/**
 * 设置页绘制：标题、分组标签、卡片、预览与滚动模糊。
 *
 * 只读页模型和 current settings；控件创建与写回仍在 SettingsView/ViewModel。
 */
internal class SettingsCardRenderer(private val context: android.content.Context) {
    private val section = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 12f)
        typeface = Ui.LABEL_FACE
    }
    private val cardTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, Ui.T_CARD)
        typeface = Ui.TITLE_FACE
    }
    private val cardSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, Ui.T_LABEL)
        typeface = Ui.BODY_FACE
        tabularNumbers()
    }
    private val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, Ui.T_TITLE)
        typeface = Ui.TITLE_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val link = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.BODY_FACE
    }
    private val repositorySizes = floatArrayOf(12f, 11f, 10f)

    private fun TextPaint.tabularNumbers() {
        try {
            fontFeatureSettings = "tnum"
        } catch (_: Exception) {
            // 旧设备不支持字体特性时保持默认字形。
        }
    }

    fun draw(
        canvas: Canvas,
        page: SettingsCardPage,
        current: ReadingSettings,
        previewLayout: StaticLayout?,
        appVersion: String,
        scroll: Int,
        width: Int,
        height: Int,
        pressedType: Int? = null,
    ) {
        val colors = Ui.palette(context)
        val d = Ui.unit(context)
        val offset = -scroll.toFloat()
        val headerBottom = 46 * d
        canvas.drawColor(colors[Ui.C_BG])

        section.color = Ui.sectionColor(context, colors)
        heading.color = colors[Ui.C_ON_SURFACE]
        heading.textSize = Ui.sp(context, Ui.T_TITLE)
        val title = context.getString(R.string.settings)
        val titleX = (width - heading.measureText(title)) / 2f
        // 与书架/阅读菜单保持一致：标题固定在顶部，不随列表滚动。
        canvas.drawText(
            title, titleX,
            Ui.baseline(heading.ascent(), heading.descent(), 25 * d), heading,
        )
        canvas.save()
        canvas.clipRect(0f, headerBottom, width.toFloat(), height.toFloat())
        canvas.drawText(context.getString(R.string.preferences), page.pad + 4 * d, offset + page.prefLabelY, section)
        canvas.drawText(context.getString(R.string.display), page.pad + 4 * d, offset + page.showLabelY, section)
        canvas.drawText(context.getString(R.string.data_section), page.pad + 4 * d, offset + page.dataLabelY, section)

        for (spec in page.cards) {
            val top = spec.bounds.top + offset
            if (top + spec.bounds.height < headerBottom || top > height) continue
            drawCard(canvas, colors, d, spec, top, current, previewLayout, appVersion, pressedType)
        }
        canvas.restore()
        Ui.drawScrollBlur(
            canvas, 0f, headerBottom, width.toFloat(), height.toFloat(), colors[Ui.C_BG],
            scroll.toFloat(), maxOf(0f, page.contentH - height), Ui.scrollBlurEdge(context),
        )
    }

    private fun drawCard(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        spec: SettingsCardSpec,
        top: Float,
        current: ReadingSettings,
        previewLayout: StaticLayout?,
        appVersion: String,
        pressedType: Int?,
    ) {
        val type = spec.type
        val left = spec.bounds.left
        val right = spec.bounds.right
        val height = spec.bounds.height
        card.color = if (type == SettingsCardSpec.T_PREVIEW) {
            Ui.cardHighColor(context, colors)
        } else {
            // 设置卡使用统一低层表面，再叠极细描边，避免融进底色。
            Ui.cardLowColor(context, colors)
        }
        cardRect.set(left, top, right, top + height)
        Ui.drawSurface(context, canvas, cardRect, card, spec.first, spec.last)
        if (type == pressedType && isWholeRowPressable(type)) {
            card.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 28)
            Ui.drawSurface(context, canvas, cardRect, card, spec.first, spec.last)
        }
        Ui.drawSurfaceStroke(context, canvas, cardRect, colors[Ui.C_OUTLINE], spec.first, spec.last)
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, spec.first, spec.last)

        cardTitle.color = colors[Ui.C_ON_SURFACE]
        cardSub.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val (title, value) = labels(type, current, appVersion)
        val textLeft = left + 16 * d
        val textRight = when {
            type == SettingsCardSpec.T_THEME -> right - 48 * d
            // 仓库地址尽量多留宽度，右侧只给「›」留一点位置。
            type == SettingsCardSpec.T_ABOUT -> right - 30 * d
            type == SettingsCardSpec.T_FONT || type == SettingsCardSpec.T_BACKUP ||
                type == SettingsCardSpec.T_GUIDE || type == SettingsCardSpec.T_SHELF_SORT_MODE ->
                right - 38 * d
            SettingsCardSpec.isToggle(type) && !spec.stackedSwitch ->
                right - 18 * d - Ui.switchWidth(context) - 10 * d
            else -> right - 16 * d
        }
        val textW = maxOf(0f, textRight - textLeft)
        // 标准行 72dp、stackedSwitch 行 110dp、关于行 96dp 分别确定文字块中心；
        // 其余带步进/预览内容的卡片把文字固定在 72dp 标准行位置。
        val textCenter = when {
            type == SettingsCardSpec.T_ABOUT -> top + height / 2f
            spec.stackedSwitch -> top + (height - 44 * d) / 2f
            else -> top + 36 * d
        }
        val titleCenter = if (type == SettingsCardSpec.T_ABOUT) textCenter - 21 * d else textCenter - 11 * d
        val subCenter = if (type == SettingsCardSpec.T_ABOUT) textCenter else textCenter + 11 * d
        canvas.drawText(
            Ui.ellipsis(cardTitle, title, textW), textLeft,
            Ui.baseline(cardTitle.ascent(), cardTitle.descent(), titleCenter), cardTitle,
        )
        canvas.drawText(
            Ui.ellipsis(cardSub, value, textW), textLeft,
            Ui.baseline(cardSub.ascent(), cardSub.descent(), subCenter), cardSub,
        )
        if (type == SettingsCardSpec.T_ABOUT) {
            drawRepository(canvas, textLeft, textW, textCenter + 21 * d, colors)
        }

        when {
            type == SettingsCardSpec.T_PREVIEW -> drawPreview(canvas, d, previewLayout, left, top)
            type == SettingsCardSpec.T_THEME || type == SettingsCardSpec.T_FONT ||
                type == SettingsCardSpec.T_BACKUP || type == SettingsCardSpec.T_ABOUT ||
                type == SettingsCardSpec.T_GUIDE || type == SettingsCardSpec.T_SHELF_SORT_MODE -> {
                if (type == SettingsCardSpec.T_THEME) {
                    accent.color = colors[Ui.C_PRIMARY]
                    canvas.drawCircle(right - 38 * d, top + height / 2f, 6 * d, accent)
                }
                Ui.drawChevron(
                    canvas, right - 22 * d, top + height / 2f, Ui.CHEVRON_RIGHT,
                    colors[Ui.C_ON_SURFACE_VARIANT], 3.4f * d, 1.8f * d,
                )
            }
        }
        canvas.restore()
    }

    private fun labels(
        type: Int,
        current: ReadingSettings,
        appVersion: String,
    ): Pair<String, String> = when (type) {
        SettingsCardSpec.T_THEME -> context.getString(R.string.theme) to Ui.themeName(current.theme)
        SettingsCardSpec.T_TAP, SettingsCardSpec.T_CLEAN, SettingsCardSpec.T_PURE_READING,
        SettingsCardSpec.T_CROWN_REVERSE ->
            SettingsCardText.toggleTitle(type) to
                SettingsCardText.toggleSubtitle(type, current.crownDirectionReversed)
        SettingsCardSpec.T_RECENT_ON_TOP -> SettingsCardText.toggleTitle(type) to
            SettingsCardText.toggleSubtitle(
                type,
                current.crownDirectionReversed,
                current.recentOnTop,
            )
        SettingsCardSpec.T_SHELF_SORT_MODE -> SettingsCardText.shelfSortModeTitle() to
            SettingsCardText.shelfSortModeSubtitle(current.shelfSortMode)
        SettingsCardSpec.T_HAPTIC -> context.getString(R.string.haptic_feedback) to "轻触反馈"
        SettingsCardSpec.T_HAPTIC_STRENGTH -> context.getString(R.string.haptic_strength) to "${current.hapticStrength}%"
        SettingsCardSpec.T_CROWN -> context.getString(R.string.crown_sensitivity) to "${current.crownSensitivity}%"
        SettingsCardSpec.T_TOUCH -> context.getString(R.string.touch_sensitivity) to "${current.touchSensitivity}%"
        SettingsCardSpec.T_TXT_CHAPTER_LIMIT ->
            SettingsCardText.txtChapterLimitTitle() to SettingsCardText.txtChapterLimitSubtitle(current.txtChapterLimit)
        SettingsCardSpec.T_FONT -> context.getString(R.string.font) to readingFontName(current.fontFace)
        SettingsCardSpec.T_SIZE -> context.getString(R.string.font_size) to "${current.fontSize} pt"
        SettingsCardSpec.T_BRIGHT -> context.getString(R.string.brightness) to
            if (current.brightness < 0) "跟随系统" else "${current.brightness}%"
        SettingsCardSpec.T_LINE -> context.getString(R.string.line_spacing) to
            String.format("%.1f 倍", current.lineSpacing / 100f)
        SettingsCardSpec.T_PREVIEW -> "预览" to
            "字号 ${current.fontSize} pt · 行距 ${String.format("%.1f", current.lineSpacing / 100f)} 倍"
        SettingsCardSpec.T_UI -> "DPI" to "${current.dpi}"
        SettingsCardSpec.T_MODES -> "亮度模式" to "系统或三档预设"
        SettingsCardSpec.T_BACKUP -> "数据备份" to "五类全量 / 单项备份"
        SettingsCardSpec.T_GUIDE -> context.getString(R.string.guide) to "重新查看操作说明"
        SettingsCardSpec.T_ABOUT -> "Summer Read" to "v$appVersion · M3E"
        else -> "" to ""
    }

    /** 整行点击才显示按压蒙版；开关/步进等自带反馈的控件不重复高亮。 */
    private fun isWholeRowPressable(type: Int): Boolean = when (type) {
        SettingsCardSpec.T_THEME, SettingsCardSpec.T_FONT, SettingsCardSpec.T_BACKUP,
        SettingsCardSpec.T_GUIDE, SettingsCardSpec.T_ABOUT,
        SettingsCardSpec.T_SHELF_SORT_MODE -> true
        else -> false
    }

    /** 第三行：仓库地址。字号自动缩到能放下为止，仍放不下才省略尾部。 */
    private fun drawRepository(
        canvas: Canvas,
        left: Float,
        maxWidth: Float,
        centerY: Float,
        colors: IntArray,
    ) {
        link.color = colors[Ui.C_PRIMARY]
        for (size in repositorySizes) {
            link.textSize = Ui.sp(context, size)
            if (link.measureText(Links.REPOSITORY_LABEL) <= maxWidth) break
        }
        canvas.drawText(
            Ui.ellipsis(link, Links.REPOSITORY_LABEL, maxWidth), left,
            Ui.baseline(link.ascent(), link.descent(), centerY), link,
        )
    }

    private fun drawPreview(canvas: Canvas, d: Float, previewLayout: StaticLayout?, left: Float, top: Float) {
        val layout = previewLayout ?: return
        canvas.save()
        canvas.translate(left + 14 * d, top + 64 * d)
        layout.draw(canvas)
        canvas.restore()
    }
}
