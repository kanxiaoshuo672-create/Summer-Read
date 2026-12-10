package com.dsh.watchreader.data.preferences

/**
 * 旧版 SharedPreferences 键名集中定义。
 *
 * 这些字符串是用户升级兼容性的一部分，不能被“更整洁”的命名替换。
 */
internal object ReadingPreferenceKeys {
    const val ONBOARDING_DONE = "onboardingDone"
    const val FONT_SIZE = "font"
    const val LINE_SPACING = "line"
    const val THEME = "theme"
    const val TAP_TO_PAGE = "tapPage"
    const val HAPTICS = "haptics"
    const val HAPTIC_STRENGTH = "hapticStrength"
    const val CLEAN_TEXT = "clean"
    const val FONT_FACE = "fontface"
    const val AUTO_SPEED = "autospeed"
    const val CROWN_SENSITIVITY = "crownSensitivity"
    const val CROWN_REVERSED = "crownDirectionReversed"
    const val TOUCH_SENSITIVITY = "touchSensitivity"
    const val DPI = "dpi"
    const val LEGACY_UI_SCALE = "uiscale"
    const val BRIGHTNESS = "bright"

    const val LAST_BOOK = "lastbook"
    const val READING_ACTIVE = "reading"
    const val TOTAL_SECONDS = "sec_total"
    const val DAY_PREFIX = "d:"
    const val BOOK_SECONDS_PREFIX = "sec:"
    const val BOOKMARK_PREFIX = "bm:"
    const val PINNED_PREFIX = "pin:"
    const val LEGACY_OFFSET_PREFIX = "p:"
    const val CHAPTER_PREFIX = "ch:"
    const val OFFSET_PREFIX = "of:"
    const val PERCENT_PREFIX = "pc:"
    const val TITLE_PREFIX = "ct:"
    const val LAST_READ_PREFIX = "t:"
    const val PENDING_CHUNKS = "session.pending.v1"
    const val APPLIED_CHUNKS = "session.settled.v1"

    /** 手动合集与自动合并豁免；存在同一个 reader 文件里，随阅读数据一起恢复。 */
    const val COLLECTIONS = "collections.v1"
    const val AUTO_IGNORE = "autoignore.v1"
}
