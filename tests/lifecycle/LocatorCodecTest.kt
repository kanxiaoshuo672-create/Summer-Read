package com.dsh.watchreader.locator

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocatorCodecTest {
    @Test
    fun wireNamesAndCreationVersionAreStable() {
        assertEquals("epub_cfi", LocatorType.EPUB_CFI.wireName)
        assertEquals("txt_offset", LocatorType.TXT_OFFSET.wireName)
        assertEquals(LocatorType.EPUB_CFI, LocatorType.fromWireName("epub_cfi"))
        assertNull(LocatorType.fromWireName("EPUB_CFI"))
        assertNull(LocatorType.fromWireName(null))

        val locator = ReadingLocator.create(LocatorType.TXT_OFFSET, "chapter:1 offset:2")
        assertNotNull(locator)
        assertEquals(ReadingLocator.CURRENT_VERSION, locator!!.locatorVersion)
    }

    @Test
    fun codecUsesRequiredFieldsAndRoundTripsUtf16Values() {
        val cases = listOf(
            LocatorType.EPUB_CFI to "epubcfi(/6/4[chap01]!/4/2/1:3)",
            LocatorType.TXT_OFFSET to "{\"chapter\":3,\"offset\":2,\"context\":\"😀\"}",
        )
        for ((type, value) in cases) {
            val locator = checkNotNull(ReadingLocator.create(type, value))
            val encoded = checkNotNull(LocatorCodec.encode(locator))
            val json = JSONObject(encoded)
            assertEquals(
                setOf("locatorVersion", "locatorType", "locatorValue"),
                json.keys().asSequence().toSet(),
            )
            assertEquals(type.wireName, json.getString("locatorType"))
            assertEquals(value, json.getString("locatorValue"))
            assertEquals(locator, LocatorCodec.decode(encoded))
        }
        // Emoji 的两个代理项都必须保留，不能按 code point 截断或改写。
        val emoji = checkNotNull(ReadingLocator.create(LocatorType.TXT_OFFSET, "😀a"))
        assertEquals(3, emoji.locatorValue.length)
        assertEquals(emoji, LocatorCodec.decode(LocatorCodec.encode(emoji)))
    }

    @Test
    fun malformedPayloadsAreRejectedWithSpecificFailures() {
        assertRejected(null, LocatorFailure.MISSING)
        assertRejected("   ", LocatorFailure.MISSING)
        assertRejected("{", LocatorFailure.MALFORMED)
        assertRejected("[]", LocatorFailure.MALFORMED)
        assertRejected("{}", LocatorFailure.MALFORMED)
        assertRejected("""{"locatorVersion":1}""", LocatorFailure.MALFORMED)
        assertRejected(
            """{"locatorVersion":"1","locatorType":"epub_cfi","locatorValue":"x"}""",
            LocatorFailure.MALFORMED,
        )
        assertRejected(
            """{"locatorVersion":1.5,"locatorType":"epub_cfi","locatorValue":"x"}""",
            LocatorFailure.MALFORMED,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":3,"locatorValue":"x"}""",
            LocatorFailure.MALFORMED,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":"unknown","locatorValue":"x"}""",
            LocatorFailure.UNSUPPORTED_TYPE,
        )
        assertRejected(
            """{"locatorVersion":2,"locatorType":"epub_cfi","locatorValue":"x"}""",
            LocatorFailure.UNSUPPORTED_VERSION,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":"epub_cfi"}""",
            LocatorFailure.MALFORMED,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":"epub_cfi","locatorValue":7}""",
            LocatorFailure.MALFORMED,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":"epub_cfi","locatorValue":""}""",
            LocatorFailure.INVALID_VALUE,
        )
        assertRejected(
            """{"locatorVersion":1,"locatorType":"epub_cfi","locatorValue":"a\u0000b"}""",
            LocatorFailure.INVALID_VALUE,
        )
        assertRejected("x".repeat(LocatorCodec.MAX_ENCODED_CHARS + 1), LocatorFailure.TOO_LONG)
    }

    @Test
    fun oversizedOrStructurallyInvalidLocatorsDoNotEncode() {
        assertNull(LocatorCodec.encode(null))
        assertNull(LocatorCodec.encode(ReadingLocator(2, LocatorType.EPUB_CFI, "epubcfi(/6)")))
        assertNull(LocatorCodec.encode(ReadingLocator(1, LocatorType.EPUB_CFI, "")))
        assertNull(LocatorCodec.encode(ReadingLocator(1, LocatorType.EPUB_CFI, "a\nb")))
        assertNull(LocatorCodec.encode(ReadingLocator(1, LocatorType.EPUB_CFI, "x".repeat(4097))))
        // 4096 个引号本身合法，但 JSON 转义后超过整串上限，必须放弃而不是截断。
        assertNull(LocatorCodec.encode(ReadingLocator(1, LocatorType.TXT_OFFSET, "\"".repeat(4096))))
    }

    @Test
    fun unpairedSurrogatesAreRejectedWhilePairsAreAccepted() {
        assertNull(ReadingLocator.create(LocatorType.TXT_OFFSET, "x\uD83D"))
        assertNull(ReadingLocator.create(LocatorType.TXT_OFFSET, "\uDE00x"))
        val valid = ReadingLocator.create(LocatorType.TXT_OFFSET, "x😀y")
        assertNotNull(valid)
    }

    @Test
    fun encodedLengthBoundaryIsEnforced() {
        val valid = checkNotNull(ReadingLocator.create(LocatorType.TXT_OFFSET, "a".repeat(4096)))
        val encoded = checkNotNull(LocatorCodec.encode(valid))
        val padded = encoded + " ".repeat(LocatorCodec.MAX_ENCODED_CHARS - encoded.length)
        assertEquals(valid, LocatorCodec.decode(padded))
        assertRejected(padded + " ", LocatorFailure.TOO_LONG)
    }

    private fun assertRejected(raw: String?, reason: LocatorFailure) {
        assertEquals(
            LocatorCodec.DecodeResult.Rejected(reason),
            LocatorCodec.decodeResult(raw),
        )
    }
}
