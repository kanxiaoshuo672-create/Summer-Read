package com.dsh.watchreader.ui

import com.dsh.watchreader.ui.settings.SettingsCardLayout

import kotlin.math.roundToInt
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.ui.settings.SettingsCardPage
import com.dsh.watchreader.ui.settings.SettingsCardSpec
import com.dsh.watchreader.Ui
import android.content.res.ColorStateList
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton

/**
 * Places real Expressive controls into the settings page's existing round-screen layout.
 *
 * 控件只在几何变化时创建一次，开关/分段状态原地更新。旧实现在每次点按时清空并重建
 * 二十来个 Material 控件：手表上要几百毫秒，既卡顿，也容易在重建中途出现一帧没有
 * 量好尺寸的子控件（可见文字、按钮却没了，下一次点按重建后才回来）。
 */
internal class SettingsMaterialControls(private val page: FrameLayout, private val host: ScreenHost) {
    private data class Item(val view: View, val bounds: RectF, val type: Int, val slot: Int)

    private val items = mutableListOf<Item>()
    private val colors get() = Ui.palette(host.appContext)

    fun clear() {
        items.forEach { page.removeView(it.view) }
        items.clear()
    }

    fun button(
        type: Int,
        slot: Int,
        bounds: RectF,
        title: String,
        label: String,
        selected: Boolean,
        size: Float,
        action: Runnable,
    ) {
        val button = M3eControls.button(host, title) { action.run() }.apply {
            contentDescription = label
            isSelected = selected
            insetTop = 0
            insetBottom = 0
            minimumWidth = 0
            minimumHeight = 0
            minWidth = 0
            minHeight = 0
            setPadding(0, 0, 0, 0)
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(host.appContext, size))
        }
        styleButton(button, selected)
        add(button, bounds, type, slot)
    }

    fun toggle(type: Int, bounds: RectF, label: String, checked: Boolean, action: Runnable) {
        add(M3eControls.toggle(host, label, checked) { action.run() }, bounds, type, 0)
    }

    /** 开关写回后只改状态，不重建控件。 */
    fun setToggleChecked(type: Int, checked: Boolean) {
        items.firstOrNull { it.type == type && it.view is M3eSwitchView }?.let {
            (it.view as M3eSwitchView).isChecked = checked
        }
    }

    /** 分段按钮（亮度模式）：只切换选中态。 */
    fun setSelected(type: Int, selectedSlot: Int) {
        items.forEach { item ->
            if (item.type != type) return@forEach
            val button = item.view as? MaterialButton ?: return@forEach
            val selected = item.slot == selectedSlot
            button.isSelected = selected
            styleButton(button, selected)
        }
    }

    fun scrollTo(offset: Int) {
        items.forEach { it.view.translationY = -offset.toFloat() }
    }

    /**
     * 只更新现有控件的边界，不 remove/add：字号或行距变化后预览卡高度改变，
     * 下方按钮/开关必须跟着移动，但按压态、焦点和硬件层都应保留。
     *
     * @return false 表示控件数量与新版页面不一致，调用方应退回整页重建。
     */
    fun reposition(next: SettingsCardPage, unit: Float): Boolean {
        val targets = ArrayList<Triple<Int, Int, RectF>>()
        for (spec in next.cards) {
            val type = spec.type
            when {
                type == SettingsCardSpec.T_BACK ->
                    targets += Triple(type, 0, spec.bounds.toRectF())
                SettingsCardSpec.isStep(type) -> {
                    spec.minus?.let { targets += Triple(type, 0, it.toRectF()) }
                    spec.plus?.let { targets += Triple(type, 1, it.toRectF()) }
                    spec.test?.let { targets += Triple(type, 2, it.toRectF()) }
                }
                type == SettingsCardSpec.T_MODES -> {
                    spec.segments.forEachIndexed { index, bounds ->
                        targets += Triple(type, index, bounds.toRectF())
                    }
                }
                SettingsCardSpec.isToggle(type) -> {
                    val y = if (spec.stackedSwitch) spec.bounds.top + 82 * unit else spec.bounds.centerY
                    targets += Triple(type, 0, M3eControls.switchBounds(host, spec.bounds.right, y, unit))
                }
            }
        }
        if (targets.size != items.size) return false
        targets.forEachIndexed { index, (type, slot, bounds) ->
            val item = items[index]
            if (item.type != type || item.slot != slot) return false
            val left = bounds.left.roundToInt()
            val top = bounds.top.roundToInt()
            val params = item.view.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = left
            params.topMargin = top
            params.width = (bounds.right.roundToInt() - left).coerceAtLeast(1)
            params.height = (bounds.bottom.roundToInt() - top).coerceAtLeast(1)
            item.view.layoutParams = params
            item.bounds.set(bounds)
        }
        return true
    }

    private fun SettingsCardLayout.Bounds.toRectF(): RectF =
        RectF(left, top, right, bottom)

    private fun styleButton(button: MaterialButton, selected: Boolean) {
        if (selected) {
            button.backgroundTintList = ColorStateList.valueOf(colors[Ui.C_PRIMARY])
            button.setTextColor(colors[Ui.C_ON_PRIMARY])
            button.rippleColor = ColorStateList.valueOf(Ui.withAlpha(colors[Ui.C_ON_PRIMARY], 40))
        } else {
            button.backgroundTintList = ColorStateList.valueOf(colors[Ui.C_SECONDARY_CONTAINER])
            button.setTextColor(colors[Ui.C_ON_SECONDARY_CONTAINER])
            button.rippleColor = ColorStateList.valueOf(Ui.withAlpha(colors[Ui.C_ON_SECONDARY_CONTAINER], 40))
        }
    }

    private fun add(view: View, bounds: RectF, type: Int, slot: Int) {
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        val params = FrameLayout.LayoutParams(
            (bounds.right.roundToInt() - left).coerceAtLeast(1),
            (bounds.bottom.roundToInt() - top).coerceAtLeast(1),
        )
        params.leftMargin = left
        params.topMargin = top
        page.addView(view, params)
        items += Item(view, bounds, type, slot)
    }
}
