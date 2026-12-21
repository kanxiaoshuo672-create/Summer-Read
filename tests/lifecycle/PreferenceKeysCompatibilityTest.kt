package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.backup.ReadingBackupFormat
import org.junit.Assert.assertEquals
import org.junit.Test

/** These strings are persisted user data. Changing one silently breaks upgrades. */
class PreferenceKeysCompatibilityTest {
    @Test
    fun readingKeysStayAtTheirHistoricalNames() {
        assertEquals("onboardingDone", ReadingPreferenceKeys.ONBOARDING_DONE)
        assertEquals("font", ReadingPreferenceKeys.FONT_SIZE)
        assertEquals("line", ReadingPreferenceKeys.LINE_SPACING)
        assertEquals("theme", ReadingPreferenceKeys.THEME)
        assertEquals("tapPage", ReadingPreferenceKeys.TAP_TO_PAGE)
        assertEquals("haptics", ReadingPreferenceKeys.HAPTICS)
        assertEquals("hapticStrength", ReadingPreferenceKeys.HAPTIC_STRENGTH)
        assertEquals("clean", ReadingPreferenceKeys.CLEAN_TEXT)
        assertEquals("fontface", ReadingPreferenceKeys.FONT_FACE)
        assertEquals("autospeed", ReadingPreferenceKeys.AUTO_SPEED)
        assertEquals("crownSensitivity", ReadingPreferenceKeys.CROWN_SENSITIVITY)
        assertEquals("crownDirectionReversed", ReadingPreferenceKeys.CROWN_REVERSED)
        assertEquals("touchSensitivity", ReadingPreferenceKeys.TOUCH_SENSITIVITY)
        assertEquals("txtChapterLimit", ReadingPreferenceKeys.TXT_CHAPTER_LIMIT)
        assertEquals("dpi", ReadingPreferenceKeys.DPI)
        assertEquals("uiscale", ReadingPreferenceKeys.LEGACY_UI_SCALE)
        assertEquals("bright", ReadingPreferenceKeys.BRIGHTNESS)
        assertEquals("lastbook", ReadingPreferenceKeys.LAST_BOOK)
        assertEquals("reading", ReadingPreferenceKeys.READING_ACTIVE)
        assertEquals("sec_total", ReadingPreferenceKeys.TOTAL_SECONDS)
        assertEquals("d:", ReadingPreferenceKeys.DAY_PREFIX)
        assertEquals("sec:", ReadingPreferenceKeys.BOOK_SECONDS_PREFIX)
        assertEquals("bm:", ReadingPreferenceKeys.BOOKMARK_PREFIX)
        assertEquals("pin:", ReadingPreferenceKeys.PINNED_PREFIX)
        assertEquals("p:", ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX)
        assertEquals("ch:", ReadingPreferenceKeys.CHAPTER_PREFIX)
        assertEquals("of:", ReadingPreferenceKeys.OFFSET_PREFIX)
        assertEquals("pc:", ReadingPreferenceKeys.PERCENT_PREFIX)
        assertEquals("ct:", ReadingPreferenceKeys.TITLE_PREFIX)
        assertEquals("t:", ReadingPreferenceKeys.LAST_READ_PREFIX)
        assertEquals("session.pending.v1", ReadingPreferenceKeys.PENDING_CHUNKS)
        assertEquals("session.settled.v1", ReadingPreferenceKeys.APPLIED_CHUNKS)
    }

    @Test
    fun backupWireFormatStaysBackwardCompatible() {
        assertEquals(1, ReadingBackupFormat.LEGACY)
        assertEquals(2, ReadingBackupFormat.CURRENT)
        assertEquals("Summer Read", ReadingBackupFormat.APP_NAME)
        assertEquals("sha256-head-tail-64k-v1", ReadingBackupFormat.FINGERPRINT_ALGORITHM)
        assertEquals("backup.pending.v1", ReadingBackupFormat.PENDING_KEY)
    }
}
