package com.dsh.watchreader.epub

import com.dsh.watchreader.diagnostics.AppLog
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.xmlpull.v1.XmlPullParser

internal enum class EpubEncryptionKind {
    /** IDPF font obfuscation: SHA-1 of the publication identifier, first 1040 bytes. */
    IDPF_FONT,

    /** Adobe font obfuscation: 16-byte UUID key, first 1024 bytes. */
    ADOBE_FONT,

    /** AES/other real DRM; this reader must not try to decrypt it. */
    DRM,
}

internal data class EpubEncryptedResource(
    val path: String,
    val kind: EpubEncryptionKind,
    val algorithm: String,
)

/** Result of META-INF/encryption.xml. Font obfuscation is not treated as DRM. */
internal class EpubEncryptionInfo(val resources: List<EpubEncryptedResource>) {
    private val byPath: Map<String, EpubEncryptedResource> = resources.associateBy { it.path }

    val hasDrm: Boolean get() = resources.any { it.kind == EpubEncryptionKind.DRM }

    fun find(path: String): EpubEncryptedResource? = byPath[path]

    companion object {
        val NONE = EpubEncryptionInfo(emptyList())
    }
}

/**
 * Parses the OCF encryption declaration.
 *
 * Only the two standard font-obfuscation algorithms are un-obfuscated. Any other
 * algorithm is reported as DRM and is left untouched; this parser never attempts
 * to bypass it.
 */
internal object EpubEncryptionParser {
    private const val TAG = "EpubEncryption"
    private const val MAX_XML_BYTES = 512L * 1024L
    private const val IDPF_ALGORITHM = "http://www.idpf.org/2008/embedding"
    private const val ADOBE_ALGORITHM = "http://ns.adobe.com/pdf/enc#RC"

    fun parse(archive: EpubArchive, opfPath: String): EpubEncryptionInfo {
        if (!archive.has("META-INF/encryption.xml")) return EpubEncryptionInfo.NONE
        val bytes = try {
            archive.read("META-INF/encryption.xml", MAX_XML_BYTES) ?: return EpubEncryptionInfo.NONE
        } catch (error: Exception) {
            // A malformed declaration is not a license to decrypt anything. Keep the
            // publication open, but rely on actual resource decoding to fail locally.
            AppLog.w(TAG, "encryption.xml unreadable ${AppLog.errorClass(error)}")
            return EpubEncryptionInfo.NONE
        }
        return parseBytes(bytes, opfPath)
    }

    /** Host-testable entry point; [opfPath] is accepted for future path fallbacks. */
    internal fun parseBytes(bytes: ByteArray, opfPath: String): EpubEncryptionInfo {
        val result = ArrayList<EpubEncryptedResource>()
        val parser = EpubXml.parser()
        var algorithm = ""
        var uri = ""
        try {
            parser.setInput(ByteArrayInputStream(bytes), null)
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (EpubXml.local(parser.name)) {
                        "EncryptedData" -> {
                            algorithm = ""
                            uri = ""
                        }
                        "EncryptionMethod" -> algorithm = attribute(parser, "Algorithm")
                        "CipherReference" -> uri = attribute(parser, "URI")
                    }
                } else if (event == XmlPullParser.END_TAG &&
                    EpubXml.local(parser.name) == "EncryptedData"
                ) {
                    val path = resolveUri(uri, opfPath)
                    if (path.isNotEmpty()) {
                        result.add(
                            EpubEncryptedResource(
                                path = path,
                                kind = kindOf(algorithm) ?: EpubEncryptionKind.DRM,
                                algorithm = algorithm,
                            ),
                        )
                    }
                    algorithm = ""
                    uri = ""
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            // Keep whatever was fully declared before the malformed tail. An entry
            // without a complete EncryptedData is not evidence of usable content.
            AppLog.w(TAG, "encryption.xml malformed")
        }
        return EpubEncryptionInfo(result)
    }

    private fun kindOf(algorithm: String): EpubEncryptionKind? = when (algorithm.trim()) {
        IDPF_ALGORITHM -> EpubEncryptionKind.IDPF_FONT
        ADOBE_ALGORITHM -> EpubEncryptionKind.ADOBE_FONT
        else -> null
    }

    private fun attribute(parser: XmlPullParser, name: String): String {
        for (index in 0 until parser.attributeCount) {
            if (EpubXml.local(parser.getAttributeName(index)).equals(name, ignoreCase = true)) {
                return parser.getAttributeValue(index).orEmpty()
            }
        }
        return ""
    }

    private fun resolveUri(uri: String, opfPath: String): String {
        if (uri.isBlank() || '\u0000' in uri) return ""
        val fromRoot = EpubPathResolver.resolve("", uri).trimStart('/')
        if (fromRoot.isNotEmpty() && ':' !in fromRoot) return fromRoot
        // Some older producers write a path relative to the OPF even though OCF
        // specifies the container root. Use it only as a fallback.
        return EpubPathResolver.resolve(EpubPathResolver.directory(opfPath), uri).trimStart('/')
    }

    /**
     * Un-obfuscates a font prefix for the two allowed algorithms.
     *
     * The caller must have already verified that the resource kind is not DRM.
     * Returns null for DRM or when the publication identifier cannot form a key.
     */
    fun unObfuscate(
        bytes: ByteArray,
        resource: EpubEncryptedResource?,
        uniqueIdentifier: String?,
    ): ByteArray? {
        if (resource == null) return bytes
        val key: ByteArray
        val prefix: Int
        when (resource.kind) {
            EpubEncryptionKind.IDPF_FONT -> {
                val identifier = uniqueIdentifier?.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
                if (identifier.isNullOrEmpty()) return null
                key = MessageDigest.getInstance("SHA-1").digest(identifier.toByteArray(Charsets.UTF_8))
                prefix = 1040
            }
            EpubEncryptionKind.ADOBE_FONT -> {
                val raw = uniqueIdentifier?.substringAfterLast(':').orEmpty().replace("-", "")
                if (raw.length != 32 || raw.any { it !in "0123456789abcdefABCDEF" }) return null
                key = ByteArray(16)
                for (index in 0 until 16) {
                    key[index] = raw.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                }
                prefix = 1024
            }
            EpubEncryptionKind.DRM -> return null
        }
        val output = bytes.copyOf()
        val limit = minOf(output.size, prefix)
        val xor = ByteArray(limit)
        for (index in 0 until limit) {
            xor[index] = (output[index].toInt() xor key[index % key.size].toInt()).toByte()
        }
        System.arraycopy(xor, 0, output, 0, limit)
        return output
    }
}
