package com.cinemesh.app.data

import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.proto.EnvelopeBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Who is watching what from this phone, and who has watched what.
 *
 * Viewers report their position to the phone they stream from every few seconds (see
 * [EnvelopeBody.StreamStats]). The owner keeps the live list in memory and a history of the last
 * [MAX_HISTORY] viewings on disk, so it can answer "did Ravi finish it?" a week later. Nothing
 * here leaves this phone.
 */
class ViewingActivity(
    private val file: File,
    private val scope: CoroutineScope,
    private val titleOf: (mediaId: String) -> String?,
    private val nameOf: (DeviceId) -> String,
) {

    data class Viewing(
        val viewerId: String,
        val viewerName: String,
        val mediaId: String,
        val title: String,
        val positionMs: Long,
        val durationMs: Long,
        val playing: Boolean,
        val startedAtMs: Long,
        val updatedAtMs: Long,
        val stopped: Boolean,
    ) {
        val key: String get() = "$viewerId/$mediaId"
        val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val finished: Boolean get() = durationMs > 0 && positionMs >= durationMs * FINISHED_FRACTION
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Viewing>()

    private val _live = MutableStateFlow<List<Viewing>>(emptyList())

    /** Viewings that reported in the last [LIVE_WINDOW_MS] and have not stopped, newest first. */
    val live: StateFlow<List<Viewing>> = _live.asStateFlow()

    private val _history = MutableStateFlow<List<Viewing>>(emptyList())

    /** Every remembered viewing, newest first. */
    val history: StateFlow<List<Viewing>> = _history.asStateFlow()

    private val _started = MutableSharedFlow<Viewing>(extraBufferCapacity = 8)

    /** Fires once when a friend starts (or comes back to) one of this phone's titles. */
    val started: SharedFlow<Viewing> = _started.asSharedFlow()

    init {
        scope.launch(Dispatchers.IO) {
            load()
            publish()
            // Live means "reported recently": a viewer whose phone died never sends a stop.
            while (true) {
                delay(10_000L)
                publish()
            }
        }
    }

    fun onReport(from: DeviceId, stats: EnvelopeBody.StreamStats) {
        if (stats.mediaId.isBlank()) return
        val now = System.currentTimeMillis()
        val key = "${from.value}/${stats.mediaId}"
        var announce: Viewing? = null
        synchronized(lock) {
            val previous = entries[key]
            val wasLive = previous != null && !previous.stopped && now - previous.updatedAtMs < LIVE_WINDOW_MS
            val next = Viewing(
                viewerId = from.value,
                viewerName = nameOf(from),
                mediaId = stats.mediaId,
                title = titleOf(stats.mediaId) ?: previous?.title ?: "A title from this phone",
                positionMs = stats.positionMs.coerceAtLeast(0L),
                durationMs = stats.durationMs.coerceAtLeast(previous?.durationMs ?: 0L),
                playing = stats.playState == EnvelopeBody.StreamStats.PLAY_STATE_PLAYING,
                startedAtMs = if (wasLive) previous!!.startedAtMs else now,
                updatedAtMs = now,
                stopped = stats.playState == EnvelopeBody.StreamStats.PLAY_STATE_STOPPED,
            )
            entries.remove(key)
            entries[key] = next
            while (entries.size > MAX_HISTORY) entries.remove(entries.keys.first())
            if (!wasLive && !next.stopped) announce = next
        }
        announce?.let { _started.tryEmit(it) }
        publish()
        scope.launch(Dispatchers.IO) { save() }
    }

    /** Forgets every viewing, on the owner's request. */
    fun clear() {
        synchronized(lock) { entries.clear() }
        publish()
        scope.launch(Dispatchers.IO) { save() }
    }

    private fun publish() {
        val now = System.currentTimeMillis()
        val all = synchronized(lock) { entries.values.toList().asReversed() }
        _history.value = all
        _live.value = all.filter { !it.stopped && now - it.updatedAtMs < LIVE_WINDOW_MS }
    }

    private fun load() {
        val text = runCatching { file.readText() }.getOrNull() ?: return
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return
        synchronized(lock) {
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val v = Viewing(
                    viewerId = o.optString("v"),
                    viewerName = o.optString("n"),
                    mediaId = o.optString("m"),
                    title = o.optString("t"),
                    positionMs = o.optLong("p"),
                    durationMs = o.optLong("d"),
                    playing = false,
                    startedAtMs = o.optLong("s"),
                    updatedAtMs = o.optLong("u"),
                    // Anything on disk is over: the app was not running to hear the rest.
                    stopped = true,
                )
                if (v.viewerId.isNotBlank() && v.mediaId.isNotBlank()) entries[v.key] = v
            }
        }
    }

    private fun save() {
        val snapshot = synchronized(lock) { entries.values.toList() }
        val array = JSONArray()
        snapshot.forEach { v ->
            array.put(
                JSONObject()
                    .put("v", v.viewerId).put("n", v.viewerName).put("m", v.mediaId).put("t", v.title)
                    .put("p", v.positionMs).put("d", v.durationMs).put("s", v.startedAtMs).put("u", v.updatedAtMs),
            )
        }
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(array.toString())
            tmp.renameTo(file)
        }
    }

    companion object {
        const val LIVE_WINDOW_MS = 45_000L
        const val MAX_HISTORY = 300
        const val FINISHED_FRACTION = 0.92
        /** How often a viewer reports while playing. */
        const val REPORT_EVERY_MS = 5_000L
    }
}
