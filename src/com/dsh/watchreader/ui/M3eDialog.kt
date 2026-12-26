package com.dsh.watchreader.ui

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

/**
 * 手表端 M3E 对话框。
 *
 * 全屏 `surfaceContainerHigh` 容器、居中标题与说明、底部整宽胶囊按钮（主操作填充、
 * 次操作文字按钮）。蓝牙接收、连接、取消传输都从这里创建，页面只负责文案和回调，
 * 不再各自用 AlertDialog 拼出不同的间距、字阶和按钮样式。
 */
internal object M3eDialogs {
    /**
     * 展示一个 M3E 对话框并返回它，调用方可以继续挂 dismiss 监听。
     *
     * [onDismiss] 只在“拒绝/取消/返回键”时触发；点主按钮只触发 [onConfirm]。
     */
    @JvmStatic
    fun show(
        host: ScreenHost,
        title: CharSequence,
        message: CharSequence,
        meta: CharSequence?,
        confirmLabel: CharSequence,
        dismissLabel: CharSequence?,
        destructive: Boolean = false,
        onConfirm: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ): Dialog {
        val app = host.appContext
        val d = Ui.unit(app)
        val colors = Ui.palette(app)
        val dialog = Dialog(app, android.R.style.Theme_DeviceDefault_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)

        var resolved = false
        val root = FrameLayout(app).apply { setBackgroundColor(colors[Ui.C_SURFACE_HIGH]) }
        val column = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(d, 20f), 0, dp(d, 18f))
        }

        // 文案区可滚动：超长文件名或系统大字体会占满中间，操作按钮始终留在圆屏底部。
        val content = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val titleView = headline(app, title, colors)
        content.addView(
            titleView,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )
        content.addView(
            paragraph(app, message, colors[Ui.C_ON_SURFACE_VARIANT], d, Ui.sp(app, 12f)),
            margin(MATCH_PARENT, WRAP_CONTENT, d, top = 8f).apply {
                leftMargin = dp(d, 24f)
                rightMargin = dp(d, 24f)
            },
        )
        if (meta != null) {
            content.addView(
                paragraph(app, meta, Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 200), d, Ui.sp(app, 10.5f)),
                margin(MATCH_PARENT, WRAP_CONTENT, d, top = 4f).apply {
                    leftMargin = dp(d, 24f)
                    rightMargin = dp(d, 24f)
                },
            )
        }
        val scroller = ScrollView(app).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        scroller.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val actions = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(d, 30f), 0, dp(d, 30f), 0)
        }
        val primary = actionButton(host, confirmLabel, d, 42f) {
            if (resolved) return@actionButton
            resolved = true
            Haptics.click(app)
            dialog.dismiss()
            onConfirm()
        }.apply {
            backgroundTintList = ColorStateList.valueOf(
                if (destructive) colors[Ui.C_ERROR] else colors[Ui.C_PRIMARY],
            )
            setTextColor(if (destructive) colors[Ui.C_ON_ERROR] else colors[Ui.C_ON_PRIMARY])
        }
        actions.addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, dp(d, 42f)))

        if (dismissLabel != null) {
            val secondary = actionButton(host, dismissLabel, d, 36f) {
                if (resolved) return@actionButton
                resolved = true
                Haptics.tick(app)
                dialog.dismiss()
                onDismiss()
            }.apply {
                backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                setTextColor(colors[Ui.C_PRIMARY])
                rippleColor = ColorStateList.valueOf(Ui.withAlpha(colors[Ui.C_PRIMARY], 40))
            }
            actions.addView(
                secondary,
                LinearLayout.LayoutParams(MATCH_PARENT, dp(d, 36f)).apply {
                    topMargin = dp(d, 6f)
                },
            )
        }
        column.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitRoundInsets(root, titleView, actions, d)
        }
        dialog.setContentView(root)
        dialog.setOnCancelListener {
            if (resolved) return@setOnCancelListener
            resolved = true
            onDismiss()
        }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH_PARENT, MATCH_PARENT)
            setGravity(Gravity.CENTER)
            setDimAmount(0f)
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        }
        dialog.setOnShowListener {
            // 部分手表 ROM 会忽略 show 前的 setLayout，显示后再钉一次全屏。
            dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
            animateIn(column)
        }
        dialog.show()
        return dialog
    }

    private fun headline(app: android.content.Context, title: CharSequence, colors: IntArray): TextView =
        TextView(app).apply {
            text = title
            gravity = Gravity.CENTER
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            typeface = Ui.TITLE_FACE
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(app, 19f))
            setTextColor(colors[Ui.C_ON_SURFACE])
            setPadding(dp(Ui.unit(app), 20f), 0, dp(Ui.unit(app), 20f), 0)
        }

    private fun paragraph(
        app: android.content.Context,
        text: CharSequence,
        color: Int,
        d: Float,
        size: Float,
    ): TextView = TextView(app).apply {
        this.text = text
        gravity = Gravity.CENTER
        typeface = Ui.BODY_FACE
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        setTextColor(color)
        setLineSpacing(2 * d, 1f)
        includeFontPadding = false
    }

    /** 主/次操作共用的胶囊按钮；颜色由调用方按语义覆盖。 */
    private fun actionButton(
        host: ScreenHost,
        label: CharSequence,
        d: Float,
        height: Float,
        onClick: () -> Unit,
    ): MaterialButton = M3eControls.button(host, label) { onClick() }.apply {
        isAllCaps = false
        insetTop = 0
        insetBottom = 0
        includeFontPadding = false
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(d, 12f), 0, dp(d, 12f), 0)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(host.appContext, 13f))
        cornerRadius = dp(d, height / 2f)
        elevation = 0f
        stateListAnimator = null
    }

    /**
     * 圆屏顶部/底部的可视弦宽不同；按标题栏与按钮栏实际 Y 区间分别求左右内缩，
     * 而不是在贴弧的位置硬写 20/30dp。布局变化时重算，值不变就不触发下一轮布局。
     */
    private fun fitRoundInsets(root: View, title: TextView, actions: LinearLayout, d: Float) {
        if (root.width <= 0 || root.height <= 0 || title.height <= 0 || actions.height <= 0) return
        val width = root.width.toFloat()
        val height = root.height.toFloat()
        val titleSpan = verticalSpan(root, title)
        val actionSpan = verticalSpan(root, actions)
        val titleInset = maxOf(
            Ui.roundScreenInset(width, height, titleSpan.first, 2 * d),
            Ui.roundScreenInset(width, height, titleSpan.second, 2 * d),
        )
        val actionInset = maxOf(
            Ui.roundScreenInset(width, height, actionSpan.first, 2 * d),
            Ui.roundScreenInset(width, height, actionSpan.second, 2 * d),
        )
        val titlePad = maxOf(dp(d, 20f), titleInset.roundToInt())
        val actionPad = maxOf(dp(d, 30f), actionInset.roundToInt())
        if (title.paddingLeft != titlePad || title.paddingRight != titlePad) {
            title.setPadding(titlePad, 0, titlePad, 0)
        }
        if (actions.paddingLeft != actionPad || actions.paddingRight != actionPad) {
            actions.setPadding(actionPad, 0, actionPad, 0)
        }
    }

    private fun verticalSpan(root: View, child: View): Pair<Float, Float> {
        val childLoc = IntArray(2)
        val rootLoc = IntArray(2)
        child.getLocationInWindow(childLoc)
        root.getLocationInWindow(rootLoc)
        val top = (childLoc[1] - rootLoc[1]).toFloat()
        return top to (top + child.height)
    }

    private fun animateIn(root: View) {
        // M3E 强调曲线：短距离、无回弹，弹出更干脆，和按钮/开关的按压动画一致。
        root.scaleX = 0.96f
        root.scaleY = 0.96f
        root.alpha = 0.72f
        root.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(200)
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
    }

    private fun margin(width: Int, height: Int, d: Float, top: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height).apply { topMargin = dp(d, top) }

    private fun dp(d: Float, value: Float): Int = (value * d).roundToInt()
}
