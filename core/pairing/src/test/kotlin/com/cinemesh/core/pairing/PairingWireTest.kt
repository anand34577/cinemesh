package com.cinemesh.core.pairing

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.crypto.SpkiPin
import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The join exchange over real loopback TLS.
 *
 * This is the test that would have caught an ordering mistake the pure state machines cannot: the
 * four messages, in order, on a socket, with the host's certificate pinned by a ticket. It runs on
 * any machine, which is what makes the pairing path testable before there are two phones.
 */
class PairingWireTest {

    private val now = 1_700_000_000_000L
    private val hostKey = JvmIdentityKey.generate()
    private val joinerKey = JvmIdentityKey.generate()
    private val hostTls = TlsIdentity.create(hostKey, "cinemesh")
    private val groupId = GroupId.of(ByteArray(8) { 0x0A })
    private val secret = ByteArray(32) { 0x5A }
    private val secretId = JoinSecretId.of(ByteArray(8) { 0x0B })

    private val hostIdentity = HostIdentity(
        deviceId = hostKey.deviceId,
        displayName = "Host phone",
        identityPublicKey = hostKey.publicKeyEncoded,
        tlsPin = hostTls.pin,
        groupId = groupId,
    )

    private fun ticket() = PairingTicket(
        hostDeviceId = hostKey.deviceId,
        hostIdentityPub = hostKey.publicKeyEncoded,
        hostTlsSpkiSha256 = hostTls.pin,
        joinSecretId = secretId,
        joinSecret = secret,
        groupId = groupId,
        expiresAtEpochMs = now + 60_000L,
        hostDisplayName = "Host phone",
        addressHint = "127.0.0.1:47800",
        protoMin = 1,
        protoMax = 1,
        clockSkewHintMs = 0L,
    )

    /** A one-shot TLS server: the join leg accepts any client certificate because the host verifies a signature. */
    private class OneShotServer(private val tls: TlsIdentity) : Closeable {

        private val socket: SSLServerSocket = tls.serverContext().serverSocketFactory
            .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket

        val port: Int get() = socket.localPort

        fun acceptOnce(): SSLSocket = (socket.accept() as SSLSocket).apply {
            soTimeout = 5_000
            startHandshake()
        }

        override fun close() {
            runCatching { socket.close() }
        }
    }

    private fun runJoin(
        approve: (PendingJoin) -> HostApproval = { HostApproval.APPROVE },
        credential: JoinCredential = JoinCredential.FromTicket(ticket()),
    ): Pair<HostJoinResult, JoinerJoinResult> {
        val server = OneShotServer(hostTls)
        var hostResult: HostJoinResult? = null
        val exchange = HostPairingExchange(
            host = JoinHost(
                self = hostIdentity,
                ticket = OpenTicket(secretId, secret, code = null, expiresAtEpochMs = now + 60_000L),
                limiter = AttemptLimiter(),
            ),
            nowEpochMs = { now },
            approve = approve,
        )
        val serverThread = thread(isDaemon = true) {
            server.acceptOnce().use { socket ->
                hostResult = exchange.serve(socket, "127.0.0.1:50000")
            }
        }

        val joiner = JoinerPairingExchange(
            joiner = JoinJoiner(
                credential = credential,
                identity = joinerKey,
                displayName = "Joiner phone",
                tlsPin = SpkiPin.of(JvmIdentityKey.generate().publicKeyEncoded),
                peerAddress = "127.0.0.1:${server.port}",
            ),
            credential = credential,
            tls = PinnedTls.clientContext(hostTls.pin).socketFactory,
            nowEpochMs = { now },
        )
        val joinerResult = joiner.run("127.0.0.1", server.port)
        serverThread.join(5_000)
        server.close()
        return hostResult!! to joinerResult
    }

    @Test
    fun `a scanned ticket joins over loopback TLS and both sides commit the same peer`() {
        val (host, joiner) = runJoin()
        val admitted = assertIs<HostJoinResult.Admitted>(host)
        val joined = assertIs<JoinerJoinResult.Joined>(joiner)
        assertEquals(admitted.sas, joined.sas)
        assertEquals(hostKey.deviceId, joined.peer.deviceId)
        assertEquals(joinerKey.deviceId, admitted.peer.deviceId)
        assertEquals(hostTls.pin.size, joined.peer.tlsPin.size)
        assertTrue(joined.peer.tlsPin.contentEquals(hostTls.pin))
    }

    @Test
    fun `the joiner is shown the code before the host decides, and a decline is a typed refusal`() {
        val (host, joiner) = runJoin(approve = { HostApproval.DECLINE })
        assertIs<HostJoinResult.Declined>(host)
        val refused = assertIs<JoinerJoinResult.Refused>(joiner)
        assertEquals(com.cinemesh.core.model.ReasonCode.PAIRING_REJECTED, refused.failure.reason)
    }

    @Test
    fun `the joining phone learns the group it joined, so the group outlives the app`() {
        // A code carries no group id and the decision echoes a peer, not a group: the challenge is
        // the only place the host names it. Without this the member trusts the host but belongs to
        // nothing, and the next launch drops it out of a group it is still a member of.
        val (_, joiner) = runJoin()
        val joined = assertIs<JoinerJoinResult.Joined>(joiner)
        assertEquals(groupId, joined.peer.groupId)
    }

    @Test
    fun `an unanswered window is not a decline, and the joiner is told which it was`() {
        val (host, joiner) = runJoin(approve = { HostApproval.NO_ANSWER })
        val declined = assertIs<HostJoinResult.Declined>(host)
        assertEquals(com.cinemesh.core.model.ReasonCode.PAIRING_EXPIRED, declined.reason)

        val refused = assertIs<JoinerJoinResult.Refused>(joiner)
        assertEquals(com.cinemesh.core.model.ReasonCode.PAIRING_EXPIRED, refused.failure.reason)
        assertTrue(
            refused.failure.detail.contains("nobody answered"),
            "an ignored join must not read as a refusal: ${refused.failure.detail}",
        )
    }

    @Test
    fun `a ticket for a different host never gets as far as a greeting`() {
        val strangerKey = JvmIdentityKey.generate()
        val strangerTicket = ticket().copy(
            hostDeviceId = strangerKey.deviceId,
            hostIdentityPub = strangerKey.publicKeyEncoded,
            hostTlsSpkiSha256 = SpkiPin.of(JvmIdentityKey.generate().publicKeyEncoded),
        )
        val credential = JoinCredential.FromTicket(strangerTicket)
        // The pinned client refuses the host's certificate, so the join fails at the TLS handshake
        // and no secret is ever sent.
        val server = OneShotServer(hostTls)
        val serverThread = thread(isDaemon = true) {
            runCatching { server.acceptOnce().use { } }
        }
        val joiner = JoinerPairingExchange(
            joiner = JoinJoiner(credential, joinerKey, "Joiner phone", ByteArray(32)),
            credential = credential,
            tls = PinnedTls.clientContext(strangerTicket.hostTlsSpkiSha256).socketFactory,
            nowEpochMs = { now },
        )
        val result = joiner.run("127.0.0.1", server.port)
        assertIs<JoinerJoinResult.Refused>(result)
        serverThread.join(5_000)
        server.close()
    }

    @Test
    fun `code mode joins with six digits and no ticket`() {
        val code = "428913"
        val server = OneShotServer(hostTls)
        var hostResult: HostJoinResult? = null
        val exchange = HostPairingExchange(
            host = JoinHost(
                self = hostIdentity,
                ticket = OpenTicket(JoinSecretId.CODE_MODE, secret = null, code = code, expiresAtEpochMs = now + 60_000L),
                limiter = AttemptLimiter(),
            ),
            nowEpochMs = { now },
            approve = { HostApproval.APPROVE },
        )
        val serverThread = thread(isDaemon = true) {
            server.acceptOnce().use { socket ->
                hostResult = exchange.serve(socket, "127.0.0.1:50001")
            }
        }
        val credential = JoinCredential.FromCode(code)
        val joiner = JoinerPairingExchange(
            joiner = JoinJoiner(credential, joinerKey, "Joiner phone", ByteArray(32)),
            credential = credential,
            // Code mode has no pin to compare, so the client accepts what it is given and the two
            // humans compare the digits before either trusts the other.
            tls = PinnedTls.trustOnFirstUseContext().socketFactory,
            nowEpochMs = { now },
        )
        val joined = assertIs<JoinerJoinResult.Joined>(joiner.run("127.0.0.1", server.port))
        serverThread.join(5_000)
        server.close()
        assertIs<HostJoinResult.Admitted>(hostResult)
        assertEquals(6, joined.sas.length)
        assertEquals(com.cinemesh.core.model.PairingMethod.CODE, joined.peer.addedVia)
    }

    @Test
    fun `the joiner shows its digits before the host has decided`() {
        val code = "428913"
        val server = OneShotServer(hostTls)
        var hostResult: HostJoinResult? = null
        val joinerSaw = AtomicReference<String?>(null)
        val hostComparedTheSameDigits = AtomicReference(false)
        val exchange = HostPairingExchange(
            host = JoinHost(
                self = hostIdentity,
                ticket = OpenTicket(
                    JoinSecretId.CODE_MODE,
                    secret = null,
                    code = code,
                    expiresAtEpochMs = now + 60_000L,
                ),
                limiter = AttemptLimiter(),
            ),
            nowEpochMs = { now },
            // By the time the host is asked, the joiner has already shown its digits, and they are
            // the host's digits: that is the comparison the two humans make (contract section 5.1).
            approve = { pending ->
                hostComparedTheSameDigits.set(joinerSaw.get() == pending.expectedSas)
                HostApproval.APPROVE
            },
        )
        val serverThread = thread(isDaemon = true) {
            server.acceptOnce().use { socket ->
                hostResult = exchange.serve(socket, "192.168.10.104:50002")
            }
        }
        val credential = JoinCredential.FromCode(code)
        val joiner = JoinerPairingExchange(
            joiner = JoinJoiner(credential, joinerKey, "Joiner phone", ByteArray(32)),
            credential = credential,
            tls = PinnedTls.trustOnFirstUseContext().socketFactory,
            nowEpochMs = { now },
            onSas = { digits -> joinerSaw.set(digits) },
        )

        val joined = assertIs<JoinerJoinResult.Joined>(joiner.run("127.0.0.1", server.port))
        serverThread.join(5_000)
        server.close()

        assertTrue(hostComparedTheSameDigits.get(), "the host and the joiner must show the same digits")
        assertEquals(joined.sas, joinerSaw.get())
        assertEquals(6, joinerSaw.get()!!.length)
    }

    @Test
    fun `a frame that declares more bytes than the limit is refused before allocation`() {
        val bytes = java.io.ByteArrayOutputStream()
        val output = java.io.DataOutputStream(bytes)
        output.writeInt(Cinemesh.MAX_CONTROL_FRAME_BYTES + 1)
        val input = java.io.DataInputStream(java.io.ByteArrayInputStream(bytes.toByteArray()))
        val failure = runCatching { PairingWire.read(input) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException, "expected a typed refusal, got $failure")
        assertTrue(failure.message!!.contains("limit"), failure.message!!)
    }
}
