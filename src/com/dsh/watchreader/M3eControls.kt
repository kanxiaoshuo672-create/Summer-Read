package com.dsh.watchreader

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton

/** Creates Views using the official Expressive theme and the reader's selected palette. */
object M3eControls {
    @JvmStatic
    fun context(act: MainActivity): Context {
        val style = if (Ui.isDark(act.settings.current.theme)) {
            MaterialR.style.Theme_Material3Expressive_Dark_NoActionBar
        } else {
            MaterialR.style.Theme_Material3Expressive_Light_NoActionBar
        }
        return ContextThemeWrapper(act, style)
    }

    @JvmStatic
    fun button(act: MainActivity, title: CharSequence, onClick: View.OnClickListener): MaterialButton {
        val colors = Ui.palette(act)
        return MaterialButton(context(act)).apply {
            text = title
            setAllCaps(false)
            backgroundTintList = ColorStateList.valueOf(colors[Ui.C_PRIMARY])
            setTextColor(colors[Ui.C_ON_PRIMARY])
            setOnClickListener(onClick)
        }
    }
}
