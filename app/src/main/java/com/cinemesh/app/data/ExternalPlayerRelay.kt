package com.cinemesh.app.data

import android.content.Intent
import android.net.Uri
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.RelayId
import com.cinemesh.core.relay.RelayServer
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.SecureRandom
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * Lets a friend's film open in another installed player (VLC, MX Player, …).
 *
 * Another app cannot speak the pinned, token-gated protocol, so this phone runs a relay on
 * 127.0.0.1 only (ADR-0002): the external player reads plain HTTP range requests from loopback,
 * and the relay forwards each one to the owner over the pinned TLS client with the stream token.
 * The relay path carries a random 128-bit id, so another app on this phone cannot guess it, and the
 * entry is dropped when a new one replaces it.
 */
class ExternalPlayerRelay {

    private val relay = RelayServer(loopbackOnly = true)

    @Volatile
    private var current: RelayId? = null

    /** An intent that plays [ticket] in another app, or null if the relay could not start. */
    @Synchronized
    fun intentFor(ticket: StreamTicket, sizeBytes: Long, renew: () -> String?): Intent? {
        val port = runCatching { relay.start() }.getOrNull() ?: return null
        current?.let(relay::unregister)
        val id = RelayId.of(ByteArray(16).also(SecureRandom()::nextBytes))
        current = id
        relay.register(
            RelayServer.RelayEntry(
                relayId = id,
                title = ticket.title,
                source = PeerRelaySource(ticket, sizeBytes, renew),
            ),
        )
        val url = relay.mediaUrl(id, port)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(url), "video/*")
            .putExtra(Intent.EXTRA_TITLE, ticket.title)
            .putExtra("title", ticket.title)
    }

    fun close() = relay.close()
}

/** Reads a peer's file through the pinned client, renewing the token once when it expires. */
private class PeerRelaySource(
    private val ticket: StreamTicket,
    private val knownSize: Long,
    private val renew: () -> String?,
) : RelayServer.RelaySource {

    @Volatile
    private var token: String = ticket.token

    private val factory: SSLSocketFactory = PinnedTls.clientContext(ticket.pin).socketFactory

    override fun size(): Long {
        if (knownSize > 0) return knownSize
        val connection = connect(0L, head = true)
        return try {
            connection.getHeaderField("Content-Length")?.toLongOrNull() ?: throw IOException("no length")
        } finally {
            connection.disconnect()
        }
    }

    override fun contentType(): String = "video/*"

    override fun open(offset: Long): InputStream {
        var connection = connect(offset, head = false)
        if (connection.responseCode == 401) {
            connection.disconnect()
            token = renew() ?: throw IOException("the owner stopped sharing this title")
            connection = connect(offset, head = false)
        }
        if (connection.responseCode !in 200..299) {
            val code = connection.responseCode
            connection.disconnect()
            throw IOException("owner answered $code")
        }
        return connection.inputStream
    }

    private fun connect(offset: Long, head: Boolean): HttpsURLConnection {
        val connection = URL(ticket.url).openConnection() as HttpsURLConnection
        connection.sslSocketFactory = factory
        // The pin is the identity check: the certificate names no host, so the name is not.
        connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
        connection.connectTimeout = Cinemesh.CONNECT_TIMEOUT_MS.toInt()
        connection.readTimeout = Cinemesh.MEDIA_SOCKET_IDLE_TIMEOUT_MS.toInt()
        connection.requestMethod = if (head) "HEAD" else "GET"
        connection.setRequestProperty("X-CM-Token", token)
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        return connection
    }
}
