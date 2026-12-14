package com.cinemesh.core.library

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.cinemesh.core.model.GrantScope
import com.cinemesh.core.model.ThermalState
import com.cinemesh.core.model.TitleKind
import com.cinemesh.core.model.TitleSource
import com.cinemesh.core.model.toLowerHex

/**
 * The local database: one `SQLiteOpenHelper` on the platform's own SQLite, hand-written.
 *
 * **Why not Room.** Room is an annotation processor, and this project has deliberately taken on no
 * codegen at all — the protobuf codec is hand-written, the DER encoder is hand-written, and the
 * build runs no KSP step. Room would mean a second build-time toolchain in exchange for entity
 * mapping this file does by hand in about the same number of lines, and it would put the schema
 * behind generated code that cannot be read in a diff. The merged-library query (docs/08 section
 * 5.1) is SQL either way, and SQLite's own `EXPLAIN QUERY PLAN` remains available for tuning it.
 *
 * **What the schema is.** docs/08 section 5's tables, their documented columns, primary keys and
 * indices, in the documented shape: INTEGER for booleans and timestamps, TEXT elsewhere, BLOB for
 * hashes and keys. Two deliberate departures, both noted where they occur: `room_cache.rate` is
 * REAL because a playback rate is not an integer, and `stream_token_log` is not created — token
 * logging belongs to the media server's audit, and nothing in this module reads it.
 *
 * **minSdk 29 is a real constraint on the SQL here.** API 29 ships SQLite 3.22, which predates both
 * window functions (3.25) and `INSERT … ON CONFLICT … DO UPDATE` (3.24). So the merged query uses
 * `GROUP BY` with correlated subqueries, and every upsert is an `UPDATE` followed by an `INSERT`
 * when no row matched. `INSERT OR REPLACE` is *not* used anywhere a foreign key points at the row:
 * replace deletes the old row first, and `ON DELETE CASCADE` would take a title's grants, its
 * history and its peers' catalog rows with it.
 */
class CineMeshDatabase(context: Context) :
    SQLiteOpenHelper(context, CineMeshSchema.DATABASE_NAME, null, CineMeshSchema.VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        for (statement in CineMeshSchema.TABLES) db.execSQL(statement)
        for (statement in CineMeshSchema.INDICES) db.execSQL(statement)
        db.execSQL(CineMeshSchema.CREATE_MERGED_VIEW_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive only, and migrate in place: a drop-and-recreate would destroy grants and resume
        // positions, which is the one thing on this device the user cannot regenerate.
        if (oldVersion < 2) db.execSQL(CineMeshSchema.CREATE_SHARE_OVERRIDE)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // The cascades in the schema are load-bearing (docs/08 section 9); without this they are
        // inert, because SQLite enforces foreign keys only when asked.
        db.setForeignKeyConstraintsEnabled(true)
    }

    // region owned_media

    /**
     * Writes one scanned row, keeping whatever granted it and whatever was watched of it.
     *
     * `UPDATE` then `INSERT`: `INSERT OR REPLACE` would delete the row first and cascade its grants
     * away, so a rescan would silently unpublish the library.
     */
    fun upsertOwnedMedia(row: OwnedMediaRow) {
        val values = ownedMediaValues(row)
        val db = writableDatabase
        if (db.update(TABLE_OWNED_MEDIA, values, "media_id = ?", arrayOf(row.mediaId)) == 0) {
            values.put("media_id", row.mediaId)
            db.insertOrThrow(TABLE_OWNED_MEDIA, null, values)
        }
    }

    /**
     * The live rows of one tree, in document order, for the rescan diff.
     *
     * Tombstones are excluded here and read separately by [tombstonesFor]: docs/08 section 5's diff
     * query filters `deleted = 0`, and the re-adoption rule needs the tombstones as a second,
     * cheaper read.
     */
    fun ownedMediaFor(treeUri: String): List<OwnedMediaRow> = readableDatabase
        .rawQuery(
            "SELECT $OWNED_MEDIA_COLUMNS FROM $TABLE_OWNED_MEDIA WHERE tree_uri = ? AND deleted = 0 ORDER BY document_id",
            arrayOf(treeUri),
        )
        .use { rows -> rows.mapAll { it.toOwnedMediaRow() } }

    /**
     * One row by id, deleted or not: the player needs the document it points at, and a tombstone
     * must still answer with its tree rather than crash a lookup.
     */
    fun ownedMediaById(mediaId: String): OwnedMediaRow? = readableDatabase
        .rawQuery(
            "SELECT $OWNED_MEDIA_COLUMNS FROM $TABLE_OWNED_MEDIA WHERE media_id = ?",
            arrayOf(mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.toOwnedMediaRow() else null }

    /** Tombstoned rows of one tree: the hashes a re-entering copy may re-adopt. */
    fun tombstonesFor(treeUri: String): List<PreviousRow> = readableDatabase
        .rawQuery(
            "SELECT document_id, last_modified, size_bytes, media_id, quick_hash FROM $TABLE_OWNED_MEDIA" +
                " WHERE tree_uri = ? AND deleted = 1",
            arrayOf(treeUri),
        )
        .use { rows ->
            rows.mapAll {
                PreviousRow(
                    documentId = it.getString(0),
                    lastModified = it.getLong(1),
                    sizeBytes = it.getLong(2),
                    mediaId = it.getString(3),
                    quickHash = it.blobOrNull(4)?.toLowerHex(),
                    deleted = true,
                )
            }
        }

    /**
     * The row a hash already owns, or null.
     *
     * This is docs/08 section 5's re-adoption lookup verbatim, restricted to rows a scan has
     * finished with (`scan_state = 1`), so a half-written row cannot claim a file it does not
     * describe.
     *
     * The hash goes in as an `X'…'` literal rather than a bound argument because `rawQuery` binds
     * every argument as text, and a text argument never compares equal to a BLOB column. Hex is hex
     * — no quoting hazard — and the comparison still uses `index_owned_media_quick_hash`.
     */
    fun mediaIdByQuickHash(quickHash: ByteArray): String? = readableDatabase
        .rawQuery(
            "SELECT media_id FROM $TABLE_OWNED_MEDIA" +
                " WHERE quick_hash = X'${quickHash.toLowerHex()}' AND scan_state = 1 LIMIT 1",
            null,
        )
        .use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }

    /**
     * Tombstones one title.
     *
     * The row stays: grants, resume positions and poster revisions hang off `media_id`, and a file
     * that comes back must come back as itself. Deleting the row would also delete the history that
     * makes resume work across a re-appearing file (docs/08 section 9).
     */
    fun markRemoved(mediaId: String) {
        writableDatabase.execSQL(
            "UPDATE $TABLE_OWNED_MEDIA SET deleted = 1 WHERE media_id = ?",
            arrayOf<Any>(mediaId),
        )
    }

    // endregion

    // region grants

    /** Writes the grant row for one title. Deny-by-default: no row, no access, ever. */
    fun upsertGrant(mediaId: String, scope: GrantScope, deviceIds: Set<String>) {
        val values = ContentValues().apply {
            put("scope", scope.wire)
            // Space-separated base32: bounded by MAX_PEERS = 16, so ~450 bytes, and one indexed
            // row beats a join on the hot path of every media request (docs/08 section 4).
            put("device_ids", deviceIds.sorted().joinToString(" "))
            put("updated_epoch_ms", System.currentTimeMillis())
        }
        val db = writableDatabase
        if (db.update(TABLE_OWNED_GRANT, values, "media_id = ?", arrayOf(mediaId)) == 0) {
            values.put("media_id", mediaId)
            db.insertOrThrow(TABLE_OWNED_GRANT, null, values)
        }
    }

    /**
     * The grant for one title, or null when nobody may see it.
     *
     * One indexed read, exactly as docs/08 section 5 draws it: this sits on the hot path of every
     * `StreamOpen` and every `GET /v1/media/{mediaId}`.
     */
    fun grantFor(mediaId: String): GrantRow? = readableDatabase
        .rawQuery("SELECT scope, device_ids FROM $TABLE_OWNED_GRANT WHERE media_id = ?", arrayOf(mediaId))
        .use { rows ->
            if (!rows.moveToFirst()) return null
            GrantRow(
                scope = GrantScope.fromWire(rows.getInt(0)),
                deviceIds = rows.getString(1).split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() },
            )
        }

    /**
     * Whether one peer may see one title, resolved now.
     *
     * `GROUP` is deliberately not expanded into rows at grant time. docs/08 section 4: "GROUP
     * resolves against peer_trust on each check, so a newly trusted peer gains access immediately
     * and a revoked peer loses it without rewriting 5000 grant rows". The scope is therefore read
     * as data — one indexed row — and resolved here against `peer_trust.state = 1`, which is the
     * second (also indexed, also primary-key) read. Doing it in Kotlin rather than as a SQL join
     * keeps the SQL trivial and makes the deny-by-default branch visible: an unknown scope is a
     * denial, not a fallback to trust.
     */
    fun grantAllows(mediaId: String, deviceId: String): Boolean {
        val grant = grantFor(mediaId) ?: return false
        return when (grant.scope) {
            GrantScope.GROUP -> isTrusted(deviceId)
            GrantScope.DEVICES -> deviceId in grant.deviceIds
            // UNSPECIFIED is a corrupt or half-written row: deny, because absence is denial.
            GrantScope.UNSPECIFIED -> false
        }
    }

    private fun isTrusted(deviceId: String): Boolean = readableDatabase
        .rawQuery(
            "SELECT 1 FROM $TABLE_PEER_TRUST WHERE device_id = ? AND state = $TRUST_STATE_TRUSTED LIMIT 1",
            arrayOf(deviceId),
        )
        .use { rows -> rows.moveToFirst() }

    /** Takes a grant away. Deny-by-default needs no row to say no, so this deletes rather than zeroes. */
    fun deleteGrant(mediaId: String) {
        writableDatabase.delete(TABLE_OWNED_GRANT, "media_id = ?", arrayOf(mediaId))
    }

    /**
     * Every owned row, live and tombstoned, as [SharePolicy] needs it.
     *
     * One query over one indexed table: the reconcile runs after every scan, and a scan already
     * walks the filesystem, so this must not be the expensive part. Tombstones are included on
     * purpose — the policy refuses to grant them, which is how a removed file loses its grant in the
     * same pass that discovered it was gone.
     */
    fun allOwnedTitles(): List<OwnedTitle> = readableDatabase
        .rawQuery("SELECT media_id, tree_uri, deleted FROM $TABLE_OWNED_MEDIA ORDER BY media_id", null)
        .use { rows ->
            rows.mapAll {
                OwnedTitle(
                    mediaId = it.getString(0),
                    treeUri = it.getString(1),
                    deleted = it.getInt(2) != 0,
                )
            }
        }

    /** The titles the owner pinned by hand: `mediaId → visible`. Everything else follows its folder. */
    fun shareOverrides(): Map<String, Boolean> = readableDatabase
        .rawQuery("SELECT media_id, visible FROM $TABLE_SHARE_OVERRIDE", null)
        .use { rows -> rows.mapAll { it.getString(0) to (it.getInt(1) != 0) }.toMap() }

    fun setShareOverride(mediaId: String, visible: Boolean) {
        val values = ContentValues().apply {
            put("visible", visible.asInt())
            put("updated_epoch_ms", System.currentTimeMillis())
        }
        val db = writableDatabase
        if (db.update(TABLE_SHARE_OVERRIDE, values, "media_id = ?", arrayOf(mediaId)) == 0) {
            values.put("media_id", mediaId)
            db.insertOrThrow(TABLE_SHARE_OVERRIDE, null, values)
        }
    }

    /** Forgets the pin, so the title follows its folder again. */
    fun clearShareOverride(mediaId: String) {
        writableDatabase.delete(TABLE_SHARE_OVERRIDE, "media_id = ?", arrayOf(mediaId))
    }

    /**
     * The titles this phone may advertise: live rows that hold a `GROUP` grant, newest first.
     *
     * This is the **advertise** enforcement point of docs/08 section 4 made concrete: the catalogue
     * is built from a join against the grant table, so an un-granted title cannot be described to a
     * peer even by mistake. `DEVICES` grants are included as well — a catalogue page is the same for
     * every trusted peer today, and a per-device page is a filter on this query when it matters.
     */
    fun grantedOwnedRows(limit: Int): List<OwnedMediaRow> = readableDatabase
        .rawQuery(
            """
            SELECT $OWNED_MEDIA_COLUMNS FROM $TABLE_OWNED_MEDIA m
            WHERE m.deleted = 0 AND m.media_id IN (
                SELECT media_id FROM $TABLE_OWNED_GRANT
                WHERE scope IN (${GrantScope.GROUP.wire}, ${GrantScope.DEVICES.wire})
            )
            ORDER BY m.added_epoch_ms DESC, m.media_id ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        )
        .use { rows -> rows.mapAll { it.toOwnedMediaRow() } }

    /**
     * Swaps one peer's whole catalogue for the page it just sent, in one transaction.
     *
     * Replace rather than merge because a page is authoritative for its owner: a title the peer has
     * withdrawn must disappear here, and a merge cannot tell "withdrawn" from "not in this page".
     * Availability rows cascade away with their entry, so they are rewritten in the same transaction
     * — a viewer must never see a title with no availability row, which would read as offline and
     * leave the row undeletable.
     *
     * The page's owner is the parent of every row written here, and trust can be recorded a beat
     * after the page arrives on a fast link — an insert order two threads happened to pick is not a
     * reason to drop a phone's whole library. So the owner's device row is created here if it is
     * not already known, and left alone if it is: `peer_trust` owns a peer's name, not a catalogue.
     */
    fun replaceRemoteCatalog(
        ownerDeviceId: String,
        ownerDisplayName: String,
        entries: List<RemoteEntryRow>,
        availability: List<AvailabilityRow>,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                TABLE_DEVICE,
                null,
                ContentValues().apply {
                    put("device_id", ownerDeviceId)
                    put("display_name", ownerDisplayName.ifBlank { ownerDeviceId })
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
            db.delete(TABLE_REMOTE_CATALOG_ENTRY, "owner_device_id = ?", arrayOf(ownerDeviceId))
            for (entry in entries) {
                val values = remoteEntryValues(entry).apply {
                    put("owner_device_id", entry.ownerDeviceId)
                    put("media_id", entry.mediaId)
                }
                db.insertOrThrow(TABLE_REMOTE_CATALOG_ENTRY, null, values)
            }
            for (row in availability) {
                val values = availabilityValues(row).apply {
                    put("owner_device_id", row.ownerDeviceId)
                    put("media_id", row.mediaId)
                }
                db.insertOrThrow(TABLE_REMOTE_AVAILABILITY, null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** A peer's display title for one of its ids, which is what a stream request is labelled with. */
    fun remoteTitle(ownerDeviceId: String, mediaId: String): String? = readableDatabase
        .rawQuery(
            "SELECT title FROM $TABLE_REMOTE_CATALOG_ENTRY WHERE owner_device_id = ? AND media_id = ?",
            arrayOf(ownerDeviceId, mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }

    /** Which phone a remote title belongs to: the owner a poster request has to be sent to. */
    fun remoteOwnerOf(mediaId: String): String? = readableDatabase
        .rawQuery(
            "SELECT owner_device_id FROM $TABLE_REMOTE_CATALOG_ENTRY WHERE media_id = ? LIMIT 1",
            arrayOf(mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }

    /**
     * The revision a remote title's artwork is keyed by, or null when the title is not known.
     *
     * A peer bumps this when its own frame changes, which is the only way a viewer can tell a stale
     * poster from a current one — a file name carries the revision for exactly that reason.
     */
    fun remotePosterRev(mediaId: String): Int? = readableDatabase
        .rawQuery(
            "SELECT poster_rev FROM $TABLE_REMOTE_CATALOG_ENTRY WHERE media_id = ? LIMIT 1",
            arrayOf(mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.getInt(0) else null }

    /** Every accepted title of one owner, so a revoke can name what to forget. */
    fun remoteMediaIdsFor(ownerDeviceId: String): List<String> = readableDatabase
        .rawQuery(
            "SELECT media_id FROM $TABLE_REMOTE_CATALOG_ENTRY WHERE owner_device_id = ?",
            arrayOf(ownerDeviceId),
        )
        .use { rows -> rows.mapAll { it.getString(0) } }

    /** Forgets one peer's catalogue entirely: the link went, or the peer stopped sharing. */
    fun clearRemoteCatalog(ownerDeviceId: String) {
        writableDatabase.delete(TABLE_REMOTE_CATALOG_ENTRY, "owner_device_id = ?", arrayOf(ownerDeviceId))
    }

    // endregion

    // region devices and trust

    fun upsertDevice(row: DeviceRow) {
        val values = ContentValues().apply {
            put("display_name", row.displayName)
            putBlobOrNull("identity_pub", row.identityPub)
            putBlobOrNull("tls_spki_sha256", row.tlsSpkiSha256)
            put("is_self", row.isSelf.asInt())
            put("trusted_epoch_ms", row.trustedEpochMs)
            put("last_seen_epoch_ms", row.lastSeenEpochMs)
            put("addresses", row.addressesJson)
            put("caps_serve_media", row.capsServeMedia.asInt())
            put("caps_max_streams", row.capsMaxStreams)
            put("last_grants_version", row.lastGrantsVersion)
            put("last_catalog_version", row.lastCatalogVersion)
        }
        val db = writableDatabase
        if (db.update(TABLE_DEVICE, values, "device_id = ?", arrayOf(row.deviceId)) == 0) {
            values.put("device_id", row.deviceId)
            db.insertOrThrow(TABLE_DEVICE, null, values)
        }
    }

    /**
     * Records which side of the trust line one peer is on, creating its `device` row if needed.
     *
     * Trust itself is anchored in the identity keys and lives with the pairing code; this table is
     * the mirror the *queries* read, and they have to agree: `GROUP` grants resolve here, and the
     * merged grid only shows a peer's catalogue while its trust row says 1. A phone that is trusted
     * in one place and not the other is a library that shows a peer's titles and then refuses to
     * play them, or the reverse.
     */
    fun setPeerTrust(
        deviceId: String,
        displayName: String,
        trusted: Boolean,
        groupId: String?,
        /** The addresses this peer was last heard at, as the JSON array the column documents. */
        addressesJson: String? = null,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                TABLE_DEVICE,
                null,
                ContentValues().apply {
                    put("device_id", deviceId)
                    put("display_name", displayName.ifBlank { deviceId })
                    addressesJson?.let { put("addresses", it) }
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
            val values = ContentValues().apply {
                put("state", if (trusted) TRUST_STATE_TRUSTED else TRUST_STATE_REVOKED)
                putTextOrNull("group_id", groupId)
            }
            if (db.update(TABLE_PEER_TRUST, values, "device_id = ?", arrayOf(deviceId)) == 0) {
                values.put("device_id", deviceId)
                db.insertOrThrow(TABLE_PEER_TRUST, null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Every peer whose trust is currently held, which is what a `GROUP` grant resolves against. */
    fun trustedPeers(): List<DeviceRow> = readableDatabase
        .rawQuery(
            "SELECT $DEVICE_COLUMNS FROM $TABLE_DEVICE d JOIN $TABLE_PEER_TRUST t ON t.device_id = d.device_id" +
                " WHERE t.state = $TRUST_STATE_TRUSTED AND d.is_self = 0 ORDER BY d.display_name",
            null,
        )
        .use { rows -> rows.mapAll { it.toDeviceRow() } }

    /**
     * Marks a peer revoked rather than deleting it.
     *
     * `state = 2` keeps the row so a re-revocation is idempotent and a later `TrustRequest` can be
     * told apart from a stranger. Deleting the `device` row is the stronger, documented "peer
     * removed" path in docs/08 section 9, and the cascade then takes its catalog and availability
     * with it; that is a separate, deliberate call by the trust screen.
     */
    fun revokePeer(deviceId: String) {
        writableDatabase.execSQL(
            "UPDATE $TABLE_PEER_TRUST SET state = $TRUST_STATE_REVOKED WHERE device_id = ?",
            arrayOf<Any>(deviceId),
        )
    }

    // endregion

    // region remote catalog and availability

    fun upsertRemoteEntry(row: RemoteEntryRow) {
        val values = remoteEntryValues(row)
        val db = writableDatabase
        val where = "owner_device_id = ? AND media_id = ?"
        val whereArgs = arrayOf(row.ownerDeviceId, row.mediaId)
        if (db.update(TABLE_REMOTE_CATALOG_ENTRY, values, where, whereArgs) == 0) {
            values.put("owner_device_id", row.ownerDeviceId)
            values.put("media_id", row.mediaId)
            db.insertOrThrow(TABLE_REMOTE_CATALOG_ENTRY, null, values)
        }
    }

    /** One catalog row's columns, shared by the upsert and the whole-page replace. */
    private fun remoteEntryValues(row: RemoteEntryRow): ContentValues = ContentValues().apply {
        put("title", row.title)
        put("title_norm", row.titleNorm)
        put("kind", row.kind.wire)
        putIntOrNull("season", row.season)
        putIntOrNull("episode", row.episode)
        putLongOrNull("duration_ms", row.durationMs)
        put("size_bytes", row.sizeBytes)
        putBlobOrNull("quick_hash", row.quickHash)
        putTextOrNull("content_key", row.contentKey)
        put("poster_rev", row.posterRev)
        putIntOrNull("video_height", row.videoHeight)
        put("title_source", row.titleSource.wire)
        put("added_epoch_ms", row.addedEpochMs)
        put("catalog_version", row.catalogVersion)
        put("subtitles", row.subtitlesJson)
        put("audio_tracks", row.audioTracksJson)
        put("local_conflict", row.localConflict.asInt())
        put("synced_epoch_ms", row.syncedEpochMs)
    }

    fun remoteEntries(): List<RemoteEntryRow> = readableDatabase
        .rawQuery(
            "SELECT $REMOTE_ENTRY_COLUMNS FROM $TABLE_REMOTE_CATALOG_ENTRY ORDER BY owner_device_id, title_norm, media_id",
            null,
        )
        .use { rows -> rows.mapAll { it.toRemoteEntryRow() } }

    /**
     * Availability is its own table because it changes on a different clock from the catalog
     * (docs/08 section 5.1): a heartbeat must touch one small row, not 5000 catalog rows.
     */
    fun upsertAvailability(row: AvailabilityRow) {
        val values = availabilityValues(row)
        val db = writableDatabase
        val where = "owner_device_id = ? AND media_id = ?"
        val whereArgs = arrayOf(row.ownerDeviceId, row.mediaId)
        if (db.update(TABLE_REMOTE_AVAILABILITY, values, where, whereArgs) == 0) {
            values.put("owner_device_id", row.ownerDeviceId)
            values.put("media_id", row.mediaId)
            db.insertOrThrow(TABLE_REMOTE_AVAILABILITY, null, values)
        }
    }

    /** One availability row's columns, shared by the single upsert and the catalogue replace. */
    private fun availabilityValues(row: AvailabilityRow): ContentValues = ContentValues().apply {
        put("online", row.online.asInt())
        put("active_streams", row.activeStreams)
        put("max_streams", row.maxStreams)
        put("accepting", row.accepting.asInt())
        put("battery_pct", row.batteryPct)
        put("thermal", row.thermal.wire)
        put("updated_epoch_ms", row.updatedEpochMs)
    }

    fun availabilityFor(ownerDeviceId: String, mediaId: String): AvailabilityRow? = readableDatabase
        .rawQuery(
            "SELECT $AVAILABILITY_COLUMNS FROM $TABLE_REMOTE_AVAILABILITY WHERE owner_device_id = ? AND media_id = ?",
            arrayOf(ownerDeviceId, mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.toAvailabilityRow() else null }

    // endregion

    // region history and resume

    /**
     * Where to resume a title, or null when it has never been played.
     *
     * Resolved through `content_key`, so a position survives a rename, a move and a switch from one
     * source to another (docs/08 section 8). The row keyed by this very `media_id` wins over an
     * older row for the same content, because the local copy is the one whose time base the player
     * is about to use.
     */
    fun resumeFor(mediaId: String): Long? = readableDatabase
        .rawQuery(
            "SELECT h.position_ms FROM $TABLE_PLAYBACK_HISTORY h" +
                " WHERE h.media_id = ?" +
                " OR h.content_key = (SELECT m.content_key FROM $TABLE_OWNED_MEDIA m WHERE m.media_id = ?)" +
                " ORDER BY (h.media_id = ?) DESC, h.last_played_epoch_ms DESC LIMIT 1",
            arrayOf(mediaId, mediaId, mediaId),
        )
        .use { rows -> if (rows.moveToFirst()) rows.getLong(0) else null }

    /**
     * The home shelf: unfinished, past the first thirty seconds, watched within thirty days, and
     * playable right now (docs/08 section 8). `v_source` supplies the online check, local included.
     */
    fun continueWatching(nowEpochMs: Long, limit: Int): List<ContinueRow> = readableDatabase
        .rawQuery(
            "SELECT h.media_id, h.content_key, h.position_ms, h.duration_ms," +
                " COALESCE((SELECT m.title FROM $TABLE_OWNED_MEDIA m" +
                "           WHERE m.content_key = h.content_key AND m.deleted = 0 LIMIT 1)," +
                "          h.media_id) AS display_title" +
                " FROM $TABLE_PLAYBACK_HISTORY h" +
                " WHERE h.completed = 0 AND h.position_ms > $CONTINUE_WATCHING_MIN_POSITION_MS" +
                " AND h.last_played_epoch_ms > ? - $CONTINUE_WATCHING_WINDOW_MS" +
                " AND EXISTS (SELECT 1 FROM v_source s WHERE s.content_key = h.content_key AND s.online = 1)" +
                " ORDER BY h.last_played_epoch_ms DESC LIMIT ?",
            arrayOf(nowEpochMs.toString(), limit.toString()),
        )
        .use { rows -> rows.mapAll { it.toContinueRow() } }

    /**
     * Records a position, on pause, on teardown, on a room `PAUSE`/`SEEK`, and every five seconds
     * while playing. A single-row write, so a crash loses at most the last five seconds.
     *
     * `completed` is also derived here, not only taken from the caller: past 95 % of the duration
     * the title is finished and its position resets to zero, which is what takes it off Continue
     * watching while leaving it out of the unwatched filter (docs/08 section 8).
     */
    fun recordProgress(mediaId: String, positionMs: Long, durationMs: Long, completed: Boolean) {
        val finished = completed || (durationMs > 0L && positionMs * 100L > durationMs * COMPLETION_PERCENT)
        val storedPosition = if (finished) 0L else positionMs
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Two statements rather than an upsert: API 29's SQLite (3.22) has no ON CONFLICT DO
            // UPDATE, and INSERT OR REPLACE would drop play_count.
            db.execSQL(
                "INSERT OR IGNORE INTO $TABLE_PLAYBACK_HISTORY" +
                    " (media_id, content_key, quick_hash, owner_device_id, position_ms, duration_ms," +
                    "  completed, play_count, last_played_epoch_ms)" +
                    " VALUES (?, (SELECT content_key FROM $TABLE_OWNED_MEDIA WHERE media_id = ?)," +
                    "         (SELECT quick_hash FROM $TABLE_OWNED_MEDIA WHERE media_id = ?), NULL, 0, 0, 0, 0, 0)",
                arrayOf<Any>(mediaId, mediaId, mediaId),
            )
            db.execSQL(
                "UPDATE $TABLE_PLAYBACK_HISTORY SET position_ms = ?, duration_ms = ?," +
                    " completed = ?, last_played_epoch_ms = ?," +
                    " play_count = play_count + CASE WHEN completed = 0 AND ? = 1 THEN 1 ELSE 0 END" +
                    " WHERE media_id = ?",
                arrayOf<Any>(storedPosition, durationMs, finished.asInt(), now, finished.asInt(), mediaId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // endregion

    // region poster cache

    /**
     * The cache row for one title. The key is `(media_id, poster_rev)` and the revision is the
     * invalidation: a row with an older revision than the caller holds is a stale frame, and the
     * caller compares before reading the file.
     */
    fun posterCacheFor(mediaId: String): PosterRow? = readableDatabase
        .rawQuery("SELECT $POSTER_COLUMNS FROM $TABLE_POSTER_CACHE WHERE media_id = ?", arrayOf(mediaId))
        .use { rows -> if (rows.moveToFirst()) rows.toPosterRow() else null }

    /** Written after the file exists, never before: an orphan file is swept, a dangling row is not. */
    fun upsertPosterCache(row: PosterRow) {
        val values = ContentValues().apply {
            put("poster_rev", row.posterRev)
            put("width_px", row.widthPx)
            put("file_name", row.fileName)
            put("size_bytes", row.sizeBytes)
            put("origin", row.origin)
            put("created_epoch_ms", row.createdEpochMs)
            put("last_access_epoch_ms", row.lastAccessEpochMs)
        }
        val db = writableDatabase
        if (db.update(TABLE_POSTER_CACHE, values, "media_id = ?", arrayOf(row.mediaId)) == 0) {
            values.put("media_id", row.mediaId)
            db.insertOrThrow(TABLE_POSTER_CACHE, null, values)
        }
    }

    fun deletePosterCache(mediaId: String) {
        writableDatabase.delete(TABLE_POSTER_CACHE, "media_id = ?", arrayOf(mediaId))
    }

    /** Every file name the cache still wants, which is how the start-up sweep tells an orphan. */
    fun posterFileNames(): Set<String> = readableDatabase
        .rawQuery("SELECT file_name FROM $TABLE_POSTER_CACHE", null)
        .use { rows -> rows.mapAll { it.getString(0) }.toSet() }

    // endregion

    // region settings

    fun setting(key: String): String? = readableDatabase
        .rawQuery("SELECT value FROM $TABLE_SETTINGS WHERE key = ?", arrayOf(key))
        .use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }

    fun putSetting(key: String, value: String) {
        val values = ContentValues().apply {
            put("value", value)
            put("updated_epoch_ms", System.currentTimeMillis())
        }
        val db = writableDatabase
        if (db.update(TABLE_SETTINGS, values, "key = ?", arrayOf(key)) == 0) {
            values.put("key", key)
            db.insertOrThrow(TABLE_SETTINGS, null, values)
        }
    }

    // endregion

    // region the merged library

    /**
     * One page of the merged grid, from the query in [MERGED_VIEW_SQL].
     *
     * Limit and offset rather than the keyset cursor docs/08 section 6 wants for scrolling: this is
     * the whole-set entry point, and a paging source layers its cursor on top by calling it.
     */
    fun mergedPage(limit: Int, offset: Int): List<MergedRow> = readableDatabase
        .rawQuery(MERGED_VIEW_SQL, arrayOf(limit.toString(), offset.toString()))
        .use { rows -> rows.mapAll { it.toMergedRow() } }

    // endregion

    // region mapping

    private fun ownedMediaValues(row: OwnedMediaRow): ContentValues = ContentValues().apply {
        put("tree_uri", row.treeUri)
        put("document_id", row.documentId)
        put("display_name", row.displayName)
        put("mime_type", row.mimeType)
        put("size_bytes", row.sizeBytes)
        put("last_modified", row.lastModified)
        putBlobOrNull("quick_hash", row.quickHash)
        putTextOrNull("content_key", row.contentKey)
        put("title", row.title)
        put("title_norm", row.titleNorm)
        put("parsed_title", row.parsedTitle)
        putIntOrNull("parsed_season", row.parsedSeason)
        putIntOrNull("parsed_episode", row.parsedEpisode)
        putIntOrNull("season", row.season)
        putIntOrNull("episode", row.episode)
        put("kind", row.kind.wire)
        put("title_source", row.titleSource.wire)
        putIntOrNull("year", row.year)
        putIntOrNull("video_height", row.videoHeight)
        putLongOrNull("duration_ms", row.durationMs)
        put("added_epoch_ms", row.addedEpochMs)
        put("poster_rev", row.posterRev)
        put("poster_state", row.posterState)
        put("subtitles", row.subtitlesJson)
        put("audio_tracks", row.audioTracksJson)
        put("scan_state", row.scanState)
        put("parse_version", row.parseVersion)
        put("deleted", row.deleted.asInt())
    }

    private fun Cursor.toOwnedMediaRow(): OwnedMediaRow = OwnedMediaRow(
        mediaId = getString(0),
        treeUri = getString(1),
        documentId = getString(2),
        displayName = getString(3),
        mimeType = getString(4),
        sizeBytes = getLong(5),
        lastModified = getLong(6),
        quickHash = blobOrNull(7),
        contentKey = textOrNull(8),
        title = getString(9),
        titleNorm = getString(10),
        parsedTitle = getString(11),
        parsedSeason = intOrNull(12),
        parsedEpisode = intOrNull(13),
        season = intOrNull(14),
        episode = intOrNull(15),
        kind = TitleKind.fromWire(getInt(16)),
        titleSource = TitleSource.fromWire(getInt(17)),
        year = intOrNull(18),
        videoHeight = intOrNull(19),
        durationMs = longOrNull(20),
        addedEpochMs = getLong(21),
        posterRev = getInt(22),
        posterState = getInt(23),
        subtitlesJson = getString(24),
        audioTracksJson = getString(25),
        scanState = getInt(26),
        parseVersion = getInt(27),
        deleted = getInt(28) != 0,
    )

    private fun Cursor.toDeviceRow(): DeviceRow = DeviceRow(
        deviceId = getString(0),
        displayName = getString(1),
        identityPub = blobOrNull(2),
        tlsSpkiSha256 = blobOrNull(3),
        isSelf = getInt(4) != 0,
        trustedEpochMs = getLong(5),
        lastSeenEpochMs = getLong(6),
        addressesJson = getString(7),
        capsServeMedia = getInt(8) != 0,
        capsMaxStreams = getInt(9),
        lastGrantsVersion = getLong(10),
        lastCatalogVersion = getLong(11),
    )

    private fun Cursor.toRemoteEntryRow(): RemoteEntryRow = RemoteEntryRow(
        ownerDeviceId = getString(0),
        mediaId = getString(1),
        title = getString(2),
        titleNorm = getString(3),
        kind = TitleKind.fromWire(getInt(4)),
        season = intOrNull(5),
        episode = intOrNull(6),
        durationMs = longOrNull(7),
        sizeBytes = getLong(8),
        quickHash = blobOrNull(9),
        contentKey = textOrNull(10),
        posterRev = getInt(11),
        videoHeight = intOrNull(12),
        titleSource = TitleSource.fromWire(getInt(13)),
        addedEpochMs = getLong(14),
        catalogVersion = getLong(15),
        subtitlesJson = getString(16),
        audioTracksJson = getString(17),
        localConflict = getInt(18) != 0,
        syncedEpochMs = getLong(19),
    )

    private fun Cursor.toAvailabilityRow(): AvailabilityRow = AvailabilityRow(
        ownerDeviceId = getString(0),
        mediaId = getString(1),
        online = getInt(2) != 0,
        activeStreams = getInt(3),
        maxStreams = getInt(4),
        accepting = getInt(5) != 0,
        batteryPct = getInt(6),
        thermal = ThermalState.fromWire(getInt(7)),
        updatedEpochMs = getLong(8),
    )

    private fun Cursor.toContinueRow(): ContinueRow = ContinueRow(
        mediaId = getString(0),
        contentKey = textOrNull(1),
        positionMs = getLong(2),
        durationMs = getLong(3),
        displayTitle = getString(4),
    )

    private fun Cursor.toPosterRow(): PosterRow = PosterRow(
        mediaId = getString(0),
        posterRev = getInt(1),
        widthPx = getInt(2),
        fileName = getString(3),
        sizeBytes = getLong(4),
        origin = getInt(5),
        createdEpochMs = getLong(6),
        lastAccessEpochMs = getLong(7),
    )

    private fun Cursor.toMergedRow(): MergedRow = MergedRow(
        contentKey = getString(0),
        sourceCount = getInt(1),
        anyOnline = getInt(2) != 0,
        hasLocal = getInt(3) != 0,
        addedEpochMs = getLong(4),
        kind = TitleKind.fromWire(getInt(5)),
        season = intOrNull(6),
        episode = intOrNull(7),
        durationMs = longOrNull(8),
        videoHeight = intOrNull(9),
        posterRev = getInt(10),
        displayTitle = textOrNull(11),
        preferredMediaId = textOrNull(12),
        sources = getString(13) ?: "",
    )

    // endregion

    private companion object {
        const val TABLE_DEVICE = "device"
        const val TABLE_PEER_TRUST = "peer_trust"
        const val TABLE_OWNED_MEDIA = "owned_media"
        const val TABLE_OWNED_GRANT = "owned_grant"
        const val TABLE_SHARE_OVERRIDE = "share_override"
        const val TABLE_REMOTE_CATALOG_ENTRY = "remote_catalog_entry"
        const val TABLE_REMOTE_AVAILABILITY = "remote_availability"
        const val TABLE_PLAYBACK_HISTORY = "playback_history"
        const val TABLE_POSTER_CACHE = "poster_cache"
        const val TABLE_SETTINGS = "settings"

        /** `peer_trust.state`: 0 untrusted, 1 trusted, 2 revoked. */
        const val TRUST_STATE_TRUSTED = 1
        const val TRUST_STATE_REVOKED = 2

        /** docs/08 section 8: Continue watching shows titles past 30 s, watched within 30 days. */
        const val CONTINUE_WATCHING_MIN_POSITION_MS = 30_000L
        const val CONTINUE_WATCHING_WINDOW_MS = 2_592_000_000L

        /** docs/08 section 8: above 95 % of the duration a title counts as finished. */
        const val COMPLETION_PERCENT = 95L

        const val OWNED_MEDIA_COLUMNS =
            "media_id, tree_uri, document_id, display_name, mime_type, size_bytes, last_modified," +
                " quick_hash, content_key, title, title_norm, parsed_title, parsed_season, parsed_episode," +
                " season, episode, kind, title_source, year, video_height, duration_ms, added_epoch_ms," +
                " poster_rev, poster_state, subtitles, audio_tracks, scan_state, parse_version, deleted"

        const val DEVICE_COLUMNS =
            "d.device_id, d.display_name, d.identity_pub, d.tls_spki_sha256, d.is_self," +
                " d.trusted_epoch_ms, d.last_seen_epoch_ms, d.addresses, d.caps_serve_media," +
                " d.caps_max_streams, d.last_grants_version, d.last_catalog_version"

        const val REMOTE_ENTRY_COLUMNS =
            "owner_device_id, media_id, title, title_norm, kind, season, episode, duration_ms," +
                " size_bytes, quick_hash, content_key, poster_rev, video_height, title_source," +
                " added_epoch_ms, catalog_version, subtitles, audio_tracks, local_conflict, synced_epoch_ms"

        const val AVAILABILITY_COLUMNS =
            "owner_device_id, media_id, online, active_streams, max_streams, accepting," +
                " battery_pct, thermal, updated_epoch_ms"

        const val POSTER_COLUMNS =
            "media_id, poster_rev, width_px, file_name, size_bytes, origin, created_epoch_ms," +
                " last_access_epoch_ms"
    }
}

/** The documented tables of docs/08 section 5, plus the indices the queries need. */
internal object CineMeshSchema {
    const val DATABASE_NAME = "cinemesh.db"

    /**
     * 2 added `share_override`: the owner's per-title decision, kept apart from the grant it
     * produces (ADR-0018). Version 1 databases migrate with one `CREATE TABLE`.
     */
    const val VERSION = 2

    const val CREATE_DEVICE = """
        CREATE TABLE device (
            device_id TEXT NOT NULL PRIMARY KEY,
            display_name TEXT NOT NULL,
            identity_pub BLOB,
            tls_spki_sha256 BLOB,
            is_self INTEGER NOT NULL DEFAULT 0,
            trusted_epoch_ms INTEGER NOT NULL DEFAULT 0,
            last_seen_epoch_ms INTEGER NOT NULL DEFAULT 0,
            addresses TEXT NOT NULL DEFAULT '[]',
            caps_serve_media INTEGER NOT NULL DEFAULT 0,
            caps_max_streams INTEGER NOT NULL DEFAULT 0,
            last_grants_version INTEGER NOT NULL DEFAULT 0,
            last_catalog_version INTEGER NOT NULL DEFAULT 0
        )
    """

    const val CREATE_PEER_TRUST = """
        CREATE TABLE peer_trust (
            device_id TEXT NOT NULL PRIMARY KEY,
            trusted_epoch_ms INTEGER NOT NULL DEFAULT 0,
            via_device_id TEXT,
            group_id TEXT,
            state INTEGER NOT NULL DEFAULT 0,
            FOREIGN KEY (device_id) REFERENCES device (device_id) ON DELETE CASCADE
        )
    """

    const val CREATE_OWNED_MEDIA = """
        CREATE TABLE owned_media (
            media_id TEXT NOT NULL PRIMARY KEY,
            tree_uri TEXT NOT NULL,
            document_id TEXT NOT NULL,
            display_name TEXT NOT NULL,
            mime_type TEXT NOT NULL,
            size_bytes INTEGER NOT NULL DEFAULT 0,
            last_modified INTEGER NOT NULL DEFAULT 0,
            quick_hash BLOB,
            content_key TEXT,
            title TEXT NOT NULL,
            title_norm TEXT NOT NULL,
            parsed_title TEXT NOT NULL,
            parsed_season INTEGER,
            parsed_episode INTEGER,
            season INTEGER,
            episode INTEGER,
            kind INTEGER NOT NULL DEFAULT 0,
            title_source INTEGER NOT NULL DEFAULT 0,
            year INTEGER,
            video_height INTEGER,
            duration_ms INTEGER,
            added_epoch_ms INTEGER NOT NULL DEFAULT 0,
            poster_rev INTEGER NOT NULL DEFAULT 0,
            poster_state INTEGER NOT NULL DEFAULT 0,
            subtitles TEXT NOT NULL DEFAULT '[]',
            audio_tracks TEXT NOT NULL DEFAULT '[]',
            scan_state INTEGER NOT NULL DEFAULT 0,
            parse_version INTEGER NOT NULL DEFAULT 0,
            deleted INTEGER NOT NULL DEFAULT 0
        )
    """

    const val CREATE_OWNED_GRANT = """
        CREATE TABLE owned_grant (
            media_id TEXT NOT NULL PRIMARY KEY,
            scope INTEGER NOT NULL DEFAULT 0,
            device_ids TEXT NOT NULL DEFAULT '',
            updated_epoch_ms INTEGER NOT NULL DEFAULT 0,
            FOREIGN KEY (media_id) REFERENCES owned_media (media_id) ON DELETE CASCADE
        )
    """

    /**
     * What the owner said, by hand, about one title.
     *
     * Not a grant and not a second source of truth for access: `owned_grant` is still the only thing
     * a media request reads. This is the *intent* behind a grant, and it exists so a folder-level
     * "share everything in here" cannot silently undo a single title the owner hid (ADR-0018). A row
     * here outranks the folder; without one, the folder decides.
     *
     * Local-only, like the poster cache: it names no peer, never leaves the device, and can be
     * rebuilt by the owner in two taps, which is why its loss is not a data-loss event.
     */
    const val CREATE_SHARE_OVERRIDE = """
        CREATE TABLE share_override (
            media_id TEXT NOT NULL PRIMARY KEY,
            visible INTEGER NOT NULL,
            updated_epoch_ms INTEGER NOT NULL DEFAULT 0,
            FOREIGN KEY (media_id) REFERENCES owned_media (media_id) ON DELETE CASCADE
        )
    """

    const val CREATE_REMOTE_CATALOG_ENTRY = """
        CREATE TABLE remote_catalog_entry (
            owner_device_id TEXT NOT NULL,
            media_id TEXT NOT NULL,
            title TEXT NOT NULL,
            title_norm TEXT NOT NULL,
            kind INTEGER NOT NULL DEFAULT 0,
            season INTEGER,
            episode INTEGER,
            duration_ms INTEGER,
            size_bytes INTEGER NOT NULL DEFAULT 0,
            quick_hash BLOB,
            content_key TEXT,
            poster_rev INTEGER NOT NULL DEFAULT 0,
            video_height INTEGER,
            title_source INTEGER NOT NULL DEFAULT 0,
            added_epoch_ms INTEGER NOT NULL DEFAULT 0,
            catalog_version INTEGER NOT NULL DEFAULT 0,
            subtitles TEXT NOT NULL DEFAULT '[]',
            audio_tracks TEXT NOT NULL DEFAULT '[]',
            local_conflict INTEGER NOT NULL DEFAULT 0,
            synced_epoch_ms INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (owner_device_id, media_id),
            FOREIGN KEY (owner_device_id) REFERENCES device (device_id) ON DELETE CASCADE
        )
    """

    const val CREATE_REMOTE_AVAILABILITY = """
        CREATE TABLE remote_availability (
            owner_device_id TEXT NOT NULL,
            media_id TEXT NOT NULL,
            online INTEGER NOT NULL DEFAULT 0,
            active_streams INTEGER NOT NULL DEFAULT 0,
            max_streams INTEGER NOT NULL DEFAULT 0,
            accepting INTEGER NOT NULL DEFAULT 0,
            battery_pct INTEGER NOT NULL DEFAULT 0,
            thermal INTEGER NOT NULL DEFAULT 0,
            updated_epoch_ms INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (owner_device_id, media_id),
            FOREIGN KEY (owner_device_id, media_id)
                REFERENCES remote_catalog_entry (owner_device_id, media_id) ON DELETE CASCADE
        )
    """

    /**
     * History outlives the file: docs/08 section 5 gives this the one `SET NULL` foreign key in the
     * schema, so a deleted title nulls the reference and keeps the record.
     *
     * `media_id` is therefore declared without `NOT NULL` — a `SET NULL` against a `NOT NULL`
     * column aborts the parent's delete with `FOREIGN KEY constraint failed`, which is exactly the
     * opposite of the documented behaviour. (SQLite accepts a NULL in a non-integer `PRIMARY KEY`;
     * the row survives as "watched something removed", addressed by `content_key`.)
     */
    const val CREATE_PLAYBACK_HISTORY = """
        CREATE TABLE playback_history (
            media_id TEXT PRIMARY KEY,
            content_key TEXT,
            quick_hash BLOB,
            owner_device_id TEXT,
            position_ms INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0,
            completed INTEGER NOT NULL DEFAULT 0,
            play_count INTEGER NOT NULL DEFAULT 0,
            last_played_epoch_ms INTEGER NOT NULL DEFAULT 0,
            FOREIGN KEY (media_id) REFERENCES owned_media (media_id) ON DELETE SET NULL
        )
    """

    const val CREATE_POSTER_CACHE = """
        CREATE TABLE poster_cache (
            media_id TEXT NOT NULL PRIMARY KEY,
            poster_rev INTEGER NOT NULL DEFAULT 0,
            width_px INTEGER NOT NULL DEFAULT 0,
            file_name TEXT NOT NULL,
            size_bytes INTEGER NOT NULL DEFAULT 0,
            origin INTEGER NOT NULL DEFAULT 1,
            created_epoch_ms INTEGER NOT NULL DEFAULT 0,
            last_access_epoch_ms INTEGER NOT NULL DEFAULT 0
        )
    """

    const val CREATE_ROOM_CACHE = """
        CREATE TABLE room_cache (
            room_id TEXT NOT NULL PRIMARY KEY,
            title TEXT,
            media_id TEXT,
            source_device_id TEXT,
            host_device_id TEXT,
            term INTEGER NOT NULL DEFAULT 0,
            anchor_position_ms INTEGER NOT NULL DEFAULT 0,
            anchor_at_host_ns INTEGER NOT NULL DEFAULT 0,
            playing INTEGER NOT NULL DEFAULT 0,
            rate REAL NOT NULL DEFAULT 1.0,
            command_seq INTEGER NOT NULL DEFAULT 0,
            members TEXT NOT NULL DEFAULT '[]',
            updated_epoch_ms INTEGER NOT NULL DEFAULT 0
        )
    """

    const val CREATE_SETTINGS = """
        CREATE TABLE settings (
            key TEXT NOT NULL PRIMARY KEY,
            value TEXT NOT NULL,
            updated_epoch_ms INTEGER NOT NULL DEFAULT 0
        )
    """

    const val INDEX_DEVICE_IDENTITY_PUB =
        "CREATE UNIQUE INDEX index_device_identity_pub ON device (identity_pub)"

    const val INDEX_OWNED_MEDIA_DOCUMENT =
        "CREATE UNIQUE INDEX index_owned_media_tree_document ON owned_media (tree_uri, document_id)"

    const val INDEX_OWNED_MEDIA_QUICK_HASH =
        "CREATE INDEX index_owned_media_quick_hash ON owned_media (quick_hash)"

    const val INDEX_OWNED_MEDIA_CONTENT_KEY =
        "CREATE INDEX index_owned_media_content_key ON owned_media (content_key)"

    const val INDEX_OWNED_MEDIA_TITLE_NORM =
        "CREATE INDEX index_owned_media_title_norm ON owned_media (title_norm)"

    const val INDEX_OWNED_MEDIA_DELETED_KIND =
        "CREATE INDEX index_owned_media_deleted_kind ON owned_media (deleted, kind)"

    const val INDEX_REMOTE_ENTRY_TITLE_NORM =
        "CREATE INDEX index_remote_entry_owner_title ON remote_catalog_entry (owner_device_id, title_norm)"

    const val INDEX_REMOTE_ENTRY_CONTENT_KEY =
        "CREATE INDEX index_remote_entry_content_key ON remote_catalog_entry (content_key)"

    const val INDEX_REMOTE_ENTRY_QUICK_HASH =
        "CREATE INDEX index_remote_entry_quick_hash ON remote_catalog_entry (quick_hash)"

    const val INDEX_PLAYBACK_HISTORY_CONTENT_KEY =
        "CREATE INDEX index_playback_history_content_key ON playback_history (content_key)"

    const val INDEX_PLAYBACK_HISTORY_LAST_PLAYED =
        "CREATE INDEX index_playback_history_last_played ON playback_history (last_played_epoch_ms)"

    const val INDEX_POSTER_CACHE_LAST_ACCESS =
        "CREATE INDEX index_poster_cache_last_access ON poster_cache (last_access_epoch_ms)"

    const val INDEX_ROOM_CACHE_UPDATED =
        "CREATE INDEX index_room_cache_updated ON room_cache (updated_epoch_ms)"

    val TABLES: List<String> = listOf(
        CREATE_DEVICE,
        CREATE_PEER_TRUST,
        CREATE_OWNED_MEDIA,
        CREATE_OWNED_GRANT,
        CREATE_SHARE_OVERRIDE,
        CREATE_REMOTE_CATALOG_ENTRY,
        CREATE_REMOTE_AVAILABILITY,
        CREATE_PLAYBACK_HISTORY,
        CREATE_POSTER_CACHE,
        CREATE_ROOM_CACHE,
        CREATE_SETTINGS,
    )

    val INDICES: List<String> = listOf(
        INDEX_DEVICE_IDENTITY_PUB,
        INDEX_OWNED_MEDIA_DOCUMENT,
        INDEX_OWNED_MEDIA_QUICK_HASH,
        INDEX_OWNED_MEDIA_CONTENT_KEY,
        INDEX_OWNED_MEDIA_TITLE_NORM,
        INDEX_OWNED_MEDIA_DELETED_KIND,
        INDEX_REMOTE_ENTRY_TITLE_NORM,
        INDEX_REMOTE_ENTRY_CONTENT_KEY,
        INDEX_REMOTE_ENTRY_QUICK_HASH,
        INDEX_PLAYBACK_HISTORY_CONTENT_KEY,
        INDEX_PLAYBACK_HISTORY_LAST_PLAYED,
        INDEX_POSTER_CACHE_LAST_ACCESS,
        INDEX_ROOM_CACHE_UPDATED,
    )

    /**
     * `v_source`: every playable source, local and remote, in one shape (docs/08 section 5.1).
     *
     * A stored view rather than a subquery in every caller, because Continue watching reads it too
     * (section 8) and because availability is joined here, never folded into the catalog row: a
     * heartbeat must not rewrite 5000 rows, and a `CatalogDelta` must not be able to resurrect a
     * stale `online = 1`.
     *
     * Local rows are their own pseudo-source: always online, always accepting, unknown battery
     * reported as 100 (there is no radio to spend) and thermal 1 (nominal).
     */
    const val CREATE_MERGED_VIEW_SQL = """
        CREATE VIEW v_source AS
        SELECT m.content_key, m.media_id, m.title, m.title_norm, m.kind, m.season, m.episode,
               m.duration_ms, m.video_height, m.poster_rev, m.added_epoch_ms, m.title_source,
               NULL AS owner_device_id, 1 AS is_local, 1 AS online, 1 AS accepting,
               0 AS spare_streams, 100 AS battery_pct, 1 AS thermal, 0 AS hops
        FROM owned_media m WHERE m.deleted = 0
        UNION ALL
        SELECT r.content_key, r.media_id, r.title, r.title_norm, r.kind, r.season, r.episode,
               r.duration_ms, r.video_height, r.poster_rev, r.added_epoch_ms, r.title_source,
               r.owner_device_id, 0 AS is_local,
               COALESCE(a.online, 0) AS online, COALESCE(a.accepting, 0) AS accepting,
               COALESCE(a.max_streams - a.active_streams, 0) AS spare_streams,
               COALESCE(a.battery_pct, 50) AS battery_pct,
               COALESCE(a.thermal, 2) AS thermal, 1 AS hops
        FROM remote_catalog_entry r
        JOIN peer_trust t ON t.device_id = r.owner_device_id AND t.state = 1
        LEFT JOIN remote_availability a
            ON a.owner_device_id = r.owner_device_id AND a.media_id = r.media_id
        WHERE r.local_conflict = 0
    """
}

/**
 * The merged-library select: `v_source` grouped by content, with the display title and the
 * preferred source chosen by the same total order on every phone (docs/08 section 6).
 *
 * **minSdk 29 safe.** No window function appears anywhere here — API 29 ships SQLite 3.22 and
 * `ROW_NUMBER()` needs 3.25 — so the ranking is `GROUP BY` plus two correlated subqueries, which is
 * the shape section 5.1 prescribes.
 *
 * One deliberate difference from section 5.1 as printed: the group key is
 * `COALESCE(content_key, 'm:' || media_id)`. Grouping on the raw column would put every row that
 * has not been hashed yet into a single group, and section 6 asks for each of those to stand alone
 * while it waits for its hash.
 */
internal const val MERGED_VIEW_SQL: String = """
    WITH s AS (
        SELECT COALESCE(content_key, 'm:' || media_id) AS group_key, v_source.*
        FROM v_source
    ),
    g AS (
        SELECT group_key,
               COUNT(*) AS source_count,
               MAX(online) AS any_online,
               MAX(is_local) AS has_local,
               MAX(added_epoch_ms) AS added_epoch_ms,
               MIN(kind) AS kind,
               MAX(season) AS season,
               MAX(episode) AS episode,
               MIN(duration_ms) AS duration_ms,
               MAX(video_height) AS video_height,
               MAX(poster_rev) AS poster_rev
        FROM s
        GROUP BY group_key
    )
    SELECT g.group_key AS content_key,
           g.source_count, g.any_online, g.has_local, g.added_epoch_ms, g.kind, g.season,
           g.episode, g.duration_ms, g.video_height, g.poster_rev,
           (SELECT x.title FROM s x WHERE x.group_key = g.group_key
              ORDER BY (x.title_source IN (2, 3)) DESC, x.is_local DESC,
                       COALESCE(x.owner_device_id, '') ASC, x.media_id ASC LIMIT 1) AS display_title,
           (SELECT x.media_id FROM s x WHERE x.group_key = g.group_key
              ORDER BY x.is_local DESC, x.online DESC, x.spare_streams DESC,
                       x.battery_pct DESC, x.thermal ASC, x.hops ASC,
                       COALESCE(x.owner_device_id, '') ASC LIMIT 1) AS preferred_media_id,
           -- Every phone that has this title, as `device_id|online` pairs. The grid needs them to
           -- say where a title can come from; without them a title that only a peer owns has no
           -- listed source and cannot be played at all. `''` is this phone.
           (SELECT group_concat(COALESCE(x.owner_device_id, '') || '|' || x.online, ';')
              FROM s x WHERE x.group_key = g.group_key) AS sources
    FROM g
    ORDER BY g.added_epoch_ms DESC, g.group_key ASC
    LIMIT ? OFFSET ?
"""

/** One `owned_media` row. Mirrors the entity table in docs/08 section 5 column for column. */
data class OwnedMediaRow(
    val mediaId: String,
    val treeUri: String,
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val quickHash: ByteArray?,
    val contentKey: String?,
    val title: String,
    val titleNorm: String,
    val parsedTitle: String,
    val parsedSeason: Int?,
    val parsedEpisode: Int?,
    val season: Int?,
    val episode: Int?,
    val kind: TitleKind,
    val titleSource: TitleSource,
    val year: Int?,
    val videoHeight: Int?,
    val durationMs: Long?,
    val addedEpochMs: Long,
    val posterRev: Int,
    val posterState: Int,
    val subtitlesJson: String,
    val audioTracksJson: String,
    val scanState: Int,
    val parseVersion: Int,
    val deleted: Boolean,
)

/** One `device` row. `identityPub` is the 65-byte P-256 point; `tlsSpkiSha256` is the pin. */
data class DeviceRow(
    val deviceId: String,
    val displayName: String,
    val identityPub: ByteArray?,
    val tlsSpkiSha256: ByteArray?,
    val isSelf: Boolean,
    val trustedEpochMs: Long,
    val lastSeenEpochMs: Long,
    val addressesJson: String,
    val capsServeMedia: Boolean,
    val capsMaxStreams: Int,
    val lastGrantsVersion: Long,
    val lastCatalogVersion: Long,
)

/** `owned_grant` as a value: the scope, and the explicit ids when the scope is `DEVICES`. */
data class GrantRow(
    val scope: GrantScope,
    val deviceIds: Set<String>,
)

/** One `remote_catalog_entry` row: a peer's title, never rewritten with our ids. */
data class RemoteEntryRow(
    val ownerDeviceId: String,
    val mediaId: String,
    val title: String,
    val titleNorm: String,
    val kind: TitleKind,
    val season: Int?,
    val episode: Int?,
    val durationMs: Long?,
    val sizeBytes: Long,
    val quickHash: ByteArray?,
    val contentKey: String?,
    val posterRev: Int,
    val videoHeight: Int?,
    val titleSource: TitleSource,
    val addedEpochMs: Long,
    val catalogVersion: Long,
    val subtitlesJson: String,
    val audioTracksJson: String,
    val localConflict: Boolean,
    val syncedEpochMs: Long,
)

/** One `remote_availability` row: the only place "can this source serve right now" lives. */
data class AvailabilityRow(
    val ownerDeviceId: String,
    val mediaId: String,
    val online: Boolean,
    val activeStreams: Int,
    val maxStreams: Int,
    val accepting: Boolean,
    val batteryPct: Int,
    val thermal: ThermalState,
    val updatedEpochMs: Long,
)

/** One entry of the Continue watching shelf. */
data class ContinueRow(
    val mediaId: String,
    val contentKey: String?,
    val positionMs: Long,
    val durationMs: Long,
    val displayTitle: String,
)

/** One `poster_cache` row: metadata only. The JPEG itself lives under `cacheDir/posters`. */
data class PosterRow(
    val mediaId: String,
    val posterRev: Int,
    val widthPx: Int,
    val fileName: String,
    val sizeBytes: Long,
    /** 1 extracted from the file, 2 a peer's reply (docs/08 section 5). */
    val origin: Int,
    val createdEpochMs: Long,
    val lastAccessEpochMs: Long,
)

/** One row of the merged grid: one title, however many sources carry it. */
data class MergedRow(
    val contentKey: String,
    val sourceCount: Int,
    val anyOnline: Boolean,
    val hasLocal: Boolean,
    val addedEpochMs: Long,
    val kind: TitleKind,
    val season: Int?,
    val episode: Int?,
    val durationMs: Long?,
    val videoHeight: Int?,
    val posterRev: Int,
    val displayTitle: String?,
    val preferredMediaId: String?,
    /** `device_id|online` pairs, `;`-separated, `''` for this phone: where a title can come from. */
    val sources: String,
)

private fun Boolean.asInt(): Int = if (this) 1 else 0

private fun ContentValues.putIntOrNull(key: String, value: Int?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun ContentValues.putLongOrNull(key: String, value: Long?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun ContentValues.putTextOrNull(key: String, value: String?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun ContentValues.putBlobOrNull(key: String, value: ByteArray?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun Cursor.intOrNull(column: Int): Int? = if (isNull(column)) null else getInt(column)

private fun Cursor.longOrNull(column: Int): Long? = if (isNull(column)) null else getLong(column)

private fun Cursor.textOrNull(column: Int): String? = if (isNull(column)) null else getString(column)

private fun Cursor.blobOrNull(column: Int): ByteArray? = if (isNull(column)) null else getBlob(column)

/** Maps every remaining row of an already-open cursor; the caller owns closing it with `use`. */
private inline fun <T> Cursor.mapAll(map: (Cursor) -> T): List<T> {
    val out = ArrayList<T>(24)
    while (moveToNext()) out += map(this)
    return out
}
