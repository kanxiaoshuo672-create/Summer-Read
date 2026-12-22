package com.dsh.watchreader.ui.settings

/**
 * 设置卡片的固定文案。
 *
 * 绘制层（SettingsCardRenderer）和控件层（SettingsView）都用这里的结果，避免只在一层
 * 补了开关类型、另一层没有文案——9.3.2 的「纯净阅读」就是这样变成了一张空白卡片。
 */
internal object SettingsCardText {
    fun txtChapterLimitTitle(): String = "TXT 章节分段"

    fun txtChapterLimitSubtitle(limit: Int): String = "每段 $limit 字"

    /** 开关卡片标题；震动反馈的标题来自字符串资源，不在这里。 */
    fun toggleTitle(type: Int): String = when (type) {
        SettingsCardSpec.T_TAP -> "点按翻页"
        SettingsCardSpec.T_CLEAN -> "排版净化"
        SettingsCardSpec.T_PURE_READING -> "纯净阅读"
        SettingsCardSpec.T_CROWN_REVERSE -> "反转表冠方向"
        else -> ""
    }

    /** 开关卡片副标题；只有反转表冠需要当前开关状态。 */
    fun toggleSubtitle(type: Int, crownReversed: Boolean = false): String = when (type) {
        SettingsCardSpec.T_TAP -> "上下半屏翻页"
        SettingsCardSpec.T_CLEAN -> "缩进与空行"
        SettingsCardSpec.T_PURE_READING -> "只保留正文"
        SettingsCardSpec.T_CROWN_REVERSE -> if (crownReversed) "已开启" else "已关闭"
        else -> ""
    }
}
