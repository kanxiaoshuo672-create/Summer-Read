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
    }
    private val control = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 18f)
        typeface = Ui.LABEL_FACE
    }
    private val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.headlineSize(context)
        typeface = Ui.TITLE_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val link = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.BODY_FACE
    }
    private val repositorySizes = floatArrayOf(12f, 11f, 10f, 9f, 8f)

    fun draw(
        canvas: Canvas,
        page: SettingsCardPage,
        current: ReadingSettings,
        previewLayout: StaticLayout?,
        appVersion: String,
        scroll: Int,
        width: Int,
        height: Int,
    ) {
        val colors = Ui.palette(context)
        val d = Ui.unit(context)
        val offset = -scroll.toFloat()
        canvas.drawColor(colors[0])

        section.color = Ui.sectionColor(context, colors)
        heading.color = colors[Ui.C_ON_SURFACE]
        val title = context.getString(R.string.settings)
        val titleX = (width - heading.measureText(title)) / 2f
        canvas.drawText(title, titleX, offset + 44 * d, heading)
        canvas.drawText(context.getString(R.string.preferences), page.pad + 4 * d, offset + page.prefLabelY, section)
        canvas.drawText(context.getString(R.string.display), page.pad + 4 * d, offset + page.showLabelY, section)
        canvas.drawText(context.getString(R.string.data_section), page.pad + 4 * d, offset + page.dataLabelY, section)

        for (spec in page.cards) {
            val top = spec.bounds.top + offset
            if (top + spec.bounds.height < 0 || top > height) continue
            drawCard(canvas, colors, d, spec, top, current, previewLayout, appVersion)
        }
        Ui.drawScrollBlur(
            canvas, 0f, 0f, width.toFloat(), height.toFloat(), colors[0],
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
    ) {
        val type = spec.type
        val left = spec.bounds.left
        val right = spec.bounds.right
        val height = spec.bounds.height
        card.color = if (type == SettingsCardSpec.T_PREVIEW) {
            Ui.cardHighColor(context, colors)
        } else {
            colors[Ui.C_SURFACE_LOW]
        }
        cardRect.set(left, top, right, top + height)
        Ui.drawSurface(context, canvas, cardRect, card, spec.first, spec.last)
        if (!spec.last) {
            Ui.drawDivider(
                context, canvas, left + 14 * d, top + height - maxOf(1f, 0.5f * d) / 2f,
                right - 14 * d, Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_FAINT),
            )
        }
        canvas.save()
        canvas.clipRect(left, top, right, top + height)

        cardTitle.color = colors[Ui.C_ON_SURFACE]
        cardSub.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val (title, value) = labels(type, current, appVersion)
        val textLeft = left + 16 * d
        val textRight = when {
            type == SettingsCardSpec.T_THEME -> right - 48 * d
            // 仓库地址尽量多留宽度，右侧只给「›」留一点位置。
            type == SettingsCardSpec.T_ABOUT -> right - 30 * d
            type == SettingsCardSpec.T_FONT || type == SettingsCardSpec.T_BACKUP ||
                type == SettingsCardSpec.T_GUIDE -> right - 38 * d
            SettingsCardSpec.isToggle(type) && !spec.stackedSwitch ->
                right - 18 * d - Ui.switchWidth(context) - 10 * d
            else -> right - 16 * d
        }
        val textW = maxOf(0f, textRight - textLeft)
        canvas.drawText(Ui.ellipsis(cardTitle, title, textW), textLeft, top + 28 * d, cardTitle)
        canvas.drawText(Ui.ellipsis(cardSub, value, textW), textLeft, top + 50 * d, cardSub)
        if (type == SettingsCardSpec.T_ABOUT) {
            drawRepository(canvas, d, textLeft, textW, top, colors)
        }

        when {
            type == SettingsCardSpec.T_PREVIEW -> drawPreview(canvas, d, previewLayout, left, top)
            type == SettingsCardSpec.T_THEME || type == SettingsCardSpec.T_FONT ||
                type == SettingsCardSpec.T_BACKUP || type == SettingsCardSpec.T_ABOUT ||
                type == SettingsCardSpec.T_GUIDE -> {
                if (type == SettingsCardSpec.T_THEME) {
                    accent.color = colors[Ui.C_PRIMARY]
                    canvas.drawCircle(right - 38 * d, top + height / 2f, 6 * d, accent)
                }
                control.color = colors[Ui.C_ON_SURFACE_VARIANT]
                control.textSize = Ui.sp(context, 16f)
                canvas.drawText("›", right - 22 * d, top + height / 2f + 5 * d, control)
                control.textSize = Ui.sp(context, 18f)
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
            "字号 ${current.fontSize} · 行距 ${String.format("%.1f", current.lineSpacing / 100f)}"
        SettingsCardSpec.T_UI -> "DPI" to "${current.dpi} dpi"
        SettingsCardSpec.T_MODES -> "亮度模式" to
            if (current.brightness < 0) "跟随系统" else "当前 ${current.brightness}%"
        SettingsCardSpec.T_BACKUP -> "数据备份" to "五类全量 / 单项备份"
        SettingsCardSpec.T_GUIDE -> context.getString(R.string.guide) to "重新查看操作说明"
        SettingsCardSpec.T_ABOUT -> "Summer Read" to "v$appVersion · M3E"
        else -> "" to ""
    }

    /** 第三行：仓库地址。字号自动缩到能放下为止，仍放不下才省略尾部。 */
    private fun drawRepository(
        canvas: Canvas,
        d: Float,
        left: Float,
        maxWidth: Float,
        top: Float,
        colors: IntArray,
    ) {
        link.color = colors[Ui.C_PRIMARY]
        for (size in repositorySizes) {
            link.textSize = Ui.sp(context, size)
            if (link.measureText(Links.REPOSITORY_LABEL) <= maxWidth) break
        }
        canvas.drawText(Ui.ellipsis(link, Links.REPOSITORY_LABEL, maxWidth), left, top + 70 * d, link)
    }

    private fun drawPreview(canvas: Canvas, d: Float, previewLayout: StaticLayout?, left: Float, top: Float) {
        val layout = previewLayout ?: return
        canvas.save()
        canvas.translate(left + 14 * d, top + 64 * d)
        layout.draw(canvas)
        canvas.restore()
    }
}
