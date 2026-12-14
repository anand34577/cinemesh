package com.cinemesh.core.crypto

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CertificateTest {

    private val nowMs = 1_760_000_000_000L // fixed, so validity assertions are exact
    private val identity = JvmIdentityKey.generate()

    @Test
    fun `a certificate parses, carries the identity key, and verifies against it`() {
        val certificate = SelfSignedCertificate.create(identity, "Mira's Pixel", nowMs = nowMs)

        assertEquals(3, certificate.version)
        assertTrue(certificate.subjectX500Principal.name.contains("CN=Mira's Pixel"))
        assertEquals(identity.keyPairForTls().public, certificate.publicKey)
        // Signed by our own key: this throws if the DER signature block is malformed.
        certificate.verify(identity.keyPairForTls().public)
    }

    @Test
    fun `validity starts in the past and ends per the contract lifetime`() {
        val certificate = SelfSignedCertificate.create(identity, "phone", validityDays = 730, nowMs = nowMs)
        assertTrue(certificate.notBefore.time < nowMs, "an hour of clock skew is allowed for")
        val expectedEnd = nowMs + 730L * 86_400_000L
        assertTrue(kotlin.math.abs(certificate.notAfter.time - expectedEnd) < 2_000, "notAfter was ${certificate.notAfter.time}")
        certificate.checkValidity(java.util.Date(nowMs))
    }

    @Test
    fun `re-issuing keeps the pin, because the key is what is pinned`() {
        val first = TlsIdentity.create(identity, "phone-a", nowMs = nowMs)
        val later = TlsIdentity.create(identity, "phone-a", nowMs = nowMs + 86_400_000L)
        assertTrue(!first.certificateDer.contentEquals(later.certificateDer), "a re-issue is a different certificate")
        assertTrue(first.pin.contentEquals(later.pin), "the same key must pin to the same value")
        assertTrue(first.pin.contentEquals(SpkiPin.of(first.certificate.publicKey.encoded)))
    }

    @Test
    fun `different identities pin differently`() {
        val a = TlsIdentity.create(JvmIdentityKey.generate(), "a")
        val b = TlsIdentity.create(JvmIdentityKey.generate(), "b")
        assertTrue(!a.pin.contentEquals(b.pin))
    }

    @Test
    fun `a stored certificate can be read back with its key`() {
        val original = TlsIdentity.create(identity, "phone")
        val restored = TlsIdentity.of(original.certificateDer, identity.keyPairForTls().private)
        assertTrue(restored.pin.contentEquals(original.pin))
        assertEquals(original.certificate.subjectX500Principal, restored.certificate.subjectX500Principal)
    }

    @Test
    fun `a pin of the wrong size is refused rather than silently accepted`() {
        assertFailsWith<IllegalArgumentException> { PinnedTls.clientContext(ByteArray(31)) }
        assertFailsWith<IllegalArgumentException> { PinnedTls.clientContext(ByteArray(33)) }
    }
}

/**
 * End-to-end TLS: two contexts in one JVM, a real socket between them, and the pin doing the work
 * that a certificate authority would otherwise do.
 */
class TlsHandshakeTest {

    private val server = TlsIdentity.create(JvmIdentityKey.generate(), "cinemesh-server")

    @Test
    fun `a pinned client completes a handshake and exchanges bytes both ways`() {
        val reply = withServer { port -> exchange(server.pin, port, "ping") }
        assertEquals("pong:ping", reply)
    }

    @Test
    fun `TLS 1_3 is what gets negotiated`() {
        var protocol = ""
        withServer { port ->
            val socket = PinnedTls.clientContext(server.pin)
                .socketFactory.createSocket("127.0.0.1", port) as SSLSocket
            socket.use {
                it.soTimeout = 10_000
                it.startHandshake()
                protocol = it.session.protocol
                it.outputStream.write("ping".toByteArray())
                it.outputStream.flush()
                it.inputStream.readNBytes(9)
            }
        }
        assertTrue(protocol.startsWith("TLSv1.3"), "negotiated $protocol")
    }

    @Test
    fun `a client holding someone else's pin refuses the connection`() {
        val stranger = TlsIdentity.create(JvmIdentityKey.generate(), "not-the-server")
        val failure = runCatching { withServer { port -> exchange(stranger.pin, port, "ping") } }.exceptionOrNull()

        assertNotNull(failure, "the handshake must not succeed against the wrong key")
        assertTrue(
            failure is SSLException || failure is IOException,
            "expected a TLS failure, got ${failure::class.qualifiedName}",
        )
    }

    @Test
    fun `a client pinned to one peer refuses to talk to another`() {
        // Two servers with different identities: the shape of every per-peer control channel.
        val bob = TlsIdentity.create(JvmIdentityKey.generate(), "bob")
        val carol = TlsIdentity.create(JvmIdentityKey.generate(), "carol")

        // Holding Bob's pin, talking to Bob, works.
        assertEquals("pong:peer", withServerFor(bob) { port -> exchange(bob.pin, port, "peer") })

        // Holding Carol's pin, talking to Bob, does not.
        val failure = runCatching { withServerFor(bob) { port -> exchange(carol.pin, port, "peer") } }
            .exceptionOrNull()
        assertNotNull(failure, "a pin for the wrong peer must fail")
    }

    private companion object {
        const val PAYLOAD_BYTES = 4
    }

    private fun exchange(pin: ByteArray, port: Int, message: String): String {
        val socket = PinnedTls.clientContext(pin)
            .socketFactory.createSocket("127.0.0.1", port) as SSLSocket
        socket.use {
            it.soTimeout = 10_000
            it.startHandshake()
            it.outputStream.write(message.toByteArray())
            it.outputStream.flush()
            val buffer = ByteArray(32)
            val read = it.inputStream.read(buffer)
            assertTrue(read > 0, "the server said nothing")
            return String(buffer, 0, read)
        }
    }

    private fun <T> withServer(block: (Int) -> T): T = withServerFor(server, block)

    /**
     * Runs a one-connection TLS echo server on an ephemeral port and returns whatever [block]
     * does with it. A server-side [IOException] is expected when the client aborts a handshake on
     * purpose, so it is not allowed to mask the client's own assertion.
     */
    private fun <T> withServerFor(host: TlsIdentity, block: (Int) -> T): T {
        val serverSocket = host.serverContext().serverSocketFactory
            .createServerSocket(0) as SSLServerSocket
        serverSocket.soTimeout = 10_000
        val port = serverSocket.localPort
        val serverFailure = AtomicReference<Throwable?>(null)

        val worker = thread(isDaemon = true, name = "tls-test-server") {
            try {
                serverSocket.use { listener ->
                    (listener.accept() as SSLSocket).use { socket ->
                        socket.soTimeout = 10_000
                        socket.startHandshake()
                        val payload = socket.inputStream.readNBytes(PAYLOAD_BYTES)
                        socket.outputStream.write("pong:".toByteArray() + payload)
                        socket.outputStream.flush()
                    }
                }
            } catch (failure: Throwable) {
                serverFailure.set(failure)
            }
        }

        try {
            return block(port)
        } finally {
            worker.join(10_000)
            val reported = serverFailure.get()
            if (reported != null && reported !is IOException) throw reported
        }
    }
}
