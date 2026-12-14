package com.cinemesh.core.mediaserver

import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.StreamToken
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Something the media server can serve. Implemented by the SAF-backed file store on a phone and
 * by an in-memory buffer in tests, which is why the path never appears in this interface.
 *
 * Closeable because a real implementation holds an open file descriptor for the length of one
 * response: forty range requests a minute, each opening and closing a descriptor, is a hundred
 * `openFileDescriptor` round trips through the documents provider for one film. The server closes
 * it when the response is written, whether or not the write finished.
 */
interface MediaContent : Closeable {
    val mediaId: MediaId
    val size: Long
    val contentType: String

    /** Reads up to [length] bytes starting at [offset]. Returns fewer only at end of file. */
    fun read(offset: Long, length: Int): ByteArray

    /** Nothing to release for a buffer; a file handle must override this. */
    override fun close() = Unit
}

/**
 * The owner's HTTPS range server (contract section 5).
 *
 * Deliberately on a plain server socket rather than a framework: every response here has a body
 * of known length, no chunking, no compression, and one job — hand out byte ranges of one file to
 * one pinned peer. A framework would add surface without removing any of this code.
 *
 * One request per connection, then the connection closes. A player that seeks opens a new socket,
 * which is what it does anyway, and it means no half-open state to reason about on a phone that
 * just went to sleep.
 */
class MediaServer(
    private val identity: TlsIdentity,
    private val tokens: TokenTable,
    private val content: (MediaId) -> MediaContent?,
    private val port: Int = Cinemesh.MEDIA_PORT,
    private val bindAddress: String = "0.0.0.0",
    private val onRequest: (RequestOutcome) -> Unit = {},
) : Closeable {

    private val activeStreams = AtomicInteger(0)
    private var listener: ServerSocket? = null
    private var acceptor: Thread? = null

    /**
     * One worker per open response, bounded. A response is a whole film read to the end, so serving
     * on the accept thread meant a second viewer — or the same viewer seeking, which opens a new
     * range request — waited for the first response to finish.
     */
    private val workers = java.util.concurrent.ThreadPoolExecutor(
        0,
        MAX_CONCURRENT_RESPONSES,
        30L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(),
        { runnable -> Thread(runnable, "cinemesh-media-worker").apply { isDaemon = true } },
    )

    val activeStreamCount: Int get() = activeStreams.get()

    /** Binds and starts accepting. Returns the bound port, which is useful when [port] is 0. */
    fun start(): Int {
        val socket = identity.serverContext().serverSocketFactory
            .createServerSocket() as SSLServerSocket
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bindAddress, port))
        listener = socket

        val thread = Thread({
            while (!socket.isClosed) {
                val accepted = try {
                    socket.accept()
                } catch (closed: Exception) {
                    null
                } ?: break
                val job = Runnable {
                    try {
                        handle(accepted as SSLSocket)
                    } catch (ignored: Exception) {
                        // A peer that vanished mid-response is normal on a phone network.
                    } finally {
                        runCatching { accepted.close() }
                    }
                }
                // Saturated: refuse this connection rather than queue it behind a film.
                runCatching { workers.execute(job) }.onFailure { runCatching { accepted.close() } }
            }
        }, "cinemesh-media-server")
        thread.isDaemon = true
        acceptor = thread
        thread.start()
        return socket.localPort
    }

    override fun close() {
        runCatching { workers.shutdownNow() }
        runCatching { listener?.close() }
        listener = null
        acceptor = null
    }

    private fun handle(socket: SSLSocket) {
        socket.soTimeout = Cinemesh.MEDIA_SOCKET_IDLE_TIMEOUT_MS.toInt()
        socket.startHandshake()

        val input = BufferedInputStream(socket.inputStream)
        val output = BufferedOutputStream(socket.outputStream)
        val head = HttpHead.read(input) ?: return
        val request = HttpHead.parse(head) ?: run {
            respondError(output, 400, "BAD_REQUEST", "malformed request")
            return
        }

        when {
            request.path == "/v1/health" -> {
                val body = "{\"streams\":${activeStreams.get()}}".toByteArray()
                writeHead(output, 200, "OK", mapOf("Content-Type" to "application/json"), body.size.toLong())
                output.write(body)
                output.flush()
                onRequest(RequestOutcome(request.path, "health", 200))
            }

            request.method != "GET" && request.method != "HEAD" ->
                respondError(output, 405, "METHOD_NOT_ALLOWED", "only GET and HEAD are served")

            else -> serveMedia(request, input, output)
        }
    }

    private fun serveMedia(request: HttpHead.ParsedRequest, input: InputStream, output: OutputStream) {
        val mediaId = HttpHead.mediaIdFrom(request.path)
        if (mediaId == null) {
            respondError(output, 404, "NOT_FOUND", "no such route")
            return
        }
        val item = content(mediaId)
        if (item == null) {
            respondError(output, 404, "NOT_FOUND", "that file is no longer shared")
            return
        }

        val token = request.headers["x-cm-token"]?.let { StreamToken(it) }
        if (token == null) {
            respondError(output, 401, "TOKEN_REQUIRED", "a stream token is required")
            return
        }

        when (tokens.checkForMedia(token, mediaId)) {
            TokenCheck.VALID -> Unit
            TokenCheck.EXPIRED -> {
                respondError(output, 401, "TOKEN_EXPIRED", "renew the token and retry once")
                return
            }
            TokenCheck.REVOKED -> {
                respondError(output, 403, "TOKEN_REVOKED", "this stream was stopped")
                return
            }
            TokenCheck.WRONG_BINDING -> {
                respondError(output, 403, "TOKEN_WRONG_MEDIA", "that token is for another title")
                return
            }
            TokenCheck.UNKNOWN -> {
                respondError(output, 401, "TOKEN_UNKNOWN", "no such token")
                return
            }
        }

        if (activeStreams.get() >= MAX_CONCURRENT_RESPONSES) {
            respondError(output, 429, "SOCKET_LIMIT", "too many open requests")
            return
        }

        val decision = HttpRanges.parse(request.headers["range"], item.size)
        when (decision) {
            is RangeDecision.Malformed -> {
                respondError(output, 400, "BAD_RANGE", decision.reason)
                return
            }
            is RangeDecision.Unsatisfiable -> {
                writeHead(
                    output,
                    status = 416,
                    reason = "Range Not Satisfiable",
                    headers = mapOf("Content-Range" to HttpRanges.unsatisfiedContentRange(decision.size)),
                    contentLength = 0,
                )
                output.flush()
                onRequest(RequestOutcome(request.path, "range", 416))
                return
            }
            else -> Unit
        }

        val status = if (decision is RangeDecision.Full) 200 else 206
        val start = if (decision is RangeDecision.Partial) decision.start else 0L
        val end = if (decision is RangeDecision.Partial) decision.endInclusive else item.size - 1
        val length = HttpRanges.lengthOf(decision)

        val headers = buildMap {
            put("Content-Type", item.contentType)
            put("Accept-Ranges", "bytes")
            put("ETag", "\"${mediaId.value}\"")
            put("Cache-Control", "no-store")
            if (decision is RangeDecision.Partial) {
                put("Content-Range", HttpRanges.contentRange(start, end, item.size))
            }
        }

        writeHead(output, status, if (status == 206) "Partial Content" else "OK", headers, length)
        try {
            if (request.method == "GET") {
                activeStreams.incrementAndGet()
                try {
                    stream(output, item, start, length)
                } finally {
                    activeStreams.decrementAndGet()
                }
            }
            output.flush()
        } finally {
            // One response, one handle. Closing here covers a viewer that hung up mid-body as well
            // as one that read to the end, which is most of them.
            runCatching { item.close() }
        }
        onRequest(RequestOutcome(request.path, "media", status))
        input.hashCode() // the body is not read: every request this server accepts has no body
    }

    private fun stream(output: OutputStream, item: MediaContent, start: Long, length: Long) {
        var offset = start
        var remaining = length
        while (remaining > 0) {
            val want = minOf(remaining, CHUNK_BYTES.toLong()).toInt()
            val chunk = item.read(offset, want)
            if (chunk.isEmpty()) break
            output.write(chunk)
            offset += chunk.size
            remaining -= chunk.size
        }
    }

    private fun respondError(output: OutputStream, status: Int, code: String, detail: String) {
        val body = "$code: $detail".toByteArray()
        writeHead(
            output,
            status,
            reasonFor(status),
            mapOf(
                "Content-Type" to "text/plain; charset=utf-8",
                "X-CM-Reason" to code,
            ),
            body.size.toLong(),
        )
        output.write(body)
        output.flush()
        onRequest(RequestOutcome("", code, status))
    }

    private fun reasonFor(status: Int): String = when (status) {
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        416 -> "Range Not Satisfiable"
        429 -> "Too Many Requests"
        else -> "Error"
    }

    private fun writeHead(
        output: OutputStream,
        status: Int,
        reason: String,
        headers: Map<String, String>,
        contentLength: Long,
    ) {
        val builder = StringBuilder()
        builder.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        builder.append("Content-Length: ").append(contentLength).append("\r\n")
        for ((name, value) in headers) builder.append(name).append(": ").append(value).append("\r\n")
        builder.append("Connection: close\r\n\r\n")
        output.write(builder.toString().toByteArray(Charsets.US_ASCII))
    }

    data class RequestOutcome(val path: String, val what: String, val status: Int)

    private companion object {
        const val CHUNK_BYTES = 64 * 1024

        /** Every peer's sockets at once: four viewers with four range requests each. */
        const val MAX_CONCURRENT_RESPONSES = Cinemesh.MAX_STREAMS_PER_SOURCE * Cinemesh.MAX_SOCKETS_PER_PEER
    }
}

/** HTTP/1.1 head reading and the little routing this server needs. */
object HttpHead {

    private const val MAX_HEAD_BYTES = 8 * 1024
    private const val MEDIA_PREFIX = "/v1/media/"

    data class ParsedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    /** Reads up to the blank line, or returns null when the peer said nothing at all. */
    fun read(input: InputStream): String? {
        val buffer = ByteArrayOutputStream(512)
        var matched = 0
        while (true) {
            val next = input.read()
            if (next == -1) return if (buffer.size() == 0) null else throw IllegalStateException("truncated head")
            buffer.write(next)
            matched = when {
                next == 13 && matched == 0 -> 1
                next == 10 && matched == 1 -> 2
                next == 13 && matched == 2 -> 3
                next == 10 && matched == 3 -> return buffer.toString("US-ASCII")
                else -> 0
            }
            if (buffer.size() > MAX_HEAD_BYTES) throw IllegalStateException("head exceeded $MAX_HEAD_BYTES bytes")
        }
    }

    fun parse(head: String): ParsedRequest? {
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(' ') ?: return null
        if (requestLine.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            val separator = line.indexOf(':')
            if (separator <= 0) continue
            headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
        }
        return ParsedRequest(requestLine[0], requestLine[1], headers)
    }

    /** `/v1/media/{mediaId}` and its sidecars resolve to the media id; anything else is null. */
    fun mediaIdFrom(path: String): MediaId? {
        if (!path.startsWith(MEDIA_PREFIX)) return null
        val rest = path.removePrefix(MEDIA_PREFIX)
        val segment = rest.substringBefore('/')
        return runCatching { MediaId.parse(segment) }.getOrNull()
    }

    /** True for the sidecar routes: subtitle tracks and the poster. */
    fun isSidecar(path: String): Boolean =
        path.contains("/subs/") || path.endsWith("/poster.jpg")
}
