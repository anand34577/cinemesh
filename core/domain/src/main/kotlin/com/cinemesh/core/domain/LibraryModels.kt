package com.cinemesh.core.domain

import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.TitleKind

/**
 * One title as the user sees it, after duplicates from several phones have collapsed into a
 * single entry with a list of places it can be played from (requirements L4, L5).
 *
 * This is a *view* model, not a wire type: the wire has per-owner `CatalogEntry`s and this is
 * the merge of them. Nothing here is persisted; it is derived each time the library changes.
 */
data class LibraryItem(
    val mediaId: MediaId,
    val title: String,
    val kind: TitleKind,
    val season: Int? = null,
    val episode: Int? = null,
    val year: Int? = null,
    val durationMs: Long? = null,
    val sizeBytes: Long = 0L,
    val videoHeight: Int? = null,
    val sources: List<SourceRef> = emptyList(),
    /** Where the user stopped last time, if anywhere. `null` means never started. */
    val resumeAtMs: Long? = null,
    val addedAtMs: Long = 0L,
    /** Stable seed for the poster's generated gradient until a real frame is extracted. */
    val posterKey: String = mediaId.value,
    /**
     * Whether anyone else may see this title (requirements L6: the owner decides).
     *
     * Only ever true for a title this phone owns: a peer's title is theirs to publish or withdraw,
     * and the local view has no say in it. The default is `true` because the demo catalogue and the
     * previews describe a shared library; the live repository always sets the real answer.
     */
    val sharedWithGroup: Boolean = true,
) {
    /** A title is playable while at least one source is reachable. */
    val isPlayable: Boolean get() = sources.any { it.online }

    /** True when this title lives only on this phone. */
    val isOwnedHere: Boolean get() = sources.any { it.isOwn }

    /** Rough bitrate hint used to warn before a heavy title is started on a weak link. */
    val approximateMbps: Double?
        get() {
            val duration = durationMs ?: return null
            if (duration <= 0L || sizeBytes <= 0L) return null
            return (sizeBytes * 8.0) / (duration / 1000.0) / 1_000_000.0
        }
}

/** One phone that can serve this title. */
data class SourceRef(
    val deviceId: DeviceId,
    val deviceName: String,
    val online: Boolean,
    val isOwn: Boolean,
)

/**
 * One folder this phone was given, and whether its titles are published to the group.
 *
 * The folder is the unit of the owner's decision, because that is the unit they actually chose in
 * the picker: sharing one directory and pausing another is how "only this much of my library is
 * visible" is expressed, and a title inside can still be pinned either way.
 *
 * Names are local. Nothing here is ever sent to a peer: the wire carries `mediaId`s and the grant
 * table, never a path or a folder name (contract R1).
 */
data class SharedFolder(
    val treeUri: String,
    val name: String,
    val titleCount: Int,
    val sharedCount: Int,
    val shared: Boolean,
)

/** What the library screen shows at any instant. Every state is renderable: no blank screens. */
sealed interface LibraryState {
    data object Loading : LibraryState

    /** Nothing shared in the group yet, or no group at all. Carries why, so the UI can say what to do. */
    data class Empty(val reason: EmptyReason) : LibraryState

    data class Content(
        val items: List<LibraryItem>,
        val lastUpdatedMs: Long,
    ) : LibraryState

    /** Something failed, and `R8` says the user gets a sentence and a next step. */
    data class Failed(val notice: NoticeCode, val detail: String? = null) : LibraryState

    enum class EmptyReason {
        /** No group joined yet: the next step is Devices. */
        NO_GROUP,

        /** In a group, but nobody shares a folder this phone can see. */
        NO_SHARED_TITLES,

        /** This phone has not been given a folder yet, so it has nothing of its own to show. */
        NO_FOLDER,

        /** Shared, but every title is filtered out by the current search or filter. */
        FILTERED_OUT,
    }
}

enum class LibraryFilter { ALL, MOVIES, SERIES, MINE, AVAILABLE }

enum class LibrarySort { RECENTLY_ADDED, TITLE, DURATION }
