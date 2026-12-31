package com.dsh.watchreader.locator

import com.dsh.watchreader.BookLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocatorFallbackTest {
    @Test
    fun recoveredLocatorWinsOverLegacyCoordinates() {
        assertEquals(
            LocatorFallbackDecision.Located(4, 9),
            LocatorFallback.choose(LocatorResolution.Located(4, 9), chapter = 1, offset = 2, percent = 3),
        )
    }

    @Test
    fun failedOrMissingLocatorFallsBackToCanonicalThenPercent() {
        assertEquals(
            LocatorFallbackDecision.Canonical(1, 2, LocatorFailure.TOO_LONG),
            LocatorFallback.choose(
                LocatorResolution.Failed(LocatorFailure.TOO_LONG),
                chapter = 1,
                offset = 2,
                percent = 3,
            ),
        )
        assertEquals(
            LocatorFallbackDecision.Canonical(1, 2, LocatorFailure.MISSING),
            LocatorFallback.choose(null, chapter = 1, offset = 2, percent = 3),
        )
        assertEquals(
            LocatorFallbackDecision.Percent(8, LocatorFailure.NOT_FOUND),
            LocatorFallback.choose(
                LocatorResolution.Failed(LocatorFailure.NOT_FOUND),
                chapter = null,
                offset = null,
                percent = 8,
            ),
        )
        assertEquals(
            LocatorFallbackDecision.Percent(0, LocatorFailure.MISSING),
            LocatorFallback.choose(null, chapter = -1, offset = 0, percent = 0),
        )
    }

    @Test
    fun invalidResultsNeverEscapeAndNoPositionMeansUnavailable() {
        assertEquals(
            LocatorFallbackDecision.Canonical(1, 2, LocatorFailure.INVALID_VALUE),
            LocatorFallback.choose(
                LocatorResolution.Located(-1, 2),
                chapter = 1,
                offset = 2,
                percent = 3,
            ),
        )
        assertEquals(
            LocatorFallbackDecision.Unavailable,
            LocatorFallback.choose(null, chapter = null, offset = null, percent = 101),
        )
        assertEquals(
            LocatorFallbackDecision.Unavailable,
            LocatorFallback.choose(null, chapter = 0, offset = null, percent = null),
        )
    }

    @Test
    fun failedResolutionIsNotMistakenForLocated() {
        val fallback = LocatorFallback.choose(
            LocatorResolution.Failed(LocatorFailure.MALFORMED),
            chapter = 7,
            offset = 0,
        )
        assertEquals(LocatorFallbackDecision.Canonical(7, 0, LocatorFailure.MALFORMED), fallback)
    }

    @Test
    fun optionalCapabilityCanAdvertiseTypeWithoutChangingLegacyBook() {
        val type = LocatorType.TXT_OFFSET
        val fake = object : BookLocator {
            override fun createLocator(chapter: Int, offset: Int): ReadingLocator? {
                if (chapter < 0 || offset < 0) return null
                return ReadingLocator.create(type, "chapter:$chapter offset:$offset")
            }

            override fun resolveLocator(locator: ReadingLocator): LocatorResolution =
                LocatorResolution.Failed(LocatorFailure.UNSUPPORTED_TYPE)
        }
        val created = fake.createLocator(2, 5)
        assertEquals(type, created?.locatorType)
        assertEquals(
            LocatorResolution.Failed(LocatorFailure.UNSUPPORTED_TYPE),
            fake.resolveLocator(created ?: error("missing locator")),
        )
        assertNull(fake.createLocator(-1, 0))
    }
}
