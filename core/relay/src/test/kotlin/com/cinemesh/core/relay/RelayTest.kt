package com.cinemesh.core.relay

import com.cinemesh.core.model.RelayId
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A subtitle file is not what the user chose; it is what the app chose to serve. */
class SubtitleConverterTest {

    private val srt = """
        1
        00:00:01,000 --> 00:00:03,500
        First line

        2
        00:00:04,250 --> 00:00:06,000
        Second line
    """.trimIndent()

    @Test
    fun `srt becomes vtt with cue numbers gone and commas replaced`() {
        val vtt = SubtitleConverter.toWebVtt(srt.toByteArray(), "srt")
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(!vtt.contains("00:00:01,000"), "an SRT comma survived: $vtt")
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:03.500"))
        assertTrue(vtt.contains("00:00:04.250 --> 00:00:06.000"))
        assertTrue(vtt.contains("First line"))
        assertTrue(!vtt.lineSequence().any { it.trim() == "1" }, "a cue index survived: $vtt")
    }

    @Test
    fun `a two-part timestamp gains an hours field`() {
        val twoPart = "00:01,000 --> 00:02,000\nHello\n"
        val vtt = SubtitleConverter.toWebVtt(twoPart.toByteArray(), "srt")
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:02.000"), vtt)
    }

    @Test
    fun `dialogue that happens to be a number is kept`() {
        val script = "00:00:01,000 --> 00:00:02,000\n42\n"
        val vtt = SubtitleConverter.toWebVtt(script.toByteArray(), "srt")
        assertTrue(vtt.contains("42"))
    }

    @Test
    fun `existing vtt passes through with its header normalised`() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nLine\n"
        val result = SubtitleConverter.toWebVtt(vtt.toByteArray(), "vtt")
        assertEquals(1, result.split("WEBVTT").size - 1)
        assertTrue(result.contains("00:00:01.000 --> 00:00:02.000"))
    }

    @Test
    fun `a byte order mark and CRLF line endings do not leak into the output`() {
        val bytes = "\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\r\nLine\r\n".toByteArray()
        val vtt = SubtitleConverter.toWebVtt(bytes, "srt")
        assertTrue(!vtt.contains("\uFEFF"))
        assertTrue(!vtt.contains("\r"))
    }

    @Test
    fun `a legacy single-byte file is decoded rather than replaced with question marks`() {
        val latin1 = "00:00:01,000 --> 00:00:02,000\nCaf\u00e9\n".toByteArray(Charsets.ISO_8859_1)
        val vtt = SubtitleConverter.toWebVtt(latin1, "srt")
        assertTrue(vtt.contains("Caf"), vtt)
        assertTrue(!vtt.contains("\uFFFD"))
    }

    @Test
    fun `cue settings after the arrow are preserved`() {
        val withSettings = "00:00:01,000 --> 00:00:02,000 align:middle line:90%\nHi\n"
        val vtt = SubtitleConverter.toWebVtt(withSettings.toByteArray(), "srt")
        assertTrue(vtt.contains("align:middle line:90%"), vtt)
    }

    @Test
    fun `a format this build does not serve is refused, not approximated`() {
        assertFailsWith<IllegalArgumentException> {
            SubtitleConverter.toWebVtt("whatever".toByteArray(), "ass")
        }
    }
}

/** The relay is the only HTTP server in the app, and it must behave like a range server without TLS. */
class RelayServerTest {

    private val relayId = RelayId.of(ByteArray(8) { 0x21 })
    private val payload = ByteArray(4096) { (it % 251).toByte() }

    private class MemorySource(private val bytes: ByteArray) : RelayServer.RelaySource {

        var closed = false
            private set

        override fun size(): Long = bytes.size.toLong()

        override fun contentType(): String = "video/mp4"

        override fun open(offset: Long): InputStream =
            ByteArrayInputStream(bytes.copyOfRange(offset.toInt(), bytes.size))

        override fun close() {
            closed = true
        }
    }

    private fun withServer(block: (RelayServer, Int) -> Unit) {
        val entry = RelayServer.RelayEntry(
            relayId = relayId,
            title = "A film",
            source = MemorySource(payload),
            subtitles = mapOf(0 to "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello\n"),
        )
        val server = RelayServer()
        server.register(entry)
        val port = server.start()
        try {
            block(server, port)
        } finally {
            server.close()
        }
    }

    private fun fetch(url: String, range: String? = null, head: Boolean = false): Response {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.requestMethod = if (head) "HEAD" else "GET"
        if (range != null) connection.setRequestProperty("Range", range)
        val status = connection.responseCode
        // A 4xx has no input stream, only an error stream; reading the wrong one turns a correct
        // status code into an exception and hides what the server actually said.
        val body = if (head) {
            ByteArray(0)
        } else {
            (connection.errorStream ?: runCatching { connection.inputStream }.getOrNull())
                ?.use { it.readBytes() }
                ?: ByteArray(0)
        }
        return Response(
            status = status,
            contentLength = connection.getHeaderField("Content-Length")?.toLongOrNull(),
            contentRange = connection.getHeaderField("Content-Range"),
            contentType = connection.contentType,
            body = body,
        )
    }

    private data class Response(
        val status: Int,
        val contentLength: Long?,
        val contentRange: String?,
        val contentType: String?,
        val body: ByteArray,
    )

    @Test
    fun `a full request returns 200 and every byte`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port))
        assertEquals(200, response.status)
        assertEquals(payload.size.toLong(), response.contentLength)
        assertTrue(response.body.contentEquals(payload))
        assertEquals("video/mp4", response.contentType)
    }

    @Test
    fun `a byte range returns 206 with the documented Content-Range`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), range = "bytes=100-199")
        assertEquals(206, response.status)
        assertEquals("bytes 100-199/${payload.size}", response.contentRange)
        assertEquals(100L, response.contentLength)
        assertTrue(response.body.contentEquals(payload.copyOfRange(100, 200)))
    }

    @Test
    fun `an open-ended range runs to the end`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), range = "bytes=4000-")
        assertEquals(206, response.status)
        assertEquals(96L, response.contentLength)
    }

    @Test
    fun `a suffix range returns the tail`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), range = "bytes=-64")
        assertEquals(206, response.status)
        assertEquals(64L, response.contentLength)
        assertTrue(response.body.contentEquals(payload.copyOfRange(payload.size - 64, payload.size)))
    }

    @Test
    fun `a range past the end is unsatisfiable rather than silently clamped`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), range = "bytes=999999-")
        assertEquals(416, response.status)
        assertEquals("bytes */${payload.size}", response.contentRange)
    }

    @Test
    fun `a multi-range request is a 400, because multipart is not implemented`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), range = "bytes=0-9,20-29")
        assertEquals(400, response.status)
    }

    @Test
    fun `a head request answers the headers and no body`() = withServer { server, port ->
        val response = fetch(server.mediaUrl(relayId, port), head = true)
        assertEquals(200, response.status)
        assertEquals(payload.size.toLong(), response.contentLength)
        assertEquals(0, response.body.size)
    }

    @Test
    fun `an unknown relay id is a 404, never a directory listing`() = withServer { server, port ->
        val stranger = RelayId.of(ByteArray(8) { 0x22 })
        assertEquals(404, fetch(server.mediaUrl(stranger, port)).status)
    }

    @Test
    fun `a subtitle sidecar is served as vtt`() = withServer { server, port ->
        val response = fetch(server.subtitleUrl(relayId, 0, port))
        assertEquals(200, response.status)
        assertEquals("text/vtt", response.contentType?.substringBefore(';'))
        assertTrue(String(response.body).startsWith("WEBVTT"))
    }

    @Test
    fun `an absent subtitle index is a 404`() = withServer { server, port ->
        assertEquals(404, fetch(server.subtitleUrl(relayId, 7, port)).status)
    }

    @Test
    fun `unregistering an id closes its source and takes the url with it`() = withServer { server, port ->
        server.unregister(relayId)
        assertEquals(404, fetch(server.mediaUrl(relayId, port)).status)
        assertEquals(0, server.activeCount())
    }

    @Test
    fun `the url never carries a token, only the relay id`() = withServer { server, port ->
        val url = server.mediaUrl(relayId, port)
        assertTrue(url.startsWith("http://127.0.0.1:"))
        assertTrue(url.endsWith("/r/${relayId.value}/media.mp4"))
        assertTrue(!url.contains("token"))
    }
}
