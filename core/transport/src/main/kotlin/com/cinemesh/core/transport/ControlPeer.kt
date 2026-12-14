package com.cinemesh.core.transport

import com.cinemesh.core.crypto.IdentitySignatures
import com.cinemesh.core.crypto.IdentityKey
import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.crypto.Transcripts
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.proto.Capabilities
import com.cinemesh.core.proto.Codec
import com.cinemesh.core.proto.Envelope
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.asWire
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** This phone, as the handshake needs it. */
data class SelfIdentity(
    val deviceId: DeviceId,
    val displayName: String,
    val key: IdentityKey,
    val tls: TlsIdentity,
    val caps: Capabilities = Capabilities(),
)

/**
 * A peer we already trust. Everything needed to verify them is here and nothing else: the pin they
 * must present, and the key their hello must be signed with.
 */
data class TrustedPeer(
    val deviceId: DeviceId,
    val displayName: String,
    val identityPublicKey: ByteArray,
    val tlsPin: ByteArray,
    val caps: Capabilities = Capabilities(),
)

/**
 * One live control channel to one peer (contract sections 2 and 4.1).
 *
 * Frames arrive on a reader thread and land in a queue, so a caller that stops reading can never
 * wedge the socket, and a wedged peer can never stall another peer — each gets its own of these.
 * WebSocket pings are answered inside that thread; envelope-level `Ping`/`Pong` are ordinary
 * messages and travel to the caller, because they carry the clock samples.
 */
class ControlPeer internal constructor(
    val peer: TrustedPeer,
    private val socket: SSLSocket,
    private val connection: WsConnection,
    private val clockNanos: () -> Long,
) : Closeable {

    /**
     * The address this link is actually on, as the socket knows it.
     *
     * The media server lives on the same phone as this channel, so serving from here is what makes
     * a stream URL correct even when the trust record's last-known address is stale or absent.
     */
    val remoteHost: String? = socket.inetAddress?.hostAddress

    private val writeLock = Any()
    private val inbox = LinkedBlockingQueue<Envelope>()

    @Volatile
    private var closed = false

    private var reader: Thread? = null

    val isClosed: Boolean get() = closed

    internal fun startReader() {
        reader = thread(isDaemon = true, name = "cinemesh-peer-${peer.deviceId.value.take(6)}") {
            try {
                while (!closed) {
                    when (val frame = connection.readFrame()) {
                        is WsFrame.Binary -> {
                            val envelope = runCatching { Codec.decode(frame.payload) }.getOrNull()
                            // A frame we cannot parse is one peer's bug; it must not kill the channel
                            // for every other message behind it.
                            if (envelope != null) inbox.put(envelope)
                        }
                        is WsFrame.Ping -> synchronized(writeLock) { connection.writePong(frame.payload) }
                        is WsFrame.Pong -> Unit
                        is WsFrame.Close -> break
                    }
                }
            } catch (closedByPeer: Exception) {
                // Normal on a phone: the peer went out of range, or the app was killed.
            } finally {
                closed = true
            }
        }
    }

    fun send(body: EnvelopeBody, replyTo: String = ""): String {
        check(!closed) { "the control channel to ${peer.deviceId} is closed" }
        val envelope = Envelope(
            msgId = UUID.randomUUID().toString(),
            replyTo = replyTo,
            sentMonoNs = clockNanos(),
            body = body,
        )
        val bytes = Codec.encode(envelope)
        synchronized(writeLock) { connection.writeBinary(bytes) }
        return envelope.msgId
    }

    /** Next inbound message, or null if nothing arrived inside [timeoutMs]. */
    fun receive(timeoutMs: Long = Cinemesh.PEER_TIMEOUT_MS): Envelope? =
        inbox.poll(timeoutMs, TimeUnit.MILLISECONDS)

    override fun close() {
        if (closed) return
        closed = true
        runCatching { synchronized(writeLock) { connection.writeClose(WsClose.NORMAL, "bye") } }
        runCatching { socket.close() }
        reader?.interrupt()
    }
}

class ControlHandshakeException(message: String) : Exception(message)

/**
 * The mutual hello: a WebSocket upgrade over pinned TLS, then one signed message each way.
 *
 * Both sides sign the *same* transcript bytes with their identity keys, so each proves it holds
 * the key behind the `deviceId` it claims (contract 10.1). The TLS pin proves the certificate;
 * the signature proves the device. Neither alone is enough, which is why both are checked.
 */
object ControlHandshake {

    fun dial(
        host: String,
        port: Int,
        self: SelfIdentity,
        peer: TrustedPeer,
        timeoutMs: Long = Cinemesh.CONNECT_TIMEOUT_MS,
        clockNanos: () -> Long = System::nanoTime,
    ): ControlPeer {
        val socket = PinnedTls.clientContext(peer.tlsPin).socketFactory.createSocket() as SSLSocket
        try {
            socket.connect(InetSocketAddress(host, port), timeoutMs.toInt())
            socket.soTimeout = timeoutMs.toInt()
            socket.startHandshake()

            val connection = upgradeAsClient(socket, host, port)

            val transcript = transcriptFor(self, peer)
            connection.writeBinary(
                Codec.encode(
                    Envelope(
                        msgId = UUID.randomUUID().toString(),
                        sentMonoNs = clockNanos(),
                        body = EnvelopeBody.Hello(
                            deviceId = self.deviceId.value,
                            tlsSpkiSha256 = self.tls.pin,
                            displayName = self.displayName,
                            protoMin = Cinemesh.PROTOCOL_MIN,
                            protoMax = Cinemesh.PROTOCOL_MAX,
                            caps = self.caps,
                            identitySig = self.key.sign(transcript),
                        ),
                    ),
                ),
            )

            val reply = when (val frame = connection.readFrame()) {
                is WsFrame.Binary -> Codec.decode(frame.payload)
                is WsFrame.Close -> throw ControlHandshakeException(
                    "the peer refused the handshake: ${frame.code} ${frame.reason}",
                )
                else -> throw ControlHandshakeException("expected a hello reply, received another frame")
            }

            val ack = when (val body = reply.body) {
                is EnvelopeBody.HelloAck -> body.also { verifyAck(it, peer, transcript, reply.protocol) }
                is EnvelopeBody.Bye -> throw ControlHandshakeException("the peer said goodbye: ${body.reason}")
                else -> throw ControlHandshakeException("expected HelloAck, received ${body::class.simpleName}")
            }

            // The ack is where the other phone names itself. That signed claim beats whatever this
            // phone had stored: a join by code carries no ticket, so the host's name is unknown until
            // it answers on an authenticated channel.
            val named = ack.displayName.takeIf { it.isNotBlank() }
                ?.let { peer.copy(displayName = it) }
                ?: peer
            return ControlPeer(named, socket, connection, clockNanos).also { it.startReader() }
        } catch (failure: Exception) {
            runCatching { socket.close() }
            throw failure
        }
    }

    /** Completes the listener half of the handshake on an already accepted socket. */
    fun accept(
        socket: SSLSocket,
        self: SelfIdentity,
        trust: (DeviceId) -> TrustedPeer?,
        timeoutMs: Long = Cinemesh.HANDSHAKE_TIMEOUT_MS,
        clockNanos: () -> Long = System::nanoTime,
    ): ControlPeer {
        socket.soTimeout = timeoutMs.toInt()
        socket.startHandshake()

        val connection = upgradeAsServer(socket)

        val helloEnvelope = when (val frame = connection.readFrame()) {
            is WsFrame.Binary -> Codec.decode(frame.payload)
            is WsFrame.Close -> throw ControlHandshakeException("the peer closed before saying hello")
            else -> throw ControlHandshakeException("expected Hello, received another frame")
        }
        val hello = helloEnvelope.body as? EnvelopeBody.Hello
            ?: throw ControlHandshakeException("expected Hello, received ${helloEnvelope.body::class.simpleName}")

        val claimedId = runCatching { DeviceId.parse(hello.deviceId) }.getOrNull()
            ?: return refuse(connection, socket, ReasonCode.NOT_TRUSTED, "malformed device id")

        val peer = trust(claimedId)
            ?: return refuse(connection, socket, ReasonCode.NOT_TRUSTED, "this device is not approved")

        if (!hello.tlsSpkiSha256.contentEquals(peer.tlsPin)) {
            return refuse(connection, socket, ReasonCode.NOT_TRUSTED, "the pin does not match the trusted record")
        }
        if (hello.protoMin > Cinemesh.PROTOCOL_MAX || hello.protoMax < Cinemesh.PROTOCOL_MIN) {
            return refuse(connection, socket, ReasonCode.VERSION_UNSUPPORTED, "no protocol version in common")
        }

        val transcript = transcriptFor(self, peer, initiatorId = claimedId.value, initiatorPin = peer.tlsPin)
        if (!IdentitySignatures.verify(peer.identityPublicKey, transcript, hello.identitySig)) {
            return refuse(connection, socket, ReasonCode.NOT_TRUSTED, "the hello signature does not verify")
        }

        connection.writeBinary(
            Codec.encode(
                Envelope(
                    msgId = UUID.randomUUID().toString(),
                    sentMonoNs = clockNanos(),
                    body = EnvelopeBody.HelloAck(
                        proto = Cinemesh.PROTOCOL_VERSION,
                        deviceId = self.deviceId.value,
                        tlsSpkiSha256 = self.tls.pin,
                        displayName = self.displayName,
                        caps = self.caps,
                        identitySig = self.key.sign(transcript),
                    ),
                ),
            ),
        )

        val trusted = peer.copy(displayName = hello.displayName.ifBlank { peer.displayName }, caps = hello.caps)
        return ControlPeer(trusted, socket, connection, clockNanos).also { it.startReader() }
    }

    /**
     * The transcript is built from the *dialer's* point of view, which is why the initiator side is
     * passed explicitly when the listener builds it: both peers must arrive at identical bytes or
     * every signature fails.
     */
    private fun transcriptFor(
        self: SelfIdentity,
        peer: TrustedPeer,
        initiatorId: String = self.deviceId.value,
        initiatorPin: ByteArray = self.tls.pin,
    ): ByteArray = Transcripts.hello(
        initiatorId = initiatorId,
        responderId = if (initiatorId == self.deviceId.value) peer.deviceId.value else self.deviceId.value,
        initiatorSpki = initiatorPin,
        responderSpki = if (initiatorId == self.deviceId.value) peer.tlsPin else self.tls.pin,
    )

    private fun verifyAck(ack: EnvelopeBody.HelloAck, peer: TrustedPeer, transcript: ByteArray, protocol: Int) {
        if (ack.deviceId != peer.deviceId.value) {
            throw ControlHandshakeException("the peer answered as '${ack.deviceId}', not '${peer.deviceId.value}'")
        }
        if (!ack.tlsSpkiSha256.contentEquals(peer.tlsPin)) {
            throw ControlHandshakeException("the peer's certificate is not the one trusted here")
        }
        if (ack.proto < Cinemesh.PROTOCOL_MIN || ack.proto > Cinemesh.PROTOCOL_MAX) {
            throw ControlHandshakeException("no protocol version in common: peer offered ${ack.proto}")
        }
        if (!IdentitySignatures.verify(peer.identityPublicKey, transcript, ack.identitySig)) {
            throw ControlHandshakeException("the peer's hello signature does not verify")
        }
        if (protocol != Cinemesh.PROTOCOL_VERSION) {
            throw ControlHandshakeException("envelope protocol $protocol is not ${Cinemesh.PROTOCOL_VERSION}")
        }
    }

    private fun refuse(
        connection: WsConnection,
        socket: SSLSocket,
        reason: ReasonCode,
        detail: String,
    ): Nothing {
        runCatching {
            connection.writeBinary(
                Codec.encode(
                    Envelope(
                        msgId = UUID.randomUUID().toString(),
                        body = EnvelopeBody.Bye(reason = reason.asWire(), detail = detail),
                    ),
                ),
            )
            connection.writeClose(WsClose.POLICY_VIOLATION, "refused")
        }
        runCatching { socket.close() }
        throw ControlHandshakeException("refused: $detail")
    }

    private fun upgradeAsClient(socket: SSLSocket, host: String, port: Int): WsConnection {
        val key = WebSocketHandshake.newKey()
        val request = WebSocketHandshake.clientRequest("$host:$port", Cinemesh.CONTROL_PATH, key)
        socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
        socket.outputStream.flush()

        val head = WebSocketHandshake.readHead(socket.inputStream)
        if (!head.startsWith("HTTP/1.1 101")) {
            throw ControlHandshakeException("the peer did not upgrade the control channel")
        }
        if (!head.contains("Sec-WebSocket-Accept: ${WebSocketHandshake.accept(key)}", ignoreCase = true)) {
            throw ControlHandshakeException("the peer's accept key does not match")
        }
        return WsConnection(socket.inputStream, socket.outputStream, maskOutgoing = true)
    }

    private fun upgradeAsServer(socket: SSLSocket): WsConnection {
        val head = WebSocketHandshake.readHead(socket.inputStream)
        val request = WebSocketHandshake.parseClientRequest(head)
            ?: throw ControlHandshakeException("the peer did not send a websocket upgrade")
        if (request.path != Cinemesh.CONTROL_PATH) {
            throw ControlHandshakeException("unknown control path '${request.path}'")
        }
        socket.outputStream.write(WebSocketHandshake.serverResponse(request.key).toByteArray(Charsets.US_ASCII))
        socket.outputStream.flush()
        return WsConnection(socket.inputStream, socket.outputStream, maskOutgoing = false)
    }
}

/**
 * Accepts control connections on the contract port. One `accept` call completes one handshake and
 * returns a live peer, so the caller decides whether to accept on a thread pool or one at a time.
 */
class ControlListener(
    private val self: SelfIdentity,
    private val trust: (DeviceId) -> TrustedPeer?,
    private val port: Int = Cinemesh.CONTROL_PORT,
    private val bindAddress: String = "0.0.0.0",
) : Closeable {

    private var listener: ServerSocket? = null

    fun start(): Int {
        val socket = self.tls.serverContext().serverSocketFactory.createServerSocket() as SSLServerSocket
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bindAddress, port))
        listener = socket
        return socket.localPort
    }

    /** Blocks until a peer connects and completes the handshake. */
    fun accept(timeoutMs: Long = Cinemesh.HANDSHAKE_TIMEOUT_MS): ControlPeer {
        val socket = listener?.accept() as? SSLSocket
            ?: throw ControlHandshakeException("the listener is not started")
        return try {
            ControlHandshake.accept(socket, self, trust, timeoutMs)
        } catch (failure: Exception) {
            runCatching { socket.close() }
            throw failure
        }
    }

    override fun close() {
        runCatching { listener?.close() }
        listener = null
    }
}

/** Convenience for tests and for the JVM harness: a self identity with a fresh key and certificate. */
fun selfIdentityFor(displayName: String, key: JvmIdentityKey = JvmIdentityKey.generate()): SelfIdentity {
    val tls = TlsIdentity.create(key, displayName)
    return SelfIdentity(deviceId = key.deviceId, displayName = displayName, key = key, tls = tls)
}

/** The trust entry that lets [peer] be recognised, derived from its own identity. */
fun trustedPeerFor(peer: SelfIdentity): TrustedPeer = TrustedPeer(
    deviceId = peer.deviceId,
    displayName = peer.displayName,
    identityPublicKey = peer.key.publicKeyEncoded,
    tlsPin = peer.tls.pin,
)
