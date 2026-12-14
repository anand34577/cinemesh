package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * String-level checks on the schema and the merged query.
 *
 * A database cannot be opened on the JVM — the `android.jar` this module's tests run against has
 * stubs that return defaults — so nothing here executes SQL. What it does hold is the part that
 * would otherwise rot silently: the documented names (docs/08 section 5), the documented indices,
 * and the one platform limit that is invisible at runtime until a device shows an empty grid,
 * namely that API 29's SQLite has no window functions.
 */
class SqlSchemaTest {

    /** docs/08 section 5, table by table. A column that is not here does not exist. */
    private val documentedColumns = mapOf(
        "device" to listOf(
            "device_id", "display_name", "identity_pub", "tls_spki_sha256", "is_self",
            "trusted_epoch_ms", "last_seen_epoch_ms", "addresses", "caps_serve_media",
            "caps_max_streams", "last_grants_version", "last_catalog_version",
        ),
        "peer_trust" to listOf("device_id", "trusted_epoch_ms", "via_device_id", "group_id", "state"),
        "owned_media" to listOf(
            "media_id", "tree_uri", "document_id", "display_name", "mime_type", "size_bytes",
            "last_modified", "quick_hash", "content_key", "title", "title_norm", "parsed_title",
            "parsed_season", "parsed_episode", "season", "episode", "kind", "title_source", "year",
            "video_height", "duration_ms", "added_epoch_ms", "poster_rev", "poster_state",
            "subtitles", "audio_tracks", "scan_state", "parse_version", "deleted",
        ),
        "owned_grant" to listOf("media_id", "scope", "device_ids", "updated_epoch_ms"),
        "share_override" to listOf("media_id", "visible", "updated_epoch_ms"),
        "remote_catalog_entry" to listOf(
            "owner_device_id", "media_id", "title", "title_norm", "kind", "season", "episode",
            "duration_ms", "size_bytes", "quick_hash", "content_key", "poster_rev", "video_height",
            "title_source", "added_epoch_ms", "catalog_version", "subtitles", "audio_tracks",
            "local_conflict", "synced_epoch_ms",
        ),
        "remote_availability" to listOf(
            "owner_device_id", "media_id", "online", "active_streams", "max_streams", "accepting",
            "battery_pct", "thermal", "updated_epoch_ms",
        ),
        "playback_history" to listOf(
            "media_id", "content_key", "quick_hash", "owner_device_id", "position_ms", "duration_ms",
            "completed", "play_count", "last_played_epoch_ms",
        ),
        "poster_cache" to listOf(
            "media_id", "poster_rev", "width_px", "file_name", "size_bytes", "origin",
            "created_epoch_ms", "last_access_epoch_ms",
        ),
        "room_cache" to listOf(
            "room_id", "title", "media_id", "source_device_id", "host_device_id", "term",
            "anchor_position_ms", "anchor_at_host_ns", "playing", "rate", "command_seq", "members",
            "updated_epoch_ms",
        ),
        "settings" to listOf("key", "value", "updated_epoch_ms"),
    )

    /** Window functions arrived in SQLite 3.25; API 29 ships 3.22. */
    private val windowFunction = Regex(
        """(?i)\b(?:over\s*\(|row_number|dense_rank|rank\s*\(|percent_rank|cume_dist|ntile|""" +
            """lag\s*\(|lead\s*\(|first_value|last_value|nth_value|window\s+\w+)""",
    )

    @Test
    fun `every documented table is created`() {
        val created = CineMeshSchema.TABLES.joinToString("\n")

        for (table in documentedColumns.keys) {
            assertTrue(
                Regex("""(?i)CREATE TABLE\s+$table\s*\(""").containsMatchIn(created),
                "CREATE TABLE $table is missing",
            )
        }
        assertEquals(documentedColumns.size, CineMeshSchema.TABLES.size, "one statement per table")
    }

    @Test
    fun `every documented column is present on its table`() {
        for ((table, columns) in documentedColumns) {
            val statement = CineMeshSchema.TABLES.single {
                Regex("""(?i)CREATE TABLE\s+$table\s*\(""").containsMatchIn(it)
            }
            for (column in columns) {
                assertTrue(
                    Regex("""(?i)(^|[\s,(])$column\s""").containsMatchIn(statement),
                    "$table.$column is missing from $table",
                )
            }
        }
    }

    @Test
    fun `booleans and timestamps are integers and hashes are blobs`() {
        val ownedMedia = CineMeshSchema.CREATE_OWNED_MEDIA
        assertTrue(Regex("""deleted INTEGER""").containsMatchIn(ownedMedia))
        assertTrue(Regex("""quick_hash BLOB""").containsMatchIn(ownedMedia))
        assertTrue(Regex("""last_modified INTEGER""").containsMatchIn(ownedMedia))
        assertTrue(Regex("""media_id TEXT""").containsMatchIn(ownedMedia))

        val device = CineMeshSchema.CREATE_DEVICE
        assertTrue(Regex("""is_self INTEGER""").containsMatchIn(device))
        assertTrue(Regex("""identity_pub BLOB""").containsMatchIn(device))
        assertTrue(Regex("""tls_spki_sha256 BLOB""").containsMatchIn(device))

        val history = CineMeshSchema.CREATE_PLAYBACK_HISTORY
        assertTrue(Regex("""completed INTEGER""").containsMatchIn(history))
        assertTrue(Regex("""position_ms INTEGER""").containsMatchIn(history))
    }

    @Test
    fun `the grant row is keyed by media id and carries scope and a device list`() {
        val grant = CineMeshSchema.CREATE_OWNED_GRANT

        assertTrue(Regex("""media_id TEXT NOT NULL PRIMARY KEY""").containsMatchIn(grant))
        assertTrue(Regex("""scope INTEGER""").containsMatchIn(grant))
        assertTrue(Regex("""device_ids TEXT""").containsMatchIn(grant))
        assertTrue(
            Regex("""FOREIGN KEY \(media_id\) REFERENCES owned_media""").containsMatchIn(grant),
            "a grant cannot outlive the title it grants",
        )
    }

    @Test
    fun `the share override is the owner's pin and cannot outlive the title`() {
        val override = CineMeshSchema.CREATE_SHARE_OVERRIDE

        assertTrue(Regex("""media_id TEXT NOT NULL PRIMARY KEY""").containsMatchIn(override))
        assertTrue(
            Regex("""visible INTEGER NOT NULL""").containsMatchIn(override),
            "a pin is a boolean, stored the way every other boolean here is",
        )
        assertTrue(
            Regex("""FOREIGN KEY \(media_id\) REFERENCES owned_media""").containsMatchIn(override),
            "a pin without a title is a decision about nothing",
        )
        // The pins are intent, not access: nothing may read this table to answer "may this peer see
        // it". That question has one answer, and it lives in owned_grant.
        assertFalse(
            Regex("""(?i)(scope|device_ids)""").containsMatchIn(override),
            "the pin must not become a second grant table",
        )
    }

    @Test
    fun `the documented indices exist`() {
        val indices = CineMeshSchema.INDICES.joinToString("\n")

        assertTrue(Regex("""UNIQUE INDEX \w+ ON owned_media \(tree_uri, document_id\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON owned_media \(quick_hash\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON owned_media \(content_key\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON owned_media \(title_norm\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON owned_media \(deleted, kind\)""").containsMatchIn(indices))
        assertTrue(Regex("""UNIQUE INDEX \w+ ON device \(identity_pub\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON playback_history \(content_key\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON playback_history \(last_played_epoch_ms\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON poster_cache \(last_access_epoch_ms\)""").containsMatchIn(indices))
        assertTrue(Regex("""INDEX \w+ ON room_cache \(updated_epoch_ms\)""").containsMatchIn(indices))
        assertTrue(
            Regex("""INDEX \w+ ON remote_catalog_entry \(owner_device_id, title_norm\)""")
                .containsMatchIn(indices),
        )
    }

    @Test
    fun `deleting a device cascades and deleting a title does not delete its history`() {
        assertTrue(
            Regex("""REFERENCES device \(device_id\) ON DELETE CASCADE""")
                .containsMatchIn(CineMeshSchema.CREATE_PEER_TRUST),
        )
        assertTrue(
            Regex("""REFERENCES remote_catalog_entry \(owner_device_id, media_id\) ON DELETE CASCADE""")
                .containsMatchIn(CineMeshSchema.CREATE_REMOTE_AVAILABILITY),
        )
        assertTrue(
            Regex("""REFERENCES owned_media \(media_id\) ON DELETE SET NULL""")
                .containsMatchIn(CineMeshSchema.CREATE_PLAYBACK_HISTORY),
            "history outlives the file it describes",
        )
    }

    @Test
    fun `the merged view unions local and remote and joins availability`() {
        val view = CineMeshSchema.CREATE_MERGED_VIEW_SQL

        assertTrue(Regex("""(?i)CREATE VIEW v_source""").containsMatchIn(view))
        assertTrue(view.contains("UNION ALL"))
        for (source in listOf("owned_media", "remote_catalog_entry", "remote_availability", "peer_trust")) {
            assertTrue(view.contains(source), "v_source must read $source")
        }
        assertTrue(
            view.contains("t.state = 1"),
            "an untrusted peer's titles are not sources",
        )
        assertTrue(view.contains("m.deleted = 0"), "a tombstoned title is not a source")
        assertTrue(view.contains("r.local_conflict = 0"), "a rejected match stands alone")
        assertTrue(view.contains("video_height"), "the shipped view carries the resolution badge")
    }

    @Test
    fun `the merged select groups by content and picks a display title and a source`() {
        val sql = MERGED_VIEW_SQL

        assertTrue(sql.contains("v_source"))
        assertTrue(Regex("""(?i)GROUP BY""").containsMatchIn(sql))
        for (name in listOf(
            "content_key", "source_count", "any_online", "has_local", "display_title",
            "preferred_media_id", "added_epoch_ms", "poster_rev", "duration_ms", "sources",
        )) {
            assertTrue(sql.contains(name), "the merged select must expose $name")
        }
        // The phones behind one title, as `device_id|online` pairs: without them a title only a peer
        // owns arrives with no source, and the card it is drawn on cannot be played.
        assertTrue(
            Regex("""group_concat\(COALESCE\(x\.owner_device_id, ''\) \|\| '\|' \|\| x\.online, ';'\)""")
                .containsMatchIn(sql),
            "the merged select must carry the source list",
        )
        // The documented preference order: local first, then a source that can actually serve.
        assertTrue(sql.contains("x.is_local DESC"))
        assertTrue(sql.contains("x.online DESC"))
        assertTrue(sql.contains("x.hops ASC"))
        assertTrue(Regex("""LIMIT \? OFFSET \?""").containsMatchIn(sql), "one page per call")
    }

    @Test
    fun `no statement uses a window function`() {
        val statements = CineMeshSchema.TABLES +
            CineMeshSchema.INDICES +
            listOf(CineMeshSchema.CREATE_MERGED_VIEW_SQL, MERGED_VIEW_SQL)

        for (statement in statements) {
            assertFalse(
                windowFunction.containsMatchIn(statement),
                "window functions need SQLite 3.25 and minSdk 29 ships 3.22: $statement",
            )
        }
    }

    @Test
    fun `no upsert statement relies on on-conflict-do-update`() {
        val statements = CineMeshSchema.TABLES + CineMeshSchema.INDICES + listOf(MERGED_VIEW_SQL)

        for (statement in statements) {
            assertFalse(
                Regex("""(?i)ON CONFLICT""").containsMatchIn(statement),
                "upsert syntax needs SQLite 3.24; the database does UPDATE then INSERT instead",
            )
        }
    }
}
