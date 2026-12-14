package com.cinemesh.app.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.cinemesh.app.data.SessionTokenProvider
import com.cinemesh.app.data.StreamTicket
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.player.PinnedMediaDataSource

/**
 * One film, playing: the player, where it came from, and the decoder it is using.
 *
 * The two factories below are the whole difference between watching your own file and watching a
 * friend's. Everything above this class — controls, chrome, resume, progress — is shared, so a bug
 * fixed in the player is fixed for both sources, and the two cannot drift.
 *
 * **Two decoders, one session.** Phones disagree about what they can decode: 10-bit HEVC is ordinary
 * in a downloaded library and absent from a cheap tablet's hardware decoder. So the session starts on
 * the hardware path and can be rebuilt on the platform's **software** decoders when the hardware
 * refuses the file — the same thing a desktop player does when it offers "software decoding". The
 * player is held in snapshot state precisely so that swap repaints the screen instead of leaving the
 * chrome pointing at a released player.
 */
class PlayerSession private constructor(
    val mediaId: MediaId,
    val title: String,
    /** Null when the file is on this phone; otherwise the sentence that says whose it is. */
    val sourceLabel: String?,
    val resumeAtMs: Long,
    /** The phone serving the bytes, or null for this phone's own file. */
    val sourceDeviceId: com.cinemesh.core.model.DeviceId? = null,
    /** An intent that opens the same title in another installed player, or null when none can. */
    val externalIntent: (() -> android.content.Intent?)? = null,
    /** Builds a player for one decoder path, starting at one position. Called twice at most. */
    private val create: (software: Boolean, startAtMs: Long) -> ExoPlayer,
) {

    private val holder = mutableStateOf(create(forceSoftware, resumeAtMs))

    /** The player to draw. Replaced in place when the decoder path changes. */
    val exo: ExoPlayer get() = holder.value

    /** True once the file is being decoded by the CPU instead of the hardware decoder. */
    var softwareDecoding by mutableStateOf(forceSoftware)
        private set

    /**
     * Rebuilds the player on the software decoders, at the position it had reached.
     *
     * Returns false when this session is already on the software path — the caller must not loop on
     * a failure that cannot be fixed by switching, and it is the caller that has the error card.
     */
    fun retryWithSoftware(): Boolean {
        if (softwareDecoding) return false
        val previous = holder.value
        val at = previous.currentPosition.coerceAtLeast(0L)
        val wasPlaying = previous.playWhenReady
        Log.i(TAG, "player: the hardware decoder refused this file, retrying in software at ${at}ms")
        val next = runCatching { create(true, at) }.getOrNull() ?: return false
        holder.value = next
        softwareDecoding = true
        // The old player goes last: releasing first can drop the surface the new one is about to use,
        // and `playWhenReady` is copied rather than assumed because a paused film stays paused.
        next.playWhenReady = wasPlaying
        runCatching { previous.release() }
        return true
    }

    /** The window flags this keeps coherent; `C.TIME_UNSET` is the only duration Media3 promises. */
    val hasDuration: Boolean get() = exo.duration != C.TIME_UNSET

    companion object {

        private const val TAG = "CineMesh"

        /**
         * The user's "always decode in software" setting, for older phones whose hardware decoder
         * shows green frames or stutters without ever reporting an error. Read once at launch.
         */
        @Volatile
        var forceSoftware: Boolean = false

        /**
         * This phone's own file, straight from its document uri.
         *
         * No token, no server, no loopback: the app already holds a read grant to the folder, which
         * is the whole authorisation story for a file you own (ADR-0017).
         */
        fun local(
            context: Context,
            mediaId: MediaId,
            title: String,
            uri: String,
            resumeAtMs: Long,
            autoplay: Boolean = true,
        ): PlayerSession = PlayerSession(
            mediaId = mediaId,
            title = title,
            sourceLabel = "Playing from this phone",
            resumeAtMs = resumeAtMs,
            externalIntent = {
                android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(uri), "video/*")
                    .putExtra(android.content.Intent.EXTRA_TITLE, title)
                    .putExtra("title", title)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            create = { software, startAt ->
                build(context, software).apply {
                    setMediaItem(MediaItem.fromUri(Uri.parse(uri)), startAt.coerceAtLeast(0L))
                    prepare()
                    playWhenReady = autoplay
                }
            },
        )

        /**
         * A peer's title, over the pinned media client.
         *
         * The MIME type is deliberately not passed: the wire carries a `mediaId`, not a container,
         * and guessing "video/mp4" would break every Matroska file in a real library. A progressive
         * source sniffs the container from the first bytes, which is exactly what a range server
         * hands it. The pin comes from the peer's record, so the certificate that reaches this URL
         * must be theirs and nobody else's.
         */
        fun remote(
            context: Context,
            ticket: StreamTicket,
            peerPin: ByteArray,
            deviceName: String,
            sourceDeviceId: com.cinemesh.core.model.DeviceId,
            renew: () -> String?,
            autoplay: Boolean = true,
            externalIntent: (() -> android.content.Intent?)? = null,
        ): PlayerSession {
            val endpoint = object : PinnedMediaDataSource.MediaEndpoint {
                override fun pinFor(uri: Uri): ByteArray? =
                    if (uri.host != null) peerPin else null
            }
            val tokens = SessionTokenProvider(initialToken = ticket.token, renewer = renew)
            return PlayerSession(
                mediaId = ticket.mediaId,
                title = ticket.title,
                sourceLabel = "Playing from $deviceName",
                resumeAtMs = ticket.resumeAtMs,
                sourceDeviceId = sourceDeviceId,
                externalIntent = externalIntent,
                create = { software, startAt ->
                    val source = ProgressiveMediaSource.Factory(
                        PinnedMediaDataSource.Factory(endpoint, tokens),
                    ).createMediaSource(MediaItem.fromUri(Uri.parse(ticket.url)))
                    build(context, software).apply {
                        setMediaSource(source, startAt.coerceAtLeast(0L))
                        prepare()
                        playWhenReady = autoplay
                    }
                },
            )
        }

        /**
         * The renderers for one decoder path.
         *
         * `setEnableDecoderFallback(true)` covers the ordinary case — a phone with two hardware
         * decoders where the first cannot be opened. It does **not** cover the case this app meets on
         * real files: a hardware decoder that opens happily and then reports the *format* as beyond
         * its capabilities (10-bit HEVC on a budget tablet). That is a playback error, so the player
         * rebuilds on [SoftwareOnlyCodecs] instead of pretending the file is broken.
         */
        private fun build(context: Context, software: Boolean): ExoPlayer =
            ExoPlayer.Builder(context, renderers(context, software))
                // Calls, alarms and other apps' audio pause the film instead of talking over it,
                // and unplugging headphones pauses rather than blasting the speaker.
                .setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .setSeekBackIncrementMs(10_000)
                .setSeekForwardIncrementMs(10_000)
                .build()

        private fun renderers(context: Context, software: Boolean): DefaultRenderersFactory =
            DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                // Audio a phone cannot decode in hardware (AC3/DTS in many films) still plays
                // through whatever extension is present, instead of the film going silent.
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .apply { if (software) setMediaCodecSelector(SoftwareOnlyCodecs) }
    }
}

/**
 * The platform's own software decoders, and nothing else.
 *
 * These are the `c2.android.*` / `OMX.google.*` codecs that ship inside Android: slower and warmer
 * than a hardware block, and far more tolerant — the platform HEVC decoder handles profiles a
 * handset's block decoder refuses. Selecting by `softwareOnly` rather than by name keeps this honest
 * across vendors and API levels.
 */
private object SoftwareOnlyCodecs : MediaCodecSelector {

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> = MediaCodecSelector.DEFAULT
        .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        .filter { info -> info.softwareOnly }
}
