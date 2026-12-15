package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.ShelfSearchViewModel
import com.dsh.watchreader.viewmodel.ReaderModelStore
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.viewmodel.title

/** 圆屏书架搜索，支持实时匹配计数、关键词筛选和匹配书籍直达。 */
internal class LibrarySearchDialog private constructor(
    private val host: ScreenHost,
    allBooks: List<ShelfBook>,
    initialQuery: String?,
    private val callback: Callback,
) {
    interface Callback {
        fun onApply(query: String)
        fun onOpenBook(name: String)
    }

    private val owner = ReaderModelStore()
    private val model = owner.model { ShelfSearchViewModel(allBooks, initialQuery.orEmpty()) }
    private val colors = Ui.palette(host.appContext)
    private val controlsContext = M3eControls.context(host)
    private val d = Ui.unit(host.appContext)
    private val dialog = Dialog(host.appContext, android.R.style.Theme_DeviceDefault_NoActionBar)
    private val input: TextInputEditText
    private val summary: TextView
    private val filterButton: TextView
    private val rows: List<PreviewRow>

    init {
        val metrics = host.appContext.resources.displayMetrics
        val screenWidth = metrics.widthPixels.takeIf { it > 0 } ?: Ui.FALLBACK_DIAMETER_PX
        val screenHeight = metrics.heightPixels.takeIf { it > 0 } ?: Ui.FALLBACK_DIAMETER_PX
        val inset = maxOf(22 * d, Ui.roundScreenInset(screenWidth.toFloat(), screenHeight.toFloat(), 44 * d, 4 * d)).roundToInt()
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(host.appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, (16 * d).roundToInt(), inset, (24 * d).roundToInt())
            addView(label(20f, Ui.C_ON_SURFACE).apply {
                text = "搜索书架"
                typeface = Ui.TITLE_FACE
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
        summary = label(10.5f, Ui.C_ON_SURFACE_VARIANT).apply { gravity = Gravity.CENTER_HORIZONTAL }
        root.addView(summary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = (2 * d).roundToInt()
            bottomMargin = (10 * d).roundToInt()
        })

        input = TextInputEditText(controlsContext).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            hint = "输入书名关键词"
            setHintTextColor(colors[Ui.C_ON_SURFACE_VARIANT])
            setTextColor(colors[Ui.C_ON_SURFACE])
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * d)
            typeface = Ui.BODY_FACE
            setPadding(0, 0, 0, 0)
            val seed = initialQuery.orEmpty()
            setText(seed)
            setSelection(seed.length)
        }

        val fieldHeight = (40 * d).roundToInt()
        input.minimumHeight = fieldHeight
        val field = searchField(input, colors[Ui.C_SURFACE_HIGH], 20 * d).apply {
            setStartIconDrawable(SearchIcon())
            setStartIconTintList(ColorStateList.valueOf(colors[Ui.C_PRIMARY]))
            setStartIconMinSize((25 * d).roundToInt())
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            setEndIconTintList(ColorStateList.valueOf(colors[Ui.C_ON_SURFACE_VARIANT]))
            setEndIconMinSize((25 * d).roundToInt())
            setEndIconOnClickListener { clearInput() }
        }
        root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, fieldHeight).apply {
            bottomMargin = (10 * d).roundToInt()
        })

        val buttonHeight = (36 * d).roundToInt()
        val actions = LinearLayout(host.appContext)
        val back = button("返回", buttonHeight, Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER).apply {
            setOnClickListener {
                Haptics.tick(host.appContext)
                dialog.dismiss()
            }
        }
        filterButton = button("筛选书架", buttonHeight, Ui.C_PRIMARY, Ui.C_ON_PRIMARY).apply {
            setOnClickListener { applyFilter() }
        }
        actions.addView(back, LinearLayout.LayoutParams(0, buttonHeight, 1f).apply {
            rightMargin = (4 * d).roundToInt()
        })
        actions.addView(filterButton, LinearLayout.LayoutParams(0, buttonHeight, 1.35f).apply {
            leftMargin = (4 * d).roundToInt()
        })
        root.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = (10 * d).roundToInt()
        })

        // Reuse six rows while the query changes.
        val previewList = LinearLayout(host.appContext).apply { orientation = LinearLayout.VERTICAL }
        rows = List(PREVIEW_LIMIT) { PreviewRow().also { previewList.addView(it.root) } }
        root.addView(previewList, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refreshMatches()
        })
        input.setOnEditorActionListener { _, action, _ ->
            when (action) {
                EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_DONE -> {
                    applyFilter()
                    true
                }
                else -> false
            }
        }
        refreshMatches()

        dialog.setContentView(FadingScrollView(host.appContext, colors[Ui.C_BG]).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((20 * d).roundToInt())
            setBackgroundColor(colors[Ui.C_BG])
            addView(root, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(colors[Ui.C_BG]))
            setSoftInputMode(SOFT_INPUT_STATE_ALWAYS_VISIBLE or SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun refreshMatches() {
        model.search(input.text.toString())
        val state = model.state.value
        val previewCount = minOf(state.matches.size, rows.size)
        for (index in 0 until previewCount) rows[index].bind(state.matches[index])
        when {
            state.query.isEmpty() -> {
                summary.text = "共 ${state.total} 本书"
                summary.setTextColor(colors[Ui.C_ON_SURFACE_VARIANT])
            }
            state.matches.isEmpty() -> {
                summary.text = "未找到匹配书籍"
                summary.setTextColor(colors[Ui.C_ERROR])
            }
            else -> {
                summary.text = "找到 ${state.matches.size} / ${state.total} 本"
                summary.setTextColor(colors[Ui.C_PRIMARY])
            }
        }
        rows.forEachIndexed { index, row ->
            row.root.visibility = if (index < previewCount) View.VISIBLE else View.GONE
        }
    }

    private fun clearInput() {
        Haptics.tick(host.appContext)
        input.setText("")
    }

    private fun applyFilter() {
        Haptics.click(host.appContext)
        callback.onApply(input.text.toString())
        dialog.dismiss()
    }

    private inner class PreviewRow {
        private var book: ShelfBook? = null
        private val badge = label(8.5f, Ui.C_PRIMARY)
        private val title = label(12.5f, Ui.C_ON_SURFACE).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        private val progress = label(10f, Ui.C_ON_SURFACE_VARIANT)
        val root = LinearLayout(host.appContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            val horizontal = (10 * d).roundToInt()
            val vertical = (7 * d).roundToInt()
            setPadding(horizontal, vertical, horizontal, vertical)
            background = searchBackground(colors[Ui.C_SURFACE_LOW], 14 * d)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = (5 * d).roundToInt()
            }
            addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                rightMargin = (6 * d).roundToInt()
            })
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(progress, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = (6 * d).roundToInt()
            })
            setOnClickListener {
                val selected = book ?: return@setOnClickListener
                Haptics.click(host.appContext)
                dialog.dismiss()
                callback.onOpenBook(selected.name)
            }
        }

        fun bind(book: ShelfBook) {
            this.book = book
            badge.text = if (book.name.endsWith(".epub", ignoreCase = true)) "EPUB" else "TXT"
            title.text = book.title
            val percent = book.progress.percent.coerceIn(0, 100)
            progress.text = if (percent == 0) "未读" else "$percent%"
        }
    }

    private inner class SearchIcon : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors[Ui.C_PRIMARY]
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = maxOf(1.5f, 1.6f * d)
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            val radius = minOf(w, h) * 0.28f
            val x = bounds.left + w * 0.44f
            val y = bounds.top + h * 0.44f
            val offset = radius * 0.72f
            canvas.drawCircle(x, y, radius, paint)
            canvas.drawLine(x + offset, y + offset, bounds.left + w * 0.84f, bounds.top + h * 0.84f, paint)
        }

        override fun getIntrinsicWidth() = (18 * d).roundToInt()
        override fun getIntrinsicHeight() = intrinsicWidth
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun label(size: Float, color: Int) = TextView(host.appContext).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * d)
        setTextColor(colors[color])
        typeface = Ui.LABEL_FACE
    }

    private fun button(text: String, height: Int, fill: Int, foreground: Int) = searchButton(
        controlsContext, text, 12.5f * d, height / 2f,
        colors[fill], colors[foreground],
    ).apply { typeface = Ui.LABEL_FACE }

    /** ScrollView 默认的 getSolidColor 为 0，渐隐边缘会变成透明；这里显式给底色。 */
    private class FadingScrollView(context: android.content.Context, private val solidColor: Int) : ScrollView(context) {
        override fun getSolidColor(): Int = solidColor
    }

    companion object {
        private const val PREVIEW_LIMIT = 6

        @JvmStatic
        internal fun show(host: ScreenHost, allBooks: List<ShelfBook>, initialQuery: String?, callback: Callback): Dialog {
            val search = LibrarySearchDialog(host, allBooks, initialQuery, callback)
            search.dialog.setOnDismissListener { search.owner.clear() }
            search.dialog.show()
            search.dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
            search.input.requestFocus()
            return search.dialog
        }
    }
}
