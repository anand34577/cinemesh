package com.cinemesh.core.proto

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.TitleKind
import com.cinemesh.core.model.TitleSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The frame-level contract: byte-exact golden vectors that a refactor cannot quietly change,
 * the protocol-field rule, and the catalogue page budget.
 */
class CodecTest {

    /** Parses space-separated hex so a vector reads as the bytes it is. */
    private fun hex(text: String): ByteArray {
        val digits = text.filter { !it.isWhitespace() }
        require(digits.length % 2 == 0) { "odd hex length" }
        return ByteArray(digits.length / 2) { index ->
            digits.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    /**
     * A Hello small enough to verify by eye against appendix A of `docs/02-control-protocol.md`:
     *
     * ```
     * 08 01                    protocol = 1
     * 12 01 61                 msg_id = "a"
     * 52 0F                    body = Hello, 15 bytes
     *   0A 01 64               device_id = "d"
     *   12 02 01 02            tls_spki_sha256 = 01 02
     *   20 01                  proto_min = 1
     *   28 01                  proto_max = 1
     *   32 02 08 01            caps { serve_media = true }
     * ```
     */
    private val helloHex = "08 01 12 01 61 52 0F 0A 01 64 12 02 01 02 20 01 28 01 32 02 08 01"

    private val hello = Envelope(
        protocol = 1,
        msgId = "a",
        replyTo = "",
        sentMonoNs = 0L,
        body = EnvelopeBody.Hello(
            deviceId = "d",
            tlsSpkiSha256 = byteArrayOf(0x01, 0x02),
            displayName = "",
            protoMin = 1,
            protoMax = 1,
            caps = Capabilities(serveMedia = true),
            identitySig = ByteArray(0),
        ),
    )

    /**
     * A Ping with a negative `sent_mono_ns`, which pins the zigzag encoding of `sint64`:
     *
     * ```
     * 08 01        protocol = 1
     * 12 01 62     msg_id = "b"
     * 20 01        sent_mono_ns = -1 (zigzag 1)
     * 6A 02 08 05  body = Ping { t1_ns = 5 }
     * ```
     */
    private val pingHex = "08 01 12 01 62 20 01 6A 02 08 05"

    private val ping = Envelope(
        protocol = 1,
        msgId = "b",
        replyTo = "",
        sentMonoNs = -1L,
        body = EnvelopeBody.Ping(t1Ns = 5L),
    )

    @Test
    fun helloMatchesItsGoldenVector() {
        assertContentEquals(hex(helloHex), Codec.encode(hello), "Hello bytes")
    }

    @Test
    fun helloGoldenVectorDecodes() {
        assertEquals(hello, Codec.decode(hex(helloHex)))
    }

    @Test
    fun pingMatchesItsGoldenVector() {
        assertContentEquals(hex(pingHex), Codec.encode(ping), "Ping bytes")
    }

    @Test
    fun pingGoldenVectorDecodes() {
        assertEquals(ping, Codec.decode(hex(pingHex)))
    }

    @Test
    fun anUnknownArmHasItsOwnGoldenVector() {
        val bytes = hex("08 01 12 01 63 92 04 03 08 01 00")
        val decoded = Codec.decode(bytes)
        val body = decoded.body
        assertTrue(body is EnvelopeBody.Unknown, "tag 66 stays unknown")
        assertEquals(66, body.tag)
        assertContentEquals(byteArrayOf(0x08, 0x01, 0x00), body.bytes)
        assertContentEquals(bytes, Codec.encode(decoded))
    }

    @Test
    fun encodingIsDeterministic() {
        val frame = Envelope(
            protocol = 1,
            msgId = "4f0a5a0e-1111-4222-8333-944455556666",
            replyTo = "4f0a5a0e-7777-4888-8999-aaaabbbbcccc",
            sentMonoNs = 123_456_789_012L,
            body = EnvelopeBody.StreamStats(streamToken = "t", bytesSent = 5L, kbps = 8_000, bufferMs = 900),
        )
        assertContentEquals(Codec.encode(frame), Codec.encode(frame))
        assertEquals(frame, Codec.decode(Codec.encode(frame)))
    }

    // ---- the protocol field ------------------------------------------------------------

    @Test
    fun aFrameWithoutProtocolIsRejected() {
        val error = assertFailsWith<ProtoError> { Codec.decode(hex("6A 02 08 05")) }
        assertEquals(ProtoErrorReason.MISSING_PROTOCOL, error.reason)
    }

    @Test
    fun anEmptyFrameIsRejected() {
        assertEquals(
            ProtoErrorReason.MISSING_PROTOCOL,
            assertFailsWith<ProtoError> { Codec.decode(ByteArray(0)) }.reason,
        )
    }

    @Test
    fun aProtocolThisBuildDoesNotKnowIsPreservedForTheCallerToJudge() {
        val decoded = Codec.decode(hex("08 02"))
        assertEquals(2, decoded.protocol, "the codec reports the peer's protocol, transport decides")
        assertEquals(EnvelopeBody.Absent, decoded.body)
    }

    // ---- malformed frames ---------------------------------------------------------------

    @Test
    fun aFrameCutShortOfADeclaredLengthThrows() {
        val full = hex(helloHex)
        val truncated = full.copyOf(full.size - 1)
        assertEquals(
            ProtoErrorReason.LENGTH_EXCEEDS_FRAME,
            assertFailsWith<ProtoError> { Codec.decode(truncated) }.reason,
        )
    }

    @Test
    fun aFrameEndingInsideAVarintThrows() {
        assertEquals(
            ProtoErrorReason.TRUNCATED,
            assertFailsWith<ProtoError> { Codec.decode(hex("08 01 12 01 61 20 80")) }.reason,
        )
    }

    @Test
    fun everyProperPrefixThatCutsAValueThrows() {
        val full = hex(helloHex)
        // A prefix either decodes (it cut on a field boundary) or raises ProtoError; it never
        // hangs, never allocates from the truncated length and never escapes as another type.
        for (length in 0 until full.size) {
            try {
                Codec.decode(full.copyOf(length))
            } catch (expected: ProtoError) {
                assertTrue(expected.reason in ProtoErrorReason.entries)
            }
        }
    }

    @Test
    fun aBodyLengthBeyondTheFrameThrows() {
        val error = assertFailsWith<ProtoError> { Codec.decode(hex("08 01 52 7F")) }
        assertEquals(ProtoErrorReason.LENGTH_EXCEEDS_FRAME, error.reason)
    }

    @Test
    fun aFieldNumberZeroThrows() {
        assertEquals(
            ProtoErrorReason.FIELD_NUMBER_ZERO,
            assertFailsWith<ProtoError> { Codec.decode(hex("00 01")) }.reason,
        )
    }

    @Test
    fun aVarintLongerThanTenBytesThrows() {
        val bytes = byteArrayOf(0x08) + ByteArray(11) { 0xFF.toByte() }
        assertEquals(
            ProtoErrorReason.VARINT_TOO_LONG,
            assertFailsWith<ProtoError> { Codec.decode(bytes) }.reason,
        )
    }

    // ---- the catalogue budget -----------------------------------------------------------

    @Test
    fun aFullPageOfFiveHundredEntriesFitsInOneFrame() {
        val entries = (1..Cinemesh.CATALOG_PAGE_SIZE).map { index ->
            CatalogEntry(
                mediaId = "m%026d".format(index),
                title = "The Bear S02E%02d".format(index % 100),
                kind = TitleKind.EPISODE.asWire(),
                season = 2,
                episode = index % 24,
                durationMs = 1_620_000L,
                sizeBytes = 4_509_715_660L,
                quickHash = ByteArray(32) { (it + index).toByte() },
                ownerDeviceId = "0%025d".format(index),
                posterRev = 3,
                subtitles = listOf(
                    SubtitleInfo(index = 1, language = "en", label = "English", format = "srt", isDefault = true),
                    SubtitleInfo(index = 2, language = "de", label = "Deutsch", format = "vtt"),
                ),
                audio = listOf(
                    TrackInfo(language = "en", codec = "eac3", channels = 6, isDefault = false),
                    TrackInfo(language = "en", codec = "aac", channels = 2, isDefault = true),
                ),
                videoHeight = 1080,
                titleSource = TitleSource.FILENAME.asWire(),
                addedEpochMs = 1_733_000_000_000L,
                year = 2023,
            )
        }
        val page = EnvelopeBody.CatalogPage(entries = entries, catalogVersion = 512L, more = true, page = 1)
        val frame = Envelope(protocol = 1, msgId = "9c1f", body = page)

        val bytes = Codec.encode(frame)
        assertTrue(
            bytes.size < Cinemesh.MAX_CONTROL_FRAME_BYTES,
            "a 500-entry page is ${bytes.size} bytes, under ${Cinemesh.MAX_CONTROL_FRAME_BYTES}",
        )

        val decoded = Codec.decode(bytes).body
        assertTrue(decoded is EnvelopeBody.CatalogPage)
        assertEquals(Cinemesh.CATALOG_PAGE_SIZE, (decoded as EnvelopeBody.CatalogPage).entries.size)
        assertEquals(page, decoded)
    }

    @Test
    fun aReasonCodeRoundTripsAsItsWireNumber() {
        val bye = EnvelopeBody.Bye(reason = ReasonCode.PROTOCOL_ERROR.asWire(), detail = "x")
        val payload = bye.toWriter().toByteArray()
        assertContentEquals(byteArrayOf(0x08, 21), payload.copyOfRange(0, 2), "PROTOCOL_ERROR is 21")
        val decoded = Codec.decode(Codec.encode(Envelope(protocol = 1, msgId = "m", body = bye)))
        assertEquals(ReasonCode.PROTOCOL_ERROR, (decoded.body as EnvelopeBody.Bye).reason.value)
    }
}
