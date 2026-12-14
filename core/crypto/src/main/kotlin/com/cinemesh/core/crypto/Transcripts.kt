package com.cinemesh.core.crypto

import com.cinemesh.core.model.Cinemesh
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Which credential the joiner placed in the secret slot of a `CM-JOIN` transcript.
 *
 * The two paths carry secrets of different widths, so the transcript names the mode explicitly
 * (contract 10.1); without the mode byte a second implementation could read a code as a truncated
 * ticket secret.
 */
sealed interface JoinMode {

    /** QR path: the 32-byte ticket secret delivered by the QR symbol. Encoded with mode byte 1. */
    class TicketMode(val secret: ByteArray) : JoinMode

    /** Code path: the six ASCII digits a human compares. Encoded with mode byte 2. */
    class CodeMode(val digits: String) : JoinMode
}

/**
 * The signed pairing transcripts and the human code derived from them, byte for byte as fixed by
 * `docs/reference/identifiers-and-contract.md` 10.1 and 10.2.
 *
 * Every variable-length field is prefixed with one unsigned byte carrying its length, which is
 * what makes the layout unambiguous even though `CM-JOIN` mixes a 32-byte and a 6-byte secret in
 * the same slot. Signing and verification live with the key (`IdentityKey`); this object only
 * produces the bytes both sides sign.
 */
object Transcripts {

    /** Domain separator of the mutual hello. */
    const val HELLO_DOMAIN = "CM-HELLO"

    /** Domain separator of the joiner's proof. */
    const val JOIN_DOMAIN = "CM-JOIN"

    /** Domain separator of the human code. */
    const val SAS_DOMAIN = "CM-SAS"

    /** Mode byte for the QR ticket path. */
    const val MODE_TICKET = 1

    /** Mode byte for the six-digit code path. */
    const val MODE_CODE = 2

    /** `joinSecret` is 32 random bytes (contract 1). */
    const val JOIN_SECRET_BYTES = 32

    /** The code path carries exactly six ASCII digits (contract 10.1). */
    const val CODE_DIGITS = 6

    /** The SAS is reduced modulo one million, so it never needs more than six digits. */
    private const val SAS_MODULUS = 1_000_000L

    /** A length prefix is one unsigned byte, so no field may be longer than this. */
    private const val MAX_FIELD_BYTES = 255

    /**
     * The bytes both peers sign for a hello: the dialer fills the initiator role and the listener
     * the responder role, and each signs the same array (contract 10.1).
     */
    fun hello(
        initiatorId: String,
        responderId: String,
        initiatorSpki: ByteArray,
        responderSpki: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeDomain(HELLO_DOMAIN)
        out.writeField(asciiId(initiatorId, "initiatorId"), "initiatorId")
        out.writeField(asciiId(responderId, "responderId"), "responderId")
        out.writeField(initiatorSpki, "initiatorSpki")
        out.writeField(responderSpki, "responderSpki")
        return out.toByteArray()
    }

    /**
     * The bytes the joiner signs as `JoinProof.sig`: the mode byte, the secret (ticket secret or
     * code digits), the challenge nonce and both public keys, in that order (contract 10.1).
     */
    fun joinProof(
        mode: JoinMode,
        nonce: ByteArray,
        joinerPub: ByteArray,
        hostPub: ByteArray,
    ): ByteArray {
        val modeByte: Int
        val secret: ByteArray
        when (mode) {
            is JoinMode.TicketMode -> {
                modeByte = MODE_TICKET
                require(mode.secret.size == JOIN_SECRET_BYTES) {
                    "a ticket secret is $JOIN_SECRET_BYTES bytes, received ${mode.secret.size}"
                }
                secret = mode.secret
            }
            is JoinMode.CodeMode -> {
                modeByte = MODE_CODE
                secret = codeDigitBytes(mode.digits)
            }
        }

        val out = ByteArrayOutputStream()
        out.writeDomain(JOIN_DOMAIN)
        out.write(modeByte)
        out.writeField(secret, "secret")
        out.writeField(nonce, "nonce")
        out.writeField(joinerPub, "joinerPub")
        out.writeField(hostPub, "hostPub")
        return out.toByteArray()
    }

    /**
     * The human code both screens show: `be32(SHA-256("CM-SAS" || transcript)[0..4]) mod 1000000`,
     * zero padded to [Cinemesh.SAS_DIGITS] digits (contract 10.2).
     *
     * It covers the nonce and both public keys, so a replay shows a different code and a relay
     * shows a different code on each side — that mismatch is the detection.
     */
    fun sas(joinTranscript: ByteArray): String {
        require(joinTranscript.isNotEmpty()) { "the SAS is derived from a join transcript, not from nothing" }
        val digest = MessageDigest.getInstance("SHA-256")
            .apply {
                update(SAS_DOMAIN.toByteArray(Charsets.US_ASCII))
                update(joinTranscript)
            }
            .digest()

        // Big-endian uint32 of the first four bytes; a Long keeps the value unsigned.
        var value = 0L
        for (index in 0 until 4) {
            value = (value shl 8) or (digest[index].toLong() and 0xFF)
        }
        return (value % SAS_MODULUS).toString().padStart(Cinemesh.SAS_DIGITS, '0')
    }

    /** Appends a domain separator as ASCII; the fields that follow carry their own lengths. */
    private fun ByteArrayOutputStream.writeDomain(domain: String) {
        write(domain.toByteArray(Charsets.US_ASCII))
    }

    /**
     * Writes one unsigned byte length followed by the field. Empty fields are rejected because a
     * zero length would let a peer sign a transcript that omits a member the domain requires.
     */
    private fun ByteArrayOutputStream.writeField(value: ByteArray, name: String) {
        require(value.isNotEmpty()) { "$name must not be empty" }
        require(value.size <= MAX_FIELD_BYTES) {
            "$name is ${value.size} bytes, but the length prefix holds at most $MAX_FIELD_BYTES"
        }
        write(value.size)
        write(value)
    }

    /** Ids are ASCII on the wire; a non-ASCII id would encode to something the peer cannot parse. */
    private fun asciiId(id: String, name: String): ByteArray {
        require(id.isNotEmpty()) { "$name must not be empty" }
        require(id.all { it.code in 0x20..0x7E }) { "$name must be printable ASCII, was '$id'" }
        return id.toByteArray(Charsets.US_ASCII)
    }

    /** The code path's secret is exactly six ASCII digits, nothing else. */
    private fun codeDigitBytes(digits: String): ByteArray {
        require(digits.length == CODE_DIGITS) {
            "a pairing code is $CODE_DIGITS digits, received ${digits.length}"
        }
        require(digits.all { it in '0'..'9' }) { "a pairing code is ASCII digits, received '$digits'" }
        return digits.toByteArray(Charsets.US_ASCII)
    }
}
