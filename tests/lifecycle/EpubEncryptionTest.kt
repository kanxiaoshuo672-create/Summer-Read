package com.dsh.watchreader.epub

import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EpubEncryptionTest {
    private val xml = """
        <encryption xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
          <enc:EncryptedData>
            <enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
            <enc:CipherData><enc:CipherReference URI="OPS/fonts/idpf%20one.ttf"/></enc:CipherData>
          </enc:EncryptedData>
          <enc:EncryptedData>
            <enc:EncryptionMethod Algorithm="http://ns.adobe.com/pdf/enc#RC"/>
            <enc:CipherData><enc:CipherReference URI="OPS/fonts/adobe.otf"/></enc:CipherData>
          </enc:EncryptedData>
          <enc:EncryptedData>
            <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes256-cbc"/>
            <enc:CipherData><enc:CipherReference URI="OPS/text/ch.xhtml"/></enc:CipherData>
          </enc:EncryptedData>
        </encryption>
    """.trimIndent()

    @Test
    fun parsesIdpfAdobeAndDrmAlgorithmsSeparately() {
        val info = EpubEncryptionParser.parseBytes(xml.toByteArray(), "OPS/book.opf")
        assertEquals(3, info.resources.size)
        assertEquals("OPS/fonts/idpf one.ttf", info.resources[0].path)
        assertEquals(EpubEncryptionKind.IDPF_FONT, info.resources[0].kind)
        assertEquals(EpubEncryptionKind.ADOBE_FONT, info.resources[1].kind)
        assertEquals(EpubEncryptionKind.DRM, info.resources[2].kind)
        assertEquals(true, info.hasDrm)
        assertNotNull(info.find("OPS/fonts/adobe.otf"))
    }

    @Test
    fun unObfuscatesIdpfAndAdobePrefixesWithoutTouchingTheRest() {
        val identifier = "urn:uuid:01234567-89ab-cdef-0123-456789abcdef"
        val original = ByteArray(2048) { (it * 31 and 0xFF).toByte() }

        val idpfKey = MessageDigest.getInstance("SHA-1").digest(identifier.toByteArray())
        val idpfStored = original.copyOf()
        for (index in 0 until 1040) idpfStored[index] = (idpfStored[index].toInt() xor idpfKey[index % 20].toInt()).toByte()
        val idpf = EpubEncryptedResource("x.ttf", EpubEncryptionKind.IDPF_FONT, "idpf")
        assertArrayEquals(original, EpubEncryptionParser.unObfuscate(idpfStored, idpf, identifier))

        val adobeHex = identifier.substringAfterLast(':').replace("-", "")
        val adobeKey = ByteArray(16) { adobeHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val adobeStored = original.copyOf()
        for (index in 0 until 1024) adobeStored[index] = (adobeStored[index].toInt() xor adobeKey[index % 16].toInt()).toByte()
        val adobe = EpubEncryptedResource("x.otf", EpubEncryptionKind.ADOBE_FONT, "adobe")
        assertArrayEquals(original, EpubEncryptionParser.unObfuscate(adobeStored, adobe, identifier))
    }

    @Test
    fun realDrmIsNeverDecryptedOrReturnedAsPlaintext() {
        val stored = byteArrayOf(1, 2, 3, 4)
        val drm = EpubEncryptedResource("ch.xhtml", EpubEncryptionKind.DRM, "aes")
        assertNull(EpubEncryptionParser.unObfuscate(stored, drm, "urn:uuid:x"))
        assertNull(
            EpubEncryptionParser.unObfuscate(
                stored,
                EpubEncryptedResource("x.ttf", EpubEncryptionKind.IDPF_FONT, "idpf"),
                null,
            ),
        )
    }
}
