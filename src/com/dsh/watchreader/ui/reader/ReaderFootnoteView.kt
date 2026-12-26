package com.dsh.watchreader.ui.reader

import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.epub.EpubFootnote

/** 全屏脚注页：只展示解析后的脚注纯文本，退出后回到原阅读位置。 */
internal class ReaderFootnoteView(
    host: ScreenHost,
    private val reader: ReaderView,
    private val footnote: EpubFootnote,
) : Screen(host) {
    init {
        val colors = Ui.palette(context)
        val padding = Ui.dpi(context, 18f)
        val vertical = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, Ui.dpi(context, 22f), padding, Ui.dpi(context, 14f))
        }
        val title = TextView(context).apply {
            text = "脚注"
            setTextColor(colors[Ui.C_PRIMARY])
            textSize = 12f
            typeface = Typeface.create(Ui.TITLE_FACE, Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val content = TextView(context).apply {
            text = footnote.content
            setTextColor(colors[Ui.C_ON_SURFACE])
            textSize = 13f
            setLineSpacing(Ui.dp(context, 3f), 1f)
            setTextIsSelectable(false)
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val back = TextView(context).apply {
            text = "返回阅读"
            setTextColor(colors[Ui.C_ON_PRIMARY_CONTAINER])
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = Ui.LABEL_FACE
            setBackgroundColor(colors[Ui.C_PRIMARY_CONTAINER])
            setPadding(0, Ui.dpi(context, 10f), 0, Ui.dpi(context, 10f))
            isClickable = true
            isFocusable = true
            setOnClickListener { returnToReader() }
        }
        vertical.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        vertical.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        vertical.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(vertical, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onBack(): Boolean {
        returnToReader()
        return true
    }

    private fun returnToReader() {
        host.setScreen(reader)
    }
}
