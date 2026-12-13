package com.dsh.watchreader.ui

import github.summer_moon.dsh.R
import kotlin.math.max
import kotlin.math.min

/**
 * 新手引导的纯 Kotlin 内容、几何和分页状态。
 *
 * 不依赖 Android View/Canvas：Host JVM 可以直接验证四页内容、圆屏边界、
 * 页码夹取和每页滚动位置；真正的绘制仍由 [OnboardingView] 用 Canvas 完成。
 */
internal data class OnboardingCard(
    val titleRes: Int,
    val bodyRes: Int,
)

internal data class OnboardingPage(
    val titleRes: Int,
    val subtitleRes: Int,
    val cards: List<OnboardingCard>,
    val noteRes: Int,
)

internal object OnboardingContent {
    /**
     * 每页只放两张卡片：导入、阅读手势、排版、管理各占一页，避免圆屏上堆叠
     * 三行以上内容。
     *
     * 文案只描述当前版本已实现的能力；本地导入、蓝牙传书和备份恢复都能在
     * 对应页面找到入口。不要在这里加入尚未实现的功能。
     */
    val pages: List<OnboardingPage> = listOf(
        OnboardingPage(
            titleRes = R.string.guide_start_title,
            subtitleRes = R.string.guide_start_subtitle,
            cards = listOf(
                OnboardingCard(R.string.guide_phone_title, R.string.guide_phone_body),
                OnboardingCard(R.string.guide_local_title, R.string.guide_local_body),
            ),
            noteRes = R.string.guide_start_note,
        ),
        OnboardingPage(
            titleRes = R.string.guide_read,
            subtitleRes = R.string.guide_read_subtitle,
            cards = listOf(
                OnboardingCard(R.string.guide_tap_title, R.string.guide_tap_body),
                OnboardingCard(R.string.guide_hold_title, R.string.guide_hold_body),
            ),
            noteRes = R.string.guide_read_note,
        ),
        OnboardingPage(
            titleRes = R.string.guide_comfort_title,
            subtitleRes = R.string.guide_comfort_subtitle,
            cards = listOf(
                OnboardingCard(R.string.guide_crown_title, R.string.guide_crown_body),
                OnboardingCard(R.string.guide_settings_title, R.string.guide_settings_body),
            ),
            noteRes = R.string.guide_comfort_note,
        ),
        OnboardingPage(
            titleRes = R.string.guide_space_title,
            subtitleRes = R.string.guide_space_subtitle,
            cards = listOf(
                OnboardingCard(R.string.guide_shelf_title, R.string.guide_shelf_body),
                OnboardingCard(R.string.guide_data_title, R.string.guide_data_body),
            ),
            noteRes = R.string.guide_space_note,
        ),
    )

    val maxCards: Int = pages.maxOf { it.cards.size }
}

internal data class OnboardingBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

internal data class OnboardingFrame(
    val width: Float,
    val height: Float,
    val radius: Float,
    val panel: OnboardingBounds,
    val skip: OnboardingBounds,
    val next: OnboardingBounds,
    val titleCenterY: Float,
    val subtitleCenterY: Float,
    val titleMaxWidth: Float,
    val titleMaxHeight: Float,
    val subtitleMaxWidth: Float,
    val subtitleMaxHeight: Float,
    val progressY: Float,
)

/**
 * 圆屏安全区。
 *
 * 面板、按钮和进度点全部落在 `Ui.roundScreenRadius()` 定义的圆内；标题宽度再按
 * 标题高度处的弦长收紧，避免小屏或长标题被圆角裁掉。数值只和屏幕尺寸有关，
 * 不读取资源或设置，因此可以跨分辨率做 Host 测试。
 */
internal object OnboardingGeometry {
    const val PANEL_HALF_WIDTH = 0.86f
    const val PANEL_TOP = -0.44f
    const val PANEL_BOTTOM = 0.45f
    const val TITLE_CENTER = -0.68f
    const val SUBTITLE_CENTER = -0.52f
    const val TITLE_MAX_WIDTH = 1.18f
    const val TITLE_MAX_HEIGHT = 0.20f
    const val SUBTITLE_MAX_WIDTH = 1.30f
    const val SUBTITLE_MAX_HEIGHT = 0.12f
    const val ACTION_TOP = 0.46f
    const val ACTION_BOTTOM = 0.77f
    const val ACTION_OUTER = 0.60f
    const val SKIP_INNER = 0.156f
    const val NEXT_INNER = 0.116f
    const val PROGRESS = 0.88f

    fun frameFor(width: Float, height: Float): OnboardingFrame {
        val w = max(0f, width)
        val h = max(0f, height)
        val radius = min(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f
        return OnboardingFrame(
            width = w,
            height = h,
            radius = radius,
            panel = OnboardingBounds(
                cx - PANEL_HALF_WIDTH * radius,
                cy + PANEL_TOP * radius,
                cx + PANEL_HALF_WIDTH * radius,
                cy + PANEL_BOTTOM * radius,
            ),
            skip = OnboardingBounds(
                cx - ACTION_OUTER * radius,
                cy + ACTION_TOP * radius,
                cx - SKIP_INNER * radius,
                cy + ACTION_BOTTOM * radius,
            ),
            next = OnboardingBounds(
                cx - NEXT_INNER * radius,
                cy + ACTION_TOP * radius,
                cx + ACTION_OUTER * radius,
                cy + ACTION_BOTTOM * radius,
            ),
            titleCenterY = cy + TITLE_CENTER * radius,
            subtitleCenterY = cy + SUBTITLE_CENTER * radius,
            titleMaxWidth = TITLE_MAX_WIDTH * radius,
            titleMaxHeight = TITLE_MAX_HEIGHT * radius,
            subtitleMaxWidth = SUBTITLE_MAX_WIDTH * radius,
            subtitleMaxHeight = SUBTITLE_MAX_HEIGHT * radius,
            progressY = cy + PROGRESS * radius,
        )
    }
}

/**
 * 页码和每页滚动偏移的唯一状态源。
 *
 * 所有入口（滑动、按钮、返回键）都经过 [goTo]，因此快速连续操作不会越界；
 * 切页时保存当前页偏移并恢复目标页偏移，尺寸变化后再由 [clampScroll] 夹到新范围。
 */
internal class OnboardingPager(private val pageCount: Int) {
    init {
        require(pageCount > 0) { "onboarding needs at least one page" }
    }

    var page: Int = 0
        private set

    var scroll: Float = 0f
        private set

    private val offsets = FloatArray(pageCount)

    fun goTo(index: Int): Boolean {
        if (index !in 0 until pageCount || index == page) return false
        offsets[page] = scroll
        page = index
        scroll = offsets[index]
        return true
    }

    fun moveBy(delta: Int): Boolean = goTo(page + delta)

    fun setScroll(value: Float, maxScroll: Float): Boolean {
        val bounded = value.coerceIn(0f, max(0f, maxScroll))
        if (bounded == scroll) return false
        scroll = bounded
        offsets[page] = bounded
        return true
    }

    fun clampScroll(maxScroll: Float): Boolean {
        val bounded = scroll.coerceIn(0f, max(0f, maxScroll))
        offsets[page] = bounded
        if (bounded == scroll) return false
        scroll = bounded
        return true
    }
}
