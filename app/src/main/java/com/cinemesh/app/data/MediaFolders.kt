package com.cinemesh.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import com.cinemesh.core.domain.SharedFolder

/**
 * The folders the user has handed this phone, as SAF tree uris under a persisted read grant, and
 * whether each one is published to the group.
 *
 * A tree uri is the only handle the app is allowed to keep: the picker's grant is what survives a
 * reboot, and the uri is what a rescan needs to enumerate the folder again. Stored in preferences
 * rather than in the library database because losing them costs the user one picker trip, not their
 * library — the media rows stay behind and are re-adopted when the folder comes back.
 *
 * **Shared is per folder, and the flag travels with the uri.** Publishing a folder and pausing it are
 * the two ways a person expresses "only this much of my library is visible", so the flag is not a
 * separate setting that can drift out of step with the list it describes.
 *
 * A line written by an older build has no flag, and is read as **not shared**. That is the
 * deny-by-default direction on purpose: an upgrade must never widen what a peer can see without the
 * owner doing something, and the old build had no way to express "published" at all. The folder
 * shows up paused with one switch, which is one tap and an honest one.
 */
class MediaFolders(context: Context) {

    /** One line of [PREFS_NAME]: a tree uri, and whether it is published. */
    data class Permission(val treeUri: String, val shared: Boolean)

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Newest first: the folder just added is the interesting one. */
    fun all(): List<Permission> = prefs.getString(KEY_FOLDERS, null)
        ?.split('\n')
        ?.filter { it.isNotBlank() }
        ?.map { line ->
            val separator = line.lastIndexOf(FLAG_SEPARATOR)
            // A uri contains no flag separator of its own — it is percent-encoded — so the last one
            // is the boundary. A line without any predates flags and is therefore unpublished.
            if (separator < 0) {
                Permission(treeUri = line, shared = false)
            } else {
                Permission(
                    treeUri = line.substring(0, separator),
                    shared = line.substring(separator + 1) == FLAG_SHARED,
                )
            }
        }
        .orEmpty()

    fun add(treeUri: String, shared: Boolean = true) {
        val existing = all()
        if (existing.any { it.treeUri == treeUri }) return
        write(listOf(Permission(treeUri, shared)) + existing)
    }

    fun setShared(treeUri: String, shared: Boolean) = write(
        all().map { if (it.treeUri == treeUri) it.copy(shared = shared) else it },
    )

    fun remove(treeUri: String) = write(all().filterNot { it.treeUri == treeUri })

    private fun write(folders: List<Permission>) {
        prefs.edit()
            .putString(
                KEY_FOLDERS,
                folders.joinToString("\n") { "${it.treeUri}$FLAG_SEPARATOR${if (it.shared) FLAG_SHARED else FLAG_PRIVATE}" },
            )
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "cinemesh-folders"
        const val KEY_FOLDERS = "trees"
        const val FLAG_SEPARATOR = '|'
        const val FLAG_SHARED = "1"
        const val FLAG_PRIVATE = "0"
    }
}

/**
 * A folder's name for the screens, taken from the tree uri the picker returned.
 *
 * `content://com.android.externalstorage.documents/tree/primary%3AAnime` is "Anime". The name is for
 * this phone's eyes only: nothing about a folder is ever sent to a peer (contract R1).
 */
fun treeDisplayName(treeUri: String): String {
    val raw = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(treeUri)) }
        .getOrNull()
        ?: return "This folder"
    val tail = raw.substringAfterLast(':').substringAfterLast('/')
    return Uri.decode(tail).ifBlank { "This folder" }
}

/** Turn the stored permissions into the folder list the settings screen draws. */
fun List<MediaFolders.Permission>.toSharedFolders(
    stats: Map<String, Pair<Int, Int>>,
): List<SharedFolder> = map { permission ->
    val (total, shared) = stats[permission.treeUri] ?: (0 to 0)
    SharedFolder(
        treeUri = permission.treeUri,
        name = treeDisplayName(permission.treeUri),
        titleCount = total,
        sharedCount = shared,
        shared = permission.shared,
    )
}
