package com.dsh.watchreader

import android.content.res.ColorStateList
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import github.summer_moon.dsh.R
import kotlin.math.roundToInt

/**
 * Places real Expressive controls into the settings page's existing round-screen layout.
 *
 * 控件只在几何变化时创建一次，开关/分段状态原地更新。旧实现在每次点按时清空并重建
 * 二十来个 Material 控件：手表上要几百毫秒，既卡顿，也容易在重建中途出现一帧没有
 * 量好尺寸的子控件（可见文字、按钮却没了，下一次点按重建后才回来）。
 */
class SettingsMaterialControls(private val page: FrameLayout, private val act: MainActivity) {
    private data class Item(val view: View, val bounds: RectF, val type: Int, val slot: Int)

    private val items = mutableListOf<Item>()
    private val colors get() = Ui.palette(act)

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
        val button = M3eControls.button(act, title) { action.run() }.apply {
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
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(act, size))
        }
        styleButton(button, selected)
        add(button, bounds, type, slot)
    }

    fun toggle(type: Int, bounds: RectF, label: String, checked: Boolean, action: Runnable) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val toggle = MaterialSwitch(M3eControls.context(act)).apply {
            contentDescription = label
            isChecked = checked
            trackTintList = ColorStateList(states, intArrayOf(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_HIGH]))
            thumbTintList = ColorStateList(states, intArrayOf(colors[Ui.C_ON_PRIMARY], colors[Ui.C_OUTLINE]))
            // M3E：拇指内是状态图标，选中勾、未选中叉；图标取轨道色，像从拇指上镂空出来。
            thumbIconTintList = ColorStateList(
                states, intArrayOf(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_HIGH]),
            )
            thumbIconSize = Ui.dp(act, 16f).toInt()
            setThumbIconResource(R.drawable.switch_thumb_icon)
            setOnClickListener { action.run() }
        }
        add(toggle, bounds, type, 0)
    }

    /** 开关写回后只改状态，不重建控件。 */
    fun setToggleChecked(type: Int, checked: Boolean) {
        items.firstOrNull { it.type == type && it.view is MaterialSwitch }?.let {
            (it.view as MaterialSwitch).isChecked = checked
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

    private fun styleButton(button: MaterialButton, selected: Boolean) {
        if (selected) {
            button.backgroundTintList = ColorStateList.valueOf(colors[Ui.C_PRIMARY])
            button.setTextColor(colors[Ui.C_ON_PRIMARY])
        } else {
            button.backgroundTintList = ColorStateList.valueOf(colors[Ui.C_SECONDARY_CONTAINER])
            button.setTextColor(colors[Ui.C_ON_SECONDARY_CONTAINER])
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
