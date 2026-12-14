package com.cinemesh.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSourceException
import com.cinemesh.core.model.Cinemesh
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * The only client in the app allowed to open a socket to a peer's media port.
 *
 * This is where the whole streaming trust story lands (`docs/04` section 1.1). With hostname
 * verification replaced by pinning, the certificate chain means nothing: any device on the LAN can
 * present any certificate and receive the request, token header included. So the pin check lives
 * here, in one `SSLSocketFactory`, and nowhere else — no default client, no `WebView`, no
 * diagnostic fetch. An external player never sees this port at all; it goes through the loopback
 * relay.
 *
 * It is a `DataSource` rather than a `ResolvingDataSource` because it has to see `open()`'s status
 * code: a `401` with `X-CM-Reason: TOKEN_EXPIRED` is a renewal, and a bare `401` is a dead token
 * that needs a fresh `StreamOpen`. Confusing the two makes a player renew a token the source no
 * longer has, forever.
 */
class PinnedMediaDataSource(
    private val endpoint: MediaEndpoint,
    private val tokens: TokenProvider,
) : BaseDataSource(/* isNetwork = */ true) {

    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        connection = try {
            openConnection(dataSpec)
        } catch (failure: IOException) {
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }

        val active = connection!!
        active.connectTimeout = Cinemesh.CONNECT_TIMEOUT_MS.toInt()
        active.readTimeout = Cinemesh.MEDIA_SOCKET_IDLE_TIMEOUT_MS.toInt()

        val status = try {
            active.responseCode
        } catch (failure: IOException) {
            closeQuietly()
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }

        val body = when (status) {
            HttpURLConnection.HTTP_OK -> takeBody(active)
            HttpURLConnection.HTTP_PARTIAL -> takeBody(active)
            401 -> renewAndRetry(dataSpec, active)
            403 -> throw forbidden(active)
            416 -> throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            429 -> throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            else -> throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        }

        opened = true
        transferStarted(dataSpec)
        val contentLength = body.contentLengthLong.takeIf { it >= 0 } ?: C.LENGTH_UNSET.toLong()
        // A whole-body 200 answer to a ranged request still starts where the player asked, so the
        // remaining count is the shorter of the two: a server that ignores Range must not make the
        // player think it has more bytes ahead than the file holds.
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            contentLength
        }
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }
        val source = input ?: return C.RESULT_END_OF_INPUT
        val read = try {
            source.read(buffer, offset, toRead)
        } catch (failure: IOException) {
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val wasOpen = opened
        opened = false
        input = null
        uri = null
        try {
            connection?.disconnect()
        } finally {
            connection = null
            if (wasOpen) transferEnded()
        }
    }

    private fun openConnection(dataSpec: DataSpec): HttpURLConnection {
        val url = URL(dataSpec.uri.toString())
        val active = url.openConnection() as HttpURLConnection
        if (active is HttpsURLConnection) {
            val pin = endpoint.pinFor(dataSpec.uri)
                ?: throw IOException("no pin for ${dataSpec.uri.host}")
            active.sslSocketFactory = tokens.sslsSocketFactoryFor(pin)
            // Deliberate: identity is the pin, not the name. See the class comment.
            active.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
        active.instanceFollowRedirects = false
        active.requestMethod = "GET"
        active.setRequestProperty("Accept-Encoding", "identity")

        val token = tokens.tokenFor(dataSpec.uri)
        if (token != null) active.setRequestProperty("X-CM-Token", token)

        val offset = dataSpec.position
        val length = dataSpec.length
        if (offset > 0 || length != C.LENGTH_UNSET.toLong()) {
            val last = if (length == C.LENGTH_UNSET.toLong()) "" else (offset + length - 1).toString()
            active.setRequestProperty("Range", "bytes=$offset-$last")
        }
        dataSpec.httpRequestHeaders.forEach { (key, value) -> active.setRequestProperty(key, value) }
        return active
    }

    private fun takeBody(active: HttpURLConnection): Body {
        input = try {
            active.inputStream
        } catch (failure: IOException) {
            closeQuietly()
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        return Body(active.contentLengthLong)
    }

    /**
     * One renewal, then one retry, and never a loop: `docs/04` section 5.1. The retry re-sends the
     * identical `DataSpec`, so a renewal can never move the position.
     */
    private fun renewAndRetry(dataSpec: DataSpec, expired: HttpURLConnection): Body {
        val reason = expired.getHeaderField(REASON_HEADER)
        expired.disconnect()
        if (reason != REASON_TOKEN_EXPIRED) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        }
        if (!tokens.renew(dataSpec.uri)) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        }
        val retried = openConnection(dataSpec)
        connection = retried
        val status = try {
            retried.responseCode
        } catch (failure: IOException) {
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        }
        return takeBody(retried)
    }

    private fun forbidden(active: HttpURLConnection): DataSourceException {
        val body = runCatching { active.errorStream?.use { String(it.readBytes()) } }.getOrNull().orEmpty()
        closeQuietly()
        // A 403 is final: the viewer never retries it (docs/04 section 11).
        return DataSourceException(IOException(body), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    private fun closeQuietly() {
        runCatching { input?.close() }
        runCatching { connection?.disconnect() }
        input = null
        connection = null
    }

    private class Body(val contentLengthLong: Long)

    /** Where a media request goes and what its pin is. One object per live stream. */
    interface MediaEndpoint {

        /** The pin the peer's media certificate must present, or `null` when this host is not a peer. */
        fun pinFor(uri: Uri): ByteArray?
    }

    /**
     * What the data source needs from the control channel: a token for a media URI, and a way to
     * renew it. Both are synchronous because a `DataSource` is called on a loader thread.
     */
    interface TokenProvider {

        fun tokenFor(uri: Uri): String?

        /** Renews the token behind [uri]. Returns false when the source refused or is unreachable. */
        fun renew(uri: Uri): Boolean

        /** A client socket factory that trusts exactly [pin]. */
        fun sslsSocketFactoryFor(pin: ByteArray): SSLSocketFactory
    }

    /** The `Range`-free factory Media3 asks for. */
    class Factory(
        private val endpoint: MediaEndpoint,
        private val tokens: TokenProvider,
    ) : DataSource.Factory {

        override fun createDataSource(): DataSource = PinnedMediaDataSource(endpoint, tokens)
    }

    private companion object {
        const val REASON_HEADER = "X-CM-Reason"
        const val REASON_TOKEN_EXPIRED = "TOKEN_EXPIRED"
    }
}
