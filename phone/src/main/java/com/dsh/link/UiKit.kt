package com.dsh.link

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton

internal object Skin {
    const val BG = 0xFF0D1315.toInt()
    const val SURFACE = 0xFF172126.toInt()
    const val SURFACE_HIGH = 0xFF223137.toInt()
    const val PRIMARY = 0xFF7FD8C4.toInt()
    const val ON_PRIMARY = 0xFF06211C.toInt()
    const val CONTAINER = 0xFF1E4D45.toInt()
    const val TEXT = 0xFFE3ECE8.toInt()
    const val VARIANT = 0xFFA4B7B0.toInt()
    const val ERROR = 0xFFFF8A80.toInt()
    const val OUTLINE = 0xFF4B5D57.toInt()

    fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(color: Int, radius: Float, context: Context): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radius).toFloat()
    }

    fun text(context: Context, value: String, size: Float, color: Int = TEXT): TextView = TextView(context).apply {
        text = value
        setTextColor(color)
        textSize = size
        includeFontPadding = false
    }

    fun button(
        context: Context,
        label: String,
        background: Int = CONTAINER,
        foreground: Int = TEXT,
    ): MaterialButton = MaterialButton(context).apply {
        text = label
        isAllCaps = false
        minHeight = dp(context, 44f)
        minWidth = 0
        insetTop = 0
        insetBottom = 0
        cornerRadius = dp(context, 18f)
        setPadding(dp(context, 14f), 0, dp(context, 14f), 0)
        textSize = 13.5f
        backgroundTintList = ColorStateList.valueOf(background)
        setTextColor(foreground)
        stateListAnimator = null
    }

    fun smallButton(
        context: Context,
        label: String,
        background: Int = SURFACE_HIGH,
        foreground: Int = TEXT,
    ): MaterialButton = button(context, label, background, foreground).apply {
        minHeight = dp(context, 34f)
        cornerRadius = dp(context, 14f)
        textSize = 12f
        setPadding(dp(context, 10f), 0, dp(context, 10f), 0)
    }

    fun divider(context: Context): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f)).apply {
            topMargin = dp(context, 8f)
            bottomMargin = dp(context, 8f)
        }
        setBackgroundColor(SURFACE_HIGH)
    }

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun column(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
}
