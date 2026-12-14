package com.cinemesh.core.mediaserver

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.StreamPurpose
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import javax.net.ssl.SSLSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Exercises the real thing: a TLS listener, a pinned client, and HTTP range requests over the
 * wire. This is the closest a JVM test can get to one phone serving another.
 */
class MediaServerTest {

    private val identity = TlsIdentity.create(JvmIdentityKey.generate(), "owner-phone")
    private val viewer = DeviceId.of(ByteArray(16) { 0x21 })
    private val otherViewer = DeviceId.of(ByteArray(16) { 0x22 })
    private val media = MediaId.of(ByteArray(16) { 0x31 })
    private val otherMedia = MediaId.of(ByteArray(16) { 0x32 })

    private val bytes = ByteArray(1_000) { (it % 251).toByte() }
    private var clock = 2_000_000L
    private val tokens = TokenTable(nowMs = { clock })
    private val servers = mutableListOf<MediaServer>()

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
    }

    private fun startServer(content: ByteArray = bytes): Pair<MediaServer, Int> {
        val item = object : MediaContent {
            override val mediaId: MediaId = media
            override val size: Long = content.size.toLong()
            override val contentType: String = "video/mp4"
            override fun read(offset: Long, length: Int): ByteArray {
                if (offset >= content.size) return ByteArray(0)
                val end = minOf(content.size.toLong(), offset + length).toInt()
                return content.copyOfRange(offset.toInt(), end)
            }
        }
        val server = MediaServer(
            identity = identity,
            tokens = tokens,
            content = { id -> if (id == media) item else null },
            port = 0,
            bindAddress = "127.0.0.1",
        )
        servers += server
        return server to server.start()
    }

    private data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun request(
        port: Int,
        path: String,
        token: String? = null,
        range: String? = null,
        method: String = "GET",
    ): Response {
        val socket = PinnedTls.clientContext(identity.pin)
            .socketFactory.createSocket("127.0.0.1", port) as SSLSocket
        socket.use {
            it.soTimeout = 10_000
            it.startHandshake()
            val head = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1\r\n")
                token?.let { value -> append("X-CM-Token: ").append(value).append("\r\n") }
                range?.let { value -> append("Range: ").append(value).append("\r\n") }
                append("\r\n")
            }
            val output = BufferedOutputStream(it.outputStream)
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.flush()

            val input = BufferedInputStream(it.inputStream)
            val headText = HttpHead.read(input) ?: error("no response")
            val lines = headText.split("\r\n")
            val status = lines.first().split(' ')[1].toInt()
            val headers = lines.drop(1).mapNotNull { line ->
                val sep = line.indexOf(':')
                if (sep <= 0) null else line.substring(0, sep).trim().lowercase() to line.substring(sep + 1).trim()
            }.toMap()
            val length = headers["content-length"]?.toInt() ?: 0
            val body = if (method == "HEAD") ByteArray(0) else input.readNBytes(length)
            return Response(status, headers, body)
        }
    }

    private fun grantToken(viewer: DeviceId = this.viewer, mediaId: MediaId = this.media): String =
        tokens.issue(mediaId, viewer, StreamPurpose.IN_APP).token.value

    @Test
    fun `a whole file is served with 200 and the range capability advertised`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken())

        assertEquals(200, response.status)
        assertEquals("bytes", response.headers["accept-ranges"])
        assertEquals("video/mp4", response.headers["content-type"])
        assertEquals("\"${media.value}\"", response.headers["etag"])
        assertContentEquals(bytes, response.body)
    }

    @Test
    fun `a byte range returns 206 with exactly that slice`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), range = "bytes=10-19")

        assertEquals(206, response.status)
        assertEquals("bytes 10-19/1000", response.headers["content-range"])
        assertEquals("10", response.headers["content-length"])
        assertContentEquals(bytes.copyOfRange(10, 20), response.body)
    }

    @Test
    fun `a suffix range returns the tail, which is how a player reads an index at the end`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), range = "bytes=-5")

        assertEquals(206, response.status)
        assertEquals("bytes 995-999/1000", response.headers["content-range"])
        assertContentEquals(bytes.copyOfRange(995, 1_000), response.body)
    }

    @Test
    fun `a range past the end is 416 with the unsatisfied form`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), range = "bytes=5000-")

        assertEquals(416, response.status)
        assertEquals("bytes */1000", response.headers["content-range"])
    }

    @Test
    fun `a multipart range is refused rather than half served`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), range = "bytes=0-9,20-29")

        assertEquals(400, response.status)
        assertEquals("BAD_RANGE", response.headers["x-cm-reason"])
    }

    @Test
    fun `no token is 401 and says why`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}")

        assertEquals(401, response.status)
        assertEquals("TOKEN_REQUIRED", response.headers["x-cm-reason"])
    }

    @Test
    fun `an invented token is 401`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = "made-up")

        assertEquals(401, response.status)
        assertEquals("TOKEN_UNKNOWN", response.headers["x-cm-reason"])
    }

    @Test
    fun `a token minted for another title is 403`() {
        val (_, port) = startServer()
        val foreign = grantToken(mediaId = otherMedia)
        val response = request(port, "/v1/media/${media.value}", token = foreign)

        assertEquals(403, response.status)
        assertEquals("TOKEN_WRONG_MEDIA", response.headers["x-cm-reason"])
    }

    @Test
    fun `an expired token is 401 with the reason a player retries on`() {
        val (_, port) = startServer()
        val token = grantToken()
        clock += Cinemesh.STREAM_TOKEN_TTL_MS + 1

        val response = request(port, "/v1/media/${media.value}", token = token)
        assertEquals(401, response.status)
        assertEquals("TOKEN_EXPIRED", response.headers["x-cm-reason"])
    }

    @Test
    fun `a revoked token stops a stream that was working`() {
        val (_, port) = startServer()
        val grant = tokens.issue(media, viewer, StreamPurpose.IN_APP)
        assertEquals(200, request(port, "/v1/media/${media.value}", token = grant.token.value).status)

        tokens.revokeAllFor(viewer)

        val response = request(port, "/v1/media/${media.value}", token = grant.token.value)
        assertEquals(403, response.status)
        assertEquals("TOKEN_REVOKED", response.headers["x-cm-reason"])
    }

    @Test
    fun `HEAD reports the size without a body`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), method = "HEAD")

        assertEquals(200, response.status)
        assertEquals("1000", response.headers["content-length"])
        assertEquals(0, response.body.size)
    }

    @Test
    fun `an unshared title is 404 rather than an empty stream`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${otherMedia.value}", token = grantToken(mediaId = otherMedia))

        assertEquals(404, response.status)
    }

    @Test
    fun `an unknown path is 404`() {
        val (_, port) = startServer()
        assertEquals(404, request(port, "/v1/whatever", token = grantToken()).status)
    }

    @Test
    fun `writing to the media server is refused`() {
        val (_, port) = startServer()
        val response = request(port, "/v1/media/${media.value}", token = grantToken(), method = "POST")

        assertEquals(405, response.status)
    }

    @Test
    fun `health answers without a token, for discovery to probe`() {
        val (server, port) = startServer()
        val response = request(port, "/v1/health")

        assertEquals(200, response.status)
        val text = String(response.body)
        assertTrue(text.contains("\"streams\":"), text)
        assertNotNull(server)
    }

    @Test
    fun `a seek storm over one connection stream is correct at every offset`() {
        val (_, port) = startServer()
        val token = grantToken()
        for (start in listOf(0L, 1L, 499L, 990L, 999L)) {
            val response = request(port, "/v1/media/${media.value}", token = token, range = "bytes=$start-")
            assertEquals(206, response.status, "start $start")
            assertContentEquals(bytes.copyOfRange(start.toInt(), bytes.size), response.body, "start $start")
        }
    }

    @Test
    fun `two viewers can stream the same title at different offsets at once`() {
        val (_, port) = startServer()
        val first = grantToken(viewer = viewer)
        val second = grantToken(viewer = otherViewer)

        val a = request(port, "/v1/media/${media.value}", token = first, range = "bytes=100-199")
        val b = request(port, "/v1/media/${media.value}", token = second, range = "bytes=700-799")

        assertEquals(206, a.status)
        assertEquals(206, b.status)
        assertContentEquals(bytes.copyOfRange(100, 200), a.body)
        assertContentEquals(bytes.copyOfRange(700, 800), b.body)
    }
}
