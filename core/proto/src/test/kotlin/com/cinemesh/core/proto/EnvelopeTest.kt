package com.cinemesh.core.proto

import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.GrantScope
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.ThermalState
import com.cinemesh.core.model.TitleKind
import com.cinemesh.core.model.TitleSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every implemented arm of the oneof, in both directions, plus the tags that make it
 * interoperable with the `.proto` in appendix A.
 */
class EnvelopeTest {

    // ---- fixtures ----------------------------------------------------------------------

    private val deviceId = "01j9z3k4m5n6p7q8r9s0t1v2w3"
    private val pin = ByteArray(32) { (it + 1).toByte() }
    private val signature = ByteArray(72) { (it * 3).toByte() }
    private val quickHash = ByteArray(32) { (it * 7).toByte() }

    private fun capabilities() = Capabilities(
        serveMedia = true,
        hostRoom = true,
        externalPlayer = true,
        codecs = listOf("video/hevc", "video/av01", ""),
        maxStreams = 4,
        batteryPct = 87,
    )

    private fun subtitle(index: Int) = SubtitleInfo(
        index = index,
        language = "en",
        label = "English",
        format = "srt",
        isDefault = index == 1,
    )

    private fun track(language: String, codec: String, channels: Int) = TrackInfo(
        language = language,
        codec = codec,
        channels = channels,
        isDefault = channels == 2,
    )

    private fun entry(mediaId: String = "m1m2m3m4m5n6p7q8r9s0t1v2w3") = CatalogEntry(
        mediaId = mediaId,
        title = "The Bear S02E05",
        kind = TitleKind.EPISODE.asWire(),
        season = 2,
        episode = 5,
        durationMs = 1_620_000L,
        sizeBytes = 4_509_715_660L,
        quickHash = quickHash,
        ownerDeviceId = deviceId,
        posterRev = 3,
        subtitles = listOf(subtitle(1), subtitle(2)),
        audio = listOf(track("en", "eac3", 6), track("", "aac", 2)),
        videoHeight = 1080,
        titleSource = TitleSource.USER_CORRECTED.asWire(),
        addedEpochMs = 1_733_000_000_000L,
        year = 2023,
    )

    private fun availability() = MediaAvailability(
        mediaId = "m1m2m3m4m5n6p7q8r9s0t1v2w3",
        online = true,
        activeStreams = 2,
        accepting = true,
        batteryPct = 42,
        thermal = ThermalState.FAIR.asWire(),
    )

    private fun grant() = Grant(
        mediaId = "m1m2m3m4m5n6p7q8r9s0t1v2w3",
        scope = GrantScope.DEVICES.asWire(),
        deviceIds = listOf(deviceId, ""),
    )

    private fun roundTrip(body: EnvelopeBody): EnvelopeBody {
        val envelope = Envelope(
            protocol = 1,
            msgId = "6f1d9a1e-0000-4000-8000-000000000001",
            replyTo = "6f1d9a1e-0000-4000-8000-000000000002",
            sentMonoNs = -9_876_543_210L,
            body = body,
        )
        val bytes = Codec.encode(envelope)
        val decoded = Codec.decode(bytes)
        assertEquals(envelope, decoded, "round trip of ${body::class.simpleName}")
        assertContentEquals(bytes, Codec.encode(decoded), "re-encoding is byte exact")
        return decoded.body
    }

    private fun bodyPayload(body: EnvelopeBody): ByteArray = body.toWriter().toByteArray()

    private fun assertLeadsWith(field: Int, wireType: Int, payload: ByteArray, note: String = "") {
        val expected = Writer().apply { putTag(field, wireType) }.toByteArray()
        assertContentEquals(expected, payload.copyOfRange(0, expected.size), "tag of field $field $note")
    }

    private fun assertArmTag(expected: Int, body: EnvelopeBody) {
        val bytes = Codec.encode(Envelope(protocol = 1, msgId = "", replyTo = "", sentMonoNs = 0L, body = body))
        val prefix = Writer().apply {
            putTag(1, WireType.VARINT)
            putVarint(1)
            putTag(expected, WireType.LEN)
        }.toByteArray()
        assertContentEquals(prefix, bytes.copyOfRange(0, prefix.size), "arm tag $expected")
    }

    // ---- round trips -------------------------------------------------------------------

    @Test
    fun helloRoundTrips() {
        val hello = EnvelopeBody.Hello(
            deviceId = deviceId,
            tlsSpkiSha256 = pin,
            displayName = "Pixel on the sofa",
            protoMin = 1,
            protoMax = 1,
            caps = capabilities(),
            identitySig = signature,
        )
        assertEquals(hello, roundTrip(hello))
    }

    @Test
    fun helloAckRoundTrips() {
        val ack = EnvelopeBody.HelloAck(
            proto = 1,
            deviceId = deviceId,
            tlsSpkiSha256 = pin,
            displayName = "",
            caps = capabilities(),
            identitySig = signature,
        )
        assertEquals(ack, roundTrip(ack))
    }

    @Test
    fun byeRoundTrips() {
        val bye = EnvelopeBody.Bye(reason = ReasonCode.PROTOCOL_ERROR.asWire(), detail = "unknown arm 20")
        assertEquals(bye, roundTrip(bye))
    }

    @Test
    fun pingRoundTrips() {
        val ping = EnvelopeBody.Ping(t1Ns = Long.MAX_VALUE)
        assertEquals(ping, roundTrip(ping))
    }

    @Test
    fun pongRoundTrips() {
        val pong = EnvelopeBody.Pong(t1Ns = 1L, t2Ns = 2L, t3Ns = 3L)
        assertEquals(pong, roundTrip(pong))
    }

    @Test
    fun telemetryRoundTrips() {
        val telemetry = EnvelopeBody.Telemetry(
            batteryPct = 55,
            charging = true,
            activeStreams = 3,
            uploadKbps = 12_800,
            serving = true,
            thermal = ThermalState.SERIOUS.asWire(),
        )
        assertEquals(telemetry, roundTrip(telemetry))
    }

    @Test
    fun noticeRoundTrips() {
        val notice = EnvelopeBody.Notice(
            notice = NoticeCode.BUFFER_STARVED.asWire(),
            detail = "buffer underrun at 00:14",
            actionHint = ActionHint.CHOOSE_ANOTHER_SOURCE.asWire(),
        )
        assertEquals(notice, roundTrip(notice))
    }

    @Test
    fun catalogRequestRoundTrips() {
        val request = EnvelopeBody.CatalogRequest(sinceVersion = 41L, pageSize = 500)
        assertEquals(request, roundTrip(request))
    }

    @Test
    fun catalogPageRoundTrips() {
        val page = EnvelopeBody.CatalogPage(
            entries = listOf(entry(), entry("m2m2m3m4m5n6p7q8r9s0t1v2w3")),
            catalogVersion = 42L,
            more = true,
            page = 3,
        )
        assertEquals(page, roundTrip(page))
    }

    @Test
    fun catalogDeltaRoundTrips() {
        val delta = EnvelopeBody.CatalogDelta(
            added = listOf("a1", "", "a3"),
            removed = listOf("r1"),
            upserted = listOf(entry()),
            catalogVersion = 43L,
        )
        assertEquals(delta, roundTrip(delta))
    }

    @Test
    fun availabilityRoundTrips() {
        val availability = EnvelopeBody.Availability(items = listOf(availability(), availability()))
        assertEquals(availability, roundTrip(availability))
    }

    @Test
    fun shareGrantRoundTrips() {
        val grant = EnvelopeBody.ShareGrant(
            mediaIds = listOf("m1", "m2", ""),
            scope = GrantScope.GROUP.asWire(),
            deviceIds = listOf(deviceId),
            grantsVersion = 7L,
        )
        assertEquals(grant, roundTrip(grant))
    }

    @Test
    fun shareRevokeRoundTrips() {
        val revoke = EnvelopeBody.ShareRevoke(
            mediaIds = listOf("m1"),
            deviceIds = emptyList(),
            grantsVersion = 8L,
        )
        assertEquals(revoke, roundTrip(revoke))
    }

    @Test
    fun permissionSnapshotRoundTrips() {
        val snapshot = EnvelopeBody.PermissionSnapshot(grants = listOf(grant()), grantsVersion = 9L)
        assertEquals(snapshot, roundTrip(snapshot))
    }

    @Test
    fun streamOpenRoundTrips() {
        val open = EnvelopeBody.StreamOpen(
            mediaId = "m1",
            resumeAtMs = 1_620_000L,
            purpose = StreamPurpose.EXTERNAL_RELAY.asWire(),
        )
        assertEquals(open, roundTrip(open))
    }

    @Test
    fun streamOpenedRoundTrips() {
        val opened = EnvelopeBody.StreamOpened(
            mediaId = "m1",
            streamToken = "eyJhbGciOiJIUzI1NiJ9",
            expiresAtEpochMs = 1_733_000_120_000L,
            reason = ReasonCode.OK.asWire(),
            maxConcurrent = 4,
        )
        assertEquals(opened, roundTrip(opened))
    }

    @Test
    fun streamClosedRoundTrips() {
        val closed = EnvelopeBody.StreamClosed(
            streamToken = "token",
            reason = ReasonCode.PERMISSION_REVOKED.asWire(),
        )
        assertEquals(closed, roundTrip(closed))
    }

    @Test
    fun streamTokenRenewRoundTrips() {
        val renew = EnvelopeBody.StreamTokenRenew(streamToken = "token")
        assertEquals(renew, roundTrip(renew))
    }

    @Test
    fun streamKickRoundTrips() {
        val kick = EnvelopeBody.StreamKick(
            streamToken = "token",
            reason = ReasonCode.STREAM_STOPPED.asWire(),
            detail = "owner note",
        )
        assertEquals(kick, roundTrip(kick))
    }

    @Test
    fun streamStatsRoundTrips() {
        val stats = EnvelopeBody.StreamStats(
            streamToken = "token",
            bytesSent = 9_000_000_000L,
            kbps = 8_000,
            bufferMs = 1_500,
        )
        assertEquals(stats, roundTrip(stats))
    }

    @Test
    fun anEmptyArmStillRoundTrips() {
        val empty = EnvelopeBody.Notice()
        val decoded = roundTrip(empty)
        assertEquals(NoticeCode.NONE, (decoded as EnvelopeBody.Notice).notice.value)
    }

    @Test
    fun anEnvelopeWithNoBodyDecodesAsAbsent() {
        val bytes = Codec.encode(Envelope(protocol = 1, msgId = "m", body = EnvelopeBody.Absent))
        val decoded = Codec.decode(bytes)
        assertEquals(EnvelopeBody.Absent, decoded.body)
        assertEquals("m", decoded.msgId)
    }

    @Test
    fun everyArmRoundTripsItsTagThroughTheEnvelope() {
        val arms = listOf(
            BodyTag.HELLO to EnvelopeBody.Hello(deviceId = deviceId, tlsSpkiSha256 = pin),
            BodyTag.HELLO_ACK to EnvelopeBody.HelloAck(proto = 1, deviceId = deviceId),
            BodyTag.BYE to EnvelopeBody.Bye(reason = ReasonCode.OK.asWire()),
            BodyTag.PING to EnvelopeBody.Ping(t1Ns = 1L),
            BodyTag.PONG to EnvelopeBody.Pong(t3Ns = 3L),
            BodyTag.TELEMETRY to EnvelopeBody.Telemetry(batteryPct = 50),
            BodyTag.CATALOG_REQUEST to EnvelopeBody.CatalogRequest(pageSize = 500),
            BodyTag.CATALOG_PAGE to EnvelopeBody.CatalogPage(entries = listOf(entry())),
            BodyTag.CATALOG_DELTA to EnvelopeBody.CatalogDelta(added = listOf("a")),
            BodyTag.AVAILABILITY to EnvelopeBody.Availability(items = listOf(availability())),
            BodyTag.SHARE_GRANT to EnvelopeBody.ShareGrant(mediaIds = listOf("m1")),
            BodyTag.SHARE_REVOKE to EnvelopeBody.ShareRevoke(mediaIds = listOf("m1")),
            BodyTag.PERMISSION_SNAPSHOT to EnvelopeBody.PermissionSnapshot(grants = listOf(grant())),
            BodyTag.STREAM_OPEN to EnvelopeBody.StreamOpen(mediaId = "m1"),
            BodyTag.STREAM_OPENED to EnvelopeBody.StreamOpened(mediaId = "m1"),
            BodyTag.STREAM_CLOSED to EnvelopeBody.StreamClosed(streamToken = "t"),
            BodyTag.STREAM_TOKEN_RENEW to EnvelopeBody.StreamTokenRenew(streamToken = "t"),
            BodyTag.STREAM_KICK to EnvelopeBody.StreamKick(streamToken = "t"),
            BodyTag.STREAM_STATS to EnvelopeBody.StreamStats(streamToken = "t"),
            BodyTag.NOTICE to EnvelopeBody.Notice(notice = NoticeCode.NETWORK_LOST.asWire()),
        )
        for ((expected, arm) in arms) {
            assertEquals(expected, arm.tag, "tag of ${arm::class.simpleName}")
            assertArmTag(expected, arm)
        }
    }

    // ---- arm tags, one assertion each --------------------------------------------------

    @Test
    fun theArmTagNumbersAreTheContractNumbers() {
        assertEquals(10, EnvelopeBody.Hello().tag)
        assertEquals(11, EnvelopeBody.HelloAck().tag)
        assertEquals(12, EnvelopeBody.Bye().tag)
        assertEquals(13, EnvelopeBody.Ping().tag)
        assertEquals(14, EnvelopeBody.Pong().tag)
        assertEquals(15, EnvelopeBody.Telemetry().tag)
        assertEquals(30, EnvelopeBody.CatalogRequest().tag)
        assertEquals(31, EnvelopeBody.CatalogPage().tag)
        assertEquals(32, EnvelopeBody.CatalogDelta().tag)
        assertEquals(33, EnvelopeBody.Availability().tag)
        assertEquals(40, EnvelopeBody.ShareGrant().tag)
        assertEquals(41, EnvelopeBody.ShareRevoke().tag)
        assertEquals(42, EnvelopeBody.PermissionSnapshot().tag)
        assertEquals(60, EnvelopeBody.StreamOpen().tag)
        assertEquals(61, EnvelopeBody.StreamOpened().tag)
        assertEquals(62, EnvelopeBody.StreamClosed().tag)
        assertEquals(63, EnvelopeBody.StreamTokenRenew().tag)
        assertEquals(64, EnvelopeBody.StreamKick().tag)
        assertEquals(65, EnvelopeBody.StreamStats().tag)
        assertEquals(70, EnvelopeBody.Notice().tag)
    }

    @Test
    fun theEnvelopeFieldsUseTagsOneToFour() {
        val bytes = Codec.encode(
            Envelope(protocol = 1, msgId = "m", replyTo = "r", sentMonoNs = 1L, body = EnvelopeBody.Absent),
        )
        assertContentEquals(
            Writer().apply {
                putTag(1, WireType.VARINT); putVarint(1)
                putTag(2, WireType.LEN); putVarint(1); putRaw(byteArrayOf(0x6D))
                putTag(3, WireType.LEN); putVarint(1); putRaw(byteArrayOf(0x72))
                putTag(4, WireType.VARINT); putVarint(2)
            }.toByteArray(),
            bytes,
        )
    }

    // ---- field tags inside each arm ----------------------------------------------------

    @Test
    fun helloFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.Hello(deviceId = "d")))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.Hello(tlsSpkiSha256 = pin)))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.Hello(displayName = "d")))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.Hello(protoMin = 1)))
        assertLeadsWith(5, WireType.VARINT, bodyPayload(EnvelopeBody.Hello(protoMax = 1)))
        assertLeadsWith(6, WireType.LEN, bodyPayload(EnvelopeBody.Hello(caps = Capabilities(serveMedia = true))))

        // identity_sig follows caps, which is always on the wire, so the tag is checked from
        // the decoding side instead of from the first byte.
        val payload = Writer().apply { bytes(7, signature) }.toByteArray()
        val hello = EnvelopeBody.Hello.read(Reader(payload))
        assertContentEquals(signature, hello.identitySig, "identity_sig is field 7")
    }

    @Test
    fun helloAckFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.HelloAck(proto = 1)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.HelloAck(deviceId = "d")))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.HelloAck(tlsSpkiSha256 = pin)))
        assertLeadsWith(4, WireType.LEN, bodyPayload(EnvelopeBody.HelloAck(displayName = "d")))
        assertLeadsWith(5, WireType.LEN, bodyPayload(EnvelopeBody.HelloAck(caps = Capabilities(hostRoom = true))))

        val payload = Writer().apply { bytes(6, signature) }.toByteArray()
        val ack = EnvelopeBody.HelloAck.read(Reader(payload))
        assertContentEquals(signature, ack.identitySig, "identity_sig is field 6")
    }

    @Test
    fun byeFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.Bye(reason = ReasonCode.OK.asWire())))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.Bye(detail = "d")))
    }

    @Test
    fun pingAndPongFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.Ping(t1Ns = 1L)))
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.Pong(t1Ns = 1L)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.Pong(t2Ns = 1L)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.Pong(t3Ns = 1L)))
    }

    @Test
    fun telemetryFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(batteryPct = 1)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(charging = true)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(activeStreams = 1)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(uploadKbps = 1)))
        assertLeadsWith(5, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(serving = true)))
        assertLeadsWith(6, WireType.VARINT, bodyPayload(EnvelopeBody.Telemetry(thermal = ThermalState.FAIR.asWire())))
    }

    @Test
    fun noticeFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.Notice(notice = NoticeCode.HOST_LEFT.asWire())))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.Notice(detail = "d")))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.Notice(actionHint = ActionHint.RETRY.asWire())))
    }

    @Test
    fun catalogRequestAndPageFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogRequest(sinceVersion = 1L)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogRequest(pageSize = 1)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.CatalogPage(entries = listOf(entry()))))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogPage(catalogVersion = 1L)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogPage(more = true)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogPage(page = 1)))
    }

    @Test
    fun catalogDeltaFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.CatalogDelta(added = listOf("a"))))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.CatalogDelta(removed = listOf("r"))))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.CatalogDelta(upserted = listOf(entry()))))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.CatalogDelta(catalogVersion = 1L)))
    }

    @Test
    fun availabilityAndGrantFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.Availability(items = listOf(availability()))))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.ShareGrant(mediaIds = listOf("m"))))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.ShareGrant(scope = GrantScope.GROUP.asWire())))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.ShareGrant(deviceIds = listOf("d"))))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.ShareGrant(grantsVersion = 1L)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.ShareRevoke(mediaIds = listOf("m"))))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.ShareRevoke(deviceIds = listOf("d"))))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.ShareRevoke(grantsVersion = 1L)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.PermissionSnapshot(grants = listOf(grant()))))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.PermissionSnapshot(grantsVersion = 1L)))
    }

    @Test
    fun streamFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamOpen(mediaId = "m")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.StreamOpen(resumeAtMs = 1L)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.StreamOpen(purpose = StreamPurpose.IN_APP.asWire())))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamOpened(mediaId = "m")))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.StreamOpened(streamToken = "t")))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.StreamOpened(expiresAtEpochMs = 1L)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.StreamOpened(reason = ReasonCode.OK.asWire())))
        assertLeadsWith(5, WireType.VARINT, bodyPayload(EnvelopeBody.StreamOpened(maxConcurrent = 1)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamClosed(streamToken = "t")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.StreamClosed(reason = ReasonCode.BUSY.asWire())))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamTokenRenew(streamToken = "t")))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamKick(streamToken = "t")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.StreamKick(reason = ReasonCode.BUSY.asWire())))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.StreamKick(detail = "d")))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.StreamStats(streamToken = "t")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.StreamStats(bytesSent = 1L)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.StreamStats(kbps = 1)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.StreamStats(bufferMs = 1)))
    }

    // ---- field tags inside the referenced types ----------------------------------------

    @Test
    fun capabilitiesFieldTags() {
        assertLeadsWith(1, WireType.VARINT, Capabilities(serveMedia = true).toWriter().toByteArray())
        assertLeadsWith(2, WireType.VARINT, Capabilities(hostRoom = true).toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, Capabilities(externalPlayer = true).toWriter().toByteArray())
        assertLeadsWith(4, WireType.LEN, Capabilities(codecs = listOf("video/hevc")).toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, Capabilities(maxStreams = 1).toWriter().toByteArray())
        assertLeadsWith(6, WireType.VARINT, Capabilities(batteryPct = 1).toWriter().toByteArray())
    }

    @Test
    fun catalogEntryFieldTags() {
        assertLeadsWith(1, WireType.LEN, CatalogEntry(mediaId = "m").toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, CatalogEntry(title = "t").toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, CatalogEntry(kind = TitleKind.MOVIE.asWire()).toWriter().toByteArray())
        assertLeadsWith(4, WireType.VARINT, CatalogEntry(season = 1).toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, CatalogEntry(episode = 1).toWriter().toByteArray())
        assertLeadsWith(6, WireType.VARINT, CatalogEntry(durationMs = 1L).toWriter().toByteArray())
        assertLeadsWith(7, WireType.VARINT, CatalogEntry(sizeBytes = 1L).toWriter().toByteArray())
        assertLeadsWith(8, WireType.LEN, CatalogEntry(quickHash = quickHash).toWriter().toByteArray())
        assertLeadsWith(9, WireType.LEN, CatalogEntry(ownerDeviceId = "d").toWriter().toByteArray())
        assertLeadsWith(10, WireType.VARINT, CatalogEntry(posterRev = 1).toWriter().toByteArray())
        assertLeadsWith(11, WireType.LEN, CatalogEntry(subtitles = listOf(subtitle(1))).toWriter().toByteArray())
        assertLeadsWith(12, WireType.LEN, CatalogEntry(audio = listOf(track("en", "aac", 2))).toWriter().toByteArray())
        assertLeadsWith(13, WireType.VARINT, CatalogEntry(videoHeight = 1080).toWriter().toByteArray())
        assertLeadsWith(14, WireType.VARINT, CatalogEntry(titleSource = TitleSource.MANUAL.asWire()).toWriter().toByteArray())
        assertLeadsWith(15, WireType.VARINT, CatalogEntry(addedEpochMs = 1L).toWriter().toByteArray())
        assertLeadsWith(16, WireType.VARINT, CatalogEntry(year = 2023).toWriter().toByteArray())
    }

    @Test
    fun subtitleAndTrackFieldTags() {
        assertLeadsWith(1, WireType.VARINT, SubtitleInfo(index = 1).toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, SubtitleInfo(language = "en").toWriter().toByteArray())
        assertLeadsWith(3, WireType.LEN, SubtitleInfo(label = "English").toWriter().toByteArray())
        assertLeadsWith(4, WireType.LEN, SubtitleInfo(format = "srt").toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, SubtitleInfo(isDefault = true).toWriter().toByteArray())

        assertLeadsWith(1, WireType.LEN, TrackInfo(language = "en").toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, TrackInfo(codec = "aac").toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, TrackInfo(channels = 2).toWriter().toByteArray())
        assertLeadsWith(4, WireType.VARINT, TrackInfo(isDefault = true).toWriter().toByteArray())
    }

    @Test
    fun mediaAvailabilityAndGrantFieldTags() {
        assertLeadsWith(1, WireType.LEN, MediaAvailability(mediaId = "m").toWriter().toByteArray())
        assertLeadsWith(2, WireType.VARINT, MediaAvailability(online = true).toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, MediaAvailability(activeStreams = 1).toWriter().toByteArray())
        assertLeadsWith(4, WireType.VARINT, MediaAvailability(accepting = true).toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, MediaAvailability(batteryPct = 1).toWriter().toByteArray())
        assertLeadsWith(6, WireType.VARINT, MediaAvailability(thermal = ThermalState.CRITICAL.asWire()).toWriter().toByteArray())

        assertLeadsWith(1, WireType.LEN, Grant(mediaId = "m").toWriter().toByteArray())
        assertLeadsWith(2, WireType.VARINT, Grant(scope = GrantScope.GROUP.asWire()).toWriter().toByteArray())
        assertLeadsWith(3, WireType.LEN, Grant(deviceIds = listOf("d")).toWriter().toByteArray())
    }

    // ---- unknown arms ------------------------------------------------------------------

    @Test
    fun anUnknownArmRoundTripsByteForByte() {
        val payload = byteArrayOf(0x08, 0x2A, 0x12, 0x02, 0x61, 0x62)
        val envelope = Envelope(protocol = 1, msgId = "m", body = EnvelopeBody.Unknown(66, payload))
        val bytes = Codec.encode(envelope)

        val decoded = Codec.decode(bytes)
        val body = decoded.body
        assertTrue(body is EnvelopeBody.Unknown, "tag 66 must not decode as an implemented arm")
        assertEquals(66, body.tag)
        assertContentEquals(payload, body.bytes)
        assertContentEquals(bytes, Codec.encode(decoded))
    }

    @Test
    fun tagSixtySixIsAnUnknownArmAndTagSeventyIsANotice() {
        val unknownArm = Writer().apply {
            putTag(1, WireType.VARINT); putVarint(1)
            putTag(66, WireType.LEN); putVarint(3); putRaw(byteArrayOf(0x08, 0x01, 0x00))
        }.toByteArray()
        assertContentEquals(byteArrayOf(0x92.toByte(), 0x04), unknownArm.copyOfRange(2, 4), "66 << 3 | 2")

        val decoded = Codec.decode(unknownArm).body
        assertTrue(decoded is EnvelopeBody.Unknown)
        assertEquals(66, decoded.tag)

        val notice = Writer().apply {
            putTag(1, WireType.VARINT); putVarint(1)
            putTag(70, WireType.LEN); putVarint(2); putRaw(byteArrayOf(0x08, 0x0A))
        }.toByteArray()
        val noticeBody = Codec.decode(notice).body
        assertTrue(noticeBody is EnvelopeBody.Notice)
        assertEquals(NoticeCode.STREAM_LIMIT, noticeBody.notice.value)
    }

    @Test
    fun everyUnimplementedRangeStaysUnknown() {
        val tags = intArrayOf(
            16, 17, 18, 19,
            27, 28, 29,
            36, 37, 38, 39,
            43, 44, 45, 46, 47, 48, 49,
            66, 67, 68, 69,
            71, 80, 90, 99,
        )
        for (tag in tags) {
            val payload = byteArrayOf(tag.toByte(), 0x01)
            val envelope = Envelope(protocol = 1, msgId = "m", body = EnvelopeBody.Unknown(tag, payload))
            val bytes = Codec.encode(envelope)
            val body = Codec.decode(bytes).body
            assertTrue(body is EnvelopeBody.Unknown, "tag $tag should stay unknown")
            assertEquals(tag, body.tag)
            assertContentEquals(payload, body.bytes, "payload of tag $tag")
            assertContentEquals(bytes, Codec.encode(Envelope(protocol = 1, msgId = "m", body = body)))
        }
    }

    @Test
    fun unknownArmsAndBodylessFramesAreDistinguishable() {
        val absent = Codec.decode(Codec.encode(Envelope(protocol = 1, body = EnvelopeBody.Absent)))
        assertEquals(EnvelopeBody.Absent, absent.body)

        val unknown = Codec.decode(
            Codec.encode(Envelope(protocol = 1, body = EnvelopeBody.Unknown(66, ByteArray(0)))),
        )
        assertEquals(EnvelopeBody.Unknown(66, ByteArray(0)), unknown.body)
    }

    // ---- enums -------------------------------------------------------------------------

    @Test
    fun anUnknownEnumValueDecodesToUnspecifiedAndReEncodesUnchanged() {
        val payload = Writer().apply { uint32(1, 99) }.toByteArray()
        val bye = EnvelopeBody.Bye.read(Reader(payload))
        assertEquals(ReasonCode.UNSPECIFIED, bye.reason.value, "R4: unknown is the zero member")
        assertEquals(99, bye.reason.raw, "the number itself is preserved")
        assertContentEquals(payload, bye.toWriter().toByteArray(), "re-encoding keeps the unknown value")
    }

    @Test
    fun everyEnumFieldKeepsAnUnknownWireValue() {
        val unknown = 4242

        val bye = EnvelopeBody.Bye(reason = WireEnum(ReasonCode.UNSPECIFIED, unknown))
        assertEquals(unknown, (roundTrip(bye) as EnvelopeBody.Bye).reason.raw)

        val telemetry = EnvelopeBody.Telemetry(thermal = WireEnum(ThermalState.UNSPECIFIED, unknown))
        assertEquals(ThermalState.UNSPECIFIED, (roundTrip(telemetry) as EnvelopeBody.Telemetry).thermal.value)
        assertEquals(unknown, (roundTrip(telemetry) as EnvelopeBody.Telemetry).thermal.raw)

        val notice = EnvelopeBody.Notice(
            notice = WireEnum(NoticeCode.NONE, unknown),
            actionHint = WireEnum(ActionHint.NONE, unknown),
        )
        val decodedNotice = roundTrip(notice) as EnvelopeBody.Notice
        assertEquals(unknown, decodedNotice.notice.raw)
        assertEquals(unknown, decodedNotice.actionHint.raw)

        val grant = EnvelopeBody.ShareGrant(scope = WireEnum(GrantScope.UNSPECIFIED, unknown))
        assertEquals(unknown, (roundTrip(grant) as EnvelopeBody.ShareGrant).scope.raw)

        val open = EnvelopeBody.StreamOpen(purpose = WireEnum(StreamPurpose.UNSPECIFIED, unknown))
        assertEquals(unknown, (roundTrip(open) as EnvelopeBody.StreamOpen).purpose.raw)
    }

    @Test
    fun catalogEntryEnumRoundTripInsideAPage() {
        val entry = CatalogEntry(
            mediaId = "m",
            kind = WireEnum(TitleKind.UNSPECIFIED, 77),
            titleSource = WireEnum(TitleSource.UNSPECIFIED, 78),
        )
        val page = roundTrip(EnvelopeBody.CatalogPage(entries = listOf(entry))) as EnvelopeBody.CatalogPage
        val decoded = page.entries.single()
        assertEquals(TitleKind.UNSPECIFIED, decoded.kind.value)
        assertEquals(77, decoded.kind.raw)
        assertEquals(78, decoded.titleSource.raw)
    }

    @Test
    fun availabilityEnumKeepsAnUnknownWireValue() {
        val decoded = roundTrip(
            EnvelopeBody.Availability(
                items = listOf(MediaAvailability(mediaId = "m", thermal = WireEnum(ThermalState.UNSPECIFIED, 31))),
            ),
        ) as EnvelopeBody.Availability
        assertEquals(31, decoded.items.single().thermal.raw)
    }

    // ---- forward compatibility inside a message ----------------------------------------

    @Test
    fun anUnknownFieldInsideAKnownMessageIsSkipped() {
        val payload = Writer().apply {
            putTag(99, WireType.LEN); putVarint(2); putRaw(byteArrayOf(0x01, 0x02))
            string(2, "x")
        }.toByteArray()
        val bye = EnvelopeBody.Bye.read(Reader(payload))
        assertEquals("x", bye.detail, "detail still decodes past an unknown field")
        assertEquals(ReasonCode.UNSPECIFIED, bye.reason.value)
    }

    @Test
    fun anUnknownEnvelopeFieldOutsideTheBodyWindowIsSkipped() {
        val bytes = Writer().apply {
            putTag(1, WireType.VARINT); putVarint(1)
            putTag(5, WireType.LEN); putVarint(2); putRaw(byteArrayOf(0x00, 0x00))
            putTag(7, WireType.VARINT); putVarint(9)
            putTag(13, WireType.LEN); putVarint(2); putRaw(byteArrayOf(0x08, 0x05))
        }.toByteArray()
        val decoded = Codec.decode(bytes)
        assertEquals(1, decoded.protocol)
        assertEquals(5L, (decoded.body as EnvelopeBody.Ping).t1Ns)
    }
}
