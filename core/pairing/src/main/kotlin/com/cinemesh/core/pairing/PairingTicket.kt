package com.cinemesh.core.pairing

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.CrockfordBase32
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The out-of-band half of pairing: everything a joining phone needs to reach and verify a host
 * without a server, carried in one QR symbol.
 *
 * This is a bearer credential, not a URL. A `cinemesh://` deep link would hand the secret to
 * whatever app handles the scheme and invite scanning with a generic camera app; a base32 payload
 * sits inside QR alphanumeric mode and is meaningless to everything else.
 *
 * The byte layout is fixed by `docs/reference/identifiers-and-contract.md` section 10.3 and the
 * field table in `docs/03-discovery-pairing-trust.md` section 4.1. Every variable-length field is
 * length-prefixed so a future build can append a field without breaking an older decoder.
 */
data class PairingTicket(
    val hostDeviceId: DeviceId,
    val hostIdentityPub: ByteArray,
    val hostTlsSpkiSha256: ByteArray,
    val joinSecretId: JoinSecretId,
    val joinSecret: ByteArray,
    val groupId: GroupId,
    val expiresAtEpochMs: Long,
    val hostDisplayName: String,
    val addressHint: String,
    val protoMin: Int,
    val protoMax: Int,
    val clockSkewHintMs: Long,
) {

    init {
        require(hostIdentityPub.size == IDENTITY_PUB_BYTES) {
            "an identity public key is $IDENTITY_PUB_BYTES bytes, received ${hostIdentityPub.size}"
        }
        require(hostTlsSpkiSha256.size == PIN_BYTES) {
            "a pin is $PIN_BYTES bytes, received ${hostTlsSpkiSha256.size}"
        }
        require(joinSecret.size == SECRET_BYTES) {
            "a join secret is $SECRET_BYTES bytes, received ${joinSecret.size}"
        }
        require(CrockfordBase32.decode(joinSecretId.value).size == SECRET_ID_BYTES) {
            "a join secret id is $SECRET_ID_BYTES bytes"
        }
    }

    /** The pin the joiner must see on the TLS certificate before it sends anything ([hostTlsSpkiSha256]). */
    fun pinVerifier(): com.cinemesh.core.crypto.PinVerifier = com.cinemesh.core.crypto.PinVerifier(hostTlsSpkiSha256)

    /** True while the ticket is still inside its [Cinemesh.QR_TICKET_TTL_MS] window. */
    fun isLiveAt(nowEpochMs: Long): Boolean = nowEpochMs <= expiresAtEpochMs + CLOCK_SLACK_MS

    /**
     * Encodes the payload as uppercase Crockford base32, which is what the QR symbol carries.
     *
     * Encoding refuses to produce a symbol nobody can scan in one hand: over [MAX_CHARS] characters
     * is rejected at creation rather than drawn at a size that cannot be read.
     */
    fun encode(): String {
        val payload = toPayload()
        val text = CrockfordBase32.encode(payload).uppercase()
        require(text.length <= MAX_CHARS) {
            "a ticket must fit $MAX_CHARS base32 characters, this one is ${text.length}"
        }
        return text
    }

    /** The raw payload, before base32. Exposed so a test can assert the documented byte layout. */
    fun toPayload(): ByteArray {
        val out = ByteArrayOutputStream(256)
        out.write(Cinemesh.TICKET_VERSION)
        out.writeField(groupId.value.toByteArray(Charsets.US_ASCII), "groupId")
        out.writeField(hostDeviceId.value.toByteArray(Charsets.US_ASCII), "hostDeviceId")
        out.writeField(hostIdentityPub, "hostIdentityPub")
        out.writeField(hostTlsSpkiSha256, "hostTlsSpkiSha256")
        out.writeField(CrockfordBase32.decode(joinSecretId.value), "joinSecretId")
        out.writeField(joinSecret, "joinSecret")
        out.writeShortField(addressHint.toByteArray(Charsets.UTF_8), "addressHint")
        out.writeLong(expiresAtEpochMs)
        out.writeLong(clockSkewHintMs)
        out.write(protoMin and 0xFF)
        out.write(protoMax and 0xFF)
        out.writeShortField(hostDisplayName.toByteArray(Charsets.UTF_8), "hostDisplayName")
        return out.toByteArray()
    }

    /**
     * `deviceId` is `SHA-256` of the 65-byte uncompressed point, truncated to 16 bytes (contract 1).
     * A ticket whose id and key disagree is refused, because it would label the join screen with a
     * name the handshake can never confirm.
     */
    fun idMatchesIdentityPub(): Boolean {
        val digest = MessageDigest.getInstance("SHA-256").digest(hostIdentityPub)
        return DeviceId.of(digest.copyOf(DEVICE_ID_BYTES)) == hostDeviceId
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PairingTicket) return false
        return hostDeviceId == other.hostDeviceId &&
            hostIdentityPub.contentEquals(other.hostIdentityPub) &&
            hostTlsSpkiSha256.contentEquals(other.hostTlsSpkiSha256) &&
            joinSecretId == other.joinSecretId &&
            joinSecret.contentEquals(other.joinSecret) &&
            groupId == other.groupId &&
            expiresAtEpochMs == other.expiresAtEpochMs &&
            hostDisplayName == other.hostDisplayName &&
            addressHint == other.addressHint &&
            protoMin == other.protoMin &&
            protoMax == other.protoMax &&
            clockSkewHintMs == other.clockSkewHintMs
    }

    override fun hashCode(): Int {
        var result = hostDeviceId.hashCode()
        result = 31 * result + hostIdentityPub.contentHashCode()
        result = 31 * result + hostTlsSpkiSha256.contentHashCode()
        result = 31 * result + joinSecretId.hashCode()
        result = 31 * result + joinSecret.contentHashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + expiresAtEpochMs.hashCode()
        result = 31 * result + hostDisplayName.hashCode()
        result = 31 * result + addressHint.hashCode()
        result = 31 * result + protoMin
        result = 31 * result + protoMax
        result = 31 * result + clockSkewHintMs.hashCode()
        return result
    }

    override fun toString(): String =
        "PairingTicket(host=${hostDeviceId.value.take(6)}…, group=${groupId.value}, expires=$expiresAtEpochMs)"

    companion object {
        const val IDENTITY_PUB_BYTES = 65
        const val PIN_BYTES = 32
        const val SECRET_BYTES = 32
        const val SECRET_ID_BYTES = 8
        const val DEVICE_ID_BYTES = 16

        /**
         * Ceiling of one screen, one hand, no zoom at error-correction level M including the quiet
         * zone (`docs/03` section 4.2). A larger ticket is refused at creation.
         */
        const val MAX_CHARS = 430

        /**
         * A phone whose clock runs fast must not lose a ticket to its own skew, so an expiry up to
         * this far in the past is still honoured.
         */
        const val CLOCK_SLACK_MS = 60_000L

        /**
         * Reads a symbol a camera delivered. Every failure is typed and returns no partial ticket:
         * a caller must never dial on the strength of a half-decoded payload.
         */
        fun decode(text: String): TicketDecode {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return TicketDecode.Rejected(TicketProblem.EMPTY)
            if (trimmed.length > MAX_CHARS) return TicketDecode.Rejected(TicketProblem.OVERSIZE)

            val payload = try {
                CrockfordBase32.decode(trimmed)
            } catch (invalid: IllegalArgumentException) {
                return TicketDecode.Rejected(TicketProblem.NOT_BASE32)
            }
            return fromPayload(payload)
        }

        /** Decodes the raw payload. Separate from [decode] so the byte layout can be tested directly. */
        fun fromPayload(payload: ByteArray): TicketDecode {
            var at = 0

            fun need(count: Int): Boolean = payload.size - at >= count

            fun u8(): Int = payload[at++].toInt() and 0xFF

            fun field(name: String): ByteArray? {
                if (!need(1)) return null
                val length = u8()
                if (!need(length)) return null
                return payload.copyOfRange(at, at + length).also { at += length }
            }

            fun shortField(): ByteArray? {
                if (!need(2)) return null
                val length = ((payload[at].toInt() and 0xFF) shl 8) or (payload[at + 1].toInt() and 0xFF)
                at += 2
                if (!need(length)) return null
                return payload.copyOfRange(at, at + length).also { at += length }
            }

            if (!need(1)) return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val version = u8()
            if (version != Cinemesh.TICKET_VERSION) {
                return TicketDecode.Rejected(TicketProblem.UNKNOWN_VERSION)
            }

            val groupBytes = field("groupId") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val deviceBytes = field("hostDeviceId") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val identityPub = field("hostIdentityPub") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val pin = field("hostTlsSpkiSha256") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val secretIdBytes = field("joinSecretId") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val secret = field("joinSecret") ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val addressHint = shortField() ?: return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            if (!need(16)) return TicketDecode.Rejected(TicketProblem.TRUNCATED)
            val expiresAt = ByteBuffer.wrap(payload, at, 8).long.also { at += 8 }
            val skew = ByteBuffer.wrap(payload, at, 8).long.also { at += 8 }

            // Optional tail: a version-1 ticket always writes it, and an older build that does not
            // is still readable because every field after the fixed part is length-prefixed.
            var protoMin = Cinemesh.PROTOCOL_MIN
            var protoMax = Cinemesh.PROTOCOL_MAX
            var displayName = ""
            if (need(2)) {
                protoMin = u8()
                protoMax = u8()
                if (need(2)) {
                    val nameBytes = shortField()
                    if (nameBytes != null) displayName = nameBytes.toString(Charsets.UTF_8)
                }
            }

            if (identityPub.size != IDENTITY_PUB_BYTES) {
                return TicketDecode.Rejected(TicketProblem.BAD_FIELD)
            }
            if (pin.size != PIN_BYTES || secret.size != SECRET_BYTES) {
                return TicketDecode.Rejected(TicketProblem.BAD_FIELD)
            }
            if (secretIdBytes.size != SECRET_ID_BYTES) {
                return TicketDecode.Rejected(TicketProblem.BAD_FIELD)
            }

            val deviceIdText = deviceBytes.toString(Charsets.US_ASCII)
            val groupIdText = groupBytes.toString(Charsets.US_ASCII)
            if (deviceIdText.length != DeviceId.LENGTH || groupIdText.length != GroupId.LENGTH) {
                return TicketDecode.Rejected(TicketProblem.BAD_ID_LENGTH)
            }

            val ticket = PairingTicket(
                hostDeviceId = DeviceId.parse(deviceIdText),
                hostIdentityPub = identityPub,
                hostTlsSpkiSha256 = pin,
                joinSecretId = JoinSecretId.of(secretIdBytes),
                joinSecret = secret,
                groupId = GroupId.parse(groupIdText),
                expiresAtEpochMs = expiresAt,
                hostDisplayName = displayName,
                addressHint = addressHint.toString(Charsets.UTF_8),
                protoMin = protoMin,
                protoMax = protoMax,
                clockSkewHintMs = skew,
            )

            if (!ticket.idMatchesIdentityPub()) {
                return TicketDecode.Rejected(TicketProblem.IDENTITY_MISMATCH)
            }
            return TicketDecode.Ok(ticket)
        }
    }
}

/** What a scan produced: a usable ticket, or a typed reason with no partial state. */
sealed interface TicketDecode {

    data class Ok(val ticket: PairingTicket) : TicketDecode

    data class Rejected(val problem: TicketProblem) : TicketDecode

    fun ticketOrNull(): PairingTicket? = (this as? Ok)?.ticket
}

/** Every way a payload can be refused. Distinct cases so the screen can say which. */
enum class TicketProblem {

    /** The camera read nothing, or the user cancelled. */
    EMPTY,

    /** Base32 decoding failed: an illegal character or non-zero padding bits. */
    NOT_BASE32,

    /** Longer than one screenful at error-correction level M. */
    OVERSIZE,

    /** Written by a newer CineMesh; the answer is "update the app", never a guess. */
    UNKNOWN_VERSION,

    /** A length prefix runs past the end of the payload. */
    TRUNCATED,

    /** A length-prefixed field carried the wrong number of bytes. */
    BAD_FIELD,

    /** The id and the identity key are not the documented lengths. */
    BAD_ID_LENGTH,

    /** `deviceId` does not hash to `hostIdentityPub`, so the ticket is not self-consistent. */
    IDENTITY_MISMATCH,
}

private fun ByteArrayOutputStream.writeField(value: ByteArray, name: String) {
    require(value.size <= 255) { "$name is ${value.size} bytes; a one-byte length holds 255" }
    write(value.size)
    write(value)
}

private fun ByteArrayOutputStream.writeShortField(value: ByteArray, name: String) {
    require(value.size <= 65535) { "$name is ${value.size} bytes; a two-byte length holds 65535" }
    write((value.size ushr 8) and 0xFF)
    write(value.size and 0xFF)
    write(value)
}

private fun ByteArrayOutputStream.writeLong(value: Long) {
    write(ByteBuffer.allocate(8).putLong(value).array())
}
