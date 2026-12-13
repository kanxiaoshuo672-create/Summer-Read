package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.Ui
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

internal fun searchButton(
    context: Context,
    label: String,
    size: Float,
    radius: Float,
    fill: Int,
    foreground: Int,
): MaterialButton = MaterialButton(context).apply {
    setInsetTop(0)
    setInsetBottom(0)
    setAllCaps(false)
    minimumHeight = 0
    minHeight = 0
    setCornerRadius(radius.roundToInt())
    backgroundTintList = ColorStateList.valueOf(fill)
    setRippleColor(ColorStateList.valueOf(Ui.withAlpha(foreground, 32)))
    text = label
    gravity = Gravity.CENTER
    setTextColor(foreground)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    setPadding(0, 0, 0, 0)
}

internal fun searchField(
    input: TextInputEditText,
    fill: Int,
    radius: Float,
): TextInputLayout = TextInputLayout(input.context).apply {
    isHintEnabled = false
    boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_FILLED
    setBoxStrokeWidth(0)
    setBoxStrokeWidthFocused(0)
    setBoxBackgroundColor(fill)
    setBoxCornerRadii(radius, radius, radius, radius)
    input.background = null
    addView(input, MATCH_PARENT, WRAP_CONTENT)
}

internal fun searchBackground(fill: Int, radius: Float) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = radius
}
