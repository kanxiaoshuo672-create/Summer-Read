package com.dsh.watchreader.imports

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.regex.Pattern

internal object TransferHttpCodec {
    private const val MAX_HEAD_BYTES = 64 * 1024
    private const val MAX_HEADERS = 100
    private const val MAX_TARGET_CHARS = 8 * 1024
    private const val MAX_QUERY_PAIRS = 256
    private const val MAX_METHOD_CHARS = 16

    // Match Java String.split's treatment of trailing empty fields.
    private val headerLines = Pattern.compile("\r\n")
    private val requestLineFields = Pattern.compile(" +")
    private val queryPairs = Pattern.compile("&")

    class Request(
        @JvmField val method: String,
        @JvmField val path: String,
        @JvmField val query: Map<String, String>,
        @JvmField val headers: Map<String, String>
    )

    @JvmStatic
    @Throws(IOException::class)
    fun readRequest(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var previous3 = -1
        var previous2 = -1
        var previous1 = -1
        while (true) {
            val byte = input.read()
            if (byte == -1) break
            head.write(byte)
            if (byte == '\n'.code && previous1 == '\r'.code &&
                previous2 == '\n'.code && previous3 == '\r'.code
            ) break
            previous3 = previous2
            previous2 = previous1
            previous1 = byte
            if (head.size() > MAX_HEAD_BYTES) return null
        }
        if (head.size() == 0) return null
        val lines = headerLines.split(String(head.toByteArray(), Charsets.UTF_8))
        if (lines.isEmpty()) return null
        val firstLine = requestLineFields.split(lines[0])
        // Only origin-form HTTP/1.x requests are accepted. This rejects absolute
        // URI targets and HTTP/0.9 request lines before any routing happens.
        if (firstLine.size != 3) return null
        val method = firstLine[0]
        val target = firstLine[1]
        val version = firstLine[2]
        if (method.isEmpty() || method.length > MAX_METHOD_CHARS ||
            !method.all { it in 'A'..'Z' || it == '-' }
        ) {
            return null
        }
        if (version != "HTTP/1.0" && version != "HTTP/1.1") return null
        if (target.isEmpty() || target.length > MAX_TARGET_CHARS || !target.startsWith('/') ||
            target.any { it < ' ' || it == '\u007f' }
        ) {
            return null
        }
        val question = target.indexOf('?')
        val path = if (question >= 0) target.substring(0, question) else target
        val query = parseQuery(if (question >= 0) target.substring(question + 1) else "") ?: return null
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            if (lines[i].isEmpty()) continue
            if (headers.size >= MAX_HEADERS) return null
            val line = lines[i]
            val colon = line.indexOf(':')
            // Reject obsolete line folding and malformed headers instead of silently
            // ignoring them; a proxy and this server must agree on the request shape.
            if (colon <= 0 || line[0] == ' ' || line[0] == '\t') return null
            val key = line.substring(0, colon).trim { it <= ' ' }.lowercase(Locale.US)
            val value = line.substring(colon + 1).trim { it <= ' ' }
            if (key.isEmpty() || key.any { it <= ' ' || it == ':' } ||
                value.any { (it < ' ' && it != '\t') || it == '\u007f' }
            ) {
                return null
            }
            if (headers.put(key, value) != null &&
                (key == "content-length" || key == "transfer-encoding" || key == "host")
            ) {
                return null
            }
        }
        val contentLength = headers["content-length"]
        val transferEncoding = headers["transfer-encoding"]
        if (contentLength != null && transferEncoding != null) return null
        if (transferEncoding != null && !transferEncoding.equals("chunked", ignoreCase = true)) {
            return null
        }
        if (contentLength != null) {
            val raw = contentLength.trim()
            if (raw.isEmpty() || !raw.all { it in '0'..'9' }) return null
            if (raw.toLongOrNull() == null) return null
        }
        return Request(method, path, query, headers)
    }

    private fun parseQuery(raw: String): Map<String, String>? {
        val query = LinkedHashMap<String, String>()
        if (raw.isEmpty()) return query
        for (pair in queryPairs.split(raw)) {
            if (query.size >= MAX_QUERY_PAIRS) return null
            val equals = pair.indexOf('=')
            val key = if (equals >= 0) pair.substring(0, equals) else pair
            val value = if (equals >= 0) pair.substring(equals + 1) else ""
            query[decodeQueryComponent(key)] = decodeQueryComponent(value)
        }
        return query
    }

    @JvmStatic
    fun urlDecode(value: String?): String? = value?.let(::decodeQueryComponent)

    private fun decodeQueryComponent(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte == -1 && buffer.size() == 0) return null
            if (byte == -1 || byte == '\n'.code) break
            if (byte != '\r'.code) buffer.write(byte)
            if (buffer.size() > 8192) throw IOException("line too long")
        }
        return String(buffer.toByteArray(), Charsets.US_ASCII)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeJson(out: OutputStream, code: Int, status: String, message: String?) {
        val body = "{\"status\":\"$status\",\"message\":${jsonString(message)}}"
        writeBody(out, code, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8))
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeBody(out: OutputStream, code: Int, type: String?, body: ByteArray) {
        writeHead(out, code, type, body.size.toLong())
        out.write(body)
        out.flush()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeHead(out: OutputStream, code: Int, type: String?, length: Long, vararg extraHeaders: String) {
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
            if (!type.isNullOrEmpty()) append("Content-Type: ").append(type).append("\r\n")
            if (length >= 0) append("Content-Length: ").append(length).append("\r\n")
            append("Cache-Control: no-store\r\n")
            for (header in extraHeaders) append(header).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
    }

    private fun reason(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        409 -> "Conflict"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "OK"
    }

    @JvmStatic
    fun jsonString(value: String?): String {
        if (value == null) return "null"
        return buildString(value.length + 2) {
            append('"')
            for (character in value) {
                when (character) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (character < ' ') append(String.format(Locale.US, "\\u%04x", character.code))
                        else append(character)
                    }
                }
            }
            append('"')
        }
    }
}
