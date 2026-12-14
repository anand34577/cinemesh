package com.cinemesh.core.transport

import com.cinemesh.core.model.Cinemesh
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * The control channel's framing (RFC 6455, the subset this app needs).
 *
 * Both ends are this app, so the subset is small and enforced: binary frames only, no extensions
 * (RSV bits must be zero), no fragmentation (FIN must be set), control payloads under 126 bytes,
 * and a frame larger than `MAX_CONTROL_FRAME_BYTES` rejected **before** its payload is allocated,
 * which is the whole point of a frame cap. A text frame is a protocol error rather than something
 * to be generous about: the channel carries protobuf or nothing.
 */
sealed interface WsFrame {
    data class Binary(val payload: ByteArray) : WsFrame

    data class Ping(val payload: ByteArray) : WsFrame

    data class Pong(val payload: ByteArray) : WsFrame

    /** [code] 1000 is a normal closure, 1009 "message too big", 1002 "protocol error". */
    data class Close(val code: Int, val reason: String) : WsFrame
}

class WsProtocolException(message: String) : Exception(message)

object WsClose {
    const val NORMAL = 1000
    const val GOING_AWAY = 1001
    const val PROTOCOL_ERROR = 1002
    const val POLICY_VIOLATION = 1008
    const val MESSAGE_TOO_BIG = 1009
}

/**
 * The opening handshake: the few HTTP headers WebSocket needs, and the accept-key arithmetic.
 *
 * Written out rather than delegated to a library because the media port deliberately has no
 * framework on it (docs/04) and the control port scores no advantage from one: this is 40 lines
 * of header handling that we test directly.
 */
object WebSocketHandshake {

    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    const val MAX_HEAD_BYTES = 8 * 1024

    /** `base64(SHA1(key + GUID))`, per RFC 6455 section 4.2.2. */
    fun accept(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((key + GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    fun newKey(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun clientRequest(host: String, path: String, key: String): String = buildString {
        append("GET ").append(path).append(" HTTP/1.1\r\n")
        append("Host: ").append(host).append("\r\n")
        append("Upgrade: websocket\r\n")
        append("Connection: Upgrade\r\n")
        append("Sec-WebSocket-Key: ").append(key).append("\r\n")
        append("Sec-WebSocket-Version: 13\r\n")
        append("\r\n")
    }

    fun serverResponse(key: String): String = buildString {
        append("HTTP/1.1 101 Switching Protocols\r\n")
        append("Upgrade: websocket\r\n")
        append("Connection: Upgrade\r\n")
        append("Sec-WebSocket-Accept: ").append(accept(key)).append("\r\n")
        append("\r\n")
    }

    /** Reads an HTTP head from [input] up to the blank line, refusing anything implausibly large. */
    fun readHead(input: InputStream): String {
        val buffer = ByteArrayOutputStream(512)
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (true) {
            val next = input.read()
            if (next == -1) throw EOFException("the peer closed before sending a handshake")
            buffer.write(next)
            matched = if (next.toByte() == terminator[matched]) matched + 1 else if (next.toByte() == terminator[0]) 1 else 0
            if (matched == terminator.size) return buffer.toString("US-ASCII")
            if (buffer.size() > MAX_HEAD_BYTES) throw WsProtocolException("handshake head exceeded $MAX_HEAD_BYTES bytes")
        }
    }

    /** The request line and the WebSocket key from a client head, or null if it is not an upgrade. */
    fun parseClientRequest(head: String): ClientRequest? {
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 3 || parts[0] != "GET") return null
        var key: String? = null
        var upgrade = false
        for (line in lines.drop(1)) {
            val separator = line.indexOf(':')
            if (separator <= 0) continue
            val name = line.substring(0, separator).trim().lowercase()
            val value = line.substring(separator + 1).trim()
            when (name) {
                "sec-websocket-key" -> key = value
                "upgrade" -> upgrade = value.equals("websocket", ignoreCase = true)
            }
        }
        if (!upgrade || key.isNullOrBlank()) return null
        return ClientRequest(path = parts[1], key = key)
    }

    data class ClientRequest(val path: String, val key: String)
}

/**
 * Frames on a live socket.
 *
 * [maskOutgoing] distinguishes roles: a client masks what it sends and expects unmasked replies, a
 * server does the reverse. Getting this backwards produces frames that the other end silently
 * drops, so it is a constructor argument rather than a default.
 */
class WsConnection(
    private val input: InputStream,
    private val output: OutputStream,
    private val maskOutgoing: Boolean,
    private val maxFrameBytes: Int = Cinemesh.MAX_CONTROL_FRAME_BYTES,
) {
    private val maskKey = ByteArray(4)

    /**
     * Reads one frame. Blocks. Returns null when the peer closed without a payload (a close frame
     * is returned as [WsFrame.Close] so the caller can see the code and reason).
     */
    fun readFrame(): WsFrame {
        val first = readByte()
        val second = readByte()

        if (first and 0x70 != 0) throw WsProtocolException("RSV bits set: extensions are not negotiated")
        if (first and 0x80 == 0) throw WsProtocolException("fragmented frames are not supported")
        val opcode = first and 0x0F

        val masked = second and 0x80 != 0
        if (masked == maskOutgoing) {
            throw WsProtocolException(
                if (maskOutgoing) "the server must not mask frames" else "a client must mask frames",
            )
        }

        var length = (second and 0x7F).toLong()
        if (length == 126L) {
            length = ((readByte().toLong() and 0xFF) shl 8) or (readByte().toLong() and 0xFF)
        } else if (length == 127L) {
            length = 0L
            repeat(8) { length = (length shl 8) or (readByte().toLong() and 0xFF) }
            if (length < 0 || length > Int.MAX_VALUE) throw WsProtocolException("frame length $length is not addressable")
        }
        if (length > maxFrameBytes) {
            throw WsProtocolException("frame of $length bytes exceeds the $maxFrameBytes byte cap")
        }

        val key = if (masked) readBytes(4) else null
        val payload = readBytes(length.toInt())
        if (key != null) unmask(payload, key)

        return when (opcode) {
            OP_BINARY -> WsFrame.Binary(payload)
            OP_PING -> {
                if (payload.size > 125) throw WsProtocolException("a control frame may not exceed 125 bytes")
                WsFrame.Ping(payload)
            }
            OP_PONG -> WsFrame.Pong(payload)
            OP_CLOSE -> {
                val code = if (payload.size >= 2) ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF) else WsClose.NORMAL
                val reason = if (payload.size > 2) String(payload, 2, payload.size - 2, Charsets.UTF_8) else ""
                WsFrame.Close(code, reason)
            }
            OP_TEXT -> throw WsProtocolException("text frames are not used on the control channel")
            OP_CONTINUATION -> throw WsProtocolException("continuation frames are not supported")
            else -> throw WsProtocolException("unknown opcode 0x${opcode.toString(16)}")
        }
    }

    fun writeBinary(payload: ByteArray) = writeFrame(OP_BINARY, payload)

    fun writePing(payload: ByteArray = ByteArray(0)) = writeFrame(OP_PING, payload)

    fun writePong(payload: ByteArray = ByteArray(0)) = writeFrame(OP_PONG, payload)

    fun writeClose(code: Int, reason: String = "") {
        val reasonBytes = reason.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + reasonBytes.size)
        payload[0] = ((code shr 8) and 0xFF).toByte()
        payload[1] = (code and 0xFF).toByte()
        reasonBytes.copyInto(payload, 2)
        writeFrame(OP_CLOSE, payload)
    }

    fun writeFrame(opcode: Int, payload: ByteArray) {
        require(payload.size <= maxFrameBytes) { "a frame cannot exceed $maxFrameBytes bytes" }
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or opcode)

        val maskBit = if (maskOutgoing) 0x80 else 0x00
        when {
            payload.size <= 125 -> out.write(maskBit or payload.size)
            payload.size <= 0xFFFF -> {
                out.write(maskBit or 126)
                out.write((payload.size shr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(maskBit or 127)
                for (shift in 7 downTo 0) out.write(((payload.size.toLong() shr (8 * shift)) and 0xFF).toInt())
            }
        }

        if (maskOutgoing) {
            java.security.SecureRandom().nextBytes(maskKey)
            out.write(maskKey)
            val copy = payload.copyOf()
            unmask(copy, maskKey)
            out.write(copy)
        } else {
            out.write(payload)
        }

        output.write(out.toByteArray())
        output.flush()
    }

    private fun unmask(payload: ByteArray, key: ByteArray) {
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor key[i % 4].toInt()).toByte()
    }

    private fun readByte(): Int {
        val value = input.read()
        if (value == -1) throw EOFException("the peer closed mid-frame")
        return value
    }

    private fun readBytes(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read == -1) throw EOFException("the peer closed with $offset of $count bytes read")
            offset += read
        }
        return buffer
    }

    private companion object {
        const val OP_CONTINUATION = 0x0
        const val OP_TEXT = 0x1
        const val OP_BINARY = 0x2
        const val OP_CLOSE = 0x8
        const val OP_PING = 0x9
        const val OP_PONG = 0xA
    }
}
