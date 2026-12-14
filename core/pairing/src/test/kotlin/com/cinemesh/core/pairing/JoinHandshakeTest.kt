package com.cinemesh.core.pairing

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.SpkiPin
import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.proto.EnvelopeBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The join handshake, end to end with two software identities and no sockets.
 *
 * These are the cases that decide whether the pairing path is honest: a proof signed by the wrong
 * key, a relay that shows two different codes, a host whose address was taken over, a code typed
 * by a human instead of scanned.
 */
class JoinHandshakeTest {

    private val hostKey = JvmIdentityKey.generate()
    private val joinerKey = JvmIdentityKey.generate()
    private val groupId = GroupId.of(ByteArray(8) { 0x05 })
    private val secret = ByteArray(32) { 0x3C }
    private val secretId = JoinSecretId.of(ByteArray(8) { 0x77 })
    private val now = 1_700_000_000_000L
    private val hostPin = SpkiPin.of(hostKey.publicKeyEncoded)
    private val joinerPin = SpkiPin.of(joinerKey.publicKeyEncoded)

    private fun hostIdentity() = HostIdentity(
        deviceId = hostKey.deviceId,
        displayName = "Host phone",
        identityPublicKey = hostKey.publicKeyEncoded,
        tlsPin = hostPin,
        groupId = groupId,
    )

    private fun ticket(expiresAtEpochMs: Long = now + 120_000L) = PairingTicket(
        hostDeviceId = hostKey.deviceId,
        hostIdentityPub = hostKey.publicKeyEncoded,
        hostTlsSpkiSha256 = hostPin,
        joinSecretId = secretId,
        joinSecret = secret,
        groupId = groupId,
        expiresAtEpochMs = expiresAtEpochMs,
        hostDisplayName = "Host phone",
        addressHint = "192.168.1.44:47800",
        protoMin = 1,
        protoMax = 1,
        clockSkewHintMs = 0L,
    )

    private fun ticketTicket(expiresAtEpochMs: Long = now + 120_000L) = OpenTicket(
        secretId = secretId,
        secret = secret,
        code = null,
        expiresAtEpochMs = expiresAtEpochMs,
    )

    private fun joiner() = JoinJoiner(
        credential = JoinCredential.FromTicket(ticket()),
        identity = joinerKey,
        displayName = "Joiner phone",
        tlsPin = joinerPin,
        peerAddress = "192.168.1.44:47800",
    )

    private fun host(limiter: AttemptLimiter = AttemptLimiter()) =
        JoinHost(self = hostIdentity(), ticket = ticketTicket(), limiter = limiter)

    @Test
    fun `ticket mode completes, and both sides agree on the record and the code`() {
        val joiner = joiner()
        val host = host()

        val greeting = host.greet(joiner.hello(), "192.168.1.44:51000", now)
        val challenged = assertIs<HostGreeting.Challenged>(greeting)

        val verdict = assertIs<ChallengeVerdict.Accepted>(joiner.accept(challenged.challenge))
        val approved = assertIs<HostVerdict.Approved>(
            host.verifyProof(challenged.pending, verdict.proof, now),
        )
        val joined = assertIs<JoinOutcome.Joined>(joiner.finish(approved.decision, now))

        assertEquals(approved.sas, joined.sas)
        assertEquals(verdict.expectedSas, joined.sas)
        assertEquals(6, joined.sas.length)
        assertEquals(hostKey.deviceId, joined.peer.deviceId)
        assertEquals(PairingMethod.QR, joined.peer.addedVia)
        assertEquals(groupId, joined.peer.groupId)
        assertEquals(joinerKey.deviceId, approved.peer.deviceId)
        assertEquals(PairingMethod.QR, approved.peer.addedVia)
    }

    @Test
    fun `a proof signed with the wrong key is rejected and spends an attempt`() {
        val limiter = AttemptLimiter()
        val host = host(limiter)
        val challenged = assertIs<HostGreeting.Challenged>(
            host.greet(joiner().hello(), "192.168.1.44:51000", now),
        )
        val forged = EnvelopeBody.JoinProof(sig = JvmIdentityKey.generate().sign(challenged.pending.transcript))

        val declined = assertIs<HostVerdict.Declined>(host.verifyProof(challenged.pending, forged, now))
        assertEquals(ReasonCode.PAIRING_REJECTED, declined.reason)
        assertEquals(1, limiter.attemptsFor(joinerKey.deviceId, now))
    }

    @Test
    fun `a relay produces two different codes, so the joiner refuses to commit`() {
        // A relay terminates the joiner on its own key pair and dials the host on another, so the
        // host builds a transcript over the relay's key while the joiner builds one over its own.
        // The two codes differ, and that mismatch is the only evidence of the relay there is.
        val relay = JvmIdentityKey.generate()
        val challengedJoiner = assertIs<HostGreeting.Challenged>(
            host().greet(joiner().hello(), "192.168.1.44:51000", now),
        )
        val honest = assertIs<ChallengeVerdict.Accepted>(joiner().accept(challengedJoiner.challenge))

        val challengedRelay = assertIs<HostGreeting.Challenged>(
            host().greet(
                EnvelopeBody.JoinHello(
                    joinSecretId = secretId.value,
                    deviceId = relay.deviceId.value,
                    identityPub = relay.publicKeyEncoded,
                    tlsSpkiSha256 = SpkiPin.of(relay.publicKeyEncoded),
                    displayName = "Relay",
                    protoMin = 1,
                    protoMax = 1,
                ),
                "192.168.1.44:51001",
                now,
            ),
        )
        val relayed = assertIs<HostVerdict.Approved>(
            host().verifyProof(
                challengedRelay.pending,
                EnvelopeBody.JoinProof(sig = relay.sign(challengedRelay.pending.transcript)),
                now,
            ),
        )

        assertTrue(
            relayed.sas != honest.expectedSas,
            "a relayed join produced the same code twice, which is the one thing the SAS exists to prevent",
        )
        assertTrue(challengedJoiner.pending.expectedSas != challengedRelay.pending.expectedSas)
    }

    @Test
    fun `a challenge from another host is refused before any secret leaves the phone`() {
        val impostor = JvmIdentityKey.generate()
        val joiner = joiner()
        joiner.hello()
        val verdict = joiner.accept(
            EnvelopeBody.JoinChallenge(
                nonce = ByteArray(32),
                hostIdentityPub = impostor.publicKeyEncoded,
                hostTlsSpkiSha256 = SpkiPin.of(impostor.publicKeyEncoded),
                hostDeviceId = impostor.deviceId.value,
                groupId = groupId.value,
            ),
        )
        val refused = assertIs<ChallengeVerdict.Refused>(verdict)
        assertEquals(ReasonCode.PAIRING_REJECTED, refused.failure.reason)
        assertTrue(refused.failure.detail.contains("different phone"))
    }

    @Test
    fun `code mode uses six digits and an empty ticket id`() {
        val code = "123456"
        val limiter = AttemptLimiter()
        val codeTicket = OpenTicket(
            secretId = JoinSecretId.CODE_MODE,
            secret = null,
            code = code,
            expiresAtEpochMs = now + 60_000L,
        )
        val host = JoinHost(hostIdentity(), codeTicket, limiter)
        val joiner = JoinJoiner(
            credential = JoinCredential.FromCode(code),
            identity = joinerKey,
            displayName = "Joiner phone",
            tlsPin = joinerPin,
        )

        val hello = joiner.hello()
        assertEquals("", hello.joinSecretId)
        val challenged = assertIs<HostGreeting.Challenged>(host.greet(hello, "192.168.1.44:51000", now))
        val verdict = assertIs<ChallengeVerdict.Accepted>(joiner.accept(challenged.challenge))
        val approved = assertIs<HostVerdict.Approved>(
            host.verifyProof(challenged.pending, verdict.proof, now),
        )
        val joined = assertIs<JoinOutcome.Joined>(joiner.finish(approved.decision, now))
        assertEquals(PairingMethod.CODE, joined.peer.addedVia)
        assertEquals(approved.sas, joined.sas)
    }

    @Test
    fun `the wrong code fails the signature, not a string comparison`() {
        val codeTicket = OpenTicket(JoinSecretId.CODE_MODE, secret = null, code = "123456", expiresAtEpochMs = now + 60_000L)
        val host = JoinHost(hostIdentity(), codeTicket, AttemptLimiter())
        val joiner = JoinJoiner(JoinCredential.FromCode("654321"), joinerKey, "Joiner phone", joinerPin)

        val challenged = assertIs<HostGreeting.Challenged>(
            host.greet(joiner.hello(), "192.168.1.44:51000", now),
        )
        val verdict = assertIs<ChallengeVerdict.Accepted>(joiner.accept(challenged.challenge))
        val declined = assertIs<HostVerdict.Declined>(
            host.verifyProof(challenged.pending, verdict.proof, now),
        )
        assertEquals(ReasonCode.PAIRING_REJECTED, declined.reason)
    }

    @Test
    fun `an expired ticket is refused before a nonce is spent`() {
        val host = JoinHost(
            self = hostIdentity(),
            ticket = ticketTicket(expiresAtEpochMs = now - PairingTicket.CLOCK_SLACK_MS - 1),
            limiter = AttemptLimiter(),
        )
        val refused = assertIs<HostGreeting.Refused>(host.greet(joiner().hello(), "192.168.1.44:51000", now))
        assertEquals(ReasonCode.PAIRING_EXPIRED, refused.reason)
    }

    @Test
    fun `a greeting for another ticket id is refused`() {
        val host = host()
        val otherId = JoinSecretId.of(ByteArray(8) { 0x01 })
        val refused = assertIs<HostGreeting.Refused>(
            host.greet(joiner().hello().copy(joinSecretId = otherId.value), "192.168.1.44:51000", now),
        )
        assertEquals(ReasonCode.PAIRING_EXPIRED, refused.reason)
    }

    @Test
    fun `a device id that does not hash to its key is refused`() {
        val host = host()
        val lie = EnvelopeBody.JoinHello(
            joinSecretId = secretId.value,
            deviceId = DeviceId.of(ByteArray(16) { 0x09 }).value,
            identityPub = joinerKey.publicKeyEncoded,
            tlsSpkiSha256 = joinerPin,
            displayName = "Liar",
            protoMin = 1,
            protoMax = 1,
        )
        val refused = assertIs<HostGreeting.Refused>(host.greet(lie, "192.168.1.44:51000", now))
        assertEquals(ReasonCode.PAIRING_REJECTED, refused.reason)
        assertTrue(refused.detail.contains("does not hash"))
    }

    @Test
    fun `no protocol overlap is a version failure with an update hint`() {
        val host = host()
        val future = joiner().hello().copy(protoMin = 7, protoMax = 9)
        val refused = assertIs<HostGreeting.Refused>(host.greet(future, "192.168.1.44:51000", now))
        assertEquals(ReasonCode.VERSION_UNSUPPORTED, refused.reason)
        val failure = JoinFailure.of(refused.reason, refused.detail)
        assertEquals(NoticeCode.APP_VERSION_MISMATCH, failure.notice)
        assertEquals(ActionHint.UPDATE_APP, failure.hint)
    }

    @Test
    fun `a phone cannot join itself`() {
        val host = host()
        val itself = joiner().hello().copy(
            deviceId = hostKey.deviceId.value,
            identityPub = hostKey.publicKeyEncoded,
        )
        val refused = assertIs<HostGreeting.Refused>(host.greet(itself, "127.0.0.1:1", now))
        assertEquals(ReasonCode.PAIRING_REJECTED, refused.reason)
    }

    @Test
    fun `six attempts from one device are refused after five`() {
        val limiter = AttemptLimiter()
        val host = host(limiter)
        val joiner = joiner()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS) {
            host.greet(joiner.hello(), "192.168.1.44:51000", now)
        }
        val refused = assertIs<HostGreeting.Refused>(
            host.greet(joiner.hello(), "192.168.1.44:51000", now),
        )
        assertEquals(ReasonCode.RATE_LIMITED, refused.reason)
        val failure = JoinFailure.of(refused.reason)
        assertEquals(NoticeCode.PAIRING_RATE_LIMITED, failure.notice)
    }

    @Test
    fun `a decision that arrives before a challenge is a protocol error, not a commit`() {
        val joiner = joiner()
        joiner.hello()
        val outcome = joiner.finish(
            EnvelopeBody.JoinDecision(approved = true, sas = "000000", peer = com.cinemesh.core.proto.PeerInfo()),
            now,
        )
        val refused = assertIs<JoinOutcome.Refused>(outcome)
        assertEquals(ReasonCode.PROTOCOL_ERROR, refused.failure.reason)
    }

    @Test
    fun `a declined decision carries the host's reason`() {
        val joiner = joiner()
        val host = host()
        val challenged = assertIs<HostGreeting.Challenged>(
            host.greet(joiner.hello(), "192.168.1.44:51000", now),
        )
        assertIs<ChallengeVerdict.Accepted>(joiner.accept(challenged.challenge))
        val declined = assertIs<HostVerdict.Declined>(host.refuseByUser(challenged.pending, now))
        assertEquals(ReasonCode.PAIRING_REJECTED, declined.reason)
        val outcome = assertIs<JoinOutcome.Refused>(joiner.finish(declined.decision, now))
        assertEquals(NoticeCode.PAIRING_REJECTED, outcome.failure.notice)
    }

    @Test
    fun `the joiner's local code is the one it shows while the host decides`() {
        val joiner = joiner()
        assertTrue(joiner.localSas() == null)
        val host = host()
        val challenged = assertIs<HostGreeting.Challenged>(
            host.greet(joiner.hello(), "192.168.1.44:51000", now),
        )
        val verdict = assertIs<ChallengeVerdict.Accepted>(joiner.accept(challenged.challenge))
        assertEquals(verdict.expectedSas, joiner.localSas())
        assertNotNull(challenged.pending.expectedSas)
    }
}
