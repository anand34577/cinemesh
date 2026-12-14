package com.cinemesh.core.pairing

import com.cinemesh.core.crypto.IdentityKey
import com.cinemesh.core.crypto.IdentitySignatures
import com.cinemesh.core.crypto.JoinMode
import com.cinemesh.core.crypto.PinVerifier
import com.cinemesh.core.crypto.Transcripts
import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.proto.DevicePermissions
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.PeerInfo
import com.cinemesh.core.proto.WireEnum
import com.cinemesh.core.proto.asWire
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The four-message join handshake of `docs/03-discovery-pairing-trust.md` section 5, as two state
 * machines with no sockets in them.
 *
 * Keeping the decisions pure is what makes the interesting cases testable without two phones: a
 * proof signed with the wrong key, two transcripts (a relay) producing two different codes, a
 * `device_id` that does not hash to its key, a ticket for a different host. The transport layer
 * does nothing but carry the messages this pair produces.
 */

/** What the host is, for the purposes of a join. Everything the challenge must state. */
data class HostIdentity(
    val deviceId: DeviceId,
    val displayName: String,
    val identityPublicKey: ByteArray,
    val tlsPin: ByteArray,
    val groupId: GroupId,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HostIdentity) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            identityPublicKey.contentEquals(other.identityPublicKey) &&
            tlsPin.contentEquals(other.tlsPin) &&
            groupId == other.groupId
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + identityPublicKey.contentHashCode()
        result = 31 * result + tlsPin.contentHashCode()
        result = 31 * result + groupId.hashCode()
        return result
    }
}

/**
 * One open ticket. A host holds at most one (`docs/03` section 4.2): a second ticket invalidates
 * the first, so there is never a choice of which secret a greeting meant.
 */
data class OpenTicket(
    val secretId: JoinSecretId,
    val secret: ByteArray?,
    val code: String?,
    val expiresAtEpochMs: Long,
    val protoMin: Int = Cinemesh.PROTOCOL_MIN,
    val protoMax: Int = Cinemesh.PROTOCOL_MAX,
) {

    val isCodeMode: Boolean get() = secretId == JoinSecretId.CODE_MODE

    init {
        require(isCodeMode == (code != null)) {
            "code mode carries six digits and no ticket secret; ticket mode is the other way round"
        }
        require(isCodeMode || secret?.size == PairingTicket.SECRET_BYTES) {
            "a ticket secret is ${PairingTicket.SECRET_BYTES} bytes"
        }
    }

    fun isLiveAt(nowEpochMs: Long): Boolean = nowEpochMs <= expiresAtEpochMs + PairingTicket.CLOCK_SLACK_MS

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpenTicket) return false
        return secretId == other.secretId &&
            (secret?.contentEquals(other.secret) ?: (other.secret == null)) &&
            code == other.code &&
            expiresAtEpochMs == other.expiresAtEpochMs &&
            protoMin == other.protoMin &&
            protoMax == other.protoMax
    }

    override fun hashCode(): Int {
        var result = secretId.hashCode()
        result = 31 * result + (secret?.contentHashCode() ?: 0)
        result = 31 * result + (code?.hashCode() ?: 0)
        result = 31 * result + expiresAtEpochMs.hashCode()
        result = 31 * result + protoMin
        result = 31 * result + protoMax
        return result
    }
}

/** What the host does with one `JoinHello`. */
sealed interface HostGreeting {

    /** Answer this, then wait for the proof. [expectedSas] is what the host will display. */
    data class Challenged(val challenge: EnvelopeBody.JoinChallenge, val pending: PendingJoin) : HostGreeting

    /** Refuse before any proof: close with `Bye(reason)`, one attempt consumed. */
    data class Refused(val reason: ReasonCode, val detail: String) : HostGreeting
}

/** Holds the state of one attempt between the greeting and the proof. */
data class PendingJoin(
    val joinerDeviceId: DeviceId,
    val joinerDisplayName: String,
    val joinerIdentityPublicKey: ByteArray,
    val joinerPin: ByteArray,
    val joinerAddress: String,
    val nonce: ByteArray,
    val hostIdentityPublicKey: ByteArray,
    val mode: JoinMode,
    val transcript: ByteArray,
    val expectedSas: String,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingJoin) return false
        return joinerDeviceId == other.joinerDeviceId &&
            joinerDisplayName == other.joinerDisplayName &&
            joinerIdentityPublicKey.contentEquals(other.joinerIdentityPublicKey) &&
            joinerPin.contentEquals(other.joinerPin) &&
            joinerAddress == other.joinerAddress &&
            nonce.contentEquals(other.nonce) &&
            hostIdentityPublicKey.contentEquals(other.hostIdentityPublicKey) &&
            transcript.contentEquals(other.transcript) &&
            expectedSas == other.expectedSas
    }

    override fun hashCode(): Int {
        var result = joinerDeviceId.hashCode()
        result = 31 * result + joinerDisplayName.hashCode()
        result = 31 * result + joinerIdentityPublicKey.contentHashCode()
        result = 31 * result + joinerPin.contentHashCode()
        result = 31 * result + joinerAddress.hashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + hostIdentityPublicKey.contentHashCode()
        result = 31 * result + transcript.contentHashCode()
        result = 31 * result + expectedSas.hashCode()
        return result
    }
}

/** What the host does with one `JoinProof`. */
sealed interface HostVerdict {

    /**
     * The joiner is who the ticket said they would be. [peer] must be committed **before**
     * [decision] is sent: a join that dies between the two leaves one side trusting and one not,
     * and `docs/03` section 6.4 resolves that in favour of the refusing phone only if the host has
     * already written its row.
     */
    data class Approved(
        val decision: EnvelopeBody.JoinDecision,
        val peer: PeerRecord,
        val sas: String,
    ) : HostVerdict

    data class Declined(
        val decision: EnvelopeBody.JoinDecision,
        val reason: ReasonCode,
        val attemptsRemaining: Int,
    ) : HostVerdict
}

/**
 * The host half of a join.
 *
 * Nothing here signs: the host proves itself by *being reachable at the pinned certificate* and by
 * showing the same six digits, while the joiner's signature is what authorises the admission.
 */
class JoinHost(
    private val self: HostIdentity,
    private val ticket: OpenTicket,
    private val limiter: AttemptLimiter,
    private val nonceSource: () -> ByteArray = { ByteArray(32).also(SecureRandom()::nextBytes) },
) {

    /**
     * Validates `JoinHello` and answers with the challenge.
     *
     * Order matters: the ticket, then the attempt budget, then the self-consistency of the claimed
     * identity, then the protocol range. A greeting that spends no budget (a wrong secret id, a
     * closed ticket) was never an attempt at this ticket.
     */
    fun greet(
        hello: EnvelopeBody.JoinHello,
        sourceAddress: String,
        nowEpochMs: Long,
    ): HostGreeting {
        if (!ticket.isLiveAt(nowEpochMs)) {
            return HostGreeting.Refused(ReasonCode.PAIRING_EXPIRED, "the ticket has expired")
        }
        if (hello.joinSecretId != ticket.secretId.value) {
            return HostGreeting.Refused(ReasonCode.PAIRING_EXPIRED, "no open ticket matches that id")
        }

        val joinerDeviceId = try {
            DeviceId.parse(hello.deviceId)
        } catch (malformed: IllegalArgumentException) {
            return HostGreeting.Refused(ReasonCode.PAIRING_REJECTED, "the joiner's device id is not 26 characters")
        }
        if (joinerDeviceId == self.deviceId) {
            return HostGreeting.Refused(ReasonCode.PAIRING_REJECTED, "a phone cannot join itself")
        }
        if (hello.identityPub.size != PairingTicket.IDENTITY_PUB_BYTES) {
            return HostGreeting.Refused(ReasonCode.PAIRING_REJECTED, "the identity key is not a P-256 point")
        }
        if (!idHashesToDeviceId(hello.identityPub, joinerDeviceId)) {
            return HostGreeting.Refused(
                ReasonCode.PAIRING_REJECTED,
                "the device id does not hash to the identity key it presented",
            )
        }
        if (!protocolOverlaps(hello.protoMin, hello.protoMax)) {
            return HostGreeting.Refused(ReasonCode.VERSION_UNSUPPORTED, "no protocol version in common")
        }

        when (val verdict = limiter.consume(joinerDeviceId, sourceAddress, nowEpochMs)) {
            is AttemptVerdict.RateLimited ->
                return HostGreeting.Refused(ReasonCode.RATE_LIMITED, "too many attempts from ${verdict.scope}")
            is AttemptVerdict.Allowed -> Unit
        }

        val nonce = nonceSource()
        val mode: JoinMode = if (ticket.isCodeMode) {
            JoinMode.CodeMode(ticket.code!!)
        } else {
            JoinMode.TicketMode(ticket.secret!!)
        }
        val transcript = Transcripts.joinProof(
            mode = mode,
            nonce = nonce,
            joinerPub = hello.identityPub,
            hostPub = self.identityPublicKey,
        )

        val challenge = EnvelopeBody.JoinChallenge(
            nonce = nonce,
            hostIdentityPub = self.identityPublicKey,
            hostTlsSpkiSha256 = self.tlsPin,
            hostDeviceId = self.deviceId.value,
            groupId = self.groupId.value,
        )
        val pending = PendingJoin(
            joinerDeviceId = joinerDeviceId,
            joinerDisplayName = hello.displayName,
            joinerIdentityPublicKey = hello.identityPub,
            joinerPin = hello.tlsSpkiSha256,
            joinerAddress = sourceAddress,
            nonce = nonce,
            hostIdentityPublicKey = self.identityPublicKey,
            mode = mode,
            transcript = transcript,
            expectedSas = Transcripts.sas(transcript),
        )
        return HostGreeting.Challenged(challenge, pending)
    }

    /**
     * Verifies the joiner's signature over the transcript the host itself built, so a proof for a
     * different nonce or a different key pair fails even if it is a valid signature.
     */
    fun verifyProof(pending: PendingJoin, proof: EnvelopeBody.JoinProof, nowEpochMs: Long): HostVerdict {
        val attemptsLeft = limiter.attemptsFor(pending.joinerDeviceId, nowEpochMs)
            .let { (Cinemesh.PAIRING_MAX_ATTEMPTS - it).coerceAtLeast(0) }

        if (!ticket.isLiveAt(nowEpochMs)) {
            return decline(ReasonCode.PAIRING_EXPIRED, attemptsLeft)
        }
        val valid = IdentitySignatures.verify(
            publicKeyEncoded = pending.joinerIdentityPublicKey,
            message = pending.transcript,
            signature = proof.sig,
        )
        if (!valid) {
            return decline(ReasonCode.PAIRING_REJECTED, attemptsLeft)
        }

        val peer = PeerRecord(
            deviceId = pending.joinerDeviceId,
            displayName = pending.joinerDisplayName,
            identityPublicKey = pending.joinerIdentityPublicKey,
            tlsPin = pending.joinerPin,
            trustedEpochMs = nowEpochMs,
            groupId = self.groupId,
            addedVia = if (ticket.isCodeMode) PairingMethod.CODE else PairingMethod.QR,
            permissions = DevicePermissions(),
            lastSeenEpochMs = nowEpochMs,
            addresses = listOf(pending.joinerAddress),
        )
        val decision = EnvelopeBody.JoinDecision(
            approved = true,
            sas = pending.expectedSas,
            reason = ReasonCode.OK.asWire(),
            peer = peer.toInfo(),
        )
        return HostVerdict.Approved(decision, peer, pending.expectedSas)
    }

    /** A refusal the *user* caused, which still spends an attempt and still shows the code. */
    fun refuseByUser(
        pending: PendingJoin,
        nowEpochMs: Long,
        unanswered: Boolean = false,
    ): HostVerdict.Declined = decline(
        // An expired window is `PAIRING_EXPIRED`, not `PAIRING_REJECTED`: the joiner is told its
        // outcome and this is the only reason that says "nobody decided", so it has to be the one
        // that travels when nobody did.
        if (unanswered) ReasonCode.PAIRING_EXPIRED else ReasonCode.PAIRING_REJECTED,
        limiter.attemptsFor(pending.joinerDeviceId, nowEpochMs)
            .let { (Cinemesh.PAIRING_MAX_ATTEMPTS - it).coerceAtLeast(0) },
    )

    private fun decline(reason: ReasonCode, attemptsRemaining: Int): HostVerdict.Declined {
        val decision = EnvelopeBody.JoinDecision(
            approved = false,
            sas = "",
            reason = reason.asWire(),
            peer = PeerInfo(),
        )
        return HostVerdict.Declined(decision, reason, attemptsRemaining)
    }

    private fun protocolOverlaps(min: Int, max: Int): Boolean =
        min <= ticket.protoMax && max >= ticket.protoMin
}

/** The credential a joiner holds: the secret from a QR symbol, or six digits typed by a human. */
sealed interface JoinCredential {

    data class FromTicket(val ticket: PairingTicket) : JoinCredential

    data class FromCode(val code: String) : JoinCredential

    /** The transcript mode this credential implies (contract 10.1). */
    fun mode(): JoinMode = when (this) {
        is FromTicket -> JoinMode.TicketMode(ticket.joinSecret)
        is FromCode -> JoinMode.CodeMode(code)
    }
}

/** What the joiner makes of a `JoinChallenge`. */
sealed interface ChallengeVerdict {

    data class Accepted(val proof: EnvelopeBody.JoinProof, val expectedSas: String) : ChallengeVerdict

    data class Refused(val failure: JoinFailure) : ChallengeVerdict
}

/** What the joiner makes of a `JoinDecision`. */
sealed interface JoinOutcome {

    data class Joined(val peer: PeerRecord, val sas: String) : JoinOutcome

    data class Refused(val failure: JoinFailure) : JoinOutcome
}

/**
 * A failure a person can act on: reason, notice and next step, which `R8` requires of everything
 * the UI shows. The three travel together because a screen that renders one without the others is
 * the bug that rule exists for.
 */
data class JoinFailure(
    val reason: ReasonCode,
    val notice: NoticeCode,
    val hint: ActionHint,
    val detail: String,
) {
    companion object {

        /** The mapping of `docs/03` section 10.1, in one place so no screen invents its own. */
        fun of(reason: ReasonCode, detail: String = ""): JoinFailure = when (reason) {
            ReasonCode.VERSION_UNSUPPORTED ->
                JoinFailure(reason, NoticeCode.APP_VERSION_MISMATCH, ActionHint.UPDATE_APP, detail)

            ReasonCode.PAIRING_EXPIRED ->
                JoinFailure(reason, NoticeCode.PAIRING_EXPIRED, ActionHint.RETRY, detail)

            ReasonCode.PAIRING_REJECTED ->
                JoinFailure(reason, NoticeCode.PAIRING_REJECTED, ActionHint.RETRY, detail)

            ReasonCode.RATE_LIMITED ->
                JoinFailure(reason, NoticeCode.PAIRING_RATE_LIMITED, ActionHint.RETRY, detail)

            ReasonCode.BUSY ->
                JoinFailure(reason, NoticeCode.PAIRING_BUSY, ActionHint.RETRY, detail)

            ReasonCode.SOURCE_OFFLINE ->
                JoinFailure(reason, NoticeCode.SOURCE_LEFT, ActionHint.RETRY, detail)

            ReasonCode.NETWORK_LOST ->
                JoinFailure(reason, NoticeCode.NETWORK_LOST, ActionHint.OPEN_DEVICES, detail)

            else ->
                JoinFailure(reason, NoticeCode.PAIRING_REJECTED, ActionHint.RETRY, detail)
        }
    }
}

/**
 * The joiner half of a join.
 *
 * The joiner checks the host against the ticket *before* sending anything: the challenge must carry
 * the pinned certificate and the identity key the ticket named, or the join aborts and no secret
 * has left the phone. On the way back it recomputes the code rather than believing the one it was
 * sent, which is what turns the field into a detection instead of a decoration.
 */
class JoinJoiner(
    private val credential: JoinCredential,
    private val identity: IdentityKey,
    private val displayName: String,
    private val tlsPin: ByteArray,
    private val peerAddress: String = "",
    private val protoMin: Int = Cinemesh.PROTOCOL_MIN,
    private val protoMax: Int = Cinemesh.PROTOCOL_MAX,
) {

    private var hostPublicKey: ByteArray? = null
    private var hostRecord: PeerRecord? = null
    private var expectedSas: String? = null
    private var challengeGroupId: GroupId? = null

    /** The opening message. In code mode the ticket id is empty (contract 10.1 and delta D5). */
    fun hello(): EnvelopeBody.JoinHello {
        val secretId = when (val held = credential) {
            is JoinCredential.FromTicket -> held.ticket.joinSecretId.value
            is JoinCredential.FromCode -> JoinSecretId.CODE_MODE.value
        }
        return EnvelopeBody.JoinHello(
            joinSecretId = secretId,
            deviceId = deviceIdOf(identity.publicKeyEncoded).value,
            identityPub = identity.publicKeyEncoded,
            tlsSpkiSha256 = tlsPin,
            displayName = displayName,
            protoMin = protoMin,
            protoMax = protoMax,
        )
    }

    /**
     * Validates the host and produces the proof.
     *
     * In ticket mode the host must match the ticket in both key and pin, because the ticket is the
     * whole reason the joiner can tell the real host from an impostor at its old address. In code
     * mode there is nothing to compare against, so the challenge is recorded unverified and the
     * human comparison of the code is what carries the security — which is exactly why the code
     * path is labelled the weaker one.
     */
    fun accept(challenge: EnvelopeBody.JoinChallenge): ChallengeVerdict {
        val hostId = try {
            DeviceId.parse(challenge.hostDeviceId)
        } catch (malformed: IllegalArgumentException) {
            return ChallengeVerdict.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the host sent a malformed device id"),
            )
        }
        val hostPub = challenge.hostIdentityPub
        if (hostPub.size != PairingTicket.IDENTITY_PUB_BYTES || !idHashesToDeviceId(hostPub, hostId)) {
            return ChallengeVerdict.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the host's id does not hash to its key"),
            )
        }
        if (challenge.nonce.size != NONCE_BYTES) {
            return ChallengeVerdict.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the challenge nonce is not $NONCE_BYTES bytes"),
            )
        }

        val held = credential
        if (held is JoinCredential.FromTicket) {
            if (!PinVerifier(held.ticket.hostTlsSpkiSha256).matches(challenge.hostTlsSpkiSha256)) {
                return ChallengeVerdict.Refused(
                    JoinFailure.of(ReasonCode.PAIRING_REJECTED, "that code is for a different phone"),
                )
            }
            if (held.ticket.hostDeviceId != hostId ||
                !held.ticket.hostIdentityPub.contentEquals(hostPub)
            ) {
                return ChallengeVerdict.Refused(
                    JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the host is not the one this code names"),
                )
            }
        }

        val built = Transcripts.joinProof(
            mode = credential.mode(),
            nonce = challenge.nonce,
            joinerPub = identity.publicKeyEncoded,
            hostPub = hostPub,
        )
        hostPublicKey = hostPub
        // The host names its group in the challenge, and this is the only place a joining phone can
        // learn it: a code carries no group, and the decision echoes a peer, not a group. Dropping
        // it left the member knowing whom it trusted but not what it belonged to, so the group it
        // joined was gone after the next launch.
        challengeGroupId = runCatching { GroupId.parse(challenge.groupId) }.getOrNull()
        hostRecord = hostRecordFor(
            hostId = hostId,
            hostPublicKey = hostPub,
            hostPin = challenge.hostTlsSpkiSha256,
            nowEpochMs = 0L,
        )
        val sas = Transcripts.sas(built)
        expectedSas = sas
        return ChallengeVerdict.Accepted(EnvelopeBody.JoinProof(sig = identity.sign(built)), sas)
    }

    /**
     * The trust row this phone will keep for the host, assembled from the challenge. The ticket's
     * display name is a hint from the QR symbol; a later `HelloAck` replaces it with the name the
     * host proved, which is why nothing downstream may treat this one as authoritative.
     */
    private fun hostRecordFor(
        hostId: DeviceId,
        hostPublicKey: ByteArray,
        hostPin: ByteArray,
        nowEpochMs: Long,
    ): PeerRecord {
        val ticket = (credential as? JoinCredential.FromTicket)?.ticket
        return PeerRecord(
            deviceId = hostId,
            displayName = ticket?.hostDisplayName?.ifEmpty { null } ?: UNNAMED_HOST,
            identityPublicKey = hostPublicKey,
            tlsPin = hostPin,
            trustedEpochMs = nowEpochMs,
            groupId = challengeGroupId ?: ticket?.groupId,
            addedVia = when (credential) {
                is JoinCredential.FromTicket -> PairingMethod.QR
                is JoinCredential.FromCode -> PairingMethod.CODE
            },
            lastSeenEpochMs = nowEpochMs,
            addresses = listOfNotNull(peerAddress.ifEmpty { null } ?: ticket?.addressHint?.ifEmpty { null }),
        )
    }

    /**
     * Reads the decision. A locally computed code that does not match the host's is a refusal,
     * never a warning: two transcripts means a relay, and the mismatch is the only evidence there is.
     */
    fun finish(decision: EnvelopeBody.JoinDecision, nowEpochMs: Long): JoinOutcome {
        val hostPub = hostPublicKey
            ?: return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PROTOCOL_ERROR, "a decision arrived before a challenge"),
            )
        val sas = expectedSas
            ?: return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PROTOCOL_ERROR, "no transcript to compare the code against"),
            )

        if (!decision.approved) {
            // Two different sentences because the two are different events: one phone's owner said
            // no, or nobody was there to say anything. Telling a person they were declined when
            // they were only unanswered makes them go looking for a disagreement that never happened.
            val sentence = when (decision.reason.value) {
                ReasonCode.PAIRING_EXPIRED -> "nobody answered on the other phone in time"
                else -> "the host declined the join"
            }
            return JoinOutcome.Refused(JoinFailure.of(decision.reason.value, sentence))
        }
        if (decision.sas != sas) {
            return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the code on this phone does not match the host's"),
            )
        }
        val echoed = decision.peer
        if (!echoed.identityPub.contentEquals(identity.publicKeyEncoded)) {
            // The echo is the host's proof that it recorded *our* key, not somebody else's.
            return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the host recorded a different key for this phone"),
            )
        }

        val known = hostRecord
            ?: return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PROTOCOL_ERROR, "no host identity to commit"),
            )
        if (!known.identityPublicKey.contentEquals(hostPub)) {
            return JoinOutcome.Refused(
                JoinFailure.of(ReasonCode.PAIRING_REJECTED, "the decision names a different host key"),
            )
        }

        val record = known.copy(
            trustedEpochMs = maxOf(known.trustedEpochMs, nowEpochMs),
            lastSeenEpochMs = nowEpochMs,
        )
        return JoinOutcome.Joined(record, sas)
    }

    /** The code the joiner shows while the host user is being asked to approve. */
    fun localSas(): String? = expectedSas

    private companion object {
        const val NONCE_BYTES = 32

        /** Placeholder until the host's own signed `HelloAck` supplies the name it proved. */
        const val UNNAMED_HOST = "The other phone"
    }
}

/** `deviceId` = `SHA-256` of the 65-byte uncompressed point, truncated to 16 bytes (contract 1). */
fun deviceIdOf(identityPublicKey: ByteArray): DeviceId =
    DeviceId.of(MessageDigest.getInstance("SHA-256").digest(identityPublicKey).copyOf(16))

/** True when the claimed id really is the hash of the key beside it. */
fun idHashesToDeviceId(identityPublicKey: ByteArray, deviceId: DeviceId): Boolean =
    identityPublicKey.size == PairingTicket.IDENTITY_PUB_BYTES &&
        deviceIdOf(identityPublicKey) == deviceId

/** The wire form of a trust row, for `TrustGranted`, `PeerList` and `JoinDecision.peer`. */
fun PeerRecord.toInfo(): PeerInfo = PeerInfo(
    deviceId = deviceId.value,
    displayName = displayName,
    identityPub = identityPublicKey,
    tlsSpkiSha256 = tlsPin,
    trustedEpochMs = trustedEpochMs,
    permissions = permissions,
    addresses = addresses,
)

/** Reads a `PeerInfo` back. The caller decides what to do with a tombstoned or older record. */
fun PeerInfo.toRecord(
    groupId: GroupId? = null,
    addedVia: WireEnum<PairingMethod> = PairingMethod.UNSPECIFIED.asWire(),
    lastSeenEpochMs: Long = 0L,
): PeerRecord = PeerRecord(
    deviceId = DeviceId.parse(deviceId),
    displayName = displayName,
    identityPublicKey = identityPub,
    tlsPin = tlsSpkiSha256,
    trustedEpochMs = trustedEpochMs,
    groupId = groupId,
    addedVia = addedVia.value,
    permissions = permissions,
    lastSeenEpochMs = lastSeenEpochMs,
    addresses = addresses,
)
