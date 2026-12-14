package com.dsh.watchreader.imports

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 传书服务的真实 Socket 测试（host JVM，无 Android 依赖）。
 *
 * 覆盖单连接、并发、连接上限、慢客户端、非法请求、上传中断、大文件、运行中停止
 * 以及停止后立即重启。所有测试使用临时端口（0）和临时目录，不触碰用户数据。
 */
class TransferServerTest {
    @Rule
    @JvmField
    val temp = TemporaryFolder()

    private lateinit var books: File
    private var server: TransferServer? = null
    private val events = Collections.synchronizedList(mutableListOf<String>())

    private val trustAllSocketFactory: SSLSocketFactory by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
        }.socketFactory
    }

    private fun openSocket(port: Int = checkNotNull(server).port(), timeoutMs: Int = 5_000): SSLSocket {
        val socket = trustAllSocketFactory.createSocket("127.0.0.1", port) as SSLSocket
        socket.soTimeout = timeoutMs
        socket.startHandshake()
        return socket
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
    }

    private fun start(
        config: TransferServer.Config = TransferServer.Config.DEFAULT,
        directory: File = temp.newFolder("books"),
    ): TransferServer {
        books = directory
        val listener = object : TransferServer.Listener {
            override fun onUploadStarted(name: String?, totalBytes: Long) {
                events.add("started:$name")
            }
            override fun onUploadProgress(name: String?, progress: Float, bytesRead: Long, totalBytes: Long) = Unit
            override fun onUploadSaved(name: String?) {
                events.add("saved:$name")
            }
            override fun onUploadAborted() {
                events.add("aborted")
            }
            override fun onBookDeleted(name: String?) {
                events.add("deleted:$name")
            }
        }
        val created = TransferServer(directory, "<html>test</html>", listener, config)
        created.setAddressProvider { "192.0.2.10" }
        assertTrue("server must bind an ephemeral port", created.startWith(intArrayOf(0)))
        assertTrue("LAN transfer must use HTTPS", created.host()?.startsWith("https://192.0.2.10:") == true)
        server = created
        return created
    }

    private data class Response(val status: Int, val headers: String, val body: ByteArray) {
        val text: String get() = String(body, Charsets.UTF_8)
    }

    private fun parse(raw: ByteArray): Response {
        val text = String(raw, Charsets.ISO_8859_1)
        val split = text.indexOf("\r\n\r\n")
        val head = if (split >= 0) text.substring(0, split) else text
        val rawBody = if (split >= 0) raw.copyOfRange(split + 4, raw.size) else ByteArray(0)
        val status = head.lineSequence().firstOrNull()
            ?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: -1
        return Response(status, head, rawBody)
    }

    private fun exchange(
        path: String,
        method: String = "GET",
        body: ByteArray? = null,
        headers: List<Pair<String, String>> = emptyList(),
        timeoutMs: Int = 5_000,
    ): Response {
        val current = checkNotNull(server)
        openSocket(current.port(), timeoutMs).use { socket ->
            val out = socket.getOutputStream()
            val head = StringBuilder()
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            head.append("Host: 127.0.0.1\r\nConnection: close\r\n")
            if (body != null) head.append("Content-Length: ").append(body.size).append("\r\n")
            for ((name, value) in headers) head.append(name).append(": ").append(value).append("\r\n")
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.UTF_8))
            if (body != null) out.write(body)
            out.flush()
            return parse(socket.getInputStream().readBytes())
        }
    }

    private fun rawExchange(raw: ByteArray, timeoutMs: Int = 5_000): ByteArray {
        val current = checkNotNull(server)
        openSocket(current.port(), timeoutMs).use { socket ->
            socket.getOutputStream().apply {
                write(raw)
                flush()
            }
            return socket.getInputStream().readBytes()
        }
    }

    private fun waitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private fun tokenQuery(extra: String = ""): String {
        val current = checkNotNull(server)
        return "?token=${current.token()}" + if (extra.isEmpty()) "" else "&$extra"
    }

    @Test
    fun singleClientCanListBooksAndRequiresToken() {
        start()
        val ok = exchange("/api/books" + tokenQuery())
        assertEquals(200, ok.status)
        assertEquals("[]", ok.text.trim())

        val denied = exchange("/api/books")
        assertEquals(401, denied.status)
    }

    @Test
    fun serverPresentsSelfSignedCertificateForLocalAddress() {
        start()
        openSocket().use { socket ->
            val certificate = socket.session.peerCertificates.single() as X509Certificate
            assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
            certificate.checkValidity()
            assertTrue(certificate.keyUsage?.getOrNull(0) == true)
            assertTrue(
                certificate.extendedKeyUsage.orEmpty().contains("1.3.6.1.5.5.7.3.1"),
            )
            val names = certificate.subjectAlternativeNames.orEmpty()
            val detail = names.joinToString {
                "${it[0]}:${it[1]}<${it[1]?.javaClass?.simpleName}>"
            }
            val ipAddresses = names.filter { it[0] == 7 }.mapNotNull { entry ->
                when (val value = entry[1]) {
                    is String -> value
                    is ByteArray -> value.joinToString(".") { (it.toInt() and 0xFF).toString() }
                    else -> null
                }
            }
            assertTrue(
                "certificate must cover the advertised LAN and loopback IPs: $detail",
                ipAddresses.containsAll(listOf("192.0.2.10", "127.0.0.1")),
            )
        }
    }

    @Test
    fun uploadAndDownloadPreserveBytes() {
        start()
        val payload = "夏阅 TXT 测试\n第二行".toByteArray(Charsets.UTF_8)
        val upload = exchange("/upload" + tokenQuery("filename=a.txt"), "POST", payload)
        assertEquals(200, upload.status)
        assertArrayEquals(payload, File(books, "a.txt").readBytes())
        assertTrue(events.contains("saved:a.txt"))

        val download = exchange("/api/download" + tokenQuery("name=a.txt"))
        assertEquals(200, download.status)
        assertArrayEquals(payload, download.body)
    }

    @Test
    fun chunkedUploadIsSupported() {
        start()
        val chunked = "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val head = ("POST /upload" + tokenQuery("filename=chunk.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val response = parse(rawExchange(head + chunked))
        assertEquals(200, response.status)
        assertEquals("hello world", File(books, "chunk.txt").readText())
    }

    @Test
    fun interruptedUploadLeavesNoFileAndNoTemp() {
        start()
        val current = checkNotNull(server)
        openSocket(current.port()).use { socket ->
            val head = ("POST /upload" + tokenQuery("filename=broken.txt") + " HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: 100\r\n\r\n").toByteArray(Charsets.US_ASCII)
            socket.getOutputStream().apply {
                write(head)
                write(ByteArray(10) { 'a'.code.toByte() })
                flush()
            }
            socket.shutdownOutput()
            val response = parse(socket.getInputStream().readBytes())
            assertEquals(400, response.status)
        }
        assertFalse(File(books, "broken.txt").exists())
        assertTrue("temporary upload must be removed", books.listFiles().orEmpty().none { it.name.startsWith(".upload-") })
    }

    @Test
    fun connectionLimitRejectsExtraClientAndRecoversAfterDisconnect() {
        val config = TransferServer.Config(1, 1, 1, 2_000, 2_000, 5_000, 100)
        val current = start(config)
        val slow = openSocket(current.port(), 3_000)
        slow.getOutputStream().apply {
            write("GET /status HTTP/1.1\r\nHost: 127.0.0.1\r\n".toByteArray(Charsets.US_ASCII))
            flush()
        }
        assertTrue("slow client occupies the only slot", waitUntil { current.activeClientCount() == 1 })

        openSocket(current.port(), 3_000).use { extra ->
            val raw = runCatching { extra.getInputStream().readBytes() }.getOrDefault(ByteArray(0))
            assertTrue("extra client must be refused",
                raw.isEmpty() || parse(raw).status == 503)
        }
        assertEquals("connection slots must never exceed the configured limit", 1, current.peakClientCount())

        slow.close()
        assertTrue("slot is released after client disconnect", waitUntil { current.activeClientCount() == 0 })
        assertEquals(200, exchange("/status" + tokenQuery()).status)
    }

    @Test
    fun slowHeaderClientIsClosedByReadTimeout() {
        val config = TransferServer.Config(2, 2, 2, 300, 300, 1_000, 100)
        val current = start(config)
        openSocket(current.port(), 3_000).use { socket ->
            socket.getOutputStream().apply {
                write("G".toByteArray(Charsets.US_ASCII))
                flush()
            }
            val started = System.currentTimeMillis()
            val raw = runCatching { socket.getInputStream().readBytes() }.getOrDefault(ByteArray(0))
            val elapsed = System.currentTimeMillis() - started
            assertTrue("server must close a stalled header", raw.isEmpty() || parse(raw).status >= 400)
            assertTrue("close should happen promptly, took ${elapsed}ms", elapsed < 2_500)
        }
    }

    @Test
    fun wholeRequestDeadlineStopsSlowDripBody() {
        val config = TransferServer.Config(2, 2, 2, 500, 1_000, 800, 100)
        val current = start(config)
        openSocket(current.port(), 4_000).use { socket ->
            val out = socket.getOutputStream()
            out.write(("POST /upload" + tokenQuery("filename=drip.txt") + " HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: 1000\r\n\r\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            val started = System.currentTimeMillis()
            for (i in 0 until 30) {
                try {
                    out.write('x'.code)
                    out.flush()
                } catch (_: Exception) {
                    break
                }
                Thread.sleep(40)
            }
            val elapsed = System.currentTimeMillis() - started
            val raw = runCatching { socket.getInputStream().readBytes() }.getOrDefault(ByteArray(0))
            assertTrue("slow body must be terminated, took ${elapsed}ms", elapsed < 3_000)
            assertTrue(raw.isEmpty() || parse(raw).status >= 400)
        }
        assertFalse(File(books, "drip.txt").exists())
    }

    @Test
    fun malformedRequestGetsBadRequest() {
        start()
        val response = parse(rawExchange("BOGUS\r\n\r\n".toByteArray(Charsets.US_ASCII)))
        assertEquals(400, response.status)
    }

    @Test
    fun largeUploadIsSavedIntact() {
        start()
        val payload = ByteArray(1_200_000) { (it * 31).toByte() }
        val response = exchange("/upload" + tokenQuery("filename=large.txt"), "POST", payload, timeoutMs = 15_000)
        assertEquals(200, response.status)
        assertArrayEquals(payload, File(books, "large.txt").readBytes())
    }

    @Test
    fun concurrentClientsDoNotCreateUnboundedThreads() {
        val config = TransferServer.Config(8, 3, 4, 5_000, 5_000, 15_000, 5_000)
        val current = start(config)
        val executor = Executors.newFixedThreadPool(6)
        try {
            val futures = (1..6).map { index ->
                executor.submit<Response> {
                    exchange("/upload" + tokenQuery("filename=book$index.txt"), "POST",
                        "content-$index".toByteArray(), timeoutMs = 10_000)
                }
            }
            for (future in futures) {
                assertEquals(200, future.get(15, TimeUnit.SECONDS).status)
            }
            for (index in 1..6) {
                assertEquals("content-$index", File(books, "book$index.txt").readText())
            }
            assertTrue("worker pool must stay small", current.workerPoolSize() <= config.workerThreads)
            assertTrue("peak clients must not exceed the limit", current.peakClientCount() <= config.maxClients)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun stopWhileUploadingClosesClientsAndReleasesThreads() {
        val config = TransferServer.Config(4, 2, 2, 10_000, 10_000, 30_000, 100)
        val current = start(config)
        openSocket(current.port()).use { socket ->
            socket.getOutputStream().apply {
                write(("POST /upload" + tokenQuery("filename=stopped.txt") + " HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nContent-Length: 1000000\r\n\r\n").toByteArray(Charsets.US_ASCII))
                write(ByteArray(1024))
                flush()
            }
            assertTrue(waitUntil { current.activeClientCount() == 1 })
            current.stop()
            assertFalse(current.isRunning())
            val closed = runCatching { socket.getInputStream().read() }
                .let { it.isFailure || it.getOrNull() == -1 }
            assertTrue("client socket must be closed", closed)
        }
        assertFalse(File(books, "stopped.txt").exists())
        assertTrue("no worker should survive stop", waitUntil { current.workerPoolSize() == 0 })
    }

    @Test
    fun stopAndRestartRepeatedlyDoesNotInheritOldThreads() {
        start()
        val current = checkNotNull(server)
        repeat(4) { round ->
            val payload = "round-$round".toByteArray()
            assertEquals(200, exchange("/upload" + tokenQuery("filename=round$round.txt"), "POST", payload).status)
            current.stop()
            assertFalse(current.isRunning())

            assertTrue(current.startWith(intArrayOf(0)))
            assertTrue(current.port() > 0)
            val listed = exchange("/api/books" + tokenQuery())
            assertEquals(200, listed.status)
            assertTrue("previous books stay visible after restart", listed.text.contains("round$round.txt"))
        }
    }

    @Test
    fun deleteAndUploadCheckWork() {
        start()
        File(books, "old.txt").writeText("old")
        val conflict = exchange("/api/upload-check" + tokenQuery("filename=old.txt"))
        assertEquals(409, conflict.status)
        assertEquals(200, exchange("/api/books/delete" + tokenQuery("name=old.txt"), "POST").status)
        assertFalse(File(books, "old.txt").exists())
        assertTrue(events.contains("deleted:old.txt"))

        val unsupported = exchange("/api/upload-check" + tokenQuery("filename=x.pdf"))
        assertEquals(400, unsupported.status)
    }

    @Test
    fun deletingOneBookDoesNotAffectOthers() {
        start()
        File(books, "a.txt").writeText("a")
        File(books, "b.epub").writeText("b")
        assertEquals(200, exchange("/api/books/delete" + tokenQuery("name=a.txt"), "POST").status)
        assertTrue(File(books, "b.epub").exists())
        val listed = exchange("/api/books" + tokenQuery()).text
        assertFalse(listed.contains("a.txt"))
        assertTrue(listed.contains("b.epub"))
    }

    @Test
    fun chunkedUploadRejectsNegativeChunkAndLeavesNoFile() {
        start()
        val head = ("POST /upload" + tokenQuery("filename=negative.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val response = parse(rawExchange(head + "-1\r\nabc\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)))
        assertEquals(400, response.status)
        assertFalse(File(books, "negative.txt").exists())
        assertTrue(books.listFiles().orEmpty().none { it.name.startsWith(".upload-") })
    }

    @Test
    fun chunkedUploadRejectsBadDelimiterAndEmptyBody() {
        start()
        val badDelimiter = ("POST /upload" + tokenQuery("filename=bad.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.US_ASCII) +
            "5\r\nhelloX\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals(400, parse(rawExchange(badDelimiter)).status)
        assertFalse(File(books, "bad.txt").exists())

        val empty = ("POST /upload" + tokenQuery("filename=empty.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.US_ASCII) +
            "0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val emptyResponse = parse(rawExchange(empty))
        assertEquals(400, emptyResponse.status)
        assertFalse(File(books, "empty.txt").exists())
    }

    @Test
    fun chunkedUploadRejectsOversizedChunkBeforeReadingBody() {
        start()
        val head = ("POST /upload" + tokenQuery("filename=oversize.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val response = parse(rawExchange(head + "100000000\r\n".toByteArray(Charsets.US_ASCII)))
        assertEquals(413, response.status)
        assertFalse(File(books, "oversize.txt").exists())
    }

    @Test
    fun ambiguousBodyFramingIsRejectedBeforeUpload() {
        start()
        val response = parse(rawExchange(("POST /upload" + tokenQuery("filename=ambig.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nContent-Length: 4\r\nTransfer-Encoding: chunked\r\n\r\n" +
            "4\r\ntest\r\n0\r\n\r\n").toByteArray(Charsets.US_ASCII)))
        assertEquals(400, response.status)
        assertFalse(File(books, "ambig.txt").exists())
    }

    @Test
    fun unsupportedTransferEncodingAndPathTraversalNameAreRejectedSafely() {
        start()
        val unsupported = parse(rawExchange(("POST /upload" + tokenQuery("filename=a.txt") + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\nTransfer-Encoding: gzip\r\n\r\n").toByteArray(Charsets.US_ASCII)))
        assertEquals(400, unsupported.status)

        val traversal = exchange("/upload" + tokenQuery("filename=..%2Foutside.txt"), "POST", "safe".toByteArray())
        assertEquals(200, traversal.status)
        assertEquals("safe", File(books, "outside.txt").readText())
        assertFalse(File(books.parentFile, "outside.txt").exists())
    }
}
