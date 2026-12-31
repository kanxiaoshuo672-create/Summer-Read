package com.dsh.watchreader

import com.dsh.watchreader.viewmodel.model
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.lifecycle.ViewModel
import com.dsh.watchreader.lifecycle.LifecycleScope
import com.dsh.watchreader.viewmodel.ReaderModelStore
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/** 支持自绘与子控件的界面基类；M3E 入场使用轻微弹性缩放。 */
internal abstract class Screen(host: ScreenHost) : FrameLayout(host.appContext) {
    @JvmField
    internal val host: ScreenHost = host

    private val models = ReaderModelStore()

    /**
     * 只在 View 附着窗口期间存活。重复 attach 会先取消旧作用域，
     * detach 会取消所有 StateFlow 收集；重新 attach 时子类重新注册收集。
     */
    private val attachment = LifecycleScope("screen")

    internal inline fun <reified T : ViewModel> screenModel(noinline create: () -> T): T =
        modelOwner().model(create)

    internal fun modelOwner() = models

    internal fun clearModels() = models.clear()

    protected fun <T> renderState(state: StateFlow<T>, render: (T) -> Unit) {
        launchWhileAttached { state.collect(render) }
    }

    protected fun launchWhileAttached(action: suspend () -> Unit) {
        attachment.launch(action)
    }

    private var enterScale = 1f
    private var enterStarted = false
    private var enterAnimator: ValueAnimator? = null

    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var edge = false
    private var edgeLeft = false
    private var swiping = false

    init {
        setWillNotDraw(false)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        setBackgroundColor(Ui.palette(host.appContext)[0])
    }

    protected override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // start() 会取消任何上一次未 detach 的作用域，避免重复 attach 跑两份收集。
        attachment.start()
        requestFocus()
        startEnter()
    }

    /** M3E 的弹性入场：只做缩放，避免 saveLayer 在小屏上的额外开销。 */
    private fun startEnter() {
        if (enterStarted) return
        enterStarted = true
        if (!ValueAnimator.areAnimatorsEnabled()) return
        enterScale = 0.96f
        val animator = ValueAnimator.ofFloat(0.96f, 1f)
        enterAnimator = animator
        animator.duration = 260
        animator.interpolator = OvershootInterpolator(0.6f)
        animator.addUpdateListener {
            enterScale = it.animatedValue as Float
            invalidate()
        }
        animator.start()
    }

    override fun draw(c: Canvas) {
        if (abs(enterScale - 1f) > 0.001f) {
            c.save()
            c.scale(enterScale, enterScale, width / 2f, height / 2f)
            super.draw(c)
            c.restore()
        } else {
            super.draw(c)
        }
    }

    protected override fun onDetachedFromWindow() {
        attachment.cancel()
        enterAnimator?.cancel()
        animate().cancel()
        enterScale = 1f
        alpha = 1f
        translationX = 0f
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) requestFocus()
    }

    /** 是否允许左右边缘滑动返回；阅读页覆写为 false。 */
    protected open fun swipeBackEnabled(): Boolean = true

    /**
     * 当前页面是否要求保持亮屏。
     *
     * 默认普通页面不常亮，由 Android 系统屏幕超时决定；阅读页按现有阅读习惯
     * 覆写为 true，离开阅读页时由导航统一撤销 Window flag。
     */
    internal open fun keepScreenOn(): Boolean = false

    /**
     * 当前触摸起点是否还允许触发应用内边缘返回。
     *
     * 目录页在真实快滑轨道起点会让渡这个竞争；其他位置默认保持不变。
     */
    internal open fun allowsEdgeBackStart(x: Float, y: Float): Boolean = true

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!swipeBackEnabled()) return super.dispatchTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownX = e.x
                swipeDownY = e.y
                val w = width.toFloat()
                val edgeStart = allowsEdgeBackStart(e.x, e.y)
                edgeLeft = edgeStart && swipeDownX < w * 0.09f
                edge = edgeStart && (edgeLeft || swipeDownX > w * 0.91f)
                swiping = false
                animate().cancel()
                translationX = 0f
                // A tap at the rim still reaches the underlying control.
            }
            MotionEvent.ACTION_MOVE -> if (edge) {
                val dx = e.x - swipeDownX
                val dy = e.y - swipeDownY
                // 左缘只接受向右滑、右缘只接受向左滑；反向手势还给页面内容。
                val correctDirection = if (edgeLeft) dx > 0f else dx < 0f
                if (!swiping && correctDirection && abs(dx) > Ui.dp(host.appContext, 30f) &&
                    abs(dx) > abs(dy) * 1.4f
                ) {
                    swiping = true
                    val cancel = MotionEvent.obtain(e)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                }
                if (swiping) {
                    val limit = Ui.dp(host.appContext, 18f)
                    translationX = dx.coerceIn(-limit, limit)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> if (edge) {
                val back = swiping
                edge = false
                swiping = false
                animate().translationX(0f).setDuration(110).start()
                if (back) {
                    onBack()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                edge = false
                swiping = false
                animate().translationX(0f).setDuration(110).start()
            }
        }
        return super.dispatchTouchEvent(e)
    }

    open fun handleRotary(e: MotionEvent): Boolean = false

    open fun handleKey(code: Int): Boolean = false

    /** 返回 true 表示自己处理了返回键。 */
    open fun onBack(): Boolean = false

    open fun onShown() {}

    /** 宿主退到后台时调用，用于及时落盘。 */
    open fun onPause() {}

    /** 宿主回到前台时调用。 */
    open fun onResume() {}
}
