package com.cinemesh.core.discovery

import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.crypto.PinVerifier
import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.NoticeCode
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLSocket

/**
 * The reachability probe of `docs/03` section 1.4: a short TLS handshake that sends no application
 * data.
 *
 * TLS rather than a bare TCP connect because a captive portal, a printer's web page and a
 * half-open socket all accept a TCP connection; only a completed TLS 1.3 handshake with a CineMesh
 * certificate says the peer is really there. It also hands back the pin for free, so "Ready" can mean
 * *verified reachable* rather than merely *something answered*.
 */
class TlsProbe(
    private val timeoutMs: Int = Cinemesh.PROBE_TIMEOUT_MS.toInt(),
) {

    /**
     * Connects, records the pin, and closes. A refused connection and a dead address are reported
     * apart on purpose: that difference is the strongest AP-isolation signal there is (a refused
     * port means the host is reachable with nothing listening; a timeout means the link dropped it).
     */
    fun probe(host: String, port: Int = Cinemesh.CONTROL_PORT): ProbeResult {
        var observed: ByteArray? = null
        val context = PinnedTls.trustOnFirstUseContext { observed = it }
        var socket: SSLSocket? = null
        return try {
            socket = (context.socketFactory.createSocket() as SSLSocket).apply {
                soTimeout = timeoutMs
                useClientMode = true
                enabledProtocols = arrayOf(PROTOCOL)
                connect(InetSocketAddress(host, port), timeoutMs)
                startHandshake()
            }
            val pin = observed
            if (pin == null) {
                ProbeResult.Failed("the peer completed a handshake with no certificate")
            } else {
                ProbeResult.Reachable(pin)
            }
        } catch (refused: java.net.ConnectException) {
            ProbeResult.Refused
        } catch (refused: java.net.NoRouteToHostException) {
            ProbeResult.Refused
        } catch (timeout: SocketTimeoutException) {
            ProbeResult.TimedOut
        } catch (unknown: UnknownHostException) {
            ProbeResult.Failed("no address for $host")
        } catch (failure: Exception) {
            // A TLS that fails after TCP succeeded still proves a listener; treat it as present but
            // unidentified rather than as absent.
            ProbeResult.Failed(failure::class.java.simpleName + ": " + (failure.message ?: ""))
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** The probe result read against an expected identity: [pinned] is what the ticket or `Hello` said. */
    fun judge(result: ProbeResult, expectedPin: ByteArray?): ProbeJudgement = when (result) {
        is ProbeResult.Reachable -> when {
            expectedPin == null ->
                ProbeJudgement.ReachableUntrusted(result.pin)

            PinVerifier(expectedPin).matches(result.pin) ->
                ProbeJudgement.Ready(result.pin)

            else ->
                ProbeJudgement.PinMismatch(result.pin)
        }

        is ProbeResult.Refused -> ProbeJudgement.NothingListening
        is ProbeResult.TimedOut -> ProbeJudgement.Dropped
        is ProbeResult.Failed -> ProbeJudgement.Unidentified(result.detail)
    }

    private companion object {
        const val PROTOCOL = "TLSv1.3"
    }
}

/** What the probe saw, before any comparison. */
sealed interface ProbeResult {

    /** A TLS 1.3 handshake completed; [pin] is the leaf's SPKI digest. */
    data class Reachable(val pin: ByteArray) : ProbeResult

    /** The host answered and nothing is listening on that port. */
    data object Refused : ProbeResult

    /** The address gave nothing at all: the isolation signature. */
    data object TimedOut : ProbeResult

    /** TCP or TLS failed in a way that identifies nothing. */
    data class Failed(val detail: String) : ProbeResult
}

/** What the probe means for presence. Every case is a row the user can see. */
sealed interface ProbeJudgement {

    /** Pin verified: the entry point of `Ready`. */
    data class Ready(val pin: ByteArray) : ProbeJudgement

    /** Present, responsive, but not a device we trust: an unknown identity or a new key. */
    data class ReachableUntrusted(val pin: ByteArray) : ProbeJudgement

    /** The identity answered with a key that is not the one we pinned: refused, never `Ready`. */
    data class PinMismatch(val pin: ByteArray) : ProbeJudgement

    /** Host up, no listener: that phone has no group started. */
    data object NothingListening : ProbeJudgement

    /** Nothing answered: AP isolation, wrong network, or a sleeping phone. */
    data object Dropped : ProbeJudgement

    data class Unidentified(val detail: String) : ProbeJudgement
}

/**
 * The signals one browse can gather, and what they add up to (`docs/03` section 2).
 *
 * No public Android API reports client isolation, so it is inferred and then said out loud. The one
 * control that makes the rest diagnosable is seeing *our own* advertisement: it separates "our
 * multicast is blocked" from "the access point drops frames between clients", which have different
 * fixes and only one of which a hotspot can solve.
 */
data class DiscoverySignals(
    val wifiUp: Boolean = true,
    val localNetworkDenied: Boolean = false,
    val ownInstanceSeen: Boolean = false,
    val peersFound: Int = 0,
    val secondsBrowsing: Long = 0L,
    val typedAddressOutcome: TypedOutcome = TypedOutcome.NONE,
) {

    companion object {
        /** How long a browse may return nothing before it is worth diagnosing (`docs/03` section 2). */
        const val SILENCE_BEFORE_DIAGNOSIS_S = 8L
    }
}

/** What a manually typed `ip:port` did. Its two failures mean opposite things. */
enum class TypedOutcome { NONE, CONNECTED, REFUSED, TIMED_OUT }

/** The diagnosis, with the sentence and the next step `R8` requires of every failure. */
sealed interface IsolationDiagnosis {

    /** Nothing to say: peers are visible, or the browse is still young. */
    data object Undetermined : IsolationDiagnosis

    data object Healthy : IsolationDiagnosis

    /** The runtime grant is missing: nothing binds, dials or discovers. */
    data object LocalNetworkDenied : IsolationDiagnosis

    /** Wi-Fi is off or has no lease. */
    data object NetworkDown : IsolationDiagnosis

    /** Our own advertisement is missing: multicast blocked, lock not held, or a hostile portal. */
    data object MulticastBlocked : IsolationDiagnosis

    /** Our advertisement is visible and nothing else is: isolation, or nobody else has started. */
    data object RouterIsolation : IsolationDiagnosis

    /** A typed address was refused: the phone is reachable and has no group. */
    data object HostReachableNoGroup : IsolationDiagnosis

    /** A typed address timed out: the link drops unicast between clients. */
    data object HostUnreachable : IsolationDiagnosis

    companion object {

        /**
         * Reads the signals in the order of the table in `docs/03` section 2. Order matters: a
         * denied permission is not isolation, and "our own instance is missing" rules out every
         * conclusion that needs a working receive path.
         */
        fun of(signals: DiscoverySignals): IsolationDiagnosis = when {
            signals.localNetworkDenied -> LocalNetworkDenied
            !signals.wifiUp -> NetworkDown
            signals.peersFound > 0 -> Healthy
            signals.typedAddressOutcome == TypedOutcome.REFUSED -> HostReachableNoGroup
            signals.typedAddressOutcome == TypedOutcome.TIMED_OUT -> HostUnreachable
            signals.secondsBrowsing < DiscoverySignals.SILENCE_BEFORE_DIAGNOSIS_S -> Undetermined
            !signals.ownInstanceSeen -> MulticastBlocked
            else -> RouterIsolation
        }
    }

    /** The notice a screen renders, or `NONE` when there is nothing to report. */
    val notice: NoticeCode
        get() = when (this) {
            Undetermined, Healthy -> NoticeCode.NONE
            LocalNetworkDenied -> NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK
            NetworkDown -> NoticeCode.NETWORK_LOST
            MulticastBlocked, RouterIsolation, HostUnreachable -> NoticeCode.ROUTER_ISOLATION
            HostReachableNoGroup -> NoticeCode.NONE
        }

    /** The button beside the sentence. A notice without one is a bug (`R8`). */
    val hint: ActionHint
        get() = when (this) {
            Undetermined, Healthy, HostReachableNoGroup -> ActionHint.NONE
            LocalNetworkDenied -> ActionHint.OPEN_SETTINGS
            NetworkDown, MulticastBlocked, RouterIsolation, HostUnreachable -> ActionHint.OPEN_DEVICES
        }

    /** Shown under the peer list while the diagnosis holds. Never a spinner, never silence. */
    val sentence: String
        get() = when (this) {
            Undetermined, Healthy -> ""
            LocalNetworkDenied -> "Allow local network access to use CineMesh."
            NetworkDown -> "You are not on a Wi-Fi network."
            MulticastBlocked ->
                "This network hides the other phones. Check that CineMesh is open on them, then try a hotspot."

            RouterIsolation ->
                "Your router blocks phones from seeing each other. Try a hotspot."

            HostReachableNoGroup -> "That phone is reachable, but it has not started a group."
            HostUnreachable -> "That address is not answering. The network may block phones from reaching each other."
        }
}

/** Parsing a manually typed `ip:port`, with the contract's bracketed IPv6 form (`docs/02` 10.5). */
object ManualAddress {

    sealed interface Parsed {

        data class Ok(val host: String, val port: Int) : Parsed

        data class Rejected(val reason: String) : Parsed
    }

    /**
     * Accepts `1.2.3.4:47800` and `[fe80::1c2b%wlan0]:47800`. A port other than the control port is
     * refused with an explanation rather than left to time out: the app has exactly one control
     * port, and a typo in it should not cost five seconds.
     */
    fun parse(text: String): Parsed {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Parsed.Rejected("Type the address shown on the other phone.")

        val host: String
        val portText: String
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return Parsed.Rejected("An IPv6 address needs closing brackets.")
            host = trimmed.substring(1, close)
            val rest = trimmed.substring(close + 1)
            if (!rest.startsWith(":")) return Parsed.Rejected("Add the port after the address, like :47800.")
            portText = rest.substring(1)
        } else {
            val colon = trimmed.lastIndexOf(':')
            if (colon <= 0) return Parsed.Rejected("Add the port, like 192.168.1.44:47800.")
            host = trimmed.substring(0, colon)
            portText = trimmed.substring(colon + 1)
        }

        val port = portText.toIntOrNull() ?: return Parsed.Rejected("The port must be a number.")
        if (port != Cinemesh.CONTROL_PORT) {
            return Parsed.Rejected("CineMesh always uses port ${Cinemesh.CONTROL_PORT}.")
        }
        rejectHost(host)?.let { return Parsed.Rejected(it) }
        return Parsed.Ok(host, port)
    }

    /**
     * The typing rule for the join card: a bare host, or a host carrying either port the app listens
     * on.
     *
     * The join leg sits on [Cinemesh.PAIRING_PORT] rather than the control port (ADR-0015), so
     * somebody copying an address off another phone may paste either number, or neither. Both are
     * accepted and only the host is kept: the joiner dials the leg it knows about.
     */
    fun forJoin(text: String): Parsed {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Parsed.Rejected("Type the address shown on the other phone.")

        val host: String
        val portText: String?
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return Parsed.Rejected("An IPv6 address needs closing brackets.")
            host = trimmed.substring(1, close)
            val rest = trimmed.substring(close + 1)
            portText = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return Parsed.Rejected("Add the port after the address, like :${Cinemesh.PAIRING_PORT}.")
            }
        } else if (trimmed.count { it == ':' } == 1) {
            val colon = trimmed.lastIndexOf(':')
            host = trimmed.substring(0, colon)
            portText = trimmed.substring(colon + 1)
        } else {
            // No colon at all, or enough of them to be an unbracketed IPv6 address: take it whole.
            host = trimmed
            portText = null
        }

        if (portText != null) {
            val port = portText.toIntOrNull() ?: return Parsed.Rejected("The port must be a number.")
            if (port != Cinemesh.PAIRING_PORT && port != Cinemesh.CONTROL_PORT) {
                return Parsed.Rejected(
                    "CineMesh uses port ${Cinemesh.CONTROL_PORT} or ${Cinemesh.PAIRING_PORT}.",
                )
            }
        }
        rejectHost(host)?.let { return Parsed.Rejected(it) }
        return Parsed.Ok(host, portText?.toIntOrNull() ?: Cinemesh.PAIRING_PORT)
    }

    /** Why this host cannot be typed, or null when it is worth dialling. Shared by both parsers. */
    private fun rejectHost(host: String): String? = when {
        host.isEmpty() -> "Type the address shown on the other phone."
        host == "127.0.0.1" || host == "::1" || host == "localhost" ->
            "That is this phone. Type the other phone's address."

        // Link-local needs a zone to mean anything; a bare one is dead weight (contract 10.5).
        (host.startsWith("fe80:") || host.startsWith("FE80:")) && !host.contains('%') ->
            "A link-local address needs a zone, like %wlan0."

        else -> null
    }

    /** The bracketed spelling used inside `PeerInfo.addresses`. */
    fun format(host: String, port: Int = Cinemesh.CONTROL_PORT): String =
        if (host.contains(':')) "[$host]:$port" else "$host:$port"
}
