package com.cinemesh.core.player

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.ReasonCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

/**
 * One title being watched.
 *
 * `url` is built by whoever owns the control channel, because only it knows the peer's address and
 * the token. The player is handed a URL and a MIME type and never invents either: the URI has no
 * extension for Media3 to infer from, and `MediaEndpoint.specFor` has already sniffed the container.
 */
data class PlaybackRequest(
    val mediaId: MediaId,
    val url: String,
    val mimeType: String,
    val title: String,
    val resumeAtMs: Long = 0L,
    val subtitles: List<SubtitleTrack> = emptyList(),
) {

    /** One sidecar, already known to be WebVTT by the endpoint that serves it. */
    data class SubtitleTrack(
        val index: Int,
        val url: String,
        val label: String,
        val language: String = "",
        val isDefault: Boolean = false,
    )
}

/** What the screen draws, and the only thing the UI observes. */
data class PlaybackState(
    val mediaId: MediaId? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val rate: Double = 1.0,
    /** Set once, when the picture is impossible: the codec, the file, or the permission. */
    val failure: PlaybackFailure? = null,
)

/** A failure with a reason and a next step, because `R8` asks for both. */
data class PlaybackFailure(val reason: ReasonCode, val detail: String, val retryable: Boolean)

/**
 * The seam `core:room` drives. A room command must never reach the `Player` directly: under
 * `ControlPolicy.HOST_ONLY` a member's tap has to be refused, and the only way to refuse it is for
 * every command to pass through the room first (`docs/07` section 7).
 */
interface PlaybackPort {

    fun play()

    fun pause()

    fun seekTo(positionMs: Long)

    /** Pitch-preserving speed, used by the drift loop's ±3 % nudge. */
    fun setPlaybackRate(rate: Double)

    val positionMs: Long

    /** True once the buffer covers `positionMs + BUFFER_GATE_AHEAD_MS`, which is what "ready" means. */
    fun bufferedAheadMs(): Long
}

/**
 * ExoPlayer, wired so that no default HTTP stack can be substituted and no transcoding is pretended.
 *
 * Progressive HTTP only: with no transcoder there are no renditions, so a manifest would be a slower
 * way to say "range requests". The consequence is accepted and stated in the UI rather than hidden —
 * a file whose bitrate exceeds the link is not watchable here.
 */
class CineMeshPlayer(
    context: Context,
    tokens: PinnedMediaDataSource.TokenProvider,
    private val endpoint: PinnedMediaDataSource.MediaEndpoint,
) : Closeable, PlaybackPort {

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val dataSourceFactory = PinnedMediaDataSource.Factory(endpoint, tokens)

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .setLoadControl(
            DefaultLoadControl.Builder()
                // A LAN's first frame matters more than depth, and BUFFER_GATE_AHEAD_MS is what a
                // room member has to hold before it counts as ready.
                .setBufferDurationsMs(
                    MIN_BUFFER_MS.toInt(),
                    MAX_BUFFER_MS.toInt(),
                    BUFFER_FOR_PLAYBACK_MS.toInt(),
                    BUFFER_AFTER_REBUFFER_MS.toInt(),
                )
                .build(),
        )
        .build()
        .apply {
            setSeekParameters(SeekParameters.CLOSEST_SYNC)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) = publish()
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && !isPlaying) {
                        // A ready-but-not-playing player is either paused by the user or gated by a
                        // room command; neither is a failure, so only position and duration move.
                        publish()
                    } else {
                        publish()
                    }
                }

                override fun onPlaybackParametersChanged(parameters: PlaybackParameters) = publish()

                override fun onPlayerError(error: PlaybackException) {
                    _state.value = _state.value.copy(
                        buffering = false,
                        failure = classify(error),
                    )
                }
            })
        }

    private var requested: PlaybackRequest? = null

    /** Loads a title and prepares it. Position is applied from [PlaybackRequest.resumeAtMs]. */
    fun load(request: PlaybackRequest) {
        requested = request
        val item = MediaItem.Builder()
            .setUri(request.url)
            .setMimeType(request.mimeType)
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(request.title)
                    .build(),
            )
            .setSubtitleConfigurations(
                request.subtitles.map { track ->
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(track.url))
                        // The route has no extension, so Media3 cannot infer the type: without this
                        // the track silently never loads (docs/07 section 7).
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLanguage(track.language.ifEmpty { null })
                        .setLabel(track.label)
                        .setId(track.index.toString())
                        .setSelectionFlags(if (track.isDefault) C.SELECTION_FLAG_DEFAULT else 0)
                        .build()
                },
            )
            .build()

        player.setMediaItem(item, request.resumeAtMs.coerceAtLeast(0L))
        player.prepare()
        publish()
    }

    override fun play() {
        player.play()
        publish()
    }

    override fun pause() {
        player.pause()
        publish()
    }

    override fun seekTo(positionMs: Long) {
        player.seekTo(positionMs.coerceAtLeast(0L))
        publish()
    }

    override fun setPlaybackRate(rate: Double) {
        player.setPlaybackParameters(PlaybackParameters(rate.toFloat()))
        publish()
    }

    override val positionMs: Long
        get() = player.currentPosition.coerceAtLeast(0L)

    override fun bufferedAheadMs(): Long {
        val position = player.currentPosition
        val buffered = player.bufferedPosition
        return (buffered - position).coerceAtLeast(0L)
    }

    /** Re-reads the player, so the screen's state never drifts from the pipeline's. */
    fun publish() {
        val player = player
        val current = requested
        _state.value = _state.value.copy(
            mediaId = current?.mediaId,
            playing = player.isPlaying,
            buffering = player.playbackState == Player.STATE_BUFFERING,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L,
            rate = player.playbackParameters.speed.toDouble(),
        )
    }

    fun clearFailure() {
        _state.value = _state.value.copy(failure = null)
    }

    override fun close() {
        runCatching { player.release() }
    }

    /**
     * Turns a `PlaybackException` into a reason the UI can act on. A decoder failure is a normal
     * path on a phone that cannot decode the track, not a bug — and it is the one case where the
     * answer is "play it somewhere else" rather than "retry".
     */
    private fun classify(error: PlaybackException): PlaybackFailure {
        val detail = error.cause?.message ?: error.message.orEmpty()
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            ->
                PlaybackFailure(ReasonCode.UNSUPPORTED_CODEC, detail, retryable = false)

            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            ->
                PlaybackFailure(ReasonCode.MEDIA_UNAVAILABLE, detail, retryable = false)

            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            ->
                PlaybackFailure(ReasonCode.SOURCE_OFFLINE, detail, retryable = true)

            else ->
                PlaybackFailure(ReasonCode.INTERNAL, detail, retryable = true)
        }
    }

    private companion object {
        /** Local tuning, not protocol constants: a first frame matters more than depth on a LAN. */
        const val MIN_BUFFER_MS = Cinemesh.BUFFER_GATE_AHEAD_MS
        const val MAX_BUFFER_MS = 20_000L
        const val BUFFER_FOR_PLAYBACK_MS = 500L
        const val BUFFER_AFTER_REBUFFER_MS = 1_500L
    }
}
