package com.cinemesh.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.cinemesh.app.data.WatchParty
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.model.MemberState
import com.cinemesh.core.room.DriftController
import com.cinemesh.core.room.DriftDecision
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The player, at the size a film deserves.
 *
 * One screen for three situations: your own file, a friend's file on your own controls, and a room
 * where everyone watches the same second. In a room every press goes to [WatchParty] instead of the
 * player, and a sync loop (below) moves the player to wherever the shared timeline says it should be,
 * nudging speed for small drift and seeking for large drift.
 */
@Composable
fun PlayerScreen(
    session: PlayerSession,
    onClose: () -> Unit,
    onProgress: (Long) -> Unit,
    party: WatchParty? = null,
    room: WatchParty.Room? = null,
    onInvite: (() -> Unit)? = null,
    /** The next episode's label and how to start it; null for films, rooms and the last episode. */
    upNext: String? = null,
    onNext: (() -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    val exo = session.exo
    val context = LocalContext.current
    val inRoom = party != null && room != null

    var playing by remember { mutableStateOf(exo.isPlaying) }
    var buffering by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(session.resumeAtMs) }
    var durationMs by remember { mutableLongStateOf(exo.duration.takeIf { it > 0L } ?: 0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var rate by remember { mutableFloatStateOf(1f) }
    var failure by remember { mutableStateOf<String?>(null) }
    var chromeVisible by remember { mutableStateOf(true) }
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    var locked by remember { mutableStateOf(false) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var tracks by remember { mutableStateOf(exo.currentTracks) }
    var trackNotice by remember(exo) { mutableStateOf<String?>(null) }
    var ended by remember(exo) { mutableStateOf(false) }
    var upNextCancelled by remember(exo) { mutableStateOf(false) }
    var gestureHint by remember { mutableStateOf<Pair<ImageVector, Float>?>(null) }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                ended = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) {
                    durationMs = exo.duration.takeIf { it > 0L } ?: durationMs
                    failure = null
                }
            }

            override fun onTracksChanged(changed: Tracks) {
                tracks = changed
                trackNotice = unplayableNotice(changed)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.isDecoderRefusal() && session.retryWithSoftware()) {
                    failure = null
                    return
                }
                failure = error.errorCodeName
            }
        }
        exo.addListener(listener)
        onDispose {
            onProgress(exo.currentPosition.coerceAtLeast(0L))
            exo.removeListener(listener)
        }
    }

    // A film must not fall asleep half-way: the screen stays on for as long as the player is open.
    KeepScreenOn()
    ImmersiveBars(hidden = !chromeVisible || locked)
    AutoLandscape(exo)

    // Solo playback pauses when the app goes to the background; a room keeps its place in time and
    // simply catches up on return, which is what the sync loop is for.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, exo, inRoom) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !inRoom) exo.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(exo) {
        var sinceReport = 0L
        while (true) {
            delay(TICK_MS)
            positionMs = exo.currentPosition.coerceAtLeast(0L)
            bufferedMs = exo.bufferedPosition.coerceAtLeast(0L)
            durationMs = exo.duration.takeIf { it > 0L } ?: durationMs
            rate = exo.playbackParameters.speed
            sinceReport += TICK_MS
            if (sinceReport >= REPORT_MS) {
                sinceReport = 0
                onProgress(positionMs)
            }
        }
    }

    if (party != null) RoomPlayerSync(exo, party)

    LaunchedEffect(chromeVisible, playing, scrubMs, locked) {
        if (chromeVisible && (playing || locked) && scrubMs == null) {
            delay(CHROME_TIMEOUT_MS)
            chromeVisible = false
        }
    }

    LaunchedEffect(gestureHint) {
        if (gestureHint != null) {
            delay(700)
            gestureHint = null
        }
    }

    // Every control goes through these four, which is the whole difference between solo and room.
    fun seekTo(targetMs: Long) {
        val end = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val landing = targetMs.coerceIn(0L, end)
        if (inRoom) party!!.seekTo(landing) else exo.seekTo(landing)
        positionMs = landing
        scrubMs = null
    }

    fun togglePlay() {
        val roomPlaying = room?.timeline?.playing
        when {
            inRoom && roomPlaying == true -> party!!.pause()
            inRoom -> party!!.play()
            exo.playbackState == Player.STATE_ENDED -> {
                exo.seekTo(0)
                exo.play()
            }
            exo.isPlaying -> exo.pause()
            else -> exo.play()
        }
    }

    fun setRate(value: Float) {
        if (inRoom) party!!.setRate(value) else exo.setPlaybackParameters(PlaybackParameters(value))
    }

    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val window = remember(context) { context.findActivity()?.window }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(durationMs, locked) {
                detectTapGestures(
                    onTap = { chromeVisible = !chromeVisible },
                    onDoubleTap = { offset ->
                        if (!locked) seekTo(positionMs + if (offset.x < size.width / 2) -10_000L else 10_000L)
                    },
                )
            }
            .pointerInput(durationMs, locked) {
                if (locked) return@pointerInput
                var travelled = 0f
                var startPosition = 0L
                detectHorizontalDragGestures(
                    onDragStart = {
                        travelled = 0f
                        startPosition = exo.currentPosition
                        chromeVisible = true
                    },
                    onDragEnd = { scrubMs?.let(::seekTo) },
                    onDragCancel = { scrubMs = null },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        travelled += dragAmount
                        val span = size.width.coerceAtLeast(1)
                        val delta = (travelled / span) * (durationMs.coerceAtLeast(1L) / 10.0)
                        scrubMs = (startPosition + delta.toLong()).coerceIn(0L, durationMs.coerceAtLeast(0L))
                    },
                )
            }
            // Left half: brightness. Right half: volume. The gestures every phone player has taught.
            .pointerInput(locked) {
                if (locked) return@pointerInput
                var leftSide = true
                var brightness = 0.5f
                var volume = 0f
                val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        leftSide = offset.x < size.width / 2
                        brightness = window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f
                        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        val delta = -dragAmount / (size.height * 0.8f)
                        if (leftSide) {
                            brightness = (brightness + delta).coerceIn(0.02f, 1f)
                            window?.let { w ->
                                w.attributes = w.attributes.apply { screenBrightness = brightness }
                            }
                            gestureHint = Icons.Rounded.BrightnessMedium to brightness
                        } else {
                            volume = (volume + delta * maxVolume).coerceIn(0f, maxVolume.toFloat())
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume.toInt(), 0)
                            gestureHint = Icons.AutoMirrored.Rounded.VolumeUp to volume / maxVolume
                        }
                    },
                )
            },
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = false
                    player = exo
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                }
            },
            update = { view ->
                if (view.player !== exo) view.player = exo
                view.resizeMode = resizeMode
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (buffering || (inRoom && room?.clockReady == false)) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = palette.accent, strokeWidth = 3.dp, modifier = Modifier.size(44.dp))
                if (inRoom && room?.clockReady == false) {
                    Spacer(Modifier.height(Spacing.sm))
                    Text("Syncing with ${room.members.firstOrNull { it.isHost }?.name ?: "the room"}…", color = Color.White, style = CineMeshTheme.typography.bodyMedium)
                }
            }
        }

        gestureHint?.let { (icon, level) ->
            GestureLevel(icon, level, Modifier.align(Alignment.Center))
        }

        val notice = trackNotice
        if (notice != null && failure == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 72.dp, start = Spacing.md, end = Spacing.md)
                    .widthIn(max = 520.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceRaised.copy(alpha = 0.96f))
                    .border(1.dp, palette.hairline, RoundedCornerShape(16.dp))
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(notice, style = CineMeshTheme.typography.bodyMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                if (session.externalIntent != null) {
                    androidx.compose.material3.TextButton(onClick = { openExternally(context, session, exo) }) {
                        Text("Other player", color = palette.accent)
                    }
                }
                androidx.compose.material3.TextButton(onClick = { trackNotice = null }) {
                    Text("OK", color = palette.textSecondary)
                }
            }
        }

        if (onNext != null && upNext != null && !inRoom && failure == null) {
            val nearEnd = durationMs > 0 && durationMs - positionMs in 1..25_000L
            if (ended && !upNextCancelled) {
                var countdown by remember { mutableStateOf(10) }
                LaunchedEffect(Unit) {
                    while (countdown > 0) {
                        delay(1_000L)
                        countdown--
                    }
                    onNext()
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(Spacing.xl)
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(palette.surfaceRaised.copy(alpha = 0.97f))
                        .border(1.dp, palette.hairline, RoundedCornerShape(20.dp))
                        .padding(Spacing.lg),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text("Up next in $countdown", style = CineMeshTheme.typography.labelLarge, color = palette.accent)
                    Text(upNext, style = CineMeshTheme.typography.titleMedium, color = palette.textPrimary)
                    Spacer(Modifier.height(Spacing.xs))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        androidx.compose.material3.TextButton(onClick = { upNextCancelled = true }) {
                            Text("Cancel", color = palette.textSecondary)
                        }
                        PillButton(label = "Play now", icon = Icons.Rounded.SkipNext, onClick = onNext)
                    }
                }
            } else if (nearEnd && !ended) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = Spacing.lg, bottom = 150.dp),
                ) {
                    PillButton(label = "Next episode", icon = Icons.Rounded.SkipNext, onClick = onNext)
                }
            }
        }

        failure?.let { code ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(Spacing.xl)
                    .widthIn(max = 420.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.surfaceRaised.copy(alpha = 0.96f))
                    .border(1.dp, palette.hairline, RoundedCornerShape(20.dp))
                    .padding(Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Can't play this one", style = CineMeshTheme.typography.titleLarge, color = palette.textPrimary)
                Text(
                    text = failureSentence(code, softwareWasTried = session.softwareDecoding),
                    style = CineMeshTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(top = Spacing.xs),
                )
                if (session.externalIntent != null) {
                    Spacer(Modifier.height(Spacing.md))
                    PillButton(
                        label = "Open in another player",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        onClick = { openExternally(context, session, exo) },
                    )
                }
            }
        }

        val chromeAlpha by animateFloatAsState(
            targetValue = if (chromeVisible) 1f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "chrome",
        )

        if (locked) {
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterStart).padding(Spacing.lg),
            ) {
                GlassButton("Unlock controls", 1f, { locked = false }, Modifier.size(52.dp)) {
                    Icon(Icons.Rounded.Lock, null, tint = Color.White)
                }
            }
        } else if (chromeAlpha > 0.01f) {
            Column(modifier = Modifier.fillMaxSize()) {
                PlayerTopBar(
                    title = session.title,
                    subtitle = when {
                        room != null -> "Watching together · ${room.members.count { it.state != MemberState.INVITED }} in the room"
                        else -> session.sourceLabel?.let { label ->
                            if (session.softwareDecoding) "$label · software decoding" else label
                        }
                    },
                    alpha = chromeAlpha,
                    onClose = onClose,
                    tracks = tracks,
                    onSelectTrack = { type, group, index ->
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().apply {
                            if (group == null) {
                                setTrackTypeDisabled(type, true)
                            } else {
                                setTrackTypeDisabled(type, false)
                                setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                            }
                        }.build()
                    },
                    onOpenExternal = session.externalIntent?.let { { openExternally(context, session, exo) } },
                    onInvite = onInvite,
                )
                if (room != null) {
                    RoomStrip(room, chromeAlpha, Modifier.padding(horizontal = Spacing.md))
                }
                Spacer(Modifier.weight(1f))
                PlayerBottomBar(
                    alpha = chromeAlpha,
                    playing = if (inRoom) room?.timeline?.playing == true else playing,
                    positionMs = scrubMs ?: positionMs,
                    durationMs = durationMs,
                    bufferedMs = bufferedMs,
                    rate = if (inRoom) room?.timeline?.rate?.toFloat() ?: 1f else rate,
                    isScrubbing = scrubMs != null,
                    onTogglePlay = ::togglePlay,
                    onSeek = ::seekTo,
                    onScrubbing = { fraction -> scrubMs = (fraction * durationMs.coerceAtLeast(0L)).toLong() },
                    onRate = ::setRate,
                    onLock = {
                        locked = true
                        chromeVisible = true
                    },
                    onResize = {
                        resizeMode = when (resizeMode) {
                            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        }
                    },
                    onRotate = { context.findActivity()?.toggleOrientation() },
                )
            }
        }
    }

    BackHandler(onBack = { if (locked) chromeVisible = true else onClose() })
}

/**
 * Follows the room's timeline.
 *
 * Four times a second it asks where the room is now (on the host's clock, converted through the
 * measured offset) and moves the local player there: play/pause to match, then every second a drift
 * check — ignore under 100 ms, gently change speed up to 1 s, seek beyond that (ADR-0009).
 */
@Composable
private fun RoomPlayerSync(exo: Player, party: WatchParty) {
    LaunchedEffect(exo, party) {
        val drift = DriftController()
        var lastCheckNs = 0L
        while (true) {
            delay(SYNC_TICK_MS)
            val room = party.state.value.room ?: continue
            if (!room.clockReady) {
                if (exo.playWhenReady) exo.pause()
                party.localState = MemberState.JOINING
                continue
            }
            val now = System.nanoTime()
            val timeline = room.timeline
            if (now < room.effectiveAtLocalNs) continue
            val duration = exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            val expected = timeline.positionAt(party.hostNowNs()).coerceAtMost(duration)
            val ready = exo.playbackState == Player.STATE_READY

            if (!timeline.playing) {
                if (exo.playWhenReady) exo.pause()
                if (exo.playbackParameters.speed != timeline.rate.toFloat()) {
                    exo.setPlaybackParameters(PlaybackParameters(timeline.rate.toFloat()))
                }
                if (ready && abs(exo.currentPosition - timeline.anchorPositionMs) > PAUSED_TOLERANCE_MS) {
                    exo.seekTo(timeline.anchorPositionMs)
                }
                drift.reset()
                party.localDriftMs = 0
                party.localState = if (ready) MemberState.PAUSED else MemberState.BUFFERING
                continue
            }

            if (!exo.playWhenReady) {
                if (abs(exo.currentPosition - expected) > PAUSED_TOLERANCE_MS) exo.seekTo(expected)
                exo.play()
                drift.reset()
                lastCheckNs = now
                continue
            }
            if (!ready) {
                party.localState = MemberState.BUFFERING
                continue
            }
            party.localState = MemberState.PLAYING
            if (now - lastCheckNs < 1_000_000_000L) continue
            lastCheckNs = now
            val driftMs = exo.currentPosition - expected
            party.localDriftMs = driftMs.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            val base = timeline.rate.toFloat()
            when (val decision = drift.evaluate(driftMs, now, expected)) {
                DriftDecision.Hold -> if (exo.playbackParameters.speed != base) {
                    exo.setPlaybackParameters(PlaybackParameters(base))
                }
                is DriftDecision.Nudge -> exo.setPlaybackParameters(PlaybackParameters(base * decision.factor.toFloat()))
                is DriftDecision.Seek -> {
                    exo.setPlaybackParameters(PlaybackParameters(base))
                    exo.seekTo(decision.targetPositionMs.coerceAtMost(duration))
                }
            }
        }
    }
}

/** Who is in the room, and how close each phone is to the shared second. */
@Composable
private fun RoomStrip(room: WatchParty.Room, alpha: Float, modifier: Modifier = Modifier) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.45f * alpha))
            .border(1.dp, Color.White.copy(alpha = 0.12f * alpha), RoundedCornerShape(50))
            .padding(horizontal = Spacing.sm, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Icon(Icons.Rounded.Groups, null, tint = palette.accent.copy(alpha = alpha), modifier = Modifier.size(18.dp))
        room.members.filter { it.state != MemberState.INVITED }.take(6).forEach { member ->
            val color = when (member.state) {
                MemberState.PLAYING, MemberState.PAUSED, MemberState.READY -> Color(0xFF4ADE80)
                MemberState.RECONNECTING -> palette.alert
                else -> Color(0xFFFBBF24)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (member.isSelf) "You" else member.name.substringAfter("CineMesh on ").take(12),
                    color = Color.White.copy(alpha = 0.9f * alpha),
                    style = CineMeshTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PlayerTopBar(
    title: String,
    subtitle: String?,
    alpha: Float,
    onClose: () -> Unit,
    tracks: Tracks,
    onSelectTrack: (type: Int, group: Tracks.Group?, index: Int) -> Unit,
    onOpenExternal: (() -> Unit)?,
    onInvite: (() -> Unit)?,
) {
    var tracksOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f * alpha))
            .statusBarsPadding()
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        GlassButton("Close player", alpha, onClose, Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Close, null, tint = Color.White)
        }
        Column(modifier = Modifier.weight(1f).padding(start = Spacing.xxs)) {
            Text(
                text = title,
                style = CineMeshTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = CineMeshTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onInvite != null) {
            GlassButton("Invite friends", alpha, onInvite, Modifier.size(44.dp)) {
                Icon(Icons.Rounded.Groups, null, tint = Color.White)
            }
        }
        Box {
            GlassButton("Audio and subtitles", alpha, { tracksOpen = true }, Modifier.size(44.dp)) {
                Icon(Icons.Rounded.Subtitles, null, tint = Color.White)
            }
            DropdownMenu(expanded = tracksOpen, onDismissRequest = { tracksOpen = false }) {
                TrackSection("Audio", C.TRACK_TYPE_AUDIO, tracks, allowOff = false) { group, index ->
                    tracksOpen = false
                    onSelectTrack(C.TRACK_TYPE_AUDIO, group, index)
                }
                HorizontalDivider()
                TrackSection("Subtitles", C.TRACK_TYPE_TEXT, tracks, allowOff = true) { group, index ->
                    tracksOpen = false
                    onSelectTrack(C.TRACK_TYPE_TEXT, group, index)
                }
                if (onOpenExternal != null) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Open in another player") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                        onClick = {
                            tracksOpen = false
                            onOpenExternal()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackSection(
    label: String,
    type: Int,
    tracks: Tracks,
    allowOff: Boolean,
    onPick: (Tracks.Group?, Int) -> Unit,
) {
    val palette = CineMeshTheme.colors
    val groups = tracks.groups.filter { it.type == type }
    Text(
        text = label,
        style = CineMeshTheme.typography.labelMedium,
        color = palette.textTertiary,
        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
    )
    if (groups.isEmpty()) {
        DropdownMenuItem(text = { Text("None in this file", color = palette.textTertiary) }, onClick = {}, enabled = false)
        return
    }
    if (allowOff) {
        val anySelected = groups.any { it.isSelected }
        DropdownMenuItem(
            text = { Text("Off", color = if (!anySelected) palette.accent else palette.textPrimary) },
            onClick = { onPick(null, 0) },
        )
    }
    groups.forEach { group ->
        for (index in 0 until group.length) {
            if (!group.isTrackSupported(index)) continue
            val format = group.getTrackFormat(index)
            val name = listOfNotNull(
                format.label,
                format.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage.takeIf { l -> l.isNotBlank() } ?: it },
                format.channelCount.takeIf { it > 0 && type == C.TRACK_TYPE_AUDIO }?.let { if (it > 2) "${it - 1}.1" else if (it == 2) "Stereo" else "Mono" },
            ).distinct().joinToString(" · ").ifBlank { "Track ${index + 1}" }
            DropdownMenuItem(
                text = { Text(name, color = if (group.isTrackSelected(index)) palette.accent else palette.textPrimary) },
                onClick = { onPick(group, index) },
            )
        }
    }
}

@Composable
private fun PlayerBottomBar(
    alpha: Float,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    rate: Float,
    isScrubbing: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onScrubbing: (Float) -> Unit,
    onRate: (Float) -> Unit,
    onLock: () -> Unit,
    onResize: () -> Unit,
    onRotate: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    var speedOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f * alpha))
            .navigationBarsPadding()
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        if (isScrubbing) {
            Text(
                text = clock(positionMs),
                style = CineMeshTheme.typography.headlineMedium,
                color = Color.White,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(clock(positionMs), style = CineMeshTheme.typography.labelLarge, color = Color.White)
            Spacer(Modifier.weight(1f))
            Text(
                text = "-" + clock((durationMs - positionMs).coerceAtLeast(0L)),
                style = CineMeshTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
        ScrubBar(positionMs, bufferedMs, durationMs, alpha, onSeek, onScrubbing)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                GlassButton("Lock controls", alpha, onLock, Modifier.size(42.dp)) {
                    Icon(Icons.Rounded.LockOpen, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                GlassButton("Rotate", alpha, onRotate, Modifier.size(42.dp)) {
                    Icon(Icons.Rounded.ScreenRotation, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            GlassButton("Back 10 seconds", alpha, { onSeek(positionMs - 10_000L) }, Modifier.size(50.dp)) {
                Icon(Icons.Rounded.Replay10, null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(Spacing.lg))
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(palette.accent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = if (playing) "Pause" else "Play",
                        onClick = onTogglePlay,
                    )
                    .semantics { contentDescription = if (playing) "Pause" else "Play" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = palette.onAccent,
                    modifier = Modifier.size(38.dp),
                )
            }
            Spacer(Modifier.width(Spacing.lg))
            GlassButton("Forward 10 seconds", alpha, { onSeek(positionMs + 10_000L) }, Modifier.size(50.dp)) {
                Icon(Icons.Rounded.Forward10, null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End)) {
                GlassButton("Picture size", alpha, onResize, Modifier.size(42.dp)) {
                    Icon(Icons.Rounded.AspectRatio, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Box {
                    GlassButton("Playback speed", alpha, { speedOpen = true }, Modifier.size(42.dp)) {
                        if (rate == 1f) {
                            Icon(Icons.Rounded.Speed, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        } else {
                            Text("${trim(rate)}×", style = CineMeshTheme.typography.labelMedium, color = Color.White)
                        }
                    }
                    DropdownMenu(expanded = speedOpen, onDismissRequest = { speedOpen = false }) {
                        listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (option == 1f) "Normal" else "${trim(option)}×",
                                        color = if (option == rate) palette.accent else palette.textPrimary,
                                        fontWeight = if (option == rate) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    speedOpen = false
                                    onRate(option)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScrubBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    alpha: Float,
    onSeek: (Long) -> Unit,
    onScrubbing: (Float) -> Unit,
) {
    val palette = CineMeshTheme.colors
    var widthPx by remember { mutableFloatStateOf(0f) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val density = LocalDensity.current

    val shownFraction = dragFraction
        ?: if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    fun fractionAt(x: Float): Float = if (widthPx <= 0f) 0f else (x / widthPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(durationMs) {
                widthPx = size.width.toFloat()
                detectTapGestures { offset -> onSeek((fractionAt(offset.x) * durationMs).toLong()) }
            }
            .pointerInput(durationMs) {
                widthPx = size.width.toFloat()
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val at = fractionAt(offset.x)
                        dragFraction = at
                        onScrubbing(at)
                    },
                    onDragEnd = {
                        dragFraction?.let { onSeek((it * durationMs).toLong()) }
                        dragFraction = null
                    },
                    onDragCancel = { dragFraction = null },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val at = fractionAt(change.position.x)
                        dragFraction = at
                        onScrubbing(at)
                    },
                )
            }
            .semantics { contentDescription = "Playback position, ${clock(positionMs)} of ${clock(durationMs)}" },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackHeight = if (dragFraction != null) 6.dp else 4.dp
        Box(Modifier.fillMaxWidth().height(trackHeight).clip(CircleShape).background(Color.White.copy(alpha = 0.22f * alpha)))
        Box(Modifier.fillMaxWidth(bufferedFraction).height(trackHeight).clip(CircleShape).background(Color.White.copy(alpha = 0.4f * alpha)))
        Box(
            Modifier
                .fillMaxWidth(shownFraction)
                .height(trackHeight)
                .clip(CircleShape)
                .background(palette.accent)
                .then(Modifier),
        )
        val thumb = if (dragFraction != null) 20.dp else 14.dp
        val thumbOffset = with(density) { ((shownFraction * widthPx) - (thumb / 2).toPx()).coerceAtLeast(0f).toDp() }
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(thumb)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = alpha)),
        )
    }
}

@Composable
private fun GestureLevel(icon: ImageVector, level: Float, modifier: Modifier = Modifier) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(Spacing.sm))
        Box(Modifier.width(120.dp).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).fillMaxHeight().background(palette.accent))
        }
    }
}

@Composable
private fun PillButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(palette.accent)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = palette.onAccent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Spacing.xs))
        Text(label, color = palette.onAccent, style = CineMeshTheme.typography.labelLarge)
    }
}

@Composable
private fun GlassButton(
    label: String,
    alpha: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f * alpha))
            .border(1.dp, Color.White.copy(alpha = 0.14f * alpha), CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private fun openExternally(context: Context, session: PlayerSession, exo: Player) {
    val intent = session.externalIntent?.invoke() ?: return
    exo.pause()
    try {
        context.startActivity(Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "No other video player is installed.", android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // Brightness set by the gesture belongs to this film only.
            window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
        }
    }
}

/** Turns to landscape for a wide film, and gives the phone back its orientation on close. */
@Composable
private fun AutoLandscape(exo: Player) {
    val context = LocalContext.current
    DisposableEffect(exo) {
        val activity = context.findActivity()
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0 &&
                    activity?.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ) {
                    activity.requestedOrientation = if (videoSize.width >= videoSize.height) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    }
                }
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

private fun Activity.toggleOrientation() {
    requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    } else {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
}

@Composable
private fun ImmersiveBars(hidden: Boolean) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    DisposableEffect(hidden, window) {
        if (window == null) return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(window, view)
        if (hidden) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun PlaybackException.isDecoderRefusal(): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    -> true
    else -> false
}

internal fun failureSentence(code: String, softwareWasTried: Boolean = false): String = when {
    code.contains("DECOD") && softwareWasTried ->
        "This phone has no decoder for this file (10-bit HEVC is the usual reason). Try another player, " +
            "or watch it on the phone that owns it."
    code.contains("DECOD") ->
        "This phone's decoder can't handle this file — 10-bit HEVC is the usual reason."
    code.contains("IO_") || code.contains("NETWORK") || code.contains("TIMEOUT") ->
        "The phone sharing this stopped sending. Check it's still nearby, on the same Wi-Fi and in the group."
    else -> "This file could not be read."
}

internal fun clock(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val seconds = total % 60
    val minutes = total / 60
    return if (minutes >= 60) "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds) else "%d:%02d".format(minutes, seconds)
}

private fun trim(rate: Float): String =
    if (rate == rate.toInt().toFloat()) rate.toInt().toString() else rate.toString().trimEnd('0')

private const val TICK_MS = 500L
private const val REPORT_MS = 5_000L
private const val CHROME_TIMEOUT_MS = 3_500L
private const val SYNC_TICK_MS = 250L
private const val PAUSED_TOLERANCE_MS = 400L


/**
 * A sentence for a film that plays with a part missing: a track this phone has no decoder for is
 * skipped silently by the player, which looks like a broken film rather than a phone limit.
 */
private fun unplayableNotice(tracks: Tracks): String? {
    fun groupsOf(type: Int) = tracks.groups.filter { it.type == type }
    val audio = groupsOf(C.TRACK_TYPE_AUDIO)
    val video = groupsOf(C.TRACK_TYPE_VIDEO)
    return when {
        video.isNotEmpty() && video.none { it.isSupported } ->
            "This phone can't decode this video's picture format. Try another player such as VLC."
        audio.isNotEmpty() && audio.none { it.isSupported } -> {
            val codec = audio.firstOrNull()?.getTrackFormat(0)?.sampleMimeType?.substringAfter('/')?.uppercase()
            "This film's audio${codec?.let { " ($it)" } ?: ""} can't play on this phone, so it is silent. " +
                "Pick another audio track, or open it in another player."
        }
        else -> null
    }
}
