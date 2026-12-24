package com.dsh.watchreader.ui.settings

import com.dsh.watchreader.viewmodel.ShelfSortMode

/**
 * 设置卡片的固定文案。
 *
 * 绘制层（SettingsCardRenderer）和控件层（SettingsView）都用这里的结果，避免只在一层
 * 补了开关类型、另一层没有文案——9.3.2 的「纯净阅读」就是这样变成了一张空白卡片。
 */
internal object SettingsCardText {
    fun txtChapterLimitTitle(): String = "TXT 章节分段"

    fun txtChapterLimitSubtitle(limit: Int): String = "每段 $limit 字"

    fun shelfSortModeTitle(): String = "排序方式"

    fun shelfSortModeSubtitle(mode: Int): String = ShelfSortMode.fromOrdinal(mode).label

    /** 开关卡片标题；震动反馈的标题来自字符串资源，不在这里。 */
    fun toggleTitle(type: Int): String = when (type) {
        SettingsCardSpec.T_TAP -> "点按翻页"
        SettingsCardSpec.T_CLEAN -> "排版净化"
        SettingsCardSpec.T_PURE_READING -> "纯净阅读"
        SettingsCardSpec.T_RECENT_ON_TOP -> "书架排序方式"
        SettingsCardSpec.T_CROWN_REVERSE -> "反转表冠方向"
        else -> ""
    }

    /**
     * 开关卡片副标题；表冠反转和书架排序开关需要当前状态。
     * 第二个参数保持旧调用语义（表冠反转），新增状态放在末尾以兼容既有测试。
     */
    fun toggleSubtitle(
        type: Int,
        crownReversed: Boolean = false,
        recentOnTop: Boolean = false,
    ): String = when (type) {
        SettingsCardSpec.T_TAP -> "上下半屏翻页"
        SettingsCardSpec.T_CLEAN -> "缩进与空行"
        SettingsCardSpec.T_PURE_READING -> "只保留正文"
        SettingsCardSpec.T_RECENT_ON_TOP -> {
            if (recentOnTop) "已启用 · 按所选方式排序" else "默认顺序"
        }
        SettingsCardSpec.T_CROWN_REVERSE -> if (crownReversed) "已开启" else "已关闭"
        else -> ""
    }
}
