package com.cinemesh.core.library

/**
 * One `owned_media` row as the rescan diff sees it: the four columns the classification reads, plus
 * the id that must survive.
 *
 * [quickHash] is the contract's lowercase hex of the 32 digest bytes, and `null` when the row has
 * not been hashed yet. [deleted] lets a caller pass tombstones along with the live rows, which is
 * what the re-adoption rule needs; a row already tombstoned is never reported as
 * [ScanDiff.removed] a second time.
 */
data class PreviousRow(
    val documentId: String,
    val lastModified: Long,
    val sizeBytes: Long,
    val mediaId: String,
    val quickHash: String? = null,
    val deleted: Boolean = false,
)

/**
 * One file the enumeration produced, carrying the hash the hashing phase computed for it.
 *
 * A provider that reports `SIZE` or `LAST_MODIFIED` as null hands over `0` here: `0` is the
 * documented "provider blind" value and is never a real size or timestamp for a file that exists.
 */
data class ScannedFile(
    val documentId: String,
    val lastModified: Long,
    val sizeBytes: Long,
    val quickHash: String? = null,
)

/**
 * What the diff decided about one file.
 *
 * [mediaId] is the id the row keeps: the previous one for UNCHANGED, TOUCHED and MOVED, the
 * re-adopted one for a MOVED row that matched a tombstone's hash, and `null` for NEW — minting an
 * id is the caller's job because `mediaId` is random and opaque by contract, and a diff that
 * invented ids could not be asserted against in a test.
 */
data class DiffEntry(
    val documentId: String,
    val lastModified: Long,
    val sizeBytes: Long,
    val quickHash: String?,
    val mediaId: String?,
)

/**
 * The five lists of docs/08 section 1.3, kept apart because each one drives different work:
 * [unchanged] costs one row read, [added] mints an id and hashes, [touched] re-hashes and bumps
 * `poster_rev`, [moved] keeps everything and updates the parent, [removed] tombstones.
 *
 * [added] is the table's **NEW** row. Every list is deduplicated by `documentId` and sorted by it,
 * so a caller — and a test — sees one deterministic order whatever order the provider paged rows
 * in.
 */
data class ScanDiff(
    val unchanged: List<DiffEntry>,
    val added: List<DiffEntry>,
    val touched: List<DiffEntry>,
    val moved: List<DiffEntry>,
    val removed: List<DiffEntry>,
)

/**
 * Classifies a fresh walk against the rows the previous walk left behind.
 *
 * Pure Kotlin on purpose — no Android import, no I/O — because this is the one piece of the scan
 * whose mistakes are silent and permanent: a wrong classification either deletes a library or
 * orphans every resume position. It takes the previous rows and the enumerated files and returns
 * lists; it never touches a database.
 *
 * Two rules do most of the work:
 *
 * 1. A file is the same file when its `documentId` is the same. A changed `lastModified` or size
 *    is a touch, not a new file, so grants and history survive an edit.
 * 2. When an id vanishes and a file with the same content appears under a new id, the content
 *    carries its `mediaId` across. That is the quickHash re-adoption rule, and it is why a copy
 *    that leaves and re-enters scope keeps its resume position. The row it came from is then *not*
 *    reported as removed, or the tombstone would delete the very row just re-adopted.
 *
 * The provider-blind rule ordering matters: a file whose stored size and timestamp are both `0`
 * can never prove it changed, so it is classified TOUCHED rather than UNCHANGED. The caller may
 * still skip the re-hash when the enumerated pair equals the stored pair (the "skip the hash"
 * clause of section 1.3), because the classification alone cannot tell an honest `0` from a
 * provider that answered `0`.
 */
object ScanDiffClassifier {

    /**
     * @param previous live `owned_media` rows for the tree, plus any tombstones worth re-adopting.
     * @param current the files this walk enumerated, hashed where the hashing phase got to them.
     * @param completedWalk false when the walk was cancelled or any directory failed to list. A
     *   half-walk must never produce tombstones: the files it did not reach are not gone, and
     *   tombstoning them would delete the library.
     */
    fun classify(
        previous: List<PreviousRow>,
        current: List<ScannedFile>,
        completedWalk: Boolean,
    ): ScanDiff {
        val previousByDocument = LinkedHashMap<String, PreviousRow>(previous.size)
        for (row in previous) previousByDocument.putIfAbsent(row.documentId, row)

        // Duplicate children are real: a card reader can list the same document twice.
        val currentByDocument = LinkedHashMap<String, ScannedFile>(current.size)
        for (file in current) currentByDocument.putIfAbsent(file.documentId, file)
        val ordered = currentByDocument.values.sortedBy { it.documentId }

        val presentDocuments = ordered.mapTo(HashSet(ordered.size)) { it.documentId }
        val absent = previousByDocument.values
            .filter { it.documentId !in presentDocuments }
            .sortedBy { it.mediaId }

        // Candidates for re-adoption, oldest id first so which tombstone wins is deterministic.
        val byHash = HashMap<String, ArrayDeque<PreviousRow>>()
        for (row in absent) {
            val hash = row.quickHash?.lowercase() ?: continue
            byHash.getOrPut(hash) { ArrayDeque() }.addLast(row)
        }
        val adoptedFrom = HashSet<String>()

        val unchanged = ArrayList<DiffEntry>()
        val added = ArrayList<DiffEntry>()
        val touched = ArrayList<DiffEntry>()
        val moved = ArrayList<DiffEntry>()

        for (file in ordered) {
            val previousRow = previousByDocument[file.documentId]
            if (previousRow == null) {
                val hash = file.quickHash?.lowercase()
                val candidate = hash?.let { byHash[it]?.removeFirstOrNull() }
                if (candidate != null) {
                    // Same content, new id: a move inside the tree, or a tombstone re-entering scope.
                    adoptedFrom += candidate.documentId
                    moved += DiffEntry(file.documentId, file.lastModified, file.sizeBytes, file.quickHash, candidate.mediaId)
                } else {
                    added += DiffEntry(file.documentId, file.lastModified, file.sizeBytes, file.quickHash, null)
                }
                continue
            }

            val entry = DiffEntry(
                documentId = file.documentId,
                lastModified = file.lastModified,
                sizeBytes = file.sizeBytes,
                quickHash = file.quickHash ?: previousRow.quickHash,
                mediaId = previousRow.mediaId,
            )
            val blind = previousRow.lastModified == 0L ||
                previousRow.sizeBytes == 0L ||
                file.lastModified == 0L ||
                file.sizeBytes == 0L
            val sameStamp = previousRow.lastModified == file.lastModified && previousRow.sizeBytes == file.sizeBytes
            when {
                // Blind first: `0 == 0` proves nothing, so equality alone may not claim UNCHANGED.
                blind -> touched += entry
                sameStamp -> unchanged += entry
                else -> touched += entry
            }
        }

        val removed = if (completedWalk) {
            absent
                .filter { !it.deleted && it.documentId !in adoptedFrom }
                .map { DiffEntry(it.documentId, it.lastModified, it.sizeBytes, it.quickHash, it.mediaId) }
        } else {
            emptyList()
        }

        return ScanDiff(
            unchanged = unchanged.sortedBy { it.documentId },
            added = added.sortedBy { it.documentId },
            touched = touched.sortedBy { it.documentId },
            moved = moved.sortedBy { it.documentId },
            removed = removed.sortedBy { it.documentId },
        )
    }
}
