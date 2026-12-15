package com.dsh.watchreader.ui.reader

import kotlin.math.roundToInt
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.M3eControls
import com.dsh.watchreader.ui.searchBackground
import com.dsh.watchreader.ui.searchButton
import com.dsh.watchreader.ui.searchField
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.lifecycle.LifecycleScope
import com.dsh.watchreader.viewmodel.BookSearchViewModel
import com.dsh.watchreader.viewmodel.ReaderModelStore
import com.dsh.watchreader.viewmodel.model
import java.util.concurrent.atomic.AtomicBoolean

/** Full-screen book search uses the library search palette and round-screen insets. */
internal class BookSearchDialog private constructor(
    private val host: ScreenHost,
    private val reader: ReaderView,
) {
    private val colors = Ui.palette(host.appContext)
    private val d = Ui.unit(host.appContext)
    private val controlsContext = M3eControls.context(host)
    private val dialog = Dialog(host.appContext, android.R.style.Theme_DeviceDefault_NoActionBar)
    private val owner = ReaderModelStore()
    private val model = owner.model { BookSearchViewModel(reader.readingModel()) }
    private val render = LifecycleScope("book-search")
    private val closed = AtomicBoolean(false)
    private val input: TextInputEditText
    private val status = label(model.state.value.message, 10.5f, colors[Ui.C_ON_SURFACE_VARIANT])
    private val results = ResultAdapter()

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val metrics = host.appContext.resources.displayMetrics
        val pad = maxOf(24 * d, Ui.roundScreenInset(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(), 44 * d, 4 * d)).roundToInt()
        val root = LinearLayout(host.appContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors[Ui.C_BG])
            setPadding(pad, (20 * d).roundToInt(), pad, (26 * d).roundToInt())
            addView(label("书内搜索", 20f, colors[Ui.C_ON_SURFACE]).apply {
                typeface = Ui.TITLE_FACE
                gravity = Gravity.CENTER
            })
        }
        input = TextInputEditText(controlsContext).apply {
            setSingleLine(true)
            hint = "搜索章节或正文"
            setHintTextColor(colors[Ui.C_ON_SURFACE_VARIANT])
            setTextColor(colors[Ui.C_ON_SURFACE])
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * d)
            typeface = Ui.BODY_FACE
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding((12 * d).roundToInt(), 0, (12 * d).roundToInt(), 0)
        }
        val fieldHeight = (40 * d).roundToInt()
        input.minimumHeight = fieldHeight
        val field = searchField(input, colors[Ui.C_SURFACE_HIGH], 20 * d)
        root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, fieldHeight).apply {
            topMargin = (10 * d).roundToInt()
        })

        val back = button("返回", primary = false)
        val clear = button("清空", primary = false)
        val go = button("搜索", primary = true)
        val actions = LinearLayout(host.appContext)
        val buttonMargin = (2 * d).roundToInt()
        for (action in listOf(back, clear, go)) {
            actions.addView(action, LinearLayout.LayoutParams(0, (34 * d).roundToInt(), 1f).apply {
                setMargins(buttonMargin, (7 * d).roundToInt(), buttonMargin, 0)
            })
        }
        root.addView(actions)
        status.setPadding(0, (8 * d).roundToInt(), 0, (6 * d).roundToInt())
        root.addView(status)
        val list = ListView(host.appContext).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(Ui.dp(host.appContext, 20f).toInt())
            divider = null
            cacheColorHint = colors[Ui.C_BG]
            setBackgroundColor(colors[Ui.C_BG])
            adapter = results
            setOnItemClickListener { _, _, position, _ ->
                val hit = results.getItem(position)
                Haptics.click(host.appContext)
                dialog.dismiss()
                reader.openSearchResult(hit.chapter, hit.offset, hit.length)
                host.setScreen(reader)
            }
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        back.setOnClickListener { dialog.dismiss() }
        clear.setOnClickListener { input.setText("") }
        go.setOnClickListener { submitSearch() }
        input.setOnEditorActionListener { _, action, _ ->
            when (action) {
                EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_DONE -> {
                    submitSearch()
                    true
                }
                else -> false
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (closed.get()) return
                model.search(s?.toString().orEmpty(), debounce = true)
            }
        })
        dialog.setOnShowListener {
            if (closed.get()) return@setOnShowListener
            render.start()
            render.launch {
                model.state.collect {
                    status.text = it.message
                    results.replace(it.results)
                }
            }
        }
        dialog.setOnDismissListener { close() }
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(colors[Ui.C_BG]))
            setSoftInputMode(SOFT_INPUT_ADJUST_RESIZE or SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
    }

    private fun submitSearch() {
        if (closed.get()) return
        val manager = host.appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.hideSoftInputFromWindow(input.windowToken, 0)
        model.search(input.text.toString(), debounce = false)
    }

    /** 所有关闭路径（返回键、点结果、Activity 销毁）都汇合到这里。 */
    private fun close() {
        if (!closed.compareAndSet(false, true)) return
        render.cancel()
        if (dialog.isShowing) {
            try {
                dialog.dismiss()
            } catch (error: Exception) {
                AppLog.w("BookSearch", "dismiss failed ${AppLog.errorClass(error)}")
            }
        }
        owner.clear()
        host.onBookSearchDismissed(dialog)
    }

    private inner class ResultAdapter : BaseAdapter() {
        private var items = emptyList<BookSearch.Result>()

        fun replace(found: List<BookSearch.Result>) {
            items = found
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled as? ResultRow ?: ResultRow()
            val hit = getItem(position)
            row.heading.text = hit.title
            row.snippet.text = hit.snippet
            return row
        }
    }

    private inner class ResultRow : LinearLayout(host.appContext) {
        val heading = label("", 12.5f, colors[Ui.C_PRIMARY]).apply { maxLines = 2 }
        val snippet = label("", 11f, colors[Ui.C_ON_SURFACE]).apply { maxLines = 3 }

        init {
            setPadding(0, 0, 0, (6 * d).roundToInt())
            val card = LinearLayout(host.appContext).apply {
                orientation = VERTICAL
                val pad = (10 * d).roundToInt()
                setPadding(pad, pad, pad, pad)
                background = searchBackground(colors[Ui.C_SURFACE_LOW], Ui.cardRadius(host.appContext))
                addView(heading)
                addView(snippet)
            }
            addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun label(text: String, size: Float, color: Int) = TextView(host.appContext).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * d)
        typeface = Ui.BODY_FACE
    }

    private fun button(text: String, primary: Boolean) = searchButton(
        controlsContext, text, 12 * d, 17 * d,
        colors[if (primary) Ui.C_PRIMARY else Ui.C_SECONDARY_CONTAINER],
        colors[if (primary) Ui.C_ON_PRIMARY else Ui.C_ON_SECONDARY_CONTAINER],
    ).apply { typeface = Ui.BODY_FACE }

    companion object {
        @JvmStatic
        internal fun show(host: ScreenHost, reader: ReaderView) {
            val search = BookSearchDialog(host, reader)
            try {
                host.showBookSearch(search.dialog)
                search.dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
            } catch (error: Throwable) {
                AppLog.w("BookSearch", "show failed ${AppLog.errorClass(error)}")
                search.close()
                throw error
            }
        }
    }
}
