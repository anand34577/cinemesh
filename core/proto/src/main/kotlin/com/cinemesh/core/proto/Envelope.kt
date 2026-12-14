package com.cinemesh.core.proto

import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.ControlPolicy
import com.cinemesh.core.model.GrantScope
import com.cinemesh.core.model.MemberState
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.ThermalState
import com.cinemesh.core.model.TitleKind
import com.cinemesh.core.model.TitleSource

/** Shared zero-length value, so a message carrying no signature bytes allocates nothing. */
private val EMPTY = ByteArray(0)

/**
 * The control envelope and its body arms, transcribed from contract sections 3 and 4 and from
 * the `.proto` in appendix A of `docs/02-control-protocol.md`.
 *
 * Field tags are the contract's and are never reused. Every message is a plain Kotlin value:
 * no validation, no state, no I/O — a decoder produces values, and the layers above decide
 * what they mean.
 */

/**
 * The oneof tags of `Envelope.body`. Arms are grouped in families of ten (rule R1).
 *
 * These numbers are the contract. Every arm the catalog defines (contract section 4) is
 * implemented; a number inside [MIN]..[MAX] that the catalog does not define (16-19, 27-29,
 * 36-39, 43-49, 66-69 and 71 and up) decodes to [EnvelopeBody.Unknown] and re-encodes byte for
 * byte, which is what a peer running a newer catalog relies on.
 */
object BodyTag {
    const val HELLO = 10
    const val HELLO_ACK = 11
    const val BYE = 12
    const val PING = 13
    const val PONG = 14
    const val TELEMETRY = 15

    const val JOIN_HELLO = 20
    const val JOIN_CHALLENGE = 21
    const val JOIN_PROOF = 22
    const val JOIN_DECISION = 23
    const val TRUST_GRANTED = 24
    const val TRUST_REVOKED = 25
    const val PEER_LIST = 26

    const val CATALOG_REQUEST = 30
    const val CATALOG_PAGE = 31
    const val CATALOG_DELTA = 32
    const val AVAILABILITY = 33
    const val POSTER_REQUEST = 34
    const val POSTER_REPLY = 35

    const val SHARE_GRANT = 40
    const val SHARE_REVOKE = 41
    const val PERMISSION_SNAPSHOT = 42

    const val ROOM_INVITE = 50
    const val ROOM_JOIN = 51
    const val ROOM_STATE = 52
    const val ROOM_COMMAND = 53
    const val ROOM_READY = 54
    const val ROOM_MEMBER_STATE = 55
    const val ROOM_LEAVE = 56
    const val ROOM_CLAIM = 57
    const val ROOM_CLAIM_ACK = 58
    const val SOURCE_APPROVAL_REQUEST = 59

    const val STREAM_OPEN = 60
    const val STREAM_OPENED = 61
    const val STREAM_CLOSED = 62
    const val STREAM_TOKEN_RENEW = 63
    const val STREAM_KICK = 64
    const val STREAM_STATS = 65

    const val NOTICE = 70

    /** Body arms live in this window; anything outside it is an unknown envelope field. */
    const val MIN = 10
    const val MAX = 99
}

/**
 * One control frame: the protocol version, the sender's message id, the clock stamp and exactly
 * one body arm.
 *
 * `protocol` is the envelope layout version, always [Cinemesh.PROTOCOL_VERSION] in v1. It is a
 * separate number from `Hello.proto_min`/`proto_max`, which negotiate the body catalog.
 */
data class Envelope(
    val protocol: Int = Cinemesh.PROTOCOL_VERSION,
    val msgId: String = "",
    val replyTo: String = "",
    val sentMonoNs: Long = 0L,
    val body: EnvelopeBody = EnvelopeBody.Absent,
) {

    internal fun toWriter(): Writer {
        val writer = Writer()
        writer.uint32(PROTOCOL_FIELD, protocol)
        writer.string(MSG_ID_FIELD, msgId)
        writer.string(REPLY_TO_FIELD, replyTo)
        writer.sint64(SENT_MONO_NS_FIELD, sentMonoNs)
        body.appendTo(writer)
        return writer
    }

    companion object {
        internal const val PROTOCOL_FIELD = 1
        internal const val MSG_ID_FIELD = 2
        internal const val REPLY_TO_FIELD = 3
        internal const val SENT_MONO_NS_FIELD = 4

        /**
         * Decodes a frame. A missing `protocol` field is a protocol error, not a default: the
         * envelope layout is the one thing a peer may not leave implicit.
         *
         * Should a frame carry two arms, the last one wins, which is what a proto3 decoder does
         * with repeated occurrences of a oneof member.
         */
        internal fun read(reader: Reader): Envelope {
            var protocol: Int? = null
            var msgId = ""
            var replyTo = ""
            var sentMonoNs = 0L
            var body: EnvelopeBody = EnvelopeBody.Absent

            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    PROTOCOL_FIELD -> protocol = reader.readUint32(tag)
                    MSG_ID_FIELD -> msgId = reader.readString(tag)
                    REPLY_TO_FIELD -> replyTo = reader.readString(tag)
                    SENT_MONO_NS_FIELD -> sentMonoNs = reader.readSint64(tag)
                    else -> {
                        body = if (tag.number in BodyTag.MIN..BodyTag.MAX) {
                            EnvelopeBody.readArm(tag, reader)
                        } else {
                            reader.skipUnknownField(tag)
                            body
                        }
                    }
                }
            }

            val declared = protocol
                ?: throw ProtoError(ProtoErrorReason.MISSING_PROTOCOL, "envelope has no protocol field")
            return Envelope(declared, msgId, replyTo, sentMonoNs, body)
        }
    }
}

/**
 * The `oneof body`. Exactly one arm per frame, so the tag alone says what the payload is and a
 * frame cannot carry two arms at once.
 */
sealed class EnvelopeBody {

    /** The arm's tag in `Envelope.body`. */
    abstract val tag: Int

    /** The arm's fields, without the envelope tag or length prefix. */
    internal open fun toWriter(): Writer = Writer()

    internal open fun appendTo(writer: Writer) {
        writer.message(tag, toWriter())
    }

    /**
     * No arm: `BODY_NOT_SET`. An empty envelope and a frame whose arm this build does not know
     * both arrive on the wire as a body with nothing in it, and the transport drops either
     * without closing the socket (02-control-protocol §4 item 5).
     */
    object Absent : EnvelopeBody() {
        override val tag: Int get() = 0

        override fun appendTo(writer: Writer) = Unit
    }

    /**
     * An arm this build does not implement. [bytes] is the arm's payload exactly as it arrived,
     * so re-encoding a forwarded frame reproduces the original field byte for byte and a
     * version-2 peer's message survives a hop through a version-1 relay.
     */
    data class Unknown(override val tag: Int, val bytes: ByteArray) : EnvelopeBody() {
        override fun toWriter(): Writer = Writer().apply { putRaw(bytes) }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Unknown) return false
            return tag == other.tag && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * tag + bytes.contentHashCode()

        override fun toString(): String = "Unknown(tag=$tag, bytes=${bytes.size} byte(s))"
    }

    // ---- Session lifecycle (4.1) -------------------------------------------------------

    data class Hello(
        val deviceId: String = "",
        val tlsSpkiSha256: ByteArray = EMPTY,
        val displayName: String = "",
        val protoMin: Int = 0,
        val protoMax: Int = 0,
        val caps: Capabilities = Capabilities(),
        val identitySig: ByteArray = EMPTY,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.HELLO

        override fun toWriter(): Writer = Writer().apply {
            string(1, deviceId)
            bytes(2, tlsSpkiSha256)
            string(3, displayName)
            uint32(4, protoMin)
            uint32(5, protoMax)
            message(6, caps.toWriter())
            bytes(7, identitySig)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Hello) return false
            return deviceId == other.deviceId &&
                tlsSpkiSha256.contentEquals(other.tlsSpkiSha256) &&
                displayName == other.displayName &&
                protoMin == other.protoMin &&
                protoMax == other.protoMax &&
                caps == other.caps &&
                identitySig.contentEquals(other.identitySig)
        }

        override fun hashCode(): Int {
            var result = deviceId.hashCode()
            result = 31 * result + tlsSpkiSha256.contentHashCode()
            result = 31 * result + displayName.hashCode()
            result = 31 * result + protoMin
            result = 31 * result + protoMax
            result = 31 * result + caps.hashCode()
            result = 31 * result + identitySig.contentHashCode()
            return result
        }

        companion object {
            internal fun read(reader: Reader): Hello {
                var deviceId = ""
                var tlsSpkiSha256 = EMPTY
                var displayName = ""
                var protoMin = 0
                var protoMax = 0
                var caps = Capabilities()
                var identitySig = EMPTY
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> deviceId = reader.readString(tag)
                        2 -> tlsSpkiSha256 = reader.readBytes(tag)
                        3 -> displayName = reader.readString(tag)
                        4 -> protoMin = reader.readUint32(tag)
                        5 -> protoMax = reader.readUint32(tag)
                        6 -> caps = Capabilities.read(reader.readMessage(tag))
                        7 -> identitySig = reader.readBytes(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Hello(deviceId, tlsSpkiSha256, displayName, protoMin, protoMax, caps, identitySig)
            }
        }
    }

    data class HelloAck(
        val proto: Int = 0,
        val deviceId: String = "",
        val tlsSpkiSha256: ByteArray = EMPTY,
        val displayName: String = "",
        val caps: Capabilities = Capabilities(),
        val identitySig: ByteArray = EMPTY,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.HELLO_ACK

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, proto)
            string(2, deviceId)
            bytes(3, tlsSpkiSha256)
            string(4, displayName)
            message(5, caps.toWriter())
            bytes(6, identitySig)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HelloAck) return false
            return proto == other.proto &&
                deviceId == other.deviceId &&
                tlsSpkiSha256.contentEquals(other.tlsSpkiSha256) &&
                displayName == other.displayName &&
                caps == other.caps &&
                identitySig.contentEquals(other.identitySig)
        }

        override fun hashCode(): Int {
            var result = proto
            result = 31 * result + deviceId.hashCode()
            result = 31 * result + tlsSpkiSha256.contentHashCode()
            result = 31 * result + displayName.hashCode()
            result = 31 * result + caps.hashCode()
            result = 31 * result + identitySig.contentHashCode()
            return result
        }

        companion object {
            internal fun read(reader: Reader): HelloAck {
                var proto = 0
                var deviceId = ""
                var tlsSpkiSha256 = EMPTY
                var displayName = ""
                var caps = Capabilities()
                var identitySig = EMPTY
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> proto = reader.readUint32(tag)
                        2 -> deviceId = reader.readString(tag)
                        3 -> tlsSpkiSha256 = reader.readBytes(tag)
                        4 -> displayName = reader.readString(tag)
                        5 -> caps = Capabilities.read(reader.readMessage(tag))
                        6 -> identitySig = reader.readBytes(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return HelloAck(proto, deviceId, tlsSpkiSha256, displayName, caps, identitySig)
            }
        }
    }

    data class Bye(
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
        val detail: String = "",
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.BYE

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, reason.raw)
            string(2, detail)
        }

        companion object {
            internal fun read(reader: Reader): Bye {
                var reason = ReasonCode.UNSPECIFIED.asWire()
                var detail = ""
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        2 -> detail = reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Bye(reason, detail)
            }
        }
    }

    /** One leg of a clock-sync exchange, on the sender's local monotonic clock. */
    data class Ping(val t1Ns: Long = 0L) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.PING

        override fun toWriter(): Writer = Writer().apply { int64(1, t1Ns) }

        companion object {
            internal fun read(reader: Reader): Ping {
                var t1Ns = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> t1Ns = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Ping(t1Ns)
            }
        }
    }

    data class Pong(
        val t1Ns: Long = 0L,
        val t2Ns: Long = 0L,
        val t3Ns: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.PONG

        override fun toWriter(): Writer = Writer().apply {
            int64(1, t1Ns)
            int64(2, t2Ns)
            int64(3, t3Ns)
        }

        companion object {
            internal fun read(reader: Reader): Pong {
                var t1Ns = 0L
                var t2Ns = 0L
                var t3Ns = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> t1Ns = reader.readInt64(tag)
                        2 -> t2Ns = reader.readInt64(tag)
                        3 -> t3Ns = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Pong(t1Ns, t2Ns, t3Ns)
            }
        }
    }

    data class Telemetry(
        val batteryPct: Int = 0,
        val charging: Boolean = false,
        val activeStreams: Int = 0,
        val uploadKbps: Int = 0,
        val serving: Boolean = false,
        val thermal: WireEnum<ThermalState> = ThermalState.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.TELEMETRY

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, batteryPct)
            bool(2, charging)
            uint32(3, activeStreams)
            uint32(4, uploadKbps)
            bool(5, serving)
            uint32(6, thermal.raw)
        }

        companion object {
            internal fun read(reader: Reader): Telemetry {
                var batteryPct = 0
                var charging = false
                var activeStreams = 0
                var uploadKbps = 0
                var serving = false
                var thermal = ThermalState.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> batteryPct = reader.readUint32(tag)
                        2 -> charging = reader.readBool(tag)
                        3 -> activeStreams = reader.readUint32(tag)
                        4 -> uploadKbps = reader.readUint32(tag)
                        5 -> serving = reader.readBool(tag)
                        6 -> {
                            val raw = reader.readEnum(tag)
                            thermal = WireEnum(ThermalState.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Telemetry(batteryPct, charging, activeStreams, uploadKbps, serving, thermal)
            }
        }
    }

    // ---- Pairing and trust (4.2) -------------------------------------------------------

    /**
     * Opens a join on a ticket, over a socket neither side can pin yet.
     *
     * [joinSecretId] is safe to send in the clear because it only names a pending ticket; the
     * secret itself never travels. Nothing in this arm is authenticated until the host's
     * [JoinChallenge] and the joiner's [JoinProof] have been checked against that secret.
     */
    data class JoinHello(
        val joinSecretId: String = "",
        val deviceId: String = "",
        val identityPub: ByteArray = EMPTY,
        val tlsSpkiSha256: ByteArray = EMPTY,
        val displayName: String = "",
        val protoMin: Int = 0,
        val protoMax: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.JOIN_HELLO

        override fun toWriter(): Writer = Writer().apply {
            string(1, joinSecretId)
            string(2, deviceId)
            bytes(3, identityPub)
            bytes(4, tlsSpkiSha256)
            string(5, displayName)
            uint32(6, protoMin)
            uint32(7, protoMax)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is JoinHello) return false
            return joinSecretId == other.joinSecretId &&
                deviceId == other.deviceId &&
                identityPub.contentEquals(other.identityPub) &&
                tlsSpkiSha256.contentEquals(other.tlsSpkiSha256) &&
                displayName == other.displayName &&
                protoMin == other.protoMin &&
                protoMax == other.protoMax
        }

        override fun hashCode(): Int {
            var result = joinSecretId.hashCode()
            result = 31 * result + deviceId.hashCode()
            result = 31 * result + identityPub.contentHashCode()
            result = 31 * result + tlsSpkiSha256.contentHashCode()
            result = 31 * result + displayName.hashCode()
            result = 31 * result + protoMin
            result = 31 * result + protoMax
            return result
        }

        companion object {
            internal fun read(reader: Reader): JoinHello {
                var joinSecretId = ""
                var deviceId = ""
                var identityPub = EMPTY
                var tlsSpkiSha256 = EMPTY
                var displayName = ""
                var protoMin = 0
                var protoMax = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> joinSecretId = reader.readString(tag)
                        2 -> deviceId = reader.readString(tag)
                        3 -> identityPub = reader.readBytes(tag)
                        4 -> tlsSpkiSha256 = reader.readBytes(tag)
                        5 -> displayName = reader.readString(tag)
                        6 -> protoMin = reader.readUint32(tag)
                        7 -> protoMax = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return JoinHello(joinSecretId, deviceId, identityPub, tlsSpkiSha256, displayName, protoMin, protoMax)
            }
        }
    }

    /**
     * The host's answer to [JoinHello]: its own identity key and TLS pin, for the joiner to
     * record, plus a [nonce] that makes this exchange single-use.
     */
    data class JoinChallenge(
        val nonce: ByteArray = EMPTY,
        val hostIdentityPub: ByteArray = EMPTY,
        val hostTlsSpkiSha256: ByteArray = EMPTY,
        val hostDeviceId: String = "",
        val groupId: String = "",
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.JOIN_CHALLENGE

        override fun toWriter(): Writer = Writer().apply {
            bytes(1, nonce)
            bytes(2, hostIdentityPub)
            bytes(3, hostTlsSpkiSha256)
            string(4, hostDeviceId)
            string(5, groupId)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is JoinChallenge) return false
            return nonce.contentEquals(other.nonce) &&
                hostIdentityPub.contentEquals(other.hostIdentityPub) &&
                hostTlsSpkiSha256.contentEquals(other.hostTlsSpkiSha256) &&
                hostDeviceId == other.hostDeviceId &&
                groupId == other.groupId
        }

        override fun hashCode(): Int {
            var result = nonce.contentHashCode()
            result = 31 * result + hostIdentityPub.contentHashCode()
            result = 31 * result + hostTlsSpkiSha256.contentHashCode()
            result = 31 * result + hostDeviceId.hashCode()
            result = 31 * result + groupId.hashCode()
            return result
        }

        companion object {
            internal fun read(reader: Reader): JoinChallenge {
                var nonce = EMPTY
                var hostIdentityPub = EMPTY
                var hostTlsSpkiSha256 = EMPTY
                var hostDeviceId = ""
                var groupId = ""
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> nonce = reader.readBytes(tag)
                        2 -> hostIdentityPub = reader.readBytes(tag)
                        3 -> hostTlsSpkiSha256 = reader.readBytes(tag)
                        4 -> hostDeviceId = reader.readString(tag)
                        5 -> groupId = reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return JoinChallenge(nonce, hostIdentityPub, hostTlsSpkiSha256, hostDeviceId, groupId)
            }
        }
    }

    /**
     * The joiner's identity-key signature over the `CM-JOIN` transcript. This is what authorises
     * the join: possession of the QR-carried secret and of the identity key, both at once. The
     * SAS in [JoinDecision] only confirms that a human is looking at the same exchange.
     */
    data class JoinProof(val sig: ByteArray = EMPTY) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.JOIN_PROOF

        override fun toWriter(): Writer = Writer().apply { bytes(1, sig) }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is JoinProof) return false
            return sig.contentEquals(other.sig)
        }

        override fun hashCode(): Int = sig.contentHashCode()

        companion object {
            internal fun read(reader: Reader): JoinProof {
                var sig = EMPTY
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> sig = reader.readBytes(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return JoinProof(sig)
            }
        }
    }

    /**
     * The host's verdict. [sas] is shown on both screens so a human can compare the two, but a
     * matching code never authorises anything on its own.
     */
    data class JoinDecision(
        val approved: Boolean = false,
        val sas: String = "",
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
        val peer: PeerInfo = PeerInfo(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.JOIN_DECISION

        override fun toWriter(): Writer = Writer().apply {
            bool(1, approved)
            string(2, sas)
            uint32(3, reason.raw)
            message(4, peer.toWriter())
        }

        companion object {
            internal fun read(reader: Reader): JoinDecision {
                var approved = false
                var sas = ""
                var reason = ReasonCode.UNSPECIFIED.asWire()
                var peer = PeerInfo()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> approved = reader.readBool(tag)
                        2 -> sas = reader.readString(tag)
                        3 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        4 -> peer = PeerInfo.read(reader.readMessage(tag))
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return JoinDecision(approved, sas, reason, peer)
            }
        }
    }

    /**
     * A newly admitted device, broadcast to every peer already trusted, so all phones converge
     * on the same trust set without needing the host to relay it later.
     */
    data class TrustGranted(val peer: PeerInfo = PeerInfo()) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.TRUST_GRANTED

        override fun toWriter(): Writer = Writer().apply { message(1, peer.toWriter()) }

        companion object {
            internal fun read(reader: Reader): TrustGranted {
                var peer = PeerInfo()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> peer = PeerInfo.read(reader.readMessage(tag))
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return TrustGranted(peer)
            }
        }
    }

    /**
     * A device removed from the trust set.
     *
     * [revokedEpochMs] makes this a tombstone rather than an event: a [TrustGranted] carrying an
     * older timestamp must never resurrect the peer, even when it arrives afterwards.
     */
    data class TrustRevoked(
        val deviceId: String = "",
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
        val revokedEpochMs: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.TRUST_REVOKED

        override fun toWriter(): Writer = Writer().apply {
            string(1, deviceId)
            uint32(2, reason.raw)
            int64(3, revokedEpochMs)
        }

        companion object {
            internal fun read(reader: Reader): TrustRevoked {
                var deviceId = ""
                var reason = ReasonCode.UNSPECIFIED.asWire()
                var revokedEpochMs = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> deviceId = reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        3 -> revokedEpochMs = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return TrustRevoked(deviceId, reason, revokedEpochMs)
            }
        }
    }

    /** The whole trust set, sent to a peer as soon as its control socket is usable. */
    data class PeerList(val peers: List<PeerInfo> = emptyList()) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.PEER_LIST

        override fun toWriter(): Writer = Writer().apply {
            for (peer in peers) message(1, peer.toWriter())
        }

        companion object {
            internal fun read(reader: Reader): PeerList {
                val peers = ArrayList<PeerInfo>()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> peers += PeerInfo.read(reader.readMessage(tag))
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return PeerList(peers)
            }
        }
    }

    // ---- Library (4.3) -----------------------------------------------------------------

    data class CatalogRequest(
        val sinceVersion: Long = 0L,
        val pageSize: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.CATALOG_REQUEST

        override fun toWriter(): Writer = Writer().apply {
            int64(1, sinceVersion)
            uint32(2, pageSize)
        }

        companion object {
            internal fun read(reader: Reader): CatalogRequest {
                var sinceVersion = 0L
                var pageSize = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> sinceVersion = reader.readInt64(tag)
                        2 -> pageSize = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return CatalogRequest(sinceVersion, pageSize)
            }
        }
    }

    data class CatalogPage(
        val entries: List<CatalogEntry> = emptyList(),
        val catalogVersion: Long = 0L,
        val more: Boolean = false,
        val page: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.CATALOG_PAGE

        override fun toWriter(): Writer = Writer().apply {
            for (entry in entries) message(1, entry.toWriter())
            int64(2, catalogVersion)
            bool(3, more)
            uint32(4, page)
        }

        companion object {
            internal fun read(reader: Reader): CatalogPage {
                val entries = ArrayList<CatalogEntry>()
                var catalogVersion = 0L
                var more = false
                var page = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> entries += CatalogEntry.read(reader.readMessage(tag))
                        2 -> catalogVersion = reader.readInt64(tag)
                        3 -> more = reader.readBool(tag)
                        4 -> page = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return CatalogPage(entries, catalogVersion, more, page)
            }
        }
    }

    data class CatalogDelta(
        val added: List<String> = emptyList(),
        val removed: List<String> = emptyList(),
        val upserted: List<CatalogEntry> = emptyList(),
        val catalogVersion: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.CATALOG_DELTA

        override fun toWriter(): Writer = Writer().apply {
            for (mediaId in added) repeatedString(1, mediaId)
            for (mediaId in removed) repeatedString(2, mediaId)
            for (entry in upserted) message(3, entry.toWriter())
            int64(4, catalogVersion)
        }

        companion object {
            internal fun read(reader: Reader): CatalogDelta {
                val added = ArrayList<String>()
                val removed = ArrayList<String>()
                val upserted = ArrayList<CatalogEntry>()
                var catalogVersion = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> added += reader.readString(tag)
                        2 -> removed += reader.readString(tag)
                        3 -> upserted += CatalogEntry.read(reader.readMessage(tag))
                        4 -> catalogVersion = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return CatalogDelta(added, removed, upserted, catalogVersion)
            }
        }
    }

    data class Availability(val items: List<MediaAvailability> = emptyList()) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.AVAILABILITY

        override fun toWriter(): Writer = Writer().apply {
            for (item in items) message(1, item.toWriter())
        }

        companion object {
            internal fun read(reader: Reader): Availability {
                val items = ArrayList<MediaAvailability>()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> items += MediaAvailability.read(reader.readMessage(tag))
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Availability(items)
            }
        }
    }

    /**
     * The fallback path for artwork an owner never pushed: ask for a frame at [width], and the
     * owner's answer arrives as [PosterReply]. Extracting a frame is expensive, which is why this
     * is a request and not something a viewer may assume has happened.
     */
    data class PosterRequest(
        val mediaId: String = "",
        val width: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.POSTER_REQUEST

        override fun toWriter(): Writer = Writer().apply {
            string(1, mediaId)
            uint32(2, width)
        }

        companion object {
            internal fun read(reader: Reader): PosterRequest {
                var mediaId = ""
                var width = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaId = reader.readString(tag)
                        2 -> width = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return PosterRequest(mediaId, width)
            }
        }
    }

    /** An empty [jpeg] with a [reason] means "no poster available", never "try again later". */
    data class PosterReply(
        val mediaId: String = "",
        val jpeg: ByteArray = EMPTY,
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.POSTER_REPLY

        override fun toWriter(): Writer = Writer().apply {
            string(1, mediaId)
            bytes(2, jpeg)
            uint32(3, reason.raw)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PosterReply) return false
            return mediaId == other.mediaId &&
                jpeg.contentEquals(other.jpeg) &&
                reason == other.reason
        }

        override fun hashCode(): Int {
            var result = mediaId.hashCode()
            result = 31 * result + jpeg.contentHashCode()
            result = 31 * result + reason.hashCode()
            return result
        }

        companion object {
            internal fun read(reader: Reader): PosterReply {
                var mediaId = ""
                var jpeg = EMPTY
                var reason = ReasonCode.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaId = reader.readString(tag)
                        2 -> jpeg = reader.readBytes(tag)
                        3 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return PosterReply(mediaId, jpeg, reason)
            }
        }
    }

    // ---- Permissions (4.4) -------------------------------------------------------------

    data class ShareGrant(
        val mediaIds: List<String> = emptyList(),
        val scope: WireEnum<GrantScope> = GrantScope.UNSPECIFIED.asWire(),
        val deviceIds: List<String> = emptyList(),
        val grantsVersion: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.SHARE_GRANT

        override fun toWriter(): Writer = Writer().apply {
            for (mediaId in mediaIds) repeatedString(1, mediaId)
            uint32(2, scope.raw)
            for (deviceId in deviceIds) repeatedString(3, deviceId)
            int64(4, grantsVersion)
        }

        companion object {
            internal fun read(reader: Reader): ShareGrant {
                val mediaIds = ArrayList<String>()
                var scope = GrantScope.UNSPECIFIED.asWire()
                val deviceIds = ArrayList<String>()
                var grantsVersion = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaIds += reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            scope = WireEnum(GrantScope.fromWire(raw), raw)
                        }
                        3 -> deviceIds += reader.readString(tag)
                        4 -> grantsVersion = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return ShareGrant(mediaIds, scope, deviceIds, grantsVersion)
            }
        }
    }

    data class ShareRevoke(
        val mediaIds: List<String> = emptyList(),
        val deviceIds: List<String> = emptyList(),
        val grantsVersion: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.SHARE_REVOKE

        override fun toWriter(): Writer = Writer().apply {
            for (mediaId in mediaIds) repeatedString(1, mediaId)
            for (deviceId in deviceIds) repeatedString(2, deviceId)
            int64(3, grantsVersion)
        }

        companion object {
            internal fun read(reader: Reader): ShareRevoke {
                val mediaIds = ArrayList<String>()
                val deviceIds = ArrayList<String>()
                var grantsVersion = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaIds += reader.readString(tag)
                        2 -> deviceIds += reader.readString(tag)
                        3 -> grantsVersion = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return ShareRevoke(mediaIds, deviceIds, grantsVersion)
            }
        }
    }

    data class PermissionSnapshot(
        val grants: List<Grant> = emptyList(),
        val grantsVersion: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.PERMISSION_SNAPSHOT

        override fun toWriter(): Writer = Writer().apply {
            for (grant in grants) message(1, grant.toWriter())
            int64(2, grantsVersion)
        }

        companion object {
            internal fun read(reader: Reader): PermissionSnapshot {
                val grants = ArrayList<Grant>()
                var grantsVersion = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> grants += Grant.read(reader.readMessage(tag))
                        2 -> grantsVersion = reader.readInt64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return PermissionSnapshot(grants, grantsVersion)
            }
        }
    }

    // ---- Rooms (4.5) -------------------------------------------------------------------

    /**
     * A host offering a room. [controlPolicy] is fixed when the room is created so that every
     * member can decide, before joining, whether it will be allowed to drive playback.
     */
    data class RoomInvite(
        val summary: RoomSummary = RoomSummary(),
        val controlPolicy: WireEnum<ControlPolicy> = ControlPolicy.UNSPECIFIED.asWire(),
        val invitees: List<String> = emptyList(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_INVITE

        override fun toWriter(): Writer = Writer().apply {
            message(1, summary.toWriter())
            uint32(2, controlPolicy.raw)
            for (deviceId in invitees) repeatedString(3, deviceId)
        }

        companion object {
            internal fun read(reader: Reader): RoomInvite {
                var summary = RoomSummary()
                var controlPolicy = ControlPolicy.UNSPECIFIED.asWire()
                val invitees = ArrayList<String>()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> summary = RoomSummary.read(reader.readMessage(tag))
                        2 -> {
                            val raw = reader.readEnum(tag)
                            controlPolicy = WireEnum(ControlPolicy.fromWire(raw), raw)
                        }
                        3 -> invitees += reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomInvite(summary, controlPolicy, invitees)
            }
        }
    }

    /**
     * A member accepting an invitation. [joinedSeq] is assigned by the host and is the succession
     * order, so the election after a host loss has an agreed answer without a round of messages.
     */
    data class RoomJoin(
        val roomId: String = "",
        val deviceId: String = "",
        val joinedSeq: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_JOIN

        override fun toWriter(): Writer = Writer().apply {
            string(1, roomId)
            string(2, deviceId)
            uint64(3, joinedSeq)
        }

        companion object {
            internal fun read(reader: Reader): RoomJoin {
                var roomId = ""
                var deviceId = ""
                var joinedSeq = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> roomId = reader.readString(tag)
                        2 -> deviceId = reader.readString(tag)
                        3 -> joinedSeq = reader.readUint64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomJoin(roomId, deviceId, joinedSeq)
            }
        }
    }

    /**
     * The authoritative snapshot of a room: on join, on takeover, and every
     * `TIMELINE_BROADCAST_MS` while playing.
     *
     * [anchorAtHostNs] is on the host's monotonic clock and [anchorPositionMs] is the timeline
     * position at that instant, so a member derives its target position from its measured clock
     * offset rather than from the moment the frame happened to arrive.
     *
     * [soundOnlyOnDeviceId] empty means every phone is audible; otherwise only that device plays
     * sound and the rest are silent viewers.
     */
    data class RoomState(
        val summary: RoomSummary = RoomSummary(),
        val term: Int = 0,
        val anchorPositionMs: Long = 0L,
        val anchorAtHostNs: Long = 0L,
        val playing: Boolean = false,
        val rate: Float = 0F,
        val commandSeq: Long = 0L,
        val members: List<Member> = emptyList(),
        val soundOnlyOnDeviceId: String = "",
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_STATE

        override fun toWriter(): Writer = Writer().apply {
            message(1, summary.toWriter())
            uint32(2, term)
            uint64(3, anchorPositionMs)
            int64(4, anchorAtHostNs)
            bool(5, playing)
            float(6, rate)
            uint64(7, commandSeq)
            for (member in members) message(8, member.toWriter())
            string(9, soundOnlyOnDeviceId)
        }

        companion object {
            internal fun read(reader: Reader): RoomState {
                var summary = RoomSummary()
                var term = 0
                var anchorPositionMs = 0L
                var anchorAtHostNs = 0L
                var playing = false
                var rate = 0F
                var commandSeq = 0L
                val members = ArrayList<Member>()
                var soundOnlyOnDeviceId = ""
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> summary = RoomSummary.read(reader.readMessage(tag))
                        2 -> term = reader.readUint32(tag)
                        3 -> anchorPositionMs = reader.readUint64(tag)
                        4 -> anchorAtHostNs = reader.readInt64(tag)
                        5 -> playing = reader.readBool(tag)
                        6 -> rate = reader.readFloat(tag)
                        7 -> commandSeq = reader.readUint64(tag)
                        8 -> members += Member.read(reader.readMessage(tag))
                        9 -> soundOnlyOnDeviceId = reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomState(
                    summary = summary,
                    term = term,
                    anchorPositionMs = anchorPositionMs,
                    anchorAtHostNs = anchorAtHostNs,
                    playing = playing,
                    rate = rate,
                    commandSeq = commandSeq,
                    members = members,
                    soundOnlyOnDeviceId = soundOnlyOnDeviceId,
                )
            }
        }
    }

    /**
     * The only way playback changes in a room.
     *
     * [effectiveAtHostNs] sits `COMMAND_LEAD_MS` in the future so every member can prepare, and
     * [commandSeq] plus [term] are the pair a receiver checks (rule R5) before applying anything.
     * There is no `room_id`: a phone is in at most one room per role (rule R11).
     */
    data class RoomCommand(
        val term: Int = 0,
        val commandSeq: Long = 0L,
        val issuedBy: String = "",
        val action: WireEnum<CommandAction> = CommandAction.UNSPECIFIED.asWire(),
        val positionMs: Long = 0L,
        val rate: Float = 0F,
        val effectiveAtHostNs: Long = 0L,
        val mediaId: String = "",
        val episode: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_COMMAND

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, term)
            uint64(2, commandSeq)
            string(3, issuedBy)
            uint32(4, action.raw)
            uint64(5, positionMs)
            float(6, rate)
            int64(7, effectiveAtHostNs)
            string(8, mediaId)
            uint32(9, episode)
        }

        companion object {
            internal fun read(reader: Reader): RoomCommand {
                var term = 0
                var commandSeq = 0L
                var issuedBy = ""
                var action = CommandAction.UNSPECIFIED.asWire()
                var positionMs = 0L
                var rate = 0F
                var effectiveAtHostNs = 0L
                var mediaId = ""
                var episode = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> term = reader.readUint32(tag)
                        2 -> commandSeq = reader.readUint64(tag)
                        3 -> issuedBy = reader.readString(tag)
                        4 -> {
                            val raw = reader.readEnum(tag)
                            action = WireEnum(CommandAction.fromWire(raw), raw)
                        }
                        5 -> positionMs = reader.readUint64(tag)
                        6 -> rate = reader.readFloat(tag)
                        7 -> effectiveAtHostNs = reader.readInt64(tag)
                        8 -> mediaId = reader.readString(tag)
                        9 -> episode = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomCommand(
                    term = term,
                    commandSeq = commandSeq,
                    issuedBy = issuedBy,
                    action = action,
                    positionMs = positionMs,
                    rate = rate,
                    effectiveAtHostNs = effectiveAtHostNs,
                    mediaId = mediaId,
                    episode = episode,
                )
            }
        }
    }

    /** A member's buffered position for a pending command, which is what the buffer gate waits on. */
    data class RoomReady(
        val term: Int = 0,
        val commandSeq: Long = 0L,
        val deviceId: String = "",
        val bufferedUntilMs: Long = 0L,
        val ready: Boolean = false,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_READY

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, term)
            uint64(2, commandSeq)
            string(3, deviceId)
            uint64(4, bufferedUntilMs)
            bool(5, ready)
        }

        companion object {
            internal fun read(reader: Reader): RoomReady {
                var term = 0
                var commandSeq = 0L
                var deviceId = ""
                var bufferedUntilMs = 0L
                var ready = false
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> term = reader.readUint32(tag)
                        2 -> commandSeq = reader.readUint64(tag)
                        3 -> deviceId = reader.readString(tag)
                        4 -> bufferedUntilMs = reader.readUint64(tag)
                        5 -> ready = reader.readBool(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomReady(term, commandSeq, deviceId, bufferedUntilMs, ready)
            }
        }
    }

    /**
     * A membership change that is not a command. [driftMs] is `sint32` because a member can be
     * ahead of the host as well as behind it.
     */
    data class RoomMemberState(
        val deviceId: String = "",
        val state: WireEnum<MemberState> = MemberState.UNSPECIFIED.asWire(),
        val driftMs: Int = 0,
        val bufferedUntilMs: Long = 0L,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_MEMBER_STATE

        override fun toWriter(): Writer = Writer().apply {
            string(1, deviceId)
            uint32(2, state.raw)
            sint32(3, driftMs)
            uint64(4, bufferedUntilMs)
        }

        companion object {
            internal fun read(reader: Reader): RoomMemberState {
                var deviceId = ""
                var state = MemberState.UNSPECIFIED.asWire()
                var driftMs = 0
                var bufferedUntilMs = 0L
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> deviceId = reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            state = WireEnum(MemberState.fromWire(raw), raw)
                        }
                        3 -> driftMs = reader.readSint32(tag)
                        4 -> bufferedUntilMs = reader.readUint64(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomMemberState(deviceId, state, driftMs, bufferedUntilMs)
            }
        }
    }

    /** A member, or the host, leaving the room it is in. */
    data class RoomLeave(
        val deviceId: String = "",
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_LEAVE

        override fun toWriter(): Writer = Writer().apply {
            string(1, deviceId)
            uint32(2, reason.raw)
        }

        companion object {
            internal fun read(reader: Reader): RoomLeave {
                var deviceId = ""
                var reason = ReasonCode.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> deviceId = reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomLeave(deviceId, reason)
            }
        }
    }

    /**
     * A host-loss election claim. [lastState] carries the claimant's last known snapshot so that
     * whoever wins can republish a timeline instead of starting a room from nothing.
     */
    data class RoomClaim(
        val term: Int = 0,
        val claimant: String = "",
        val lastState: RoomState = RoomState(),
        val successionIndex: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_CLAIM

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, term)
            string(2, claimant)
            message(3, lastState.toWriter())
            uint32(4, successionIndex)
        }

        companion object {
            internal fun read(reader: Reader): RoomClaim {
                var term = 0
                var claimant = ""
                var lastState = RoomState()
                var successionIndex = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> term = reader.readUint32(tag)
                        2 -> claimant = reader.readString(tag)
                        3 -> lastState = RoomState.read(reader.readMessage(tag))
                        4 -> successionIndex = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomClaim(term, claimant, lastState, successionIndex)
            }
        }
    }

    /**
     * A member's answer to a [RoomClaim]. [accepted] false carries a [reason], so a refused claim
     * says whether the term was stale or the claimant lost the tie-break.
     */
    data class RoomClaimAck(
        val term: Int = 0,
        val claimant: String = "",
        val accepted: Boolean = false,
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.ROOM_CLAIM_ACK

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, term)
            string(2, claimant)
            bool(3, accepted)
            uint32(4, reason.raw)
        }

        companion object {
            internal fun read(reader: Reader): RoomClaimAck {
                var term = 0
                var claimant = ""
                var accepted = false
                var reason = ReasonCode.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> term = reader.readUint32(tag)
                        2 -> claimant = reader.readString(tag)
                        3 -> accepted = reader.readBool(tag)
                        4 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return RoomClaimAck(term, claimant, accepted, reason)
            }
        }
    }

    /**
     * Asks the owner of [mediaId] whether its title may be played in a room someone else hosts.
     * The owner's answer reuses this arm with [approved] set, which keeps the exchange to one
     * round of messages on a socket that is already authenticated.
     */
    data class SourceApprovalRequest(
        val roomId: String = "",
        val mediaId: String = "",
        val requester: String = "",
        val approved: Boolean = false,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.SOURCE_APPROVAL_REQUEST

        override fun toWriter(): Writer = Writer().apply {
            string(1, roomId)
            string(2, mediaId)
            string(3, requester)
            bool(4, approved)
        }

        companion object {
            internal fun read(reader: Reader): SourceApprovalRequest {
                var roomId = ""
                var mediaId = ""
                var requester = ""
                var approved = false
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> roomId = reader.readString(tag)
                        2 -> mediaId = reader.readString(tag)
                        3 -> requester = reader.readString(tag)
                        4 -> approved = reader.readBool(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return SourceApprovalRequest(roomId, mediaId, requester, approved)
            }
        }
    }

    // ---- Streams (4.6) -----------------------------------------------------------------

    data class StreamOpen(
        val mediaId: String = "",
        val resumeAtMs: Long = 0L,
        val purpose: WireEnum<StreamPurpose> = StreamPurpose.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_OPEN

        override fun toWriter(): Writer = Writer().apply {
            string(1, mediaId)
            uint64(2, resumeAtMs)
            uint32(3, purpose.raw)
        }

        companion object {
            internal fun read(reader: Reader): StreamOpen {
                var mediaId = ""
                var resumeAtMs = 0L
                var purpose = StreamPurpose.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaId = reader.readString(tag)
                        2 -> resumeAtMs = reader.readUint64(tag)
                        3 -> {
                            val raw = reader.readEnum(tag)
                            purpose = WireEnum(StreamPurpose.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamOpen(mediaId, resumeAtMs, purpose)
            }
        }
    }

    data class StreamOpened(
        val mediaId: String = "",
        val streamToken: String = "",
        val expiresAtEpochMs: Long = 0L,
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
        val maxConcurrent: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_OPENED

        override fun toWriter(): Writer = Writer().apply {
            string(1, mediaId)
            string(2, streamToken)
            int64(3, expiresAtEpochMs)
            uint32(4, reason.raw)
            uint32(5, maxConcurrent)
        }

        companion object {
            internal fun read(reader: Reader): StreamOpened {
                var mediaId = ""
                var streamToken = ""
                var expiresAtEpochMs = 0L
                var reason = ReasonCode.UNSPECIFIED.asWire()
                var maxConcurrent = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> mediaId = reader.readString(tag)
                        2 -> streamToken = reader.readString(tag)
                        3 -> expiresAtEpochMs = reader.readInt64(tag)
                        4 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        5 -> maxConcurrent = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamOpened(mediaId, streamToken, expiresAtEpochMs, reason, maxConcurrent)
            }
        }
    }

    data class StreamClosed(
        val streamToken: String = "",
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_CLOSED

        override fun toWriter(): Writer = Writer().apply {
            string(1, streamToken)
            uint32(2, reason.raw)
        }

        companion object {
            internal fun read(reader: Reader): StreamClosed {
                var streamToken = ""
                var reason = ReasonCode.UNSPECIFIED.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> streamToken = reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamClosed(streamToken, reason)
            }
        }
    }

    data class StreamTokenRenew(val streamToken: String = "") : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_TOKEN_RENEW

        override fun toWriter(): Writer = Writer().apply { string(1, streamToken) }

        companion object {
            internal fun read(reader: Reader): StreamTokenRenew {
                var streamToken = ""
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> streamToken = reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamTokenRenew(streamToken)
            }
        }
    }

    data class StreamKick(
        val streamToken: String = "",
        val reason: WireEnum<ReasonCode> = ReasonCode.UNSPECIFIED.asWire(),
        val detail: String = "",
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_KICK

        override fun toWriter(): Writer = Writer().apply {
            string(1, streamToken)
            uint32(2, reason.raw)
            string(3, detail)
        }

        companion object {
            internal fun read(reader: Reader): StreamKick {
                var streamToken = ""
                var reason = ReasonCode.UNSPECIFIED.asWire()
                var detail = ""
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> streamToken = reader.readString(tag)
                        2 -> {
                            val raw = reader.readEnum(tag)
                            reason = WireEnum(ReasonCode.fromWire(raw), raw)
                        }
                        3 -> detail = reader.readString(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamKick(streamToken, reason, detail)
            }
        }
    }

    /**
     * A viewer's report to the phone it is streaming from. Fields 5 to 8 are the viewing itself, so
     * the owner can see who is watching what and how far along they are; an older peer skips them.
     */
    data class StreamStats(
        val streamToken: String = "",
        val bytesSent: Long = 0L,
        val kbps: Int = 0,
        val bufferMs: Int = 0,
        val mediaId: String = "",
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        /** [PLAY_STATE_PLAYING], [PLAY_STATE_PAUSED] or [PLAY_STATE_STOPPED]; 0 = not said. */
        val playState: Int = 0,
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.STREAM_STATS

        override fun toWriter(): Writer = Writer().apply {
            string(1, streamToken)
            uint64(2, bytesSent)
            uint32(3, kbps)
            uint32(4, bufferMs)
            string(5, mediaId)
            int64(6, positionMs)
            int64(7, durationMs)
            uint32(8, playState)
        }

        companion object {
            internal fun read(reader: Reader): StreamStats {
                var streamToken = ""
                var bytesSent = 0L
                var kbps = 0
                var bufferMs = 0
                var mediaId = ""
                var positionMs = 0L
                var durationMs = 0L
                var playState = 0
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> streamToken = reader.readString(tag)
                        2 -> bytesSent = reader.readUint64(tag)
                        3 -> kbps = reader.readUint32(tag)
                        4 -> bufferMs = reader.readUint32(tag)
                        5 -> mediaId = reader.readString(tag)
                        6 -> positionMs = reader.readInt64(tag)
                        7 -> durationMs = reader.readInt64(tag)
                        8 -> playState = reader.readUint32(tag)
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return StreamStats(streamToken, bytesSent, kbps, bufferMs, mediaId, positionMs, durationMs, playState)
            }

            const val PLAY_STATE_PLAYING = 1
            const val PLAY_STATE_PAUSED = 2
            const val PLAY_STATE_STOPPED = 3
        }
    }

    // ---- Notices (4.7) -----------------------------------------------------------------

    data class Notice(
        val notice: WireEnum<NoticeCode> = NoticeCode.NONE.asWire(),
        val detail: String = "",
        val actionHint: WireEnum<ActionHint> = ActionHint.NONE.asWire(),
    ) : EnvelopeBody() {

        override val tag: Int get() = BodyTag.NOTICE

        override fun toWriter(): Writer = Writer().apply {
            uint32(1, notice.raw)
            string(2, detail)
            uint32(3, actionHint.raw)
        }

        companion object {
            internal fun read(reader: Reader): Notice {
                var notice = NoticeCode.NONE.asWire()
                var detail = ""
                var actionHint = ActionHint.NONE.asWire()
                while (reader.hasMore) {
                    val tag = reader.readTag()
                    when (tag.number) {
                        1 -> {
                            val raw = reader.readEnum(tag)
                            notice = WireEnum(NoticeCode.fromWire(raw), raw)
                        }
                        2 -> detail = reader.readString(tag)
                        3 -> {
                            val raw = reader.readEnum(tag)
                            actionHint = WireEnum(ActionHint.fromWire(raw), raw)
                        }
                        else -> reader.skipUnknownField(tag)
                    }
                }
                return Notice(notice, detail, actionHint)
            }
        }
    }

    companion object {
        /**
         * Reads one body arm. An arm this build does not implement keeps its payload, so the
         * frame can be logged or forwarded without losing bytes.
         */
        internal fun readArm(tag: Tag, reader: Reader): EnvelopeBody = when (tag.number) {
            BodyTag.HELLO -> Hello.read(reader.readMessage(tag))
            BodyTag.HELLO_ACK -> HelloAck.read(reader.readMessage(tag))
            BodyTag.BYE -> Bye.read(reader.readMessage(tag))
            BodyTag.PING -> Ping.read(reader.readMessage(tag))
            BodyTag.PONG -> Pong.read(reader.readMessage(tag))
            BodyTag.TELEMETRY -> Telemetry.read(reader.readMessage(tag))
            BodyTag.JOIN_HELLO -> JoinHello.read(reader.readMessage(tag))
            BodyTag.JOIN_CHALLENGE -> JoinChallenge.read(reader.readMessage(tag))
            BodyTag.JOIN_PROOF -> JoinProof.read(reader.readMessage(tag))
            BodyTag.JOIN_DECISION -> JoinDecision.read(reader.readMessage(tag))
            BodyTag.TRUST_GRANTED -> TrustGranted.read(reader.readMessage(tag))
            BodyTag.TRUST_REVOKED -> TrustRevoked.read(reader.readMessage(tag))
            BodyTag.PEER_LIST -> PeerList.read(reader.readMessage(tag))
            BodyTag.CATALOG_REQUEST -> CatalogRequest.read(reader.readMessage(tag))
            BodyTag.CATALOG_PAGE -> CatalogPage.read(reader.readMessage(tag))
            BodyTag.CATALOG_DELTA -> CatalogDelta.read(reader.readMessage(tag))
            BodyTag.AVAILABILITY -> Availability.read(reader.readMessage(tag))
            BodyTag.POSTER_REQUEST -> PosterRequest.read(reader.readMessage(tag))
            BodyTag.POSTER_REPLY -> PosterReply.read(reader.readMessage(tag))
            BodyTag.SHARE_GRANT -> ShareGrant.read(reader.readMessage(tag))
            BodyTag.SHARE_REVOKE -> ShareRevoke.read(reader.readMessage(tag))
            BodyTag.PERMISSION_SNAPSHOT -> PermissionSnapshot.read(reader.readMessage(tag))
            BodyTag.ROOM_INVITE -> RoomInvite.read(reader.readMessage(tag))
            BodyTag.ROOM_JOIN -> RoomJoin.read(reader.readMessage(tag))
            BodyTag.ROOM_STATE -> RoomState.read(reader.readMessage(tag))
            BodyTag.ROOM_COMMAND -> RoomCommand.read(reader.readMessage(tag))
            BodyTag.ROOM_READY -> RoomReady.read(reader.readMessage(tag))
            BodyTag.ROOM_MEMBER_STATE -> RoomMemberState.read(reader.readMessage(tag))
            BodyTag.ROOM_LEAVE -> RoomLeave.read(reader.readMessage(tag))
            BodyTag.ROOM_CLAIM -> RoomClaim.read(reader.readMessage(tag))
            BodyTag.ROOM_CLAIM_ACK -> RoomClaimAck.read(reader.readMessage(tag))
            BodyTag.SOURCE_APPROVAL_REQUEST -> SourceApprovalRequest.read(reader.readMessage(tag))
            BodyTag.STREAM_OPEN -> StreamOpen.read(reader.readMessage(tag))
            BodyTag.STREAM_OPENED -> StreamOpened.read(reader.readMessage(tag))
            BodyTag.STREAM_CLOSED -> StreamClosed.read(reader.readMessage(tag))
            BodyTag.STREAM_TOKEN_RENEW -> StreamTokenRenew.read(reader.readMessage(tag))
            BodyTag.STREAM_KICK -> StreamKick.read(reader.readMessage(tag))
            BodyTag.STREAM_STATS -> StreamStats.read(reader.readMessage(tag))
            BodyTag.NOTICE -> Notice.read(reader.readMessage(tag))
            else -> Unknown(tag.number, reader.readBytes(tag))
        }
    }
}

// ---- Types the catalog refers to (4.2, 4.3, 4.5 and 4.8) --------------------------------

/** `Hello.caps` and `HelloAck.caps`: what a phone is willing to do on this network. */
data class Capabilities(
    val serveMedia: Boolean = false,
    val hostRoom: Boolean = false,
    val externalPlayer: Boolean = false,
    val codecs: List<String> = emptyList(),
    val maxStreams: Int = 0,
    val batteryPct: Int = 0,
) {

    internal fun toWriter(): Writer = Writer().apply {
        bool(1, serveMedia)
        bool(2, hostRoom)
        bool(3, externalPlayer)
        for (codec in codecs) repeatedString(4, codec)
        uint32(5, maxStreams)
        uint32(6, batteryPct)
    }

    companion object {
        internal fun read(reader: Reader): Capabilities {
            var serveMedia = false
            var hostRoom = false
            var externalPlayer = false
            val codecs = ArrayList<String>()
            var maxStreams = 0
            var batteryPct = 0
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> serveMedia = reader.readBool(tag)
                    2 -> hostRoom = reader.readBool(tag)
                    3 -> externalPlayer = reader.readBool(tag)
                    4 -> codecs += reader.readString(tag)
                    5 -> maxStreams = reader.readUint32(tag)
                    6 -> batteryPct = reader.readUint32(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return Capabilities(serveMedia, hostRoom, externalPlayer, codecs, maxStreams, batteryPct)
        }
    }
}

/**
 * One row of the shared catalog. A `season` or `episode` of `0` means *unknown*, which is the
 * only honest encoding a `uint32` can give a file called `EP1085` or `- 12`.
 */
data class CatalogEntry(
    val mediaId: String = "",
    val title: String = "",
    val kind: WireEnum<TitleKind> = TitleKind.UNSPECIFIED.asWire(),
    val season: Int = 0,
    val episode: Int = 0,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val quickHash: ByteArray = ByteArray(0),
    val ownerDeviceId: String = "",
    val posterRev: Int = 0,
    val subtitles: List<SubtitleInfo> = emptyList(),
    val audio: List<TrackInfo> = emptyList(),
    val videoHeight: Int = 0,
    val titleSource: WireEnum<TitleSource> = TitleSource.UNSPECIFIED.asWire(),
    val addedEpochMs: Long = 0L,
    val year: Int = 0,
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, mediaId)
        string(2, title)
        uint32(3, kind.raw)
        uint32(4, season)
        uint32(5, episode)
        uint64(6, durationMs)
        uint64(7, sizeBytes)
        bytes(8, quickHash)
        string(9, ownerDeviceId)
        uint32(10, posterRev)
        for (subtitle in subtitles) message(11, subtitle.toWriter())
        for (track in audio) message(12, track.toWriter())
        uint32(13, videoHeight)
        uint32(14, titleSource.raw)
        int64(15, addedEpochMs)
        uint32(16, year)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CatalogEntry) return false
        return mediaId == other.mediaId &&
            title == other.title &&
            kind == other.kind &&
            season == other.season &&
            episode == other.episode &&
            durationMs == other.durationMs &&
            sizeBytes == other.sizeBytes &&
            quickHash.contentEquals(other.quickHash) &&
            ownerDeviceId == other.ownerDeviceId &&
            posterRev == other.posterRev &&
            subtitles == other.subtitles &&
            audio == other.audio &&
            videoHeight == other.videoHeight &&
            titleSource == other.titleSource &&
            addedEpochMs == other.addedEpochMs &&
            year == other.year
    }

    override fun hashCode(): Int {
        var result = mediaId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + season
        result = 31 * result + episode
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + quickHash.contentHashCode()
        result = 31 * result + ownerDeviceId.hashCode()
        result = 31 * result + posterRev
        result = 31 * result + subtitles.hashCode()
        result = 31 * result + audio.hashCode()
        result = 31 * result + videoHeight
        result = 31 * result + titleSource.hashCode()
        result = 31 * result + addedEpochMs.hashCode()
        result = 31 * result + year
        return result
    }

    companion object {
        internal fun read(reader: Reader): CatalogEntry {
            var mediaId = ""
            var title = ""
            var kind = TitleKind.UNSPECIFIED.asWire()
            var season = 0
            var episode = 0
            var durationMs = 0L
            var sizeBytes = 0L
            var quickHash = ByteArray(0)
            var ownerDeviceId = ""
            var posterRev = 0
            val subtitles = ArrayList<SubtitleInfo>()
            val audio = ArrayList<TrackInfo>()
            var videoHeight = 0
            var titleSource = TitleSource.UNSPECIFIED.asWire()
            var addedEpochMs = 0L
            var year = 0
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> mediaId = reader.readString(tag)
                    2 -> title = reader.readString(tag)
                    3 -> {
                        val raw = reader.readEnum(tag)
                        kind = WireEnum(TitleKind.fromWire(raw), raw)
                    }
                    4 -> season = reader.readUint32(tag)
                    5 -> episode = reader.readUint32(tag)
                    6 -> durationMs = reader.readUint64(tag)
                    7 -> sizeBytes = reader.readUint64(tag)
                    8 -> quickHash = reader.readBytes(tag)
                    9 -> ownerDeviceId = reader.readString(tag)
                    10 -> posterRev = reader.readUint32(tag)
                    11 -> subtitles += SubtitleInfo.read(reader.readMessage(tag))
                    12 -> audio += TrackInfo.read(reader.readMessage(tag))
                    13 -> videoHeight = reader.readUint32(tag)
                    14 -> {
                        val raw = reader.readEnum(tag)
                        titleSource = WireEnum(TitleSource.fromWire(raw), raw)
                    }
                    15 -> addedEpochMs = reader.readInt64(tag)
                    16 -> year = reader.readUint32(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return CatalogEntry(
                mediaId = mediaId,
                title = title,
                kind = kind,
                season = season,
                episode = episode,
                durationMs = durationMs,
                sizeBytes = sizeBytes,
                quickHash = quickHash,
                ownerDeviceId = ownerDeviceId,
                posterRev = posterRev,
                subtitles = subtitles,
                audio = audio,
                videoHeight = videoHeight,
                titleSource = titleSource,
                addedEpochMs = addedEpochMs,
                year = year,
            )
        }
    }
}

/** A sidecar an owner can serve at `/v1/media/{id}/subs/{index}`. */
data class SubtitleInfo(
    val index: Int = 0,
    val language: String = "",
    val label: String = "",
    val format: String = "",
    val isDefault: Boolean = false,
) {

    internal fun toWriter(): Writer = Writer().apply {
        uint32(1, index)
        string(2, language)
        string(3, label)
        string(4, format)
        bool(5, isDefault)
    }

    companion object {
        internal fun read(reader: Reader): SubtitleInfo {
            var index = 0
            var language = ""
            var label = ""
            var format = ""
            var isDefault = false
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> index = reader.readUint32(tag)
                    2 -> language = reader.readString(tag)
                    3 -> label = reader.readString(tag)
                    4 -> format = reader.readString(tag)
                    5 -> isDefault = reader.readBool(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return SubtitleInfo(index, language, label, format, isDefault)
        }
    }
}

/** One audio track of a title, so a viewer can refuse a codec before it asks for a stream. */
data class TrackInfo(
    val language: String = "",
    val codec: String = "",
    val channels: Int = 0,
    val isDefault: Boolean = false,
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, language)
        string(2, codec)
        uint32(3, channels)
        bool(4, isDefault)
    }

    companion object {
        internal fun read(reader: Reader): TrackInfo {
            var language = ""
            var codec = ""
            var channels = 0
            var isDefault = false
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> language = reader.readString(tag)
                    2 -> codec = reader.readString(tag)
                    3 -> channels = reader.readUint32(tag)
                    4 -> isDefault = reader.readBool(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return TrackInfo(language, codec, channels, isDefault)
        }
    }
}

/** Per-title online state for one media item, as seen by its owner. */
data class MediaAvailability(
    val mediaId: String = "",
    val online: Boolean = false,
    val activeStreams: Int = 0,
    val accepting: Boolean = false,
    val batteryPct: Int = 0,
    val thermal: WireEnum<ThermalState> = ThermalState.UNSPECIFIED.asWire(),
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, mediaId)
        bool(2, online)
        uint32(3, activeStreams)
        bool(4, accepting)
        uint32(5, batteryPct)
        uint32(6, thermal.raw)
    }

    companion object {
        internal fun read(reader: Reader): MediaAvailability {
            var mediaId = ""
            var online = false
            var activeStreams = 0
            var accepting = false
            var batteryPct = 0
            var thermal = ThermalState.UNSPECIFIED.asWire()
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> mediaId = reader.readString(tag)
                    2 -> online = reader.readBool(tag)
                    3 -> activeStreams = reader.readUint32(tag)
                    4 -> accepting = reader.readBool(tag)
                    5 -> batteryPct = reader.readUint32(tag)
                    6 -> {
                        val raw = reader.readEnum(tag)
                        thermal = WireEnum(ThermalState.fromWire(raw), raw)
                    }
                    else -> reader.skipUnknownField(tag)
                }
            }
            return MediaAvailability(mediaId, online, activeStreams, accepting, batteryPct, thermal)
        }
    }
}

/** One entry of `PermissionSnapshot.grants`: who may see a title, and how wide that is. */
data class Grant(
    val mediaId: String = "",
    val scope: WireEnum<GrantScope> = GrantScope.UNSPECIFIED.asWire(),
    val deviceIds: List<String> = emptyList(),
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, mediaId)
        uint32(2, scope.raw)
        for (deviceId in deviceIds) repeatedString(3, deviceId)
    }

    companion object {
        internal fun read(reader: Reader): Grant {
            var mediaId = ""
            var scope = GrantScope.UNSPECIFIED.asWire()
            val deviceIds = ArrayList<String>()
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> mediaId = reader.readString(tag)
                    2 -> {
                        val raw = reader.readEnum(tag)
                        scope = WireEnum(GrantScope.fromWire(raw), raw)
                    }
                    3 -> deviceIds += reader.readString(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return Grant(mediaId, scope, deviceIds)
        }
    }
}

/**
 * One phone as the trust set sees it.
 *
 * Trust is anchored in [identityPub] and not in an address (rule R3), so [addresses] are advisory
 * `ip:port` hints that may change between two frames without meaning a different device; a
 * different identity key means a different device, which needs approving again.
 */
data class PeerInfo(
    val deviceId: String = "",
    val displayName: String = "",
    val identityPub: ByteArray = EMPTY,
    val tlsSpkiSha256: ByteArray = EMPTY,
    val trustedEpochMs: Long = 0L,
    val permissions: DevicePermissions = DevicePermissions(),
    val addresses: List<String> = emptyList(),
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, deviceId)
        string(2, displayName)
        bytes(3, identityPub)
        bytes(4, tlsSpkiSha256)
        int64(5, trustedEpochMs)
        message(6, permissions.toWriter())
        for (address in addresses) repeatedString(7, address)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PeerInfo) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            identityPub.contentEquals(other.identityPub) &&
            tlsSpkiSha256.contentEquals(other.tlsSpkiSha256) &&
            trustedEpochMs == other.trustedEpochMs &&
            permissions == other.permissions &&
            addresses == other.addresses
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + identityPub.contentHashCode()
        result = 31 * result + tlsSpkiSha256.contentHashCode()
        result = 31 * result + trustedEpochMs.hashCode()
        result = 31 * result + permissions.hashCode()
        result = 31 * result + addresses.hashCode()
        return result
    }

    companion object {
        internal fun read(reader: Reader): PeerInfo {
            var deviceId = ""
            var displayName = ""
            var identityPub = EMPTY
            var tlsSpkiSha256 = EMPTY
            var trustedEpochMs = 0L
            var permissions = DevicePermissions()
            val addresses = ArrayList<String>()
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> deviceId = reader.readString(tag)
                    2 -> displayName = reader.readString(tag)
                    3 -> identityPub = reader.readBytes(tag)
                    4 -> tlsSpkiSha256 = reader.readBytes(tag)
                    5 -> trustedEpochMs = reader.readInt64(tag)
                    6 -> permissions = DevicePermissions.read(reader.readMessage(tag))
                    7 -> addresses += reader.readString(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return PeerInfo(
                deviceId = deviceId,
                displayName = displayName,
                identityPub = identityPub,
                tlsSpkiSha256 = tlsSpkiSha256,
                trustedEpochMs = trustedEpochMs,
                permissions = permissions,
                addresses = addresses,
            )
        }
    }
}

/**
 * What one trusted device is allowed to do, and how it came to be trusted.
 *
 * [maxStreams] of `0` means no individual limit; the owner's own upload ceiling still applies.
 * [addedVia] is kept so the devices screen can explain how a peer got here.
 */
data class DevicePermissions(
    val canControlRooms: Boolean = false,
    val canOpenStreams: Boolean = false,
    val maxStreams: Int = 0,
    val addedVia: WireEnum<PairingMethod> = PairingMethod.UNSPECIFIED.asWire(),
) {

    internal fun toWriter(): Writer = Writer().apply {
        bool(1, canControlRooms)
        bool(2, canOpenStreams)
        uint32(3, maxStreams)
        uint32(4, addedVia.raw)
    }

    companion object {
        internal fun read(reader: Reader): DevicePermissions {
            var canControlRooms = false
            var canOpenStreams = false
            var maxStreams = 0
            var addedVia = PairingMethod.UNSPECIFIED.asWire()
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> canControlRooms = reader.readBool(tag)
                    2 -> canOpenStreams = reader.readBool(tag)
                    3 -> maxStreams = reader.readUint32(tag)
                    4 -> {
                        val raw = reader.readEnum(tag)
                        addedVia = WireEnum(PairingMethod.fromWire(raw), raw)
                    }
                    else -> reader.skipUnknownField(tag)
                }
            }
            return DevicePermissions(canControlRooms, canOpenStreams, maxStreams, addedVia)
        }
    }
}

/** The short form of a room that travels in an invitation, a snapshot and a claim. */
data class RoomSummary(
    val roomId: String = "",
    val title: String = "",
    val mediaId: String = "",
    val sourceDeviceId: String = "",
    val hostDeviceId: String = "",
    val createdEpochMs: Long = 0L,
    val guestCount: Int = 0,
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, roomId)
        string(2, title)
        string(3, mediaId)
        string(4, sourceDeviceId)
        string(5, hostDeviceId)
        int64(6, createdEpochMs)
        uint32(7, guestCount)
    }

    companion object {
        internal fun read(reader: Reader): RoomSummary {
            var roomId = ""
            var title = ""
            var mediaId = ""
            var sourceDeviceId = ""
            var hostDeviceId = ""
            var createdEpochMs = 0L
            var guestCount = 0
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> roomId = reader.readString(tag)
                    2 -> title = reader.readString(tag)
                    3 -> mediaId = reader.readString(tag)
                    4 -> sourceDeviceId = reader.readString(tag)
                    5 -> hostDeviceId = reader.readString(tag)
                    6 -> createdEpochMs = reader.readInt64(tag)
                    7 -> guestCount = reader.readUint32(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return RoomSummary(roomId, title, mediaId, sourceDeviceId, hostDeviceId, createdEpochMs, guestCount)
        }
    }
}

/**
 * One row of `RoomState.members`: who is in the room, in what state, and how far its playback has
 * drifted from the host's (`sint32`, because a member can run ahead as well as behind).
 */
data class Member(
    val deviceId: String = "",
    val displayName: String = "",
    val state: WireEnum<MemberState> = MemberState.UNSPECIFIED.asWire(),
    val joinedSeq: Long = 0L,
    val canControl: Boolean = false,
    val driftMs: Int = 0,
) {

    internal fun toWriter(): Writer = Writer().apply {
        string(1, deviceId)
        string(2, displayName)
        uint32(3, state.raw)
        uint64(4, joinedSeq)
        bool(5, canControl)
        sint32(6, driftMs)
    }

    companion object {
        internal fun read(reader: Reader): Member {
            var deviceId = ""
            var displayName = ""
            var state = MemberState.UNSPECIFIED.asWire()
            var joinedSeq = 0L
            var canControl = false
            var driftMs = 0
            while (reader.hasMore) {
                val tag = reader.readTag()
                when (tag.number) {
                    1 -> deviceId = reader.readString(tag)
                    2 -> displayName = reader.readString(tag)
                    3 -> {
                        val raw = reader.readEnum(tag)
                        state = WireEnum(MemberState.fromWire(raw), raw)
                    }
                    4 -> joinedSeq = reader.readUint64(tag)
                    5 -> canControl = reader.readBool(tag)
                    6 -> driftMs = reader.readSint32(tag)
                    else -> reader.skipUnknownField(tag)
                }
            }
            return Member(deviceId, displayName, state, joinedSeq, canControl, driftMs)
        }
    }
}
