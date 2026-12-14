package com.cinemesh.core.transport

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.proto.EnvelopeBody
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two phones in one JVM: a real TLS socket, a real WebSocket upgrade, and two signatures that have
 * to verify before either side will talk.
 */
class ControlPeerTest {

    private class Pair(val client: ControlPeer, val server: ControlPeer, val listener: ControlListener)

    private fun connect(
        trustAtServer: (SelfIdentity) -> ((com.cinemesh.core.model.DeviceId) -> TrustedPeer?) = { peer ->
            { id -> if (id == peer.deviceId) trustedPeerFor(peer) else null }
        },
        peerOverride: (TrustedPeer) -> TrustedPeer = { it },
    ): Pair {
        val a = selfIdentityFor("Mira's Pixel")
        val b = selfIdentityFor("This phone")

        val listener = ControlListener(b, trustAtServer(a), port = 0, bindAddress = "127.0.0.1")
        val port = listener.start()

        val accepted = AtomicReference<ControlPeer?>()
        val serverFailure = AtomicReference<Throwable?>()
        val worker = thread(name = "test-acceptor") {
            try {
                accepted.set(listener.accept(timeoutMs = 10_000))
            } catch (failure: Throwable) {
                serverFailure.set(failure)
            }
        }

        val client = try {
            ControlHandshake.dial(
                host = "127.0.0.1",
                port = port,
                self = a,
                peer = peerOverride(trustedPeerFor(b)),
                timeoutMs = 10_000,
            )
        } catch (failure: Throwable) {
            worker.join(5_000)
            listener.close()
            throw failure
        }

        worker.join(10_000)
        serverFailure.get()?.let { failure ->
            client.close()
            listener.close()
            throw failure
        }
        return Pair(client, assertNotNull(accepted.get()), listener)
    }

    private fun Pair.close() {
        client.close()
        server.close()
        listener.close()
    }

    @Test
    fun `both sides learn who they are talking to`() {
        val pair = connect()
        try {
            assertEquals("This phone", pair.client.peer.displayName)
            assertEquals("Mira's Pixel", pair.server.peer.displayName)
            assertTrue(pair.client.peer.deviceId != pair.server.peer.deviceId)
        } finally {
            pair.close()
        }
    }

    @Test
    fun `a placeholder name is replaced by the one the peer signs for itself`() {
        // A join by code carries no ticket, so the host's row starts as a placeholder. Its own ack
        // is a signed claim about its name, which is better than anything this phone invented.
        val pair = connect(peerOverride = { peer -> peer.copy(displayName = "The other phone") })
        try {
            assertEquals("This phone", pair.client.peer.displayName)
        } finally {
            pair.close()
        }
    }

    @Test
    fun `an envelope crosses the channel in both directions`() {
        val pair = connect()
        try {
            pair.client.send(EnvelopeBody.Ping(t1Ns = 42L))
            val inbound = pair.server.receive(5_000)
            assertNotNull(inbound)
            val ping = assertIs<EnvelopeBody.Ping>(inbound.body)
            assertEquals(42L, ping.t1Ns)
            assertTrue(inbound.msgId.isNotBlank(), "every message carries an id for correlation")
            assertTrue(inbound.sentMonoNs > 0L, "every message carries the sender's monotonic clock")

            pair.server.send(EnvelopeBody.Pong(t1Ns = 42L, t2Ns = 43L, t3Ns = 44L), replyTo = inbound.msgId)
            val reply = pair.client.receive(5_000)
            assertNotNull(reply)
            assertEquals(inbound.msgId, reply.replyTo)
            assertIs<EnvelopeBody.Pong>(reply.body)
        } finally {
            pair.close()
        }
    }

    @Test
    fun `a dial with the wrong pin never gets a hello out of the server`() {
        val wrong = ByteArray(32) { 0x5A }
        assertFailsWith<Exception> {
            connect(peerOverride = { peer -> peer.copy(tlsPin = wrong) })
        }
    }

    @Test
    fun `an unapproved device is refused`() {
        assertFailsWith<Exception> {
            connect(trustAtServer = { _ -> { _ -> null } })
        }
    }

    @Test
    fun `a hello signed by a key the trust store does not hold is refused`() {
        // The pin is right, the device id is right, but the signature comes from another key:
        // exactly the shape of a phone that was factory reset and kept its address.
        val impostor = JvmIdentityKey.generate().publicKeyEncoded
        assertFailsWith<Exception> {
            connect(peerOverride = { peer -> peer.copy(identityPublicKey = impostor) })
        }
    }

    @Test
    fun `closing one end is noticed by the other`() {
        val pair = connect()
        try {
            pair.client.close()
            val deadline = System.currentTimeMillis() + 5_000
            while (!pair.server.isClosed && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            assertTrue(pair.server.isClosed, "the server side should see the channel close")
            // Nothing further arrives, and asking does not hang.
            assertNull(pair.server.receive(500))
        } finally {
            pair.client.close()
            pair.server.close()
            pair.listener.close()
        }
    }

    @Test
    fun `sending after close is a clear failure rather than a silent drop`() {
        val pair = connect()
        pair.close()
        assertFailsWith<IllegalStateException> { pair.client.send(EnvelopeBody.Ping(t1Ns = 1L)) }
    }
}
