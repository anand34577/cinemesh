package com.cinemesh.core.relay

import com.cinemesh.core.mediaserver.HttpHead
import com.cinemesh.core.mediaserver.HttpRanges
import com.cinemesh.core.mediaserver.RangeDecision
import com.cinemesh.core.model.RelayId
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * The loopback relay external players use, and the reason it exists.
 *
 * VLC and MX Player will not accept a self-signed certificate and cannot send `X-CM-Token`, so the
 * app proxies the bytes it is already allowed to read and hands the player a URL meaningful only
 * inside this device. The connection never leaves the phone, which is why plain HTTP is correct
 * here rather than a compromise: there is no network in the path to protect.
 *
 * The path carries [RelayId], never the stream token. Players keep URLs in history, resume
 * databases and "recently played" lists, and a token in a URL would be a credential in a place the
 * app does not control (`docs/04` section 4). A relay id expires with the stream that minted it and
 * means nothing off this device.
 */
class RelayServer(
    private val loopbackOnly: Boolean = true,
) : Closeable {

    /** One live relay: the bytes behind one id, and the token that authorises them. */
    data class RelayEntry(
        val relayId: RelayId,
        val title: String,
        /** Range-capable reader over the bytes, wherever they really live. */
        val source: RelaySource,
        /** Subtitle sidecars by their stable index, already converted to WebVTT. */
        val subtitles: Map<Int, String> = emptyMap(),
    )

    /** Where the relay's bytes come from: a local file, or the peer's media server over TLS. */
    interface RelaySource {

        /** The full size in bytes, used to answer `HEAD` and to clamp ranges. */
        fun size(): Long

        /** The container MIME type the player is told. */
        fun contentType(): String

        /** An independent stream starting at [offset]. Range addressing is absolute, per request. */
        fun open(offset: Long): InputStream

        fun close() = Unit
    }

    private val running = ConcurrentHashMap<String, RelayEntry>()
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null

    /** Binds loopback on an ephemeral port and starts accepting. Returns the port. */
    @Synchronized
    fun start(): Int {
        if (server != null) return port
        val socket = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK))
        server = socket
        acceptThread = thread(isDaemon = true, name = "cinemesh-relay") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (closed: Exception) {
                    break
                }
                thread(isDaemon = true, name = "cinemesh-relay-client") { serve(client) }
            }
        }
        return socket.localPort
    }

    val port: Int get() = server?.localPort ?: 0

    /** The URL to hand a player. `media.mp4` is a fixed literal: several players decide from it. */
    fun mediaUrl(relayId: RelayId, port: Int = this.port): String =
        "http://$LOOPBACK:$port/r/${relayId.value}/media.mp4"

    /** The URL of one subtitle sidecar, already WebVTT. */
    fun subtitleUrl(relayId: RelayId, index: Int, port: Int = this.port): String =
        "http://$LOOPBACK:$port/r/${relayId.value}/subs/$index.vtt"

    fun register(entry: RelayEntry) {
        running[entry.relayId.value] = entry
    }

    fun unregister(relayId: RelayId) {
        running.remove(relayId.value)?.source?.close()
    }

    fun activeCount(): Int = running.size

    @Synchronized
    override fun close() {
        running.values.forEach { runCatching { it.source.close() } }
        running.clear()
        runCatching { server?.close() }
        server = null
        acceptThread = null
    }

    /**
     * Answers one player. Anything that did not arrive on loopback is refused before the path is
     * parsed, so a misconfigured interface cannot become a way to read a file from another phone.
     */
    private fun serve(client: Socket) {
        client.use { socket ->
            if (loopbackOnly && !socket.inetAddress.isLoopbackAddress) return
            socket.soTimeout = READ_TIMEOUT_MS
            val input = socket.getInputStream().buffered()
            val output = socket.getOutputStream().buffered()
            val head = HttpHead.read(input) ?: return
            val parsed = HttpHead.parse(head) ?: run {
                respond(output, 400, null, 0)
                return
            }
            val request = Request(
                path = parsed.path,
                range = parsed.headers["range"],
                headOnly = parsed.method.equals("HEAD", ignoreCase = true),
            )
            when (val route = route(request.path)) {
                is Route.Unknown -> respond(output, 404, null, 0)
                is Route.Subtitle -> serveSubtitle(output, route.entry, route.index, request)
                is Route.Media -> serveMedia(output, route.entry, request)
            }
        }
    }

    private fun serveSubtitle(output: OutputStream, entry: RelayEntry, index: Int, request: Request) {
        val body = entry.subtitles[index]?.toByteArray(Charsets.UTF_8)
        if (body == null) {
            respond(output, 404, null, 0)
            return
        }
        val decision = HttpRanges.parse(request.range, body.size.toLong())
        when (val outcome = decision) {
            is RangeDecision.Malformed -> respond(output, 400, null, 0)
            is RangeDecision.Unsatisfiable -> respond(output, 416, null, 0)
            is RangeDecision.Full -> {
                writeBody(output, 200, SubtitleConverter.CONTENT_TYPE, null, null, body)
            }
            is RangeDecision.Partial -> {
                val slice = body.copyOfRange(outcome.start.toInt(), (outcome.endInclusive + 1).toInt())
                writeBody(
                    output,
                    206,
                    SubtitleConverter.CONTENT_TYPE,
                    HttpRanges.contentRange(outcome.start, outcome.endInclusive, body.size.toLong()),
                    null,
                    slice,
                )
            }
        }
    }

    private fun serveMedia(output: OutputStream, entry: RelayEntry, request: Request) {
        val size = runCatching { entry.source.size() }.getOrElse {
            // The source refused, so the relay is dead: answer 503 and let the player report it
            // rather than handing it a truncated body that looks like a corrupt file.
            respond(output, 503, null, 0)
            return
        }
        when (val decision = HttpRanges.parse(request.range, size)) {
            is RangeDecision.Malformed -> respond(output, 400, null, 0)
            is RangeDecision.Unsatisfiable -> respond(
                output,
                416,
                HttpRanges.unsatisfiedContentRange(size),
                0,
            )

            is RangeDecision.Full -> stream(output, entry, 200, null, 0L, size, request.headOnly)
            is RangeDecision.Partial -> stream(
                output,
                entry,
                status = 206,
                contentRange = HttpRanges.contentRange(decision.start, decision.endInclusive, size),
                start = decision.start,
                length = decision.endInclusive - decision.start + 1,
                headOnly = request.headOnly,
            )
        }
    }

    private fun stream(
        output: OutputStream,
        entry: RelayEntry,
        status: Int,
        contentRange: String?,
        start: Long,
        length: Long,
        headOnly: Boolean,
    ) {
        val header = buildHead(entry, status, contentRange, length)
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (headOnly) {
            output.flush()
            return
        }
        val source = runCatching { entry.source.open(start) }.getOrElse {
            output.flush()
            return
        }
        source.use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var remaining = length
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                output.write(buffer, 0, read)
                remaining -= read
            }
        }
        output.flush()
    }

    private fun writeBody(
        output: OutputStream,
        status: Int,
        contentType: String,
        contentRange: String?,
        etag: String?,
        body: ByteArray,
    ) {
        val text = StringBuilder()
        text.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        text.append("Content-Type: ").append(contentType).append("\r\n")
        text.append("Content-Length: ").append(body.size).append("\r\n")
        text.append("Accept-Ranges: bytes\r\n")
        if (contentRange != null) text.append("Content-Range: ").append(contentRange).append("\r\n")
        if (etag != null) text.append("ETag: ").append(etag).append("\r\n")
        text.append("Cache-Control: no-store\r\n")
        text.append("Connection: close\r\n\r\n")
        output.write(text.toString().toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun buildHead(entry: RelayEntry, status: Int, contentRange: String?, length: Long): String {
        val text = StringBuilder()
        text.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        text.append("Content-Type: ").append(entry.source.contentType()).append("\r\n")
        text.append("Content-Length: ").append(length).append("\r\n")
        text.append("Accept-Ranges: bytes\r\n")
        if (contentRange != null) text.append("Content-Range: ").append(contentRange).append("\r\n")
        text.append("Cache-Control: no-store\r\n")
        text.append("Connection: close\r\n\r\n")
        return text.toString()
    }

    private fun respond(output: OutputStream, status: Int, contentRange: String?, length: Long) {
        val text = StringBuilder()
        text.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        text.append("Content-Length: ").append(length).append("\r\n")
        if (contentRange != null) text.append("Content-Range: ").append(contentRange).append("\r\n")
        text.append("Connection: close\r\n\r\n")
        output.write(text.toString().toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    /** Resolves a player's path. Anything outside the two fixed shapes is a 404, never a probe. */
    private fun route(path: String): Route {
        val segments = path.trim('/').split('/')
        if (segments.size < 3 || segments[0] != "r") return Route.Unknown
        val entry = running[segments[1]] ?: return Route.Unknown
        return when {
            segments.size == 3 && segments[2] == MEDIA_FILE -> Route.Media(entry)
            segments.size == 4 && segments[2] == "subs" -> {
                val index = segments[3].removeSuffix(".vtt").toIntOrNull() ?: return Route.Unknown
                Route.Subtitle(entry, index)
            }

            else -> Route.Unknown
        }
    }

    private sealed interface Route {

        data object Unknown : Route

        data class Media(val entry: RelayEntry) : Route

        data class Subtitle(val entry: RelayEntry, val index: Int) : Route
    }

    private data class Request(val path: String, val range: String?, val headOnly: Boolean)

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        503 -> "Service Unavailable"
        else -> "OK"
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val MEDIA_FILE = "media.mp4"
        const val BACKLOG = 16
        const val READ_TIMEOUT_MS = 10_000
        const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
