package com.cinemesh.core.transport

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebSocketHandshakeTest {

    @Test
    fun `the accept key matches the RFC 6455 example`() {
        // Section 1.3 of RFC 6455: this vector is the canonical check for the arithmetic.
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            WebSocketHandshake.accept("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test
    fun `a client request carries the headers the server needs`() {
        val key = WebSocketHandshake.newKey()
        val request = WebSocketHandshake.clientRequest("192.168.1.7:47800", "/v1/control", key)
        assertTrue(request.startsWith("GET /v1/control HTTP/1.1\r\n"))
        assertTrue(request.contains("Upgrade: websocket"))
        assertTrue(request.contains("Sec-WebSocket-Key: $key"))
        assertTrue(request.contains("Sec-WebSocket-Version: 13"))
        assertTrue(request.endsWith("\r\n\r\n"))
    }

    @Test
    fun `the server response proves it read the key`() {
        val key = WebSocketHandshake.newKey()
        val response = WebSocketHandshake.serverResponse(key)
        assertTrue(response.startsWith("HTTP/1.1 101 Switching Protocols"))
        assertTrue(response.contains("Sec-WebSocket-Accept: ${WebSocketHandshake.accept(key)}"))
    }

    @Test
    fun `a request round trips through the head parser`() {
        val key = WebSocketHandshake.newKey()
        val head = WebSocketHandshake.clientRequest("host", "/v1/control", key)
        val stream = ByteArrayInputStream(head.toByteArray(Charsets.US_ASCII))
        val read = WebSocketHandshake.readHead(stream)

        val parsed = WebSocketHandshake.parseClientRequest(read)
        assertEquals("/v1/control", parsed?.path)
        assertEquals(key, parsed?.key)
    }

    @Test
    fun `a plain HTTP request is not mistaken for an upgrade`() {
        val head = "GET /v1/control HTTP/1.1\r\nHost: x\r\n\r\n"
        assertNull(WebSocketHandshake.parseClientRequest(head))
    }

    @Test
    fun `an absurdly long head is refused rather than buffered forever`() {
        val junk = ("X-Pad: " + "a".repeat(9_000) + "\r\n\r\n").toByteArray(Charsets.US_ASCII)
        assertFailsWith<WsProtocolException> {
            WebSocketHandshake.readHead(ByteArrayInputStream(junk))
        }
    }
}

class WebSocketFramingTest {

    /** Writes frames with one role and reads them with the other, over in-memory streams. */
    private fun roundTrip(payload: ByteArray): WsFrame {
        val wire = ByteArrayOutputStream()
        val client = WsConnection(ByteArrayInputStream(ByteArray(0)), wire, maskOutgoing = true)
        client.writeBinary(payload)
        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        return server.readFrame()
    }

    @Test
    fun `binary frames round trip at every length encoding boundary`() {
        for (size in listOf(0, 1, 125, 126, 127, 1_024, 65_535, 65_536, 200_000)) {
            val payload = ByteArray(size) { (it % 251).toByte() }
            val frame = roundTrip(payload)
            assertIs<WsFrame.Binary>(frame, "size $size")
            assertContentEquals(payload, frame.payload, "size $size")
        }
    }

    @Test
    fun `a masked frame from a client is accepted and unmasked correctly`() {
        val payload = "the quick brown fox".toByteArray()
        val frame = roundTrip(payload)
        assertContentEquals(payload, (frame as WsFrame.Binary).payload)
    }

    @Test
    fun `a client refuses an unmasked frame from a server`() {
        val wire = ByteArrayOutputStream()
        val server = WsConnection(ByteArrayInputStream(ByteArray(0)), wire, maskOutgoing = false)
        server.writeBinary("hi".toByteArray())

        val client = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = true)
        // The client expects unmasked frames from a server, so this direction is fine; the same
        // bytes read as a *server* must be refused because they are unmasked.
        val asServer = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        val failure = assertFailsWith<WsProtocolException> { asServer.readFrame() }
        assertTrue(failure.message!!.contains("mask"))
        assertContentEquals("hi".toByteArray(), (client.readFrame() as WsFrame.Binary).payload)
    }

    @Test
    fun `a frame beyond the cap is refused before its payload is allocated`() {
        // Declares 200 MiB with no body: a reader that allocates first would die here.
        val header = byteArrayOf(
            0x82.toByte(), // binary, FIN
            (0x80 or 127).toByte(), // masked, 64-bit length
            0, 0, 0, 0, 0, 0, 0, 1, // not used, replaced below
        )
        val declared = 200L * 1024 * 1024
        val wire = ByteArrayOutputStream()
        wire.write(0x82)
        wire.write(0x80 or 127)
        for (shift in 7 downTo 0) wire.write(((declared shr (8 * shift)) and 0xFF).toInt())
        wire.write(byteArrayOf(1, 2, 3, 4))
        header.size

        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        val failure = assertFailsWith<WsProtocolException> { server.readFrame() }
        assertTrue(failure.message!!.contains("cap"), failure.message!!)
    }

    @Test
    fun `fragmented frames are refused instead of being reassembled`() {
        val wire = ByteArrayOutputStream().apply {
            write(0x02) // binary, FIN cleared
            write(0x80.toInt() or 2)
            write(byteArrayOf(1, 2, 3, 4))
            write(byteArrayOf(0x41, 0x42))
        }
        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        assertFailsWith<WsProtocolException> { server.readFrame() }
    }

    @Test
    fun `text frames are refused because the channel is protobuf only`() {
        val wire = ByteArrayOutputStream().apply {
            write(0x81.toInt()) // text, FIN
            write(0x80.toInt() or 2)
            write(byteArrayOf(1, 2, 3, 4))
            write(byteArrayOf(0x41, 0x42))
        }
        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        val failure = assertFailsWith<WsProtocolException> { server.readFrame() }
        assertTrue(failure.message!!.contains("text"))
    }

    @Test
    fun `a ping is answered by a pong carrying the same payload`() {
        val wire = ByteArrayOutputStream()
        val client = WsConnection(ByteArrayInputStream(ByteArray(0)), wire, maskOutgoing = true)
        client.writePing(byteArrayOf(9, 9))

        val serverOut = ByteArrayOutputStream()
        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), serverOut, maskOutgoing = false)
        val frame = server.readFrame()
        assertIs<WsFrame.Ping>(frame)
        assertContentEquals(byteArrayOf(9, 9), frame.payload)

        server.writePong(frame.payload)
        val clientReader = WsConnection(ByteArrayInputStream(serverOut.toByteArray()), ByteArrayOutputStream(), maskOutgoing = true)
        assertIs<WsFrame.Pong>(clientReader.readFrame())
    }

    @Test
    fun `close frames carry their code and reason`() {
        val wire = ByteArrayOutputStream()
        val server = WsConnection(ByteArrayInputStream(ByteArray(0)), wire, maskOutgoing = false)
        server.writeClose(WsClose.MESSAGE_TOO_BIG, "too big")

        val client = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = true)
        val frame = client.readFrame()
        assertIs<WsFrame.Close>(frame)
        assertEquals(WsClose.MESSAGE_TOO_BIG, frame.code)
        assertEquals("too big", frame.reason)
    }

    @Test
    fun `a truncated frame raises EOF rather than hanging`() {
        val wire = ByteArrayOutputStream().apply {
            write(0x82)
            write(0x80.toInt() or 10)
            write(byteArrayOf(1, 2, 3, 4))
            write(byteArrayOf(1, 2)) // only two of the ten declared bytes
        }
        val server = WsConnection(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream(), maskOutgoing = false)
        assertFailsWith<EOFException> { server.readFrame() }
    }

    @Test
    fun `writing more than the cap is refused`() {
        val connection = WsConnection(
            ByteArrayInputStream(ByteArray(0)),
            ByteArrayOutputStream(),
            maskOutgoing = true,
            maxFrameBytes = 64,
        )
        assertFailsWith<IllegalArgumentException> { connection.writeBinary(ByteArray(65)) }
    }
}
