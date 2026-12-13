package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.Limits
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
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

/** 合集命名：预填系列名，允许改名；空名/超长直接提示，不写入。 */
internal class CollectionNameDialog(
    private val host: ScreenHost,
    initial: String,
    private val onConfirm: (String) -> Unit,
) {
    private val colors = Ui.palette(host.appContext)
    private val controlsContext = M3eControls.context(host)
    private val d = Ui.unit(host.appContext)
    private val dialog = Dialog(host.appContext, android.R.style.Theme_DeviceDefault_NoActionBar)
    private val input: TextInputEditText
    private val error: TextView

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val metrics = host.appContext.resources.displayMetrics
        val inset = maxOf(
            24 * d,
            Ui.roundScreenInset(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(), 40 * d, 4 * d),
        ).roundToInt()
        val root = LinearLayout(host.appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, (18 * d).roundToInt(), inset, (20 * d).roundToInt())
            addView(TextView(host.appContext).apply {
                text = "新建合集"
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * d)
                setTextColor(colors[Ui.C_ON_SURFACE])
                typeface = Ui.TITLE_FACE
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }

        input = TextInputEditText(controlsContext).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            hint = "合集名，例如：书名"
            setHintTextColor(colors[Ui.C_ON_SURFACE_VARIANT])
            setTextColor(colors[Ui.C_ON_SURFACE])
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * d)
            typeface = Ui.BODY_FACE
            setPadding(0, 0, 0, 0)
            setText(initial)
            setSelection(text?.length ?: 0)
        }
        val fieldHeight = (40 * d).roundToInt()
        val field = searchField(input, colors[Ui.C_SURFACE_HIGH], 20 * d).apply {
            setEndIconTintList(ColorStateList.valueOf(colors[Ui.C_ON_SURFACE_VARIANT]))
        }
        root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, fieldHeight).apply {
            topMargin = (12 * d).roundToInt()
        })

        error = TextView(host.appContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 10 * d)
            setTextColor(colors[Ui.C_ERROR])
            visibility = TextView.GONE
        }
        root.addView(error, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = (4 * d).roundToInt()
        })

        val buttons = LinearLayout(host.appContext).apply { orientation = LinearLayout.HORIZONTAL }
        val buttonHeight = (36 * d).roundToInt()
        val cancel = searchButton(
            controlsContext, "取消", 12.5f * d, buttonHeight / 2f,
            colors[Ui.C_SECONDARY_CONTAINER], colors[Ui.C_ON_SECONDARY_CONTAINER],
        ).apply {
            typeface = Ui.LABEL_FACE
            setOnClickListener {
                Haptics.tick(host.appContext)
                dialog.dismiss()
            }
        }
        val confirm = searchButton(
            controlsContext, "保存", 12.5f * d, buttonHeight / 2f,
            colors[Ui.C_PRIMARY], colors[Ui.C_ON_PRIMARY],
        ).apply {
            typeface = Ui.LABEL_FACE
            setOnClickListener { submit() }
        }
        buttons.addView(cancel, LinearLayout.LayoutParams(0, buttonHeight, 1f).apply {
            rightMargin = (4 * d).roundToInt()
        })
        buttons.addView(confirm, LinearLayout.LayoutParams(0, buttonHeight, 1.2f).apply {
            leftMargin = (4 * d).roundToInt()
        })
        root.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = (14 * d).roundToInt()
        })

        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }

        dialog.setContentView(ScrollView(host.appContext).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setBackgroundColor(colors[Ui.C_BG])
            addView(root, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(colors[Ui.C_BG]))
            setSoftInputMode(SOFT_INPUT_STATE_ALWAYS_VISIBLE or SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun submit() {
        val name = input.text?.toString()?.trim().orEmpty()
        when {
            name.isEmpty() -> showError("合集名不能为空")
            name.length > Limits.MAX_COLLECTION_NAME -> showError("最多 ${Limits.MAX_COLLECTION_NAME} 个字")
            else -> {
                Haptics.click(host.appContext)
                dialog.dismiss()
                onConfirm(name)
            }
        }
    }

    private fun showError(text: String) {
        error.text = text
        error.visibility = TextView.VISIBLE
        Haptics.warning(host.appContext)
    }

    fun show(): Dialog {
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
        input.requestFocus()
        return dialog
    }
}
