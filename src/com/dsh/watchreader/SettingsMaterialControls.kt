package com.dsh.watchreader

import android.content.res.ColorStateList
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

/** Places real Expressive controls into the settings page's existing round-screen layout. */
class SettingsMaterialControls(private val page: FrameLayout, private val act: MainActivity) {
    private data class Item(val view: View, val bounds: RectF)
    private val items = mutableListOf<Item>()

    fun clear() {
        items.forEach { page.removeView(it.view) }
        items.clear()
    }

    fun button(bounds: RectF, title: String, label: String, selected: Boolean, size: Float, action: Runnable) {
        val colors = Ui.palette(act)
        val button = M3eControls.button(act, title) { action.run() }.apply {
            contentDescription = label
            isSelected = selected
            if (!selected) {
                backgroundTintList = ColorStateList.valueOf(colors[Ui.C_SECONDARY_CONTAINER])
                setTextColor(colors[Ui.C_ON_SECONDARY_CONTAINER])
            }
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
        add(button, bounds)
    }

    fun toggle(bounds: RectF, label: String, checked: Boolean, action: Runnable) {
        val colors = Ui.palette(act)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val toggle = MaterialSwitch(M3eControls.context(act)).apply {
            contentDescription = label
            isChecked = checked
            trackTintList = ColorStateList(states, intArrayOf(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_HIGH]))
            thumbTintList = ColorStateList(states, intArrayOf(colors[Ui.C_ON_PRIMARY], colors[Ui.C_OUTLINE]))
            setOnClickListener { action.run() }
        }
        add(toggle, bounds)
    }

    fun scrollTo(offset: Int) {
        items.forEach { item ->
            item.view.translationY = -offset.toFloat()
            val visible = item.bounds.bottom > offset && item.bounds.top < offset + page.height
            item.view.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun add(view: View, bounds: RectF) {
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        val params = FrameLayout.LayoutParams(
            (bounds.right.roundToInt() - left).coerceAtLeast(1),
            (bounds.bottom.roundToInt() - top).coerceAtLeast(1),
        )
        params.leftMargin = left
        params.topMargin = top
        page.addView(view, params)
        items += Item(view, bounds)
    }
}
