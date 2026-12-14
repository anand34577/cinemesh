package com.cinemesh.core.library

/**
 * One owned row as the share decision sees it: the id, which folder it came from, and whether the
 * file is still there.
 *
 * Nothing else is needed, and that is the point — the owner's controls must not depend on a title,
 * a hash or a parsed season, because a rename or a re-parse must never change who can see it.
 */
data class OwnedTitle(
    val mediaId: String,
    val treeUri: String,
    val deleted: Boolean = false,
)

/** What one title's grant should be, given the owner's folder choice and any per-title override. */
data class ShareDecision(
    val mediaId: String,
    val visibleToGroup: Boolean,
)

/**
 * Resolves the owner's intent into one grant per title.
 *
 * Three inputs decide, in this order, and the order is the whole design:
 *
 *  1. **A tombstone is never visible.** A file that left the folder has no grant, whatever the
 *     folder says; docs/08 section 9 revokes on removal, and this is the same rule stated once.
 *  2. **A per-title override wins over the folder.** The owner hiding one film inside a shared
 *     folder, or sharing one film out of a paused folder, is the case the whole feature exists for;
 *     a folder-level flag that could overrule it would make the per-title switch a lie.
 *  3. **Otherwise the folder decides**, and a folder the app has never heard of decides "no". That
 *     is deny-by-default reaching the last branch: the fall-through is refusal, not permission.
 *
 * `owned_grant` remains the enforced truth — this produces the writes, it does not replace the
 * table. Keeping the two apart is what lets a scan re-derive every grant from scratch without ever
 * having to ask a peer, and what makes `grantAllows()` free of special cases.
 *
 * Deterministic: decisions come back sorted by id and deduplicated (first wins), so a reconcile that
 * writes rows one at a time produces the same database in the same order every run, and a test can
 * assert on the whole list.
 */
object SharePolicy {

    fun decide(
        titles: List<OwnedTitle>,
        sharedFolders: Set<String>,
        overrides: Map<String, Boolean>,
    ): List<ShareDecision> {
        val seen = LinkedHashSet<String>(titles.size)
        return titles
            .filter { seen.add(it.mediaId) }
            .sortedBy { it.mediaId }
            .map { title ->
                val visible = overrides[title.mediaId]
                    ?: sharedFolders.contains(title.treeUri)
                ShareDecision(
                    mediaId = title.mediaId,
                    visibleToGroup = visible && !title.deleted,
                )
            }
    }
}
