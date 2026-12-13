package com.dsh.watchreader.imports

import kotlin.math.roundToInt
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.M3eControls
import android.content.res.ColorStateList
import android.graphics.RectF
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

// Shared by the four transfer screens. Their view bounds follow the watch canvas layout.
internal fun Screen.transferButton(
    host: ScreenHost,
    label: String,
    backgroundRole: Int,
    textRole: Int,
    onClick: () -> Unit,
): MaterialButton {
    val palette = Ui.palette(host.appContext)
    val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
    val style = if (backgroundRole == Ui.C_PRIMARY) MaterialR.attr.materialButtonStyle
        else MaterialR.attr.materialButtonTonalStyle
    return MaterialButton(M3eControls.context(host), null, style).apply {
        text = label
        setAllCaps(false)
        setOnClickListener { onClick() }
        insetTop = 0
        insetBottom = 0
        includeFontPadding = false
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        backgroundTintList = ColorStateList(states, intArrayOf(palette[Ui.C_SURFACE_HIGH], palette[backgroundRole]))
        setTextColor(ColorStateList(states, intArrayOf(palette[Ui.C_ON_SURFACE_VARIANT], palette[textRole])))
        rippleColor = ColorStateList.valueOf(Ui.withAlpha(palette[textRole], 40))
        this@transferButton.addView(this, FrameLayout.LayoutParams(0, 0))
    }
}

internal fun Screen.transferProgress(host: ScreenHost): LinearProgressIndicator {
    val palette = Ui.palette(host.appContext)
    return LinearProgressIndicator(M3eControls.context(host)).apply {
        setIndicatorColor(palette[Ui.C_PRIMARY])
        trackColor = palette[Ui.C_SURFACE_LOW]
        this@transferProgress.addView(this, FrameLayout.LayoutParams(0, 0))
    }
}

private fun View.placeTransferControl(bounds: RectF) {
    val params = layoutParams as FrameLayout.LayoutParams
    params.leftMargin = bounds.left.roundToInt()
    params.topMargin = bounds.top.roundToInt()
    params.gravity = Gravity.TOP or Gravity.LEFT
    params.width = (bounds.right.roundToInt() - params.leftMargin).coerceAtLeast(0)
    params.height = (bounds.bottom.roundToInt() - params.topMargin).coerceAtLeast(0)
}

internal fun MaterialButton.placeTransferButton(bounds: RectF, unit: Float, labelSize: Float) {
    placeTransferControl(bounds)
    val horizontalPadding = (12 * unit).roundToInt()
    if (paddingLeft != horizontalPadding || paddingTop != 0 || paddingBottom != 0) {
        setPadding(horizontalPadding, 0, horizontalPadding, 0)
    }
    val size = labelSize * unit
    if (textSize != size) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
}

internal fun LinearProgressIndicator.placeTransferProgress(bounds: RectF) {
    placeTransferControl(bounds)
    val thickness = layoutParams.height.coerceAtLeast(1)
    if (trackThickness != thickness) trackThickness = thickness
}
