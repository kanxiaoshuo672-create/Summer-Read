package com.dsh.watchreader

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import github.summer_moon.dsh.R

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

    /**
     * M3E 指示开关：设置页和阅读菜单共用同一个 MaterialSwitch，拇指内是状态图标
     * （选中勾、未选中叉，图标取轨道色，像从拇指上镂空出来），颜色跟随当前主题。
     */
    @JvmStatic
    fun toggle(
        act: MainActivity,
        label: CharSequence,
        checked: Boolean,
        onClick: View.OnClickListener,
    ): MaterialSwitch {
        val colors = Ui.palette(act)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        return MaterialSwitch(context(act)).apply {
            contentDescription = label
            isChecked = checked
            trackTintList = ColorStateList(states, intArrayOf(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_HIGH]))
            thumbTintList = ColorStateList(states, intArrayOf(colors[Ui.C_ON_PRIMARY], colors[Ui.C_OUTLINE]))
            thumbIconTintList = ColorStateList(
                states, intArrayOf(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_HIGH]),
            )
            thumbIconSize = Ui.dp(act, 16f).toInt()
            setThumbIconResource(R.drawable.switch_thumb_icon)
            setOnClickListener(onClick)
        }
    }
}
