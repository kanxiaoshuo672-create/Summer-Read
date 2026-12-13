package com.dsh.watchreader.imports

import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferAccessTokenTest {
    @Test
    fun generatedTokenHasFixedAlphabetAndLength() {
        val token = TransferAccessToken()
        assertEquals(12, token.value().length)
        assertTrue(token.value().all { it.isDigit() || it in 'A'..'Z' || it in 'a'..'z' })
        assertNotEquals(token.value(), TransferAccessToken().value())
    }

    @Test
    fun matchesOnlyTheExactPresentedToken() {
        val token = TransferAccessToken("AbC123")
        assertTrue(token.matches("AbC123"))
        assertFalse(token.matches(null))
        assertFalse(token.matches(""))
        assertFalse(token.matches("AbC12"))
        assertFalse(token.matches("AbC1234"))
        assertFalse(token.matches("abc123"))
    }

    @Test
    fun urlKeepsExistingQrContractAndHandlesUnknownHost() {
        val token = TransferAccessToken("AbC123")
        assertEquals("http://127.0.0.1:8888/?token=AbC123", token.url("http://127.0.0.1:8888"))
        assertNull(token.url(null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyConfiguredToken() {
        TransferAccessToken("")
    }
}
