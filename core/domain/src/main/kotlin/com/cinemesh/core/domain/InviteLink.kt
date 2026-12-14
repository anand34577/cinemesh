package com.cinemesh.core.domain

import java.net.URI
import java.net.URLDecoder

/**
 * The invitation a QR code carries: `cinemesh://join?c=123456&h=192.168.1.5&p=<pin hex>&n=<name>`.
 *
 * Code, address and the host's certificate pin together, so a friend points a camera and joins
 * without typing anything, and the pairing TLS session is pinned instead of trusted on first use.
 * The six digits are still compared on both screens and the host still approves the phone.
 */
object InviteLink {

    const val SCHEME = "cinemesh"
    const val HOST = "join"

    data class Invite(val code: String, val host: String, val pin: ByteArray?, val hostName: String?) {
        override fun equals(other: Any?): Boolean =
            other is Invite && code == other.code && host == other.host && hostName == other.hostName &&
                (pin?.contentEquals(other.pin ?: return false) ?: (other.pin == null))

        override fun hashCode(): Int = code.hashCode() * 31 + host.hashCode()
    }

    fun format(code: String, host: String, pin: ByteArray, encodedName: String): String =
        "$SCHEME://$HOST?c=$code&h=$host&p=${pin.toHex()}&n=$encodedName"

    /** Null for anything that is not a well-formed invite: a caller never dials half a link. */
    fun parse(text: String): Invite? {
        val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals(SCHEME, ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) return null
        val query = uri.rawQuery ?: return null
        val params = query.split('&').mapNotNull { part ->
            val key = part.substringBefore('=', "")
            if (key.isEmpty()) null else key to URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }.toMap()
        val code = params["c"]?.filter { it.isDigit() }?.takeIf { it.length == 6 } ?: return null
        val host = params["h"]?.takeIf { ADDRESS.matches(it) } ?: return null
        val pin = params["p"]?.let { hex -> runCatching { hex.fromHex() }.getOrNull()?.takeIf { it.size == 32 } }
        return Invite(code, host, pin, params["n"]?.take(64))
    }

    private val ADDRESS = Regex("""^[0-9a-fA-F:.]{3,45}$""")

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray {
        require(length % 2 == 0)
        return ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
