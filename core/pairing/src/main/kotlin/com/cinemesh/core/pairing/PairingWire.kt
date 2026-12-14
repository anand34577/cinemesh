package com.cinemesh.core.pairing

import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.proto.Codec
import com.cinemesh.core.proto.Envelope
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.asWire
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The four-message join exchange, carried over a plain TLS socket rather than the control channel's
 * WebSocket.
 *
 * A joining phone has no trusted peer to speak WebSocket *with*: the handshake that would prove
 * identity is exactly the one being attempted. So the join leg is TLS with the ticket's pin
 * (or nothing to verify yet, in code mode), and each message is one length-prefixed `Envelope`.
 *
 * Nothing here decides anything; every branch is [JoinHost]'s or [JoinJoiner]'s. This file is the
 * wire, and being able to run it over loopback in a test is the point: the signature checks,
 * the ticketing and the refusals are all exercised without a second phone.
 */
object PairingWire {

    /**
     * 32 bytes of `sint64` stamp, 2 of frame length, and the envelope. The separate length prefix
     * is what keeps a hostile sender from declaring a frame the reader cannot allocate: the check
     * happens before the array exists, which is the same rule the control channel follows.
     */
    fun write(output: DataOutputStream, envelope: Envelope) {
        val bytes = Codec.encode(envelope)
        require(bytes.size <= Cinemesh.MAX_CONTROL_FRAME_BYTES) {
            "a join frame of ${bytes.size} bytes exceeds ${Cinemesh.MAX_CONTROL_FRAME_BYTES}"
        }
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun read(input: DataInputStream): Envelope {
        val length = input.readInt()
        if (length < 0 || length > Cinemesh.MAX_CONTROL_FRAME_BYTES) {
            throw IOException("a join frame declared $length bytes, over the $Cinemesh.MAX_CONTROL_FRAME_BYTES limit")
        }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return Codec.decode(bytes)
    }
}

/** What a host's side of one exchange ended in. */
sealed interface HostJoinResult {

    data class Admitted(val peer: PeerRecord, val sas: String) : HostJoinResult

    data class Declined(val reason: ReasonCode, val detail: String) : HostJoinResult
}

/**
 * What the host's human answered.
 *
 * [NO_ANSWER] is its own answer on purpose. A window that closed with nobody in front of the phone
 * is not a refusal, and reporting it as one told the joining phone "the host declined the join"
 * when in fact nobody had declined anything — a sentence that sends people looking for a
 * disagreement that never happened.
 */
enum class HostApproval { APPROVE, DECLINE, NO_ANSWER }

/**
 * Serves one join attempt on an accepted socket.
 *
 * [approve] is the human decision: the host screen shows the name, the address and the six digits,
 * and the tap that follows is what admits a phone. A code never authorises on its own (`docs/03`
 * section 4.3), which is why the callback exists rather than an automatic yes.
 */
class HostPairingExchange(
    private val host: JoinHost,
    private val nowEpochMs: () -> Long,
    private val approve: (PendingJoin) -> HostApproval,
) {

    fun serve(socket: SSLSocket, sourceAddress: String): HostJoinResult {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val greeting = PairingWire.read(input)

        val hello = greeting.body as? EnvelopeBody.JoinHello
            ?: return HostJoinResult.Declined(ReasonCode.PROTOCOL_ERROR, "the first join message was not a JoinHello")

        return when (val greeted = host.greet(hello, sourceAddress, nowEpochMs())) {
            is HostGreeting.Refused -> {
                runCatching { PairingWire.write(output, Envelope(msgId = greeting.msgId, body = EnvelopeBody.Bye(greeted.reason.asWire(), greeted.detail))) }
                HostJoinResult.Declined(greeted.reason, greeted.detail)
            }

            is HostGreeting.Challenged -> {
                PairingWire.write(output, Envelope(msgId = greeting.msgId, body = greeted.challenge))
                val proof = PairingWire.read(input).body as? EnvelopeBody.JoinProof
                    ?: return HostJoinResult.Declined(ReasonCode.PROTOCOL_ERROR, "the answer was not a JoinProof")

                val answer = approve(greeted.pending)
                if (answer != HostApproval.APPROVE) {
                    val unanswered = answer == HostApproval.NO_ANSWER
                    val declined = host.refuseByUser(greeted.pending, nowEpochMs(), unanswered)
                    PairingWire.write(output, Envelope(body = declined.decision))
                    return HostJoinResult.Declined(
                        declined.reason,
                        if (unanswered) "nobody answered on the host" else "declined on the host",
                    )
                }

                when (val verdict = host.verifyProof(greeted.pending, proof, nowEpochMs())) {
                    is HostVerdict.Declined -> {
                        PairingWire.write(output, Envelope(body = verdict.decision))
                        HostJoinResult.Declined(verdict.reason, "the proof did not verify")
                    }

                    is HostVerdict.Approved -> {
                        // Commit first, then tell the joiner (docs/03 section 5.3): a join that dies
                        // between the two leaves one side trusting, and the refusing phone wins.
                        PairingWire.write(output, Envelope(body = verdict.decision))
                        HostJoinResult.Admitted(verdict.peer, verdict.sas)
                    }
                }
            }
        }
    }
}

/** What the joining phone ended in. */
sealed interface JoinerJoinResult {

    data class Joined(val peer: PeerRecord, val sas: String) : JoinerJoinResult

    data class Refused(val failure: JoinFailure) : JoinerJoinResult
}

/**
 * Dials a host and runs the join from the joiner's side.
 *
 * The TLS layer is given the ticket's pin in QR mode, so a host at the wrong address is refused
 * *before* `JoinHello` is sent and the secret never leaves the phone. In code mode there is nothing
 * to pin, and the human comparison of the six digits is what carries the security — which is why
 * that path is documented as the weaker one.
 */
class JoinerPairingExchange(
    private val joiner: JoinJoiner,
    private val credential: JoinCredential,
    private val tls: SSLSocketFactory,
    private val nowEpochMs: () -> Long,
    /**
     * Called with the six digits the moment they are computed, which is *before* the decision
     * arrives. Both phones show the same number at the same time, so the comparison in contract
     * section 5.1 happens while the host is still deciding, not after both sides have committed.
     */
    private val onSas: (String) -> Unit = {},
    private val timeoutMs: Int = Cinemesh.HANDSHAKE_TIMEOUT_MS.toInt(),
) {

    fun run(host: String, port: Int = Cinemesh.CONTROL_PORT): JoinerJoinResult {
        var socket: SSLSocket? = null
        return try {
            socket = (tls.createSocket() as SSLSocket).apply {
                soTimeout = timeoutMs
                useClientMode = true
                enabledProtocols = arrayOf("TLSv1.3")
                connect(InetSocketAddress(host, port), Cinemesh.CONNECT_TIMEOUT_MS.toInt())
                startHandshake()
            }
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            val hello = joiner.hello()
            PairingWire.write(output, Envelope(body = hello))

            val answer = PairingWire.read(input)
            when (val body = answer.body) {
                is EnvelopeBody.Bye -> JoinerJoinResult.Refused(JoinFailure.of(body.reason.value, body.detail))
                is EnvelopeBody.JoinChallenge -> {
                    when (val challenge = joiner.accept(body)) {
                        is ChallengeVerdict.Refused -> JoinerJoinResult.Refused(challenge.failure)
                        is ChallengeVerdict.Accepted -> {
                            onSas(challenge.expectedSas)
                            PairingWire.write(output, Envelope(msgId = answer.msgId, body = challenge.proof))
                            // The next read waits for a human on the host, not for a handshake: the
                            // approval window, plus a margin for the decision to cross the link.
                            socket.soTimeout = (Cinemesh.PAIRING_APPROVAL_TIMEOUT_MS + 5_000L).toInt()
                            val decision = PairingWire.read(input)
                            when (val outcome = joiner.finish(decision.body as EnvelopeBody.JoinDecision, nowEpochMs())) {
                                is JoinOutcome.Joined -> JoinerJoinResult.Joined(outcome.peer, outcome.sas)
                                is JoinOutcome.Refused -> JoinerJoinResult.Refused(outcome.failure)
                            }
                        }
                    }
                }

                else -> JoinerJoinResult.Refused(
                    JoinFailure.of(ReasonCode.PROTOCOL_ERROR, "the host answered with a ${answer.body.tag}"),
                )
            }
        } catch (failure: IOException) {
            JoinerJoinResult.Refused(
                JoinFailure(ReasonCode.SOURCE_OFFLINE, NoticeCode.SOURCE_LEFT, ActionHint.RETRY, failure.describe()),
            )
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun IOException.describe(): String =
        message ?: this::class.java.simpleName
}
