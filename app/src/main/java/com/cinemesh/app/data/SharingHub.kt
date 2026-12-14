package com.cinemesh.app.data

import android.content.Context
import android.util.Log
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.discovery.DiscoveryTxt
import com.cinemesh.core.discovery.DiscoverySignals
import com.cinemesh.core.discovery.IsolationDiagnosis
import com.cinemesh.core.discovery.ManualAddress
import com.cinemesh.core.discovery.NsdDiscovery
import com.cinemesh.core.discovery.PeerLink
import com.cinemesh.core.discovery.PresenceTracker
import com.cinemesh.core.discovery.DiscoveryCandidate
import com.cinemesh.core.domain.GroupRepository
import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.JoinRequest
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.domain.SharingController
import com.cinemesh.core.domain.SharingState
import com.cinemesh.core.library.CineMeshDatabase
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.domain.InviteLink
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.pairing.HostApproval
import com.cinemesh.core.pairing.HostIdentity
import com.cinemesh.core.pairing.HostJoinResult
import com.cinemesh.core.pairing.HostPairingExchange
import com.cinemesh.core.pairing.JoinCredential
import com.cinemesh.core.pairing.JoinFailure
import com.cinemesh.core.pairing.JoinHost
import com.cinemesh.core.pairing.JoinJoiner
import com.cinemesh.core.pairing.JoinerJoinResult
import com.cinemesh.core.pairing.JoinerPairingExchange
import com.cinemesh.core.pairing.AttemptLimiter
import com.cinemesh.core.pairing.OpenTicket
import com.cinemesh.core.pairing.PairingTicket
import com.cinemesh.core.pairing.PendingJoin
import com.cinemesh.core.pairing.PeerRecord
import com.cinemesh.core.pairing.toInfo
import com.cinemesh.core.pairing.toRecord
import com.cinemesh.core.pairing.TrustStore
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.asWire
import com.cinemesh.core.proto.Capabilities
import com.cinemesh.core.transport.ControlListener
import com.cinemesh.core.transport.ControlPeer
import com.cinemesh.core.transport.SelfIdentity
import com.cinemesh.core.transport.TrustedPeer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import java.io.Closeable
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Everything that makes this phone part of a group: its identity, its trust set, its listeners, its
 * discovery advertisement and the pairing exchanges.
 *
 * One object owns all of it because they share one process, one identity key and one permission
 * story (contract section 2). A phone that is hosting registers an advertisement, answers both the
 * control channel and the join leg, and can admit a device; a phone that joined dials the host and
 * keeps that channel. The mesh is deliberately not dialled from discovery yet: every link here was
 * created by a pairing this app performed, which is the honest state of the build.
 */
class SharingHub(
    context: Context,
    private val identity: IdentityStore.Stored,
    private val peerStore: PeerStore,
    private val groupFile: GroupFile = GroupFile(java.io.File(context.filesDir, "group.txt")),
    private val battery: () -> Int? = { BatteryMeter.read(context) },
    private val database: CineMeshDatabase? = null,
    private val onLibraryChanged: () -> Unit = {},
) : Closeable {

    /**
     * Both halves of peer playback, built here because this is where the sockets are.
     *
     * `null` only when no database was supplied — the pairing tests and the previews construct a hub
     * without a library, and a hub that cannot read a grant table must not pretend it can serve.
     */
    private val streaming: PeerStreaming? = database?.let { db ->
        PeerStreaming(
            database = db,
            resolver = context.contentResolver,
            tls = identity.tls,
            selfDeviceId = identity.deviceId,
            batteryPct = battery,
            onLibraryChanged = onLibraryChanged,
        )
    }

    /**
     * The bytes of one of this phone's own posters, set by whoever owns poster extraction.
     *
     * A `var` rather than a constructor parameter because the poster store is built on top of the
     * library, which is built on top of nothing else; wiring it the other way round would make the
     * hub know about a cache. Null means "no frames on this build", which answers every request
     * with the honest empty reply.
     */
    @Volatile
    var posterSource: ((String) -> ByteArray?)? = null

    /**
     * One poster frame from the phone that owns [mediaId].
     *
     * Null means no answer (the link is down, or the peer ignored it); an empty array means the peer
     * answered that it has no frame. The two are deliberately different to the caller.
     */
    suspend fun requestPoster(owner: DeviceId, mediaId: MediaId): ByteArray? {
        val peer = peerFor(owner) ?: return null
        return streaming?.requestPoster(peer, mediaId, Cinemesh.POSTER_WIDTH_PX)
    }

    /** Asks a peer for one of its titles, and returns what the player needs to open it. */
    suspend fun requestStream(deviceId: DeviceId, mediaId: MediaId, resumeAtMs: Long): StreamTicket? {
        val peer = peerFor(deviceId) ?: return null
        return streaming?.requestStream(peer, mediaId, resumeAtMs)
    }

    /**
     * The owner changed what they share: cut what is no longer shared, then tell the other phone.
     *
     * Order matters. Revoking first means a stream that is already open stops because its token is
     * dead; re-advertising second means the peer's grid is right before the user looks at it. Doing
     * it the other way round leaves a window where the grid says "gone" and the bytes still flow.
     *
     * `changed` is both directions, not only the removals: a title the owner puts back has to be sent
     * again, and the revoke is a no-op for a title that had no stream.
     */
    fun onSharingChanged(changed: Collection<MediaId>) {
        withdrawStreams(changed)
        livePeers().forEach { peer -> runCatching { streaming?.advertise(peer) } }
    }

    /** The owner withdrew titles: their live streams stop now rather than at the next scan. */
    fun withdrawStreams(mediaIds: Collection<MediaId>) {
        streaming?.withdraw(mediaIds)
    }

    /**
     * Another token for a stream already open, called from the media loader's thread.
     *
     * A token lives two minutes and a film does not, so this is the ordinary path; it returns null
     * when the peer refused or the link went, and the player then stops with a sentence instead of
     * retrying forever.
     */
    fun renewStream(deviceId: DeviceId, mediaId: MediaId): String? {
        val peer = peerFor(deviceId) ?: return null
        return streaming?.renewBlocking(peer, mediaId)
    }

    /** What the Devices screen draws. Every field is something this phone can actually prove. */
    data class HubState(
        val hosting: Boolean = false,
        val joined: Boolean = false,
        val groupName: String? = null,
        val selfName: String? = null,
        val ticketText: String? = null,
        val code: String? = null,
        val pendingApproval: PendingJoin? = null,
        /** The digits the joining phone shows while it waits, computed on this phone's side. */
        val joinDigits: String? = null,
        val peers: List<PeerRow> = emptyList(),
        val notice: NoticeCode = NoticeCode.NONE,
        val diagnosis: IsolationDiagnosis = IsolationDiagnosis.Undetermined,
        val lastError: String? = null,
        val selfDeviceId: DeviceId? = null,
        val selfPinShort: String? = null,
    )

    /** One row of the peer list: a device, its state, and the last thing it said. */
    data class PeerRow(
        val deviceId: DeviceId,
        val displayName: String,
        val online: Boolean,
        val trusted: Boolean,
        val link: PeerLink,
        val address: String?,
        val lastSeenMs: Long,
        val batteryPct: Int? = null,
    )

    private val _state = MutableStateFlow(
        HubState(
            selfName = identity.displayName,
            selfDeviceId = identity.deviceId,
            selfPinShort = identity.tls.pin.take(4).joinToString("") { "%02x".format(it) },
        ),
    )
    val state: StateFlow<HubState> = _state.asStateFlow()

    @Volatile
    private var lastPeerSnapshot: String = ""

    /** What was on disk at launch: the id, the role, and the host a member should dial back. */
    private val saved: SavedGroup? = groupFile.read()

    private var groupId: GroupId? = saved?.groupId ?: peerStore.groupIdFrom(peerStore.read())

    private val trust: TrustStore = TrustStore(initial = withoutSelf(peerStore.read())) { written ->
        peerStore.write(trust.all())
        mirrorTrust()
        publish()
        // A new member is only reachable by the others once they trust it too. The admitting phone
        // vouches for it to every live link, and the members converge from there (ADR-0003).
        val trustedNow = trust.trusted().map { it.deviceId.value }.sorted().joinToString(",")
        if (trustedNow != lastTrustedSnapshot) {
            lastTrustedSnapshot = trustedNow
            broadcastPeerList()
        }
    }

    @Volatile
    private var lastTrustedSnapshot: String = ""

    /**
     * Copies the trust set into SQLite, where the queries that act on it live.
     *
     * Pairing owns the decision and the keys; the database owns the questions asked on every tap —
     * may this peer see this title (`GROUP` resolves against `peer_trust`), and may the grid show
     * its catalogue (`v_source` joins the same table). Without this pass both answer no, and a
     * paired phone watches its library stay empty while the other one serves nothing.
     */
    private fun mirrorTrust() {
        val db = database ?: return
        runCatching {
            for (record in trust.all()) {
                db.setPeerTrust(
                    deviceId = record.deviceId.value,
                    displayName = record.displayName,
                    trusted = record.isTrusted,
                    groupId = record.groupId?.value,
                    addressesJson = record.addresses.joinToString(",", "[", "]") { "\"$it\"" },
                )
            }
        }.onFailure { Log.w(TAG, "trust mirror failed: $it") }
        onLibraryChanged()
    }

    private val presence = PresenceTracker()

    /** The last battery each peer reported over its own channel, by device id. */
    private val peerBattery = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val limiter = AttemptLimiter()
    private val selfIdentity = SelfIdentity(
        deviceId = identity.deviceId,
        displayName = identity.displayName,
        key = identity.key,
        tls = identity.tls,
        caps = Capabilities(serveMedia = false, hostRoom = true, batteryPct = BATTERY_UNKNOWN),
    )

    private val discovery = NsdDiscovery(context, ::txtRecord, object : NsdDiscovery.Listener {
        override fun onRegistered() = publish()

        override fun onCandidate(candidate: DiscoveryCandidate) {
            val known = trust.get(candidate.txt.deviceId)
            synchronized(presence) {
                presence.onFound(
                    deviceId = candidate.txt.deviceId,
                    address = candidate.address,
                    displayName = candidate.txt.displayName.ifEmpty { known?.displayName ?: "A phone" },
                    nowMs = System.currentTimeMillis(),
                )
            }
            publish()
        }

        override fun onServiceLost(deviceId: DeviceId) {
            // Advisory only: presence comes from the link, not from a goodbye several stacks never
            // send (docs/03 section 1.2).
            publish()
        }

        override fun onBrowseFailed(detail: String) {
            _state.value = _state.value.copy(lastError = detail, diagnosis = IsolationDiagnosis.of(signals()))
        }

        override fun onRegistrationFailed(detail: String) {
            _state.value = _state.value.copy(lastError = detail)
        }
    })

    private var controlListener: ControlListener? = null
    private var pairingListener: SSLServerSocket? = null

    /**
     * One authenticated control link per peer: the mesh of ADR-0003.
     *
     * A group of four is four phones that each talk to the other three, so a friend can watch a
     * second friend's film without the host carrying a byte of it. When both ends dial each other at
     * once there are briefly two links to the same phone; both ends keep the one dialled by the
     * lower device id, so the pair converges on the same socket without a negotiation.
     */
    private class Link(val peer: ControlPeer, val dialledBySelf: Boolean)

    private val links = java.util.concurrent.ConcurrentHashMap<String, Link>()

    /** Device ids a dial is currently in flight to, so the mesh loop never stacks two. */
    private val dialling = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** When each peer may next be dialled; doubles on failure up to [MAX_REDIAL_MS]. */
    private val redialAt = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()

    @Volatile
    private var meshThread: Thread? = null

    /** Room traffic and link changes, consumed by the watch-together engine. */
    @Volatile
    var roomSink: ((from: DeviceId, body: EnvelopeBody, receivedNs: Long) -> Unit)? = null

    /** Viewing reports from friends streaming this phone's titles (who watches what, how far). */
    var viewingSink: ((from: DeviceId, stats: EnvelopeBody.StreamStats) -> Unit)? = null

    @Volatile
    var linkListener: ((peer: DeviceId, up: Boolean) -> Unit)? = null

    /** The live link to one peer, or null when it is offline or not in the group. */
    fun peerFor(deviceId: DeviceId): ControlPeer? = links[deviceId.value]?.peer?.takeIf { !it.isClosed }

    /** Every live link. */
    fun livePeers(): List<ControlPeer> = links.values.map { it.peer }.filterNot { it.isClosed }

    /** Sends one message to one peer; false when there is no live link or the write failed. */
    fun sendTo(deviceId: DeviceId, body: EnvelopeBody): Boolean {
        val peer = peerFor(deviceId) ?: return false
        return runCatching { peer.send(body) }.isSuccess
    }

    /** The name this phone shows for a peer. */
    fun nameOf(deviceId: DeviceId): String =
        if (deviceId == identity.deviceId) identity.displayName
        else trust.get(deviceId)?.displayName?.takeIf { it.isNotBlank() } ?: "A phone"

    private fun broadcastPeerList() {
        val peers = trust.trusted().map { it.toInfo() }
        if (peers.isEmpty()) return
        livePeers().forEach { peer -> runCatching { peer.send(EnvelopeBody.PeerList(peers = peers)) } }
    }

    /**
     * Removes a phone from the group, for everyone.
     *
     * The revocation is local first (its link is cut and its token refused), then sent to every other
     * member, whose trust stores tombstone it so a stale peer list cannot bring it back.
     */
    fun removePeer(deviceId: DeviceId) {
        val now = System.currentTimeMillis()
        val record = trust.get(deviceId) ?: return
        trust.revoke(deviceId, now, "removed from the group")
        links.remove(deviceId.value)?.peer?.let { runCatching { it.close() } }
        streaming?.forget(deviceId)
        livePeers().forEach { peer ->
            runCatching {
                peer.send(
                    EnvelopeBody.TrustRevoked(
                        deviceId = deviceId.value,
                        revokedEpochMs = now,
                        reason = ReasonCode.PERMISSION_REVOKED.asWire(),
                    ),
                )
            }
        }
        synchronized(presence) { presence.onLost(deviceId, now) }
        Log.i(TAG, "trust: removed ${record.displayName}")
        publish()
    }
    private var openTicket: OpenTicket? = null
    private var pendingDecision: ((Boolean) -> Unit)? = null
    private val started = AtomicBoolean(false)

    init {
        // Runs after every property above is initialised, which is the whole reason it sits at the
        // bottom: an earlier `init` read `started` while it was still null and crashed the process.
        // One pass here gives the sharing panel this phone's own row and its real battery before
        // anything happens, so a screen never says "unknown" while the status bar says 75.
        publish()
        // A trust file written before this table existed still has to answer the queries that read
        // it: one pass on launch is what makes an upgrade keep its paired phones.
        mirrorTrust()
        // Browsing from launch is what lets a phone that has no group find one to join.
        discovery.browseOnly()
        // A group is not a session: closing the app is not leaving it. The phone puts back whatever
        // part it played, so the group a person joined yesterday is still their group today.
        resumeGroup()
    }

    /**
     * Rejoins the group this phone was already in, on launch.
     *
     * The host puts its listeners, its advertisement and a fresh code back up, because the previous
     * code was a secret with a five-minute life. A member dials the phone that admitted it at the
     * last address it was seen at: trust is on disk and is not re-derived, since re-pairing on every
     * launch would turn six digits into a password.
     */
    private fun resumeGroup() {
        val group = saved ?: return
        if (groupId == null) return
        if (group.role == GroupRole.HOST) {
            openTicket = newTicket()
            listenForPeers()
            discovery.registerOnly()
            started.set(true)
            startMesh()
            _state.value = _state.value.copy(
                hosting = true,
                groupName = group.groupId.value,
                code = openTicket?.code,
            )
            publish()
            return
        }
        _state.value = _state.value.copy(joined = true, groupName = group.groupId.value)
        started.set(true)
        // A member listens and advertises too: in a mesh every phone is somebody's source.
        listenForPeers()
        discovery.registerOnly()
        publish()
        // The mesh loop dials every trusted phone, the host first, and keeps redialling the ones
        // that drop: a member that dials nobody is a phone sitting in a group it cannot see.
        startMesh()
    }

    // ---- group lifecycle ---------------------------------------------------------------

    /** Taps the ticket the Devices screen shows: a group id, an advertisement, and a join code. */
    @Synchronized
    fun startGroup(displayName: String) {
        val group = GroupId.of(randomBytes(8))
        groupId = group
        groupFile.write(SavedGroup(group, GroupRole.HOST))
        openTicket = newTicket()
        listenForPeers()
        // Browse first (it sets the running flag), then register: a host is findable and can still
        // see other phones advertising.
        discovery.browseOnly()
        discovery.registerOnly()
        started.set(true)
        startMesh()
        _state.value = _state.value.copy(
            hosting = true,
            joined = false,
            groupName = group.value,
            ticketText = null,
            code = openTicket?.code,
        )
        publish()
    }

    /**
     * Joins with the six digits and an address.
     *
     * Code mode is the weaker path and is labelled as such in the UI: there is no pin to compare, so
     * the two humans comparing six digits is what carries the security (`docs/03` section 4.3).
     */
    @Synchronized
    fun joinWithCode(
        code: String,
        typedHost: String?,
        displayName: String,
        pin: ByteArray? = null,
    ): JoinFailure? {
        val host = typedHost?.takeIf { it.isNotBlank() }?.let { typed ->
            when (val parsed = ManualAddress.forJoin(typed)) {
                is ManualAddress.Parsed.Ok -> parsed.host
                // Refused here rather than left to time out: a typo costs nothing to explain.
                is ManualAddress.Parsed.Rejected ->
                    return JoinFailure.of(ReasonCode.NETWORK_LOST, parsed.reason)
            }
        } ?: nearbyHostAddress()
        if (host == null) {
            return JoinFailure.of(ReasonCode.NETWORK_LOST, "no phone is advertising nearby; type its address")
        }
        val digits = code.filter { it.isDigit() }
        if (digits.length != Cinemesh.SAS_DIGITS) {
            return JoinFailure.of(ReasonCode.PAIRING_REJECTED, "a code is ${Cinemesh.SAS_DIGITS} digits")
        }
        val credential = JoinCredential.FromCode(digits)
        val result = JoinerPairingExchange(
            joiner = JoinJoiner(
                credential = credential,
                identity = identity.key,
                displayName = displayName,
                tlsPin = identity.tls.pin,
                // The only chance to learn where the host lives: code mode has no ticket to carry
                // an address, so the address that was just dialled becomes the peer's address and
                // the control channel can follow the join.
                peerAddress = ManualAddress.format(host, PAIRING_PORT),
            ),
            credential = credential,
            // No pin to compare in code mode, so the client accepts the certificate and the two
            // users compare the digits. The trust decision is the human one.
            // A scanned invite carries the host's pin, which turns the weak path into the strong one.
            tls = (pin?.let { PinnedTls.clientContext(it) } ?: PinnedTls.trustOnFirstUseContext()).socketFactory,
            nowEpochMs = System::currentTimeMillis,
            // Showing the digits now, not after the answer: the host is looking at the same number
            // while it decides (contract section 5.1).
            onSas = { sas -> _state.value = _state.value.copy(joinDigits = sas) },
        ).run(host, PAIRING_PORT)

        return when (result) {
            is JoinerJoinResult.Joined -> {
                trust.merge(result.peer)
                groupId = result.peer.groupId
                groupFile.write(
                    SavedGroup(
                        groupId = result.peer.groupId ?: groupId ?: return JoinFailure.of(
                            ReasonCode.PROTOCOL_ERROR,
                            "the host admitted this phone without naming its group",
                        ),
                        role = GroupRole.MEMBER,
                        // The phone that admitted this one: the address to dial after a restart.
                        hostDeviceId = result.peer.deviceId.value,
                    ),
                )
                afterJoined(result.peer)
                _state.value = _state.value.copy(
                    joined = true,
                    hosting = false,
                    groupName = result.peer.groupId?.value,
                    joinDigits = result.sas,
                )
                publish()
                null
            }

            is JoinerJoinResult.Refused -> {
                val detail = when (result.failure.reason) {
                    // A socket's own words ("failed to connect to /10.0.2.2 (port 47802) …") are
                    // diagnostic output, not an explanation. The address is the thing the user
                    // typed, so it is the thing the sentence names.
                    ReasonCode.SOURCE_OFFLINE, ReasonCode.NETWORK_LOST, ReasonCode.CONTROL_LOST ->
                        "Nothing answered at $host. Check that the other phone is hosting, that its " +
                            "address is right, and that both phones are on the same Wi-Fi."

                    else -> result.failure.detail
                }
                Log.w(TAG, "join to $host refused: ${result.failure.reason} ${result.failure.detail}")
                _state.value = _state.value.copy(lastError = detail, joinDigits = null)
                JoinFailure.of(result.failure.reason, detail)
            }
        }
    }

    /** The invite the QR code carries, or null when this phone is not handing out a code. */
    fun inviteLinkFor(code: String?): String? {
        code ?: return null
        val address = selfAddress() ?: return null
        val name = java.net.URLEncoder.encode(identity.displayName, "UTF-8")
        return InviteLink.format(code, address, identity.tls.pin, name)
    }

    /** Joins from a scanned invite link. */
    fun joinWithLink(link: String, displayName: String): JoinFailure? {
        val invite = InviteLink.parse(link)
            ?: return JoinFailure.of(ReasonCode.PAIRING_REJECTED, "That QR code isn't a CineMesh invite.")
        return joinWithCode(invite.code, invite.host, displayName, invite.pin)
    }

    /** This phone's IPv4 address on the local network, Wi-Fi or hotspot first. */
    private fun selfAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { iface ->
                val n = iface.name.lowercase()
                when {
                    n.startsWith("wlan") -> 0
                    n.startsWith("ap") || n.startsWith("swlan") -> 1
                    n.startsWith("eth") -> 2
                    else -> 3
                }
            }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    /** Joins by scanning (or pasting) a ticket, which is the strong path: the pin is pre-shared. */
    @Synchronized
    fun joinWithTicket(ticket: PairingTicket, displayName: String): JoinFailure? {
        val credential = JoinCredential.FromTicket(ticket)
        val result = JoinerPairingExchange(
            joiner = JoinJoiner(
                credential = credential,
                identity = identity.key,
                displayName = displayName,
                tlsPin = identity.tls.pin,
                peerAddress = ticket.addressHint,
            ),
            credential = credential,
            // The ticket's pin is the pin: a host at the wrong address is refused at the handshake,
            // before JoinHello is sent, so the secret never leaves this phone.
            tls = PinnedTls.clientContext(ticket.hostTlsSpkiSha256).socketFactory,
            nowEpochMs = System::currentTimeMillis,
            onSas = { sas -> _state.value = _state.value.copy(joinDigits = sas) },
        ).run(ticket.addressHint.substringBeforeLast(':'), PAIRING_PORT)

        return when (result) {
            is JoinerJoinResult.Joined -> {
                trust.merge(result.peer)
                groupId = result.peer.groupId
                groupFile.write(
                    SavedGroup(
                        groupId = result.peer.groupId ?: groupId ?: return JoinFailure.of(
                            ReasonCode.PROTOCOL_ERROR,
                            "the host admitted this phone without naming its group",
                        ),
                        role = GroupRole.MEMBER,
                        // The phone that admitted this one: the address to dial after a restart.
                        hostDeviceId = result.peer.deviceId.value,
                    ),
                )
                afterJoined(result.peer)
                _state.value = _state.value.copy(
                    joined = true,
                    groupName = result.peer.groupId?.value,
                    joinDigits = result.sas,
                )
                publish()
                null
            }

            is JoinerJoinResult.Refused -> {
                _state.value = _state.value.copy(lastError = result.failure.detail)
                result.failure
            }
        }
    }

    @Synchronized
    fun leave() {
        // Tell the others first, while the links still exist, so their lists drop this phone now
        // instead of after a timeout.
        livePeers().forEach { peer ->
            runCatching { peer.send(EnvelopeBody.Bye(reason = ReasonCode.OK.asWire(), detail = BYE_LEFT_GROUP)) }
        }
        trust.trusted().forEach { record ->
            trust.revoke(record.deviceId, System.currentTimeMillis(), "left the group")
        }
        close()
        groupId = null
        groupFile.write(null)
        _state.value = HubState(
            selfName = identity.displayName,
            selfDeviceId = identity.deviceId,
            selfPinShort = identity.tls.pin.take(4).joinToString("") { "%02x".format(it) },
        )
    }

    /** The ticket as one string a person can copy or show as a symbol. */
    fun currentTicketText(): String? = _state.value.ticketText

    /** The host's answer to "P4 wants to join": a decision, not a dismissal. */
    fun answerPending(approved: Boolean) {
        val decision = synchronized(this) { pendingDecision.also { pendingDecision = null } }
        decision?.invoke(approved)
        publish()
    }

    // ---- listeners ---------------------------------------------------------------------

    private fun listenForPeers() {
        if (controlListener == null) {
            val listener = ControlListener(selfIdentity, ::trustedPeerFor)
            runCatching { listener.start() }
                .onSuccess {
                    controlListener = listener
                    thread(isDaemon = true, name = "cinemesh-control-accept") { acceptLoop(listener) }
                }
                .onFailure { _state.value = _state.value.copy(lastError = it::class.java.simpleName) }
        }
        if (pairingListener == null) {
            runCatching {
                val socket = identity.tls.serverContext().serverSocketFactory
                    .createServerSocket(PAIRING_PORT, 4, InetAddress.getByName("0.0.0.0")) as SSLServerSocket
                pairingListener = socket
                thread(isDaemon = true, name = "cinemesh-pairing-accept") { pairingLoop(socket) }
            }.onFailure { _state.value = _state.value.copy(lastError = it::class.java.simpleName) }
        }
    }

    private fun acceptLoop(listener: ControlListener) {
        while (controlListener === listener) {
            val peer = runCatching { listener.accept() }.getOrElse { failure ->
                // A closed listener ends the loop. Anything else is one peer's failed handshake,
                // which must not spin this thread or take the phone out of the group.
                if (controlListener !== listener) return
                Log.w(TAG, "control: accepting a peer failed: $failure")
                continue
            }
            thread(isDaemon = true, name = "cinemesh-peer-${peer.peer.deviceId.value.take(6)}") {
                // One peer's broken socket is that peer's problem. An exception escaping this thread
                // would take the whole phone out of the group.
                runCatching { readPeer(peer, dialledBySelf = false) }
                    .onFailure { Log.w(TAG, "control: link to ${peer.peer.deviceId} ended: $it") }
            }
        }
    }

    private fun pairingLoop(server: SSLServerSocket) {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() as SSLSocket }.getOrNull() ?: continue
            thread(isDaemon = true, name = "cinemesh-pairing") {
                // A connection that opens and hangs up must cost nothing, and there are three
                // ordinary ways that happens: a port scanner, the discovery probe (a handshake and
                // then goodbye), and a phone that loses Wi-Fi mid-handshake. On a phone an
                // uncaught exception on a worker thread kills the process, which is what this
                // runCatching is for: it was a real crash, twice, on a real device.
                runCatching {
                    socket.use { accepted ->
                        accepted.soTimeout = Cinemesh.HANDSHAKE_TIMEOUT_MS.toInt()
                        accepted.startHandshake()
                        serveJoin(accepted)
                    }
                }.onFailure { Log.w(TAG, "join leg: connection from ${socket.inetAddress?.hostAddress} ended: $it") }
            }
        }
    }

    /**
     * Serves one join attempt. The approval is the host user's tap, so this blocks on a latch with
     * the ticket's own lifetime as the ceiling: a join that dies leaves nothing behind and spends
     * no attempt (`docs/03` section 5.3).
     */
    private fun serveJoin(socket: SSLSocket) {
        val ticket = openTicket ?: return
        val host = JoinHost(
            self = HostIdentity(
                deviceId = identity.deviceId,
                displayName = identity.displayName,
                identityPublicKey = identity.key.publicKeyEncoded,
                tlsPin = identity.tls.pin,
                groupId = groupId ?: return,
            ),
            ticket = ticket,
            limiter = limiter,
        )
        val exchange = HostPairingExchange(
            host = host,
            nowEpochMs = System::currentTimeMillis,
            approve = { pending -> awaitApproval(pending) },
        )
        val source = socket.inetAddress?.hostAddress ?: "unknown"
        Log.i(TAG, "join leg: serving $source")
        when (val result = exchange.serve(socket, source)) {
            is HostJoinResult.Admitted -> {
                trust.merge(result.peer)
                // A new ticket per admission, so a used code cannot be replayed.
                openTicket = newTicket()
                _state.value = _state.value.copy(code = openTicket?.code, notice = NoticeCode.NONE)
                publish()
            }

            is HostJoinResult.Declined -> {
                _state.value = _state.value.copy(lastError = result.detail, notice = NoticeCode.PAIRING_REJECTED)
                publish()
            }
        }
    }

    /**
     * Answers one `PosterRequest` from a peer.
     *
     * The grant check is the whole of the privacy story here: an un-granted title gets an empty
     * reply and no extraction runs at all, so a viewer cannot learn a frame — or even that a frame
     * could be drawn — from a title the owner hid.
     */
    private fun servePoster(peer: ControlPeer, request: EnvelopeBody.PosterRequest) {
        val db = database
        val allowed = db != null &&
            request.mediaId.isNotEmpty() &&
            db.grantAllows(request.mediaId, peer.peer.deviceId.value)
        val jpeg = if (allowed) posterSource?.invoke(request.mediaId) ?: ByteArray(0) else ByteArray(0)
        peer.send(
            EnvelopeBody.PosterReply(
                mediaId = request.mediaId,
                jpeg = jpeg,
                reason = if (allowed && jpeg.isNotEmpty()) {
                    ReasonCode.OK.asWire()
                } else {
                    ReasonCode.MEDIA_UNAVAILABLE.asWire()
                },
            ),
        )
    }

    private fun awaitApproval(pending: PendingJoin): HostApproval {
        val latch = CountDownLatch(1)
        val answered = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        synchronized(this) {
            pendingDecision = { decision ->
                answered.set(decision)
                latch.countDown()
            }
        }
        _state.value = _state.value.copy(pendingApproval = pending)
        publish()
        val settled = latch.await(APPROVAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // Only the attempt that is still the one on screen may clear the card. A slow attempt whose
        // window has expired must not erase a newer phone's prompt or swallow its Approve tap: that
        // left a card that never appeared and a join that could only time out.
        synchronized(this) {
            if (_state.value.pendingApproval === pending) {
                _state.value = _state.value.copy(pendingApproval = null)
                pendingDecision = null
            }
        }
        Log.i(TAG, "join leg: attempt from ${pending.joinerDisplayName} settled=$settled approved=${answered.get()}")
        return when {
            // Nobody tapped anything before the window closed. That is not a refusal, and the card
            // is gone: the honest answer travels back so the other phone can say what happened.
            !settled -> HostApproval.NO_ANSWER
            answered.get() == true -> HostApproval.APPROVE
            else -> HostApproval.DECLINE
        }
    }

    /**
     * One trusted peer's channel. Only three things happen here for now: clock-sync replies, the
     * telemetry that feeds the sharing panel, and trust-set convergence. Playback commands and
     * catalogue pages arrive with the room and library stages.
     */
    private fun readPeer(peer: ControlPeer, dialledBySelf: Boolean) {
        val link = attach(peer, dialledBySelf) ?: return
        // The address that just worked is the best one to dial next time, for both directions.
        peer.remoteHost?.let { host -> trust.noteSeen(peer.peer.deviceId, System.currentTimeMillis(), host) }
        redialAt.remove(peer.peer.deviceId.value)
        Log.i(TAG, "control: link up with ${peer.peer.deviceId.value.take(6)} '${peer.peer.displayName}'")
        adoptName(peer)
        trust.noteSeen(peer.peer.deviceId, System.currentTimeMillis())
        synchronized(presence) { presence.onReady(peer.peer.deviceId, System.currentTimeMillis()) }
        publish()
        // Both ends say who they trust on every link, which is how a member learns of the others.
        runCatching { peer.send(EnvelopeBody.PeerList(peers = trust.trusted().map { it.toInfo() })) }
        linkListener?.invoke(peer.peer.deviceId, true)
        // Two messages and the library is real on both sides: this asks for the peer's catalogue and
        // hands over ours. Nothing is sent that is not granted.
        streaming?.onLinked(peer)
        try {
            var lastBeatMs = 0L
            while (!peer.isClosed) {
                // A beat a second keeps the link READY on the other phone and carries the battery
                // figure its panel shows. Without it the row sat at "Offline" while the socket was
                // open, which is a lie the peer list told on a real device.
                val nowBeatMs = System.currentTimeMillis()
                if (nowBeatMs - lastBeatMs >= Cinemesh.HEARTBEAT_INTERVAL_MS) {
                    lastBeatMs = nowBeatMs
                    runCatching {
                        peer.send(EnvelopeBody.Telemetry(batteryPct = battery() ?: BATTERY_UNKNOWN))
                    }
                }
                val envelope = peer.receive(Cinemesh.HEARTBEAT_INTERVAL_MS) ?: continue
                when (val body = envelope.body) {
                    is EnvelopeBody.Ping ->
                        peer.send(EnvelopeBody.Pong(t1Ns = body.t1Ns, t2Ns = System.nanoTime(), t3Ns = System.nanoTime()))

                    is EnvelopeBody.Telemetry -> {
                        if (body.batteryPct <= Cinemesh.LOW_BATTERY_STOP_PCT && body.batteryPct != BATTERY_UNKNOWN) {
                            _state.value = _state.value.copy(notice = NoticeCode.BATTERY_STOP)
                        }
                        if (body.batteryPct != BATTERY_UNKNOWN) {
                            peerBattery[peer.peer.deviceId.value] = body.batteryPct
                        }
                        synchronized(presence) { presence.onHeartbeat(peer.peer.deviceId, System.currentTimeMillis()) }
                        publish()
                    }

                    is EnvelopeBody.PeerList -> body.peers
                        // A joiner that does not yet know the host's name sends it as a placeholder,
                        // and a phone that trusts its own row shows itself twice under that name.
                        .filterNot { info -> info.deviceId == identity.deviceId.value }
                        .forEach { info ->
                        runCatching { trust.merge(info.toRecord()) }
                    }

                    is EnvelopeBody.TrustGranted ->
                        runCatching { trust.merge(body.peer.toRecord()) }

                    is EnvelopeBody.TrustRevoked -> {
                        val revoked = runCatching { DeviceId.parse(body.deviceId) }.getOrNull()
                        when {
                            revoked == null -> Unit
                            // Somebody removed this phone from the group: leave it properly, off
                            // this thread, because leave() closes the link this loop is reading.
                            revoked == identity.deviceId -> thread(isDaemon = true) {
                                runCatching { leave() }
                                _state.value = _state.value.copy(lastError = "You were removed from the group.")
                            }
                            else -> {
                                trust.revoke(
                                    revoked,
                                    body.revokedEpochMs.takeIf { it > 0 } ?: System.currentTimeMillis(),
                                    body.reason.value.name,
                                )
                                links.remove(revoked.value)?.peer?.let { runCatching { it.close() } }
                                streaming?.forget(revoked)
                            }
                        }
                    }

                    is EnvelopeBody.Bye -> {
                        // A phone that left the group on purpose is not one to keep redialling.
                        if (body.detail == BYE_LEFT_GROUP) {
                            trust.revoke(peer.peer.deviceId, System.currentTimeMillis(), "left the group")
                        }
                        break
                    }

                    // Peer playback. A message this phone does not own is left alone, which is how
                    // a newer peer can talk to an older one without either failing. Everything here
                    // is wrapped: one bad catalogue row must not drop the control channel with it,
                    // which is exactly what happened the first time this ran on two devices.
                    is EnvelopeBody.CatalogRequest ->
                        runCatching { streaming?.onCatalogRequest(peer, body) }
                            .onFailure { Log.w(TAG, "catalog request failed: $it") }

                    is EnvelopeBody.CatalogPage ->
                        runCatching { streaming?.onCatalogPage(peer.peer.deviceId, peer.peer.displayName, body) }
                            .onFailure { Log.w(TAG, "catalog page failed: $it") }

                    is EnvelopeBody.StreamOpen ->
                        runCatching { streaming?.onStreamOpen(peer, body) }
                            .onFailure { Log.w(TAG, "stream open failed: $it") }

                    is EnvelopeBody.StreamOpened -> streaming?.onStreamOpened(peer.peer.deviceId, body)

                    // Artwork, both directions. A viewer has no bytes of a peer's file to decode, so
                    // the only honest source of its frame is the phone that owns it; the request is
                    // answered only for a granted id, because a poster is a frame of the film.
                    is EnvelopeBody.PosterRequest ->
                        runCatching { servePoster(peer, body) }
                            .onFailure { Log.w(TAG, "poster request failed: $it") }

                    is EnvelopeBody.PosterReply -> streaming?.onPosterReply(peer.peer.deviceId, body)

                    is EnvelopeBody.StreamStats ->
                        runCatching { viewingSink?.invoke(peer.peer.deviceId, body) }

                    // Watch together: clock samples and room traffic go to the room engine, which
                    // owns the timeline. The receive time is taken here, as close to the wire as
                    // this loop gets, because it is one of the four clock-sync timestamps.
                    is EnvelopeBody.Pong,
                    is EnvelopeBody.RoomInvite,
                    is EnvelopeBody.RoomJoin,
                    is EnvelopeBody.RoomState,
                    is EnvelopeBody.RoomCommand,
                    is EnvelopeBody.RoomMemberState,
                    is EnvelopeBody.RoomLeave,
                    -> {
                        val receivedNs = System.nanoTime()
                        runCatching { roomSink?.invoke(peer.peer.deviceId, body, receivedNs) }
                            .onFailure { Log.w(TAG, "room message failed: $it") }
                    }

                    else -> Unit
                }
            }
        } finally {
            runCatching { peer.close() }
            // Only the link that is still the current one may tear the peer down: a duplicate that
            // lost the tie-break must not take the winner's titles off the grid with it.
            if (links.remove(peer.peer.deviceId.value, link)) {
                Log.i(TAG, "control: link down with ${peer.peer.deviceId.value.take(6)}")
                synchronized(presence) { presence.onLost(peer.peer.deviceId, System.currentTimeMillis()) }
                // Their titles leave the grid with the link: a film you cannot reach is not a source.
                streaming?.forget(peer.peer.deviceId)
                linkListener?.invoke(peer.peer.deviceId, false)
                publish()
            }
        }
    }

    /**
     * Takes the name the other phone signed for itself.
     *
     * A join by code carries no ticket, so the host's row starts life as "The other phone". The
     * first authenticated channel is where that placeholder can be replaced with the truth.
     */
    private fun adoptName(peer: ControlPeer) {
        val known = trust.get(peer.peer.deviceId) ?: return
        val claimed = peer.peer.displayName
        if (claimed.isBlank() || claimed == known.displayName) return
        runCatching { trust.merge(known.copy(displayName = claimed)) }
    }

    /** After a successful join: become a full member of the mesh, listening and dialling. */
    private fun afterJoined(host: PeerRecord) {
        started.set(true)
        listenForPeers()
        discovery.browseOnly()
        discovery.registerOnly()
        redialAt.remove(host.deviceId.value)
        dial(host)
        startMesh()
    }

    /**
     * Keeps a link up to every trusted phone, for as long as this phone is in a group.
     *
     * Every few seconds each trusted peer without a live link is dialled, at the address it was last
     * reached on or the one discovery just found. A failure backs off exponentially, so a friend who
     * went home costs one connect attempt every half a minute, not a busy loop.
     */
    private fun startMesh() {
        if (meshThread?.isAlive == true) return
        meshThread = thread(isDaemon = true, name = "cinemesh-mesh") {
            while (started.get()) {
                runCatching { meshTick() }.onFailure { Log.w(TAG, "mesh: $it") }
                runCatching { Thread.sleep(MESH_TICK_MS) }.onFailure { return@thread }
            }
        }
    }

    private fun meshTick() {
        val now = System.currentTimeMillis()
        for (record in trust.trusted()) {
            val id = record.deviceId.value
            if (record.deviceId == identity.deviceId) continue
            if (peerFor(record.deviceId) != null || id in dialling) continue
            val (at, _) = redialAt[id] ?: (0L to 0L)
            if (now < at) continue
            dial(record)
        }
        publish()
    }

    /** The addresses worth trying for one peer: what discovery sees now, then what worked before. */
    private fun addressesFor(record: PeerRecord): List<String> {
        val discovered = synchronized(presence) { presence.get(record.deviceId)?.address }
        return (listOfNotNull(discovered) + record.addresses)
            .map { it.removePrefix("https://").removePrefix("http://") }
            .map { address ->
                // `host:port` loses its port; a bare IPv4 address has no colon to lose.
                if (address.count { it == ':' } == 1) address.substringBeforeLast(':') else address
            }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun dial(record: PeerRecord) {
        val id = record.deviceId.value
        if (!dialling.add(id)) return
        thread(isDaemon = true, name = "cinemesh-dial-${id.take(6)}") {
            try {
                val trusted = trustedPeerFor(record.deviceId) ?: return@thread
                var peer: ControlPeer? = null
                for (host in addressesFor(record)) {
                    peer = runCatching {
                        com.cinemesh.core.transport.ControlHandshake.dial(
                            host = host,
                            port = Cinemesh.CONTROL_PORT,
                            self = selfIdentity,
                            peer = trusted,
                        )
                    }.onFailure { Log.d(TAG, "control: dialling $host failed: $it") }.getOrNull()
                    if (peer != null) break
                }
                if (peer == null) {
                    val (_, previous) = redialAt[id] ?: (0L to 0L)
                    val backoff = (previous * 2).coerceIn(MIN_REDIAL_MS, MAX_REDIAL_MS)
                    redialAt[id] = (System.currentTimeMillis() + backoff) to backoff
                    return@thread
                }
                dialling.remove(id)
                // Before announcing anything: the peer's own ack names it, and a placeholder pushed
                // to the other phones would stick in their trust stores.
                adoptName(peer)
                runCatching { readPeer(peer, dialledBySelf = true) }
                    .onFailure { Log.w(TAG, "control: link to ${record.displayName} ended: $it") }
            } finally {
                dialling.remove(id)
            }
        }
    }

    /**
     * Makes [peer] the link for its device, or refuses it when an existing link wins the tie-break.
     * Returns the stored link, or null when this one was closed as the duplicate.
     */
    private fun attach(peer: ControlPeer, dialledBySelf: Boolean): Link? {
        val id = peer.peer.deviceId.value
        val fresh = Link(peer, dialledBySelf)
        synchronized(links) {
            val existing = links[id]
            if (existing != null && !existing.peer.isClosed) {
                val preferSelfDialled = identity.deviceId.value < id
                if (dialledBySelf != preferSelfDialled) {
                    Log.i(TAG, "control: duplicate link to ${id.take(6)} closed (tie-break)")
                    runCatching { peer.close() }
                    return null
                }
                links[id] = fresh
                runCatching { existing.peer.close() }
                return fresh
            }
            links[id] = fresh
            return fresh
        }
    }

    @Synchronized
    override fun close() {
        started.set(false)
        meshThread?.interrupt()
        meshThread = null
        links.values.forEach { runCatching { it.peer.close() } }
        links.clear()
        redialAt.clear()
        runCatching { controlListener?.close() }
        controlListener = null
        runCatching { pairingListener?.close() }
        pairingListener = null
        discovery.stop()
        synchronized(presence) { presence.clear() }
        // Browsing stays on so a phone that left can still find a group to join.
        discovery.browseOnly()
    }

    // ---- helpers -----------------------------------------------------------------------

    /** The address of the phone that was last seen advertising, or null when nothing is. */
    private fun nearbyHostAddress(): String? = synchronized(presence) { presence.all() }
        .filterNot { it.deviceId == identity.deviceId }
        .mapNotNull { it.address }
        .firstOrNull()
        ?.substringBeforeLast(':', "")
        ?.takeIf { it.isNotEmpty() }

    private fun newTicket(): OpenTicket {
        val code = (SecureRandom().nextInt(900_000) + 100_000).toString()
        return OpenTicket(
            secretId = JoinSecretId.CODE_MODE,
            secret = null,
            code = code,
            expiresAtEpochMs = System.currentTimeMillis() + Cinemesh.QR_TICKET_TTL_MS,
        )
    }

    private fun txtRecord() = DiscoveryTxt(
        deviceId = identity.deviceId,
        displayName = identity.displayName,
        groupId = groupId,
    )

    private fun trustedPeerFor(deviceId: DeviceId): TrustedPeer? = trust.get(deviceId)
        ?.takeIf { it.isTrusted }
        ?.let { record ->
            TrustedPeer(
                deviceId = record.deviceId,
                displayName = record.displayName,
                identityPublicKey = record.identityPublicKey,
                tlsPin = record.tlsPin,
            )
        }

    private fun signals() = DiscoverySignals(
        wifiUp = true,
        peersFound = _state.value.peers.count { it.trusted && !it.online.not() },
        ownInstanceSeen = _state.value.hosting,
        secondsBrowsing = if (started.get()) DiscoverySignals.SILENCE_BEFORE_DIAGNOSIS_S else 0L,
    )

    private fun publish() {
        val self = PeerRow(
            deviceId = identity.deviceId,
            displayName = identity.displayName,
            online = true,
            trusted = true,
            link = PeerLink.READY,
            address = null,
            lastSeenMs = System.currentTimeMillis(),
            batteryPct = battery(),
        )
        // This phone's own advertisement can come back through mDNS, and a row for yourself is not
        // a phone in the group: it drew the host twice, once under its own name and once under the
        // name in its own TXT record.
        val others = synchronized(presence) { presence.all() }
            .filterNot { presenceRow -> presenceRow.deviceId == identity.deviceId }
            .map { presenceRow ->
            val record = trust.get(presenceRow.deviceId)
            PeerRow(
                deviceId = presenceRow.deviceId,
                displayName = record?.displayName?.takeIf { it.isNotBlank() }
                    ?: presenceRow.displayName.ifBlank { "A phone" },
                online = presenceRow.link == PeerLink.READY || presenceRow.link == PeerLink.DEGRADED,
                trusted = record?.isTrusted == true,
                link = presenceRow.link,
                address = presenceRow.address,
                lastSeenMs = presenceRow.lastSeenMs,
                batteryPct = peerBattery[presenceRow.deviceId.value],
            )
        }
        _state.value = _state.value.copy(
            peers = listOf(self) + others,
            diagnosis = IsolationDiagnosis.of(signals()),
        )
        val snapshot = others.joinToString { "${it.deviceId.value.take(6)}:${it.link}:${it.online}" }
        if (snapshot != lastPeerSnapshot) {
            lastPeerSnapshot = snapshot
            Log.i(TAG, "peers: ${others.size} besides this phone [$snapshot]")
        }
    }

    /**
     * The stored peers without a row for this phone.
     *
     * A row naming this device is not a peer. It arrives when another phone pushes a peer list that
     * learned this id before it knew this phone's name, and keeping it draws this phone twice, once
     * under a placeholder and once under its own name.
     */
    private fun withoutSelf(records: List<PeerRecord>): List<PeerRecord> =
        records.filterNot { record -> record.deviceId == identity.deviceId }

    private fun randomBytes(count: Int): ByteArray = ByteArray(count).also(SecureRandom()::nextBytes)

    companion object {
        /** Logcat tag for the pairing and control legs, so a device run can be read afterwards. */
        private const val TAG = "CineMesh"

        /** Unknown battery travels as 255 (contract section 3). */
        const val BATTERY_UNKNOWN = 255

        /**
         * Where the join leg listens.
         *
         * The contract puts pairing on the control port. That is the right shape and it is not what
         * this build does: one acceptor cannot tell a WebSocket upgrade from a length-prefixed join
         * frame without buffering support the transport does not have yet, so the join leg sits on
         * its own port and the ticket's address hint carries it. Closing this gap is a transport
         * change, not a protocol one.
         */
        const val PAIRING_PORT = Cinemesh.PAIRING_PORT

        /** How long the host waits for its user to answer before the attempt is abandoned. */
        const val APPROVAL_TIMEOUT_MS = Cinemesh.PAIRING_APPROVAL_TIMEOUT_MS

        private const val MESH_TICK_MS = 3_000L
        private const val BYE_LEFT_GROUP = "left-group"
        private const val MIN_REDIAL_MS = 3_000L
        private const val MAX_REDIAL_MS = 30_000L
    }
}

/** The group the UI sees, read from the hub as a derived flow rather than a copy. */
class HubGroupRepository(
    private val hub: SharingHub,
    scope: CoroutineScope,
) : GroupRepository {

    override val state: StateFlow<GroupState> =
        hub.state.map { it.groupState().copy(inviteLink = hub.inviteLinkFor(it.code)) }
            .stateIn(scope, SharingStarted.Eagerly, hub.state.value.groupState())

    override suspend fun startGroup(displayName: String) = withContext(Dispatchers.IO) {
        hub.startGroup(displayName)
    }

    override suspend fun joinWithCode(code: String, host: String?) {
        // With no typed address, the phone advertising nearby is the one to ask: on a LAN with one
        // host that is unambiguous, and with several the code belongs to only one of them.
        //
        // Off the caller's thread: a join waits for a human to tap Approve on another phone, which
        // is tens of seconds of blocking, and the caller is the screen's scope.
        val failure = withContext(Dispatchers.IO) {
            hub.joinWithCode(code, host, hub.state.value.selfName.orEmpty())
        }
        // A refusal is a sentence the user needs, not a return value the port drops on the floor.
        if (failure != null) throw JoinRefused(failure.detail)
    }

    override suspend fun answerJoin(approved: Boolean) = withContext(Dispatchers.IO) {
        hub.answerPending(approved)
    }

    override suspend fun leave() = withContext(Dispatchers.IO) { hub.leave() }

    override suspend fun joinWithLink(link: String) {
        val failure = withContext(Dispatchers.IO) {
            hub.joinWithLink(link, hub.state.value.selfName.orEmpty())
        }
        if (failure != null) throw JoinRefused(failure.detail)
    }

    override suspend fun removePeer(deviceId: DeviceId) = withContext(Dispatchers.IO) {
        hub.removePeer(deviceId)
    }

}

/** A join the host refused, carried to the screen so it can say why (`docs/03` section 3.2, R8). */
class JoinRefused(override val message: String) : Exception(message)

/** The hub's state as the group port's shape. Top level so a derived flow can call it. */
private fun SharingHub.HubState.groupState() = GroupState(
        joined = hosting || joined,
        groupName = groupName,
        selfName = selfName ?: "This phone",
        inviteCode = code,
        pendingJoin = pendingApproval?.let { pending ->
            JoinRequest(
                deviceId = pending.joinerDeviceId,
                displayName = pending.joinerDisplayName.ifBlank { "A phone" },
                address = pending.joinerAddress,
                code = pending.expectedSas,
            )
        },
        joinDigits = joinDigits,
        peers = peers.map { row ->
            PeerSummary(
                deviceId = row.deviceId,
                displayName = row.displayName,
                online = row.online,
                isSelf = row.deviceId == selfDeviceId,
                sharing = false,
                streamsServed = 0,
                batteryPct = row.batteryPct,
                sharedTitleCount = 0,
                lastSeenMs = row.lastSeenMs,
        )
    },
)

/**
 * The sharing panel. Its battery figure is the phone's own, not a placeholder: the low-battery stop
 * is a promise the user can check against their status bar, so it must not be invented.
 */
class HubSharingController(
    private val hub: SharingHub,
    scope: CoroutineScope,
) : SharingController {

    private val _state = MutableStateFlow(
        SharingState(
            enabled = false,
            sharedFolderCount = 0,
            lowBatteryStopPct = Cinemesh.LOW_BATTERY_STOP_PCT,
        ),
    )
    override val state: StateFlow<SharingState> = _state.asStateFlow()

    init {
        scope.launch {
            hub.state.collect { published ->
                val self = published.peers.firstOrNull { it.deviceId == published.selfDeviceId }
                _state.value = _state.value.copy(batteryPct = self?.batteryPct)
            }
        }
    }

    override suspend fun start() {
        _state.value = _state.value.copy(enabled = true)
    }

    override suspend fun stop() {
        _state.value = _state.value.copy(enabled = false, activeStreams = 0, uploadingKbps = 0)
    }

    override suspend fun stopStream(streamId: String) = Unit

    override suspend fun stopEverything() {
        hub.leave()
        _state.value = _state.value.copy(enabled = false, activeStreams = 0, uploadingKbps = 0)
    }
}
