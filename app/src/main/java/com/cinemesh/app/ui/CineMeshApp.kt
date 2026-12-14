package com.cinemesh.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cinemesh.app.CineMeshApplication
import com.cinemesh.app.data.WatchParty
import com.cinemesh.app.permission.LocalNetwork
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SourceRef
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.feature.devices.DevicesRoute
import com.cinemesh.feature.home.HomeRoute
import com.cinemesh.feature.library.LibraryRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app: four tabs, Settings behind the gear, and the player as an overlay above them.
 *
 * Three ways to watch, one player: your own file, a friend's file on your own controls (solo), and
 * a watch party where everyone in the room sees the same second (together).
 */
@Composable
fun CineMeshApp(
    container: CineMeshApplication.Container,
    incomingLink: String? = null,
    onLinkConsumed: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    // An invite opened from the camera belongs on the Friends tab, where the join shows its progress.
    LaunchedEffect(incomingLink) { if (incomingLink != null) tab = Tab.DEVICES }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // ---- permissions -----------------------------------------------------------------------
    // Android 16+ blocks private-address traffic without this; asking at launch is the difference
    // between a working group and a timeout that looks like a broken router.
    var localNetworkBlocked by remember { mutableStateOf(LocalNetwork.needed(context)) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        localNetworkBlocked = LocalNetwork.needed(context)
        if (allowed) scope.launch { container.library.refresh() }
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(Unit) {
        if (localNetworkBlocked) {
            askLocalNetwork.launch(LocalNetwork.PERMISSION)
        } else if (Build.VERSION.SDK_INT >= 33) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        container.library.refresh()
    }

    fun announce(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    val groupState by container.group.state.collectAsStateWithLifecycle()
    val hubState by container.hub.state.collectAsStateWithLifecycle()
    val partyState by container.party.state.collectAsStateWithLifecycle()
    val watchingNow by container.viewing.live.collectAsStateWithLifecycle()
    val viewingHistory by container.viewing.history.collectAsStateWithLifecycle()
    // The owner hears about it the moment a friend starts one of their titles.
    LaunchedEffect(Unit) {
        container.viewing.started.collect { v -> announce("${v.viewerName} started watching ${v.title} from your phone") }
    }
    val posterPaths by container.posters.paths.collectAsStateWithLifecycle()

    // A join request is a question only this phone can answer: go to where it is answered.
    LaunchedEffect(groupState.pendingJoin?.deviceId) {
        val pending = groupState.pendingJoin ?: return@LaunchedEffect
        if (tab != Tab.DEVICES || showSettings) {
            showSettings = false
            tab = Tab.DEVICES
            announce("${pending.displayName} wants to join")
        }
    }
    LaunchedEffect(hubState.lastError) {
        hubState.lastError?.takeIf { it.startsWith("You were removed") }?.let(::announce)
    }
    LaunchedEffect(partyState.eventSeq) {
        partyState.event?.let { announce(it) }
        container.party.consumeEvent()
    }

    var session by remember { mutableStateOf<PlayerSession?>(null) }
    /** The room the open player belongs to, or null for solo playback. */
    var sessionRoomId by remember { mutableStateOf<String?>(null) }
    var pickingFriendsFor by remember { mutableStateOf<LibraryItem?>(null) }
    var invitingMore by remember { mutableStateOf(false) }
    var pendingSeries by remember { mutableStateOf<String?>(null) }

    fun closeSession() {
        val active = session ?: return
        session = null
        sessionRoomId = null
        runCatching { active.exo.release() }
    }

    fun libraryItem(mediaId: MediaId): LibraryItem? =
        (container.library.state.value as? LibraryState.Content)?.items?.firstOrNull { it.mediaId == mediaId }

    /**
     * Opens a player for one title from one phone. Own files open straight from their document uri;
     * a friend's file is asked for over the control channel and then read through the pinned client.
     */
    suspend fun open(
        mediaId: MediaId,
        title: String,
        sourceId: DeviceId,
        sourceName: String,
        resumeAtMs: Long,
        autoplay: Boolean,
    ): PlayerSession? {
        if (sourceId == container.identity.deviceId) {
            val uri = container.library.documentUriFor(mediaId)
            if (uri == null) {
                announce("That file isn't in a folder this phone can open any more.")
                return null
            }
            return PlayerSession.local(context, mediaId, title, uri, resumeAtMs, autoplay)
        }
        val ticket = withContext(Dispatchers.IO) { container.hub.requestStream(sourceId, mediaId, resumeAtMs) }
        if (ticket == null) {
            announce(
                if (container.hub.peerFor(sourceId) == null) {
                    "Can't reach $sourceName right now. Make sure it's on the same Wi-Fi with CineMesh open."
                } else {
                    "$sourceName isn't sharing that title any more."
                },
            )
            return null
        }
        val size = libraryItem(mediaId)?.sizeBytes ?: 0L
        val renew = { container.hub.renewStream(sourceId, mediaId) }
        return PlayerSession.remote(
            context = context,
            ticket = ticket.copy(title = title.ifBlank { ticket.title }),
            peerPin = ticket.pin,
            deviceName = sourceName,
            sourceDeviceId = sourceId,
            renew = renew,
            autoplay = autoplay,
            externalIntent = { container.externalRelay.intentFor(ticket, size, renew) },
        )
    }

    /** A source's dialable id: the library names this phone with a placeholder. */
    fun realId(source: SourceRef): DeviceId = if (source.isOwn) container.identity.deviceId else source.deviceId

    fun play(item: LibraryItem, source: SourceRef) {
        if (partyState.room != null) {
            announce("You're in a watch party. Leave it first to watch something on your own.")
            return
        }
        if (!source.isOwn) announce("Connecting to ${source.deviceName}…")
        scope.launch {
            val opened = open(item.mediaId, item.title, realId(source), source.deviceName, item.resumeAtMs ?: 0L, autoplay = true)
            if (opened != null) {
                closeSession()
                session = opened
            }
        }
    }

    /** The episode after this one in the same show, by season then episode; null for films. */
    fun nextEpisode(mediaId: MediaId): LibraryItem? {
        val items = (container.library.state.value as? LibraryState.Content)?.items ?: return null
        val current = items.firstOrNull { it.mediaId == mediaId } ?: return null
        if (current.episode == null) return null
        val key = com.cinemesh.core.domain.seriesKey(current.title)
        val ordered = items
            .filter { it.episode != null && com.cinemesh.core.domain.seriesKey(it.title) == key }
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        val index = ordered.indexOfFirst { it.mediaId == mediaId }
        return ordered.getOrNull(index + 1)?.takeIf { next -> next.sources.any { it.online } }
    }

    fun bestSource(item: LibraryItem): SourceRef? =
        item.sources.firstOrNull { it.isOwn && it.online } ?: item.sources.firstOrNull { it.online }

    fun playById(mediaId: MediaId) {
        val item = libraryItem(mediaId)
        val source = item?.let(::bestSource)
        if (item == null || source == null) {
            announce("Nobody in your group can play that title right now.")
            return
        }
        play(item, source)
    }

    fun startParty(mediaId: MediaId) {
        val item = libraryItem(mediaId) ?: return
        if (groupState.peers.none { !it.isSelf && it.online }) {
            announce("No friends are connected yet. Invite them from the Friends tab.")
            tab = Tab.DEVICES
            return
        }
        if (bestSource(item) == null) {
            announce("Nobody can play that title right now.")
            return
        }
        pickingFriendsFor = item
    }

    // The room drives the player: joining opens it paused, the room ending closes it.
    val room = partyState.room
    LaunchedEffect(room?.roomId) {
        if (room == null) {
            if (sessionRoomId != null) closeSession()
            return@LaunchedEffect
        }
        if (sessionRoomId == room.roomId) return@LaunchedEffect
        val item = libraryItem(room.mediaId)
        val sourceName = container.hub.nameOf(room.sourceId)
        val opened = open(
            mediaId = room.mediaId,
            title = room.title.ifBlank { item?.title.orEmpty() },
            sourceId = room.sourceId,
            sourceName = sourceName,
            resumeAtMs = room.timeline.anchorPositionMs,
            autoplay = false,
        )
        if (opened == null) {
            container.party.leaveRoom()
            return@LaunchedEffect
        }
        closeSession()
        session = opened
        sessionRoomId = room.roomId
    }

    // The folder picker hands back a tree uri; only the launching activity can keep its grant.
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { announce("Android didn't keep access to that folder. Try another one.") }
        announce("Scanning for videos…")
        scope.launch {
            container.library.addFolder(uri.toString())
            val added = (container.library.state.value as? LibraryState.Content)?.items?.count { it.isOwnedHere } ?: 0
            announce(if (added == 0) "No videos found in that folder." else "$added videos ready to share.")
        }
    }

    val inviteCount = partyState.invites.size

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = if (showSettings) null else tab,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "screen",
        ) { current ->
            when (current) {
                null -> SettingsScreen(
                    container = container,
                    onAddFolder = { pickFolder.launch(null) },
                    onBack = { showSettings = false },
                    onTabSelected = {
                        tab = it
                        showSettings = false
                    },
                    announce = ::announce,
                )

                Tab.HOME -> HomeRoute(
                    libraryRepository = container.library,
                    groupRepository = container.group,
                    sharingController = container.sharing,
                    onPlay = ::playById,
                    onResume = ::playById,
                    onSeeAll = { tab = Tab.LIBRARY },
                    onOpenTogether = { tab = Tab.TOGETHER },
                    onOpenDevices = { tab = Tab.DEVICES },
                    onOpenSettings = { showSettings = true },
                    onTabSelected = { tab = it },
                    posterPaths = posterPaths,
                    onOpenSeries = { key ->
                        pendingSeries = key
                        tab = Tab.LIBRARY
                    },
                    onWatchTogether = ::startParty,
                )

                Tab.LIBRARY -> LibraryRoute(
                    libraryRepository = container.library,
                    groupRepository = container.group,
                    sharingController = container.sharing,
                    onPlay = { mediaId, sourceDeviceId ->
                        val item = libraryItem(mediaId)
                        val source = item?.sources?.firstOrNull { it.deviceId == sourceDeviceId } ?: item?.let(::bestSource)
                        if (item != null && source != null) play(item, source)
                    },
                    onWatchTogether = ::startParty,
                    onAddFolder = { pickFolder.launch(null) },
                    onOpenDevices = { tab = Tab.DEVICES },
                    onOpenSettings = { showSettings = true },
                    onTabSelected = {
                        pendingSeries = null
                        tab = it
                    },
                    posterPaths = posterPaths,
                    initialSeries = pendingSeries,
                )

                Tab.TOGETHER -> TogetherScreen(
                    party = partyState,
                    groupState = groupState,
                    posterPaths = posterPaths,
                    onAccept = { container.party.acceptInvite(it) },
                    onDecline = { container.party.declineInvite(it) },
                    onLeaveRoom = { container.party.leaveRoom() },
                    onOpenSettings = { showSettings = true },
                    onTabSelected = { tab = it },
                    onOpenLibrary = { tab = Tab.LIBRARY },
                    onOpenFriends = { tab = Tab.DEVICES },
                    inviteBadge = inviteCount,
                    watchingNow = watchingNow,
                    history = viewingHistory,
                    onClearHistory = { container.viewing.clear() },
                )

                Tab.DEVICES -> DevicesRoute(
                    groupRepository = container.group,
                    sharingController = container.sharing,
                    localNetworkBlocked = localNetworkBlocked,
                    onAllowLocalNetwork = { askLocalNetwork.launch(LocalNetwork.PERMISSION) },
                    onOpenSettings = { showSettings = true },
                    onTabSelected = { tab = it },
                    scanQr = { done -> scanInvite(context, done) },
                    incomingLink = incomingLink,
                    onLinkConsumed = onLinkConsumed,
                )
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = Spacing.md)
                .padding(bottom = if (session != null) Spacing.xl else Dimens.navHeight + Spacing.md),
            snackbar = { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = CineMeshTheme.colors.surfaceRaised,
                    contentColor = CineMeshTheme.colors.textPrimary,
                    actionColor = CineMeshTheme.colors.accent,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                )
            },
        )

        session?.let { active ->
            ReportViewing(active, container)
            val activeRoom = partyState.room?.takeIf { it.roomId == sessionRoomId }
            val next = remember(active) { if (activeRoom == null) nextEpisode(active.mediaId) else null }
            PlayerScreen(
                session = active,
                onClose = {
                    if (activeRoom != null) {
                        container.party.leaveRoom()
                        announce(if (activeRoom.isHost) "You ended the watch party." else "You left the watch party.")
                    }
                    closeSession()
                },
                onProgress = { positionMs ->
                    scope.launch { container.library.recordProgress(active.mediaId, positionMs) }
                },
                party = if (activeRoom != null) container.party else null,
                room = activeRoom,
                onInvite = if (activeRoom?.isHost == true) ({ invitingMore = true }) else null,
                upNext = next?.let { n -> "S${n.season ?: 1} · E${n.episode} — ${n.title}" },
                onNext = next?.let { n -> { bestSource(n)?.let { src -> play(n.copy(resumeAtMs = 0L), src) } } },
            )
        }

        // An invite is a question with a time limit: ask it wherever the person is.
        val invite = partyState.invites.lastOrNull()
        if (invite != null && partyState.room == null) {
            InviteDialog(
                invite = invite,
                posterPath = posterPaths[invite.mediaId.value],
                onJoin = { container.party.acceptInvite(invite) },
                onDecline = { container.party.declineInvite(invite) },
            )
        }

        pickingFriendsFor?.let { item ->
            val online = groupState.peers.filter { !it.isSelf && it.online }
            FriendPickerDialog(
                title = "Watch ${item.title} together",
                friends = online,
                confirmLabel = "Start watch party",
                onDismiss = { pickingFriendsFor = null },
                onConfirm = { chosen ->
                    pickingFriendsFor = null
                    val source = bestSource(item) ?: return@FriendPickerDialog
                    container.party.createRoom(
                        mediaId = item.mediaId,
                        title = item.title,
                        // The real id, never the library's "this phone" placeholder: friends dial it.
                        sourceId = realId(source),
                        invitees = chosen,
                    )
                    announce("Invited ${chosen.size} ${if (chosen.size == 1) "friend" else "friends"}. Press play when everyone's in.")
                },
            )
        }

        if (invitingMore) {
            val inRoom = partyState.room?.members?.map { it.deviceId }.orEmpty()
            val online = groupState.peers.filter { !it.isSelf && it.online && it.deviceId !in inRoom }
            FriendPickerDialog(
                title = "Invite more friends",
                friends = online,
                confirmLabel = "Send invites",
                onDismiss = { invitingMore = false },
                onConfirm = { chosen ->
                    invitingMore = false
                    container.party.inviteMore(chosen)
                },
            )
        }
    }
}

/** For the Together tab: which watch-party room is live, for screens that only need the state. */
internal val WatchParty.PartyState.hasActivity: Boolean get() = room != null || invites.isNotEmpty()


/**
 * Google's code scanner: no camera permission, the system draws the viewfinder. A phone without
 * Play services gets a sentence instead, and the six-digit code still works there.
 */
private fun scanInvite(context: android.content.Context, done: (String?) -> Unit) {
    val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
        .build()
    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context, options)
        .startScan()
        .addOnSuccessListener { barcode -> done(barcode.rawValue) }
        .addOnCanceledListener { done(null) }
        .addOnFailureListener {
            android.widget.Toast.makeText(
                context,
                "This phone can't scan right now. Type the six-digit code instead.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            done(null)
        }
}


/**
 * Tells the phone a friend's film comes from how far along this one is, every few seconds while
 * the player is open and once more when it closes, so its owner can see who is watching what.
 */
@Composable
private fun ReportViewing(session: PlayerSession, container: CineMeshApplication.Container) {
    val source = session.sourceDeviceId ?: return
    fun send(state: Int) {
        if (!container.prefs.shareProgress.value) return
        val exo = session.exo
        val duration = exo.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0L
        val body = com.cinemesh.core.proto.EnvelopeBody.StreamStats(
            mediaId = session.mediaId.value,
            positionMs = exo.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            playState = state,
        )
        Thread { runCatching { container.hub.sendTo(source, body) } }.start()
    }
    LaunchedEffect(session) {
        while (true) {
            kotlinx.coroutines.delay(com.cinemesh.app.data.ViewingActivity.REPORT_EVERY_MS)
            send(
                if (session.exo.isPlaying) com.cinemesh.core.proto.EnvelopeBody.StreamStats.PLAY_STATE_PLAYING
                else com.cinemesh.core.proto.EnvelopeBody.StreamStats.PLAY_STATE_PAUSED,
            )
        }
    }
    androidx.compose.runtime.DisposableEffect(session) {
        onDispose { runCatching { send(com.cinemesh.core.proto.EnvelopeBody.StreamStats.PLAY_STATE_STOPPED) } }
    }
}
