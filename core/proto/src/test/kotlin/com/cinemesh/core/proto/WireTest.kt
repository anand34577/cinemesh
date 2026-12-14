package com.cinemesh.core.proto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The primitives every future message depends on: one test per encoding rule, and one per way a
 * hostile peer can try to make the reader overrun, over-allocate or spin.
 */
class WireTest {

    // ---- varints -----------------------------------------------------------------------

    @Test
    fun varintRoundTripsEverySize() {
        val values = longArrayOf(
            0L, 1L, 127L, 128L, 300L, 16_383L, 16_384L,
            Int.MAX_VALUE.toLong(), Long.MAX_VALUE, -1L, -2L, Long.MIN_VALUE,
        )
        for (value in values) {
            val bytes = Writer().apply { putVarint(value) }.toByteArray()
            val decoded = Reader(bytes).readVarint()
            assertEquals(value, decoded, "varint round trip for $value")
        }
    }

    @Test
    fun negativeLongTakesTenBytes() {
        val bytes = Writer().apply { putVarint(-1L) }.toByteArray()
        assertEquals(10, bytes.size, "a negative int64 is sign-extended to ten varint bytes")
    }

    @Test
    fun varintOfOneHundredTwentyEightIsTwoBytes() {
        val bytes = Writer().apply { putVarint(128L) }.toByteArray()
        assertContentEquals(byteArrayOf(0x80.toByte(), 0x01), bytes)
    }

    @Test
    fun truncatedVarintThrows() {
        val error = assertFailsWith<ProtoError> { Reader(byteArrayOf(0x80.toByte())).readVarint() }
        assertEquals(ProtoErrorReason.TRUNCATED, error.reason)
    }

    @Test
    fun varintLongerThanTenBytesThrows() {
        val bytes = ByteArray(11) { 0xFF.toByte() }
        val error = assertFailsWith<ProtoError> { Reader(bytes).readVarint() }
        assertEquals(ProtoErrorReason.VARINT_TOO_LONG, error.reason)
    }

    @Test
    fun emptyReaderHasNothing() {
        val reader = Reader(ByteArray(0))
        assertTrue(!reader.hasMore)
        assertEquals(0, reader.remaining)
        assertEquals(ProtoErrorReason.TRUNCATED, assertFailsWith<ProtoError> { reader.readVarint() }.reason)
    }

    // ---- zigzag ------------------------------------------------------------------------

    @Test
    fun sint32RoundTripsIncludingTheExtremes() {
        val values = intArrayOf(0, 1, -1, 2, -2, 63, -64, Int.MAX_VALUE, Int.MIN_VALUE)
        for (value in values) {
            val bytes = Writer().apply { sint32(1, value) }.toByteArray()
            if (value == 0) {
                assertEquals(0, bytes.size, "proto3 omits a zero sint32")
                continue
            }
            val reader = Reader(bytes)
            assertEquals(value, reader.readSint32(reader.readTag()), "sint32 round trip for $value")
        }
    }

    @Test
    fun sint64RoundTripsIncludingTheExtremes() {
        val values = longArrayOf(0L, 1L, -1L, 1234L, -1234L, Long.MAX_VALUE, Long.MIN_VALUE)
        for (value in values) {
            val bytes = Writer().apply { sint64(4, value) }.toByteArray()
            if (value == 0L) {
                assertEquals(0, bytes.size, "proto3 omits a zero sint64")
                continue
            }
            val reader = Reader(bytes)
            assertEquals(value, reader.readSint64(reader.readTag()), "sint64 round trip for $value")
        }
    }

    @Test
    fun sint32MinValueIsFiveBytes() {
        val bytes = Writer().apply { sint32(1, Int.MIN_VALUE) }.toByteArray()
        assertContentEquals(
            byteArrayOf(0x08, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F),
            bytes,
        )
    }

    @Test
    fun negativeInt32IsSignExtendedToTenBytes() {
        val bytes = Writer().apply { int32(1, -1) }.toByteArray()
        assertEquals(1 + 10, bytes.size, "proto3 int32 sign-extends a negative value")
        val reader = Reader(bytes)
        assertEquals(-1, reader.readInt32(reader.readTag()))
    }

    @Test
    fun uint32CarriesTheFullUnsignedRange() {
        val bytes = Writer().apply { uint32(1, -1) }.toByteArray()
        assertEquals(1 + 5, bytes.size)
        val reader = Reader(bytes)
        assertEquals(-1, reader.readUint32(reader.readTag()), "0xFFFFFFFF survives as Int bits")
    }

    // ---- fixed width, strings, bytes ---------------------------------------------------

    @Test
    fun floatRoundTrips() {
        for (value in floatArrayOf(1.0f, -1.5f, 0.03f, 1e30f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val bytes = Writer().apply { float(6, value) }.toByteArray()
            val reader = Reader(bytes)
            val decoded = reader.readFloat(reader.readTag())
            if (value.isNaN()) {
                assertTrue(decoded.isNaN(), "NaN survives")
            } else {
                assertEquals(value, decoded, "float round trip for $value")
            }
        }
    }

    @Test
    fun floatIsFourLittleEndianBytes() {
        val bytes = Writer().apply { float(6, 1.0f) }.toByteArray()
        assertContentEquals(
            byteArrayOf(0x35, 0x00, 0x00, 0x80.toByte(), 0x3F),
            bytes,
            "tag (6<<3)|5 then 0x3F800000 little endian",
        )
    }

    @Test
    fun zeroFloatIsOmitted() {
        assertEquals(0, Writer().apply { float(6, 0f) }.toByteArray().size)
        assertEquals(0, Writer().apply { float(6, -0f) }.toByteArray().size)
    }

    @Test
    fun truncatedFixed32Throws() {
        val bytes = Writer().apply { putTag(6, WireType.I32) }.toByteArray() + byteArrayOf(0, 0)
        val reader = Reader(bytes)
        val tag = reader.readTag()
        assertEquals(ProtoErrorReason.TRUNCATED, assertFailsWith<ProtoError> { reader.readFloat(tag) }.reason)
    }

    @Test
    fun stringRoundTripsUtf8() {
        val text = "épisode ☃ 12"
        val bytes = Writer().apply { string(2, text) }.toByteArray()
        val reader = Reader(bytes)
        assertEquals(text, reader.readString(reader.readTag()))
    }

    @Test
    fun emptyStringIsOmittedButARepeatedEntryIsNot() {
        assertEquals(0, Writer().apply { string(2, "") }.toByteArray().size)
        val repeated = Writer().apply { repeatedString(2, "") }.toByteArray()
        assertContentEquals(byteArrayOf(0x12, 0x00), repeated)

        val reader = Reader(repeated)
        assertEquals("", reader.readString(reader.readTag()))
    }

    @Test
    fun bytesRoundTrip() {
        val value = ByteArray(300) { (it and 0xFF).toByte() }
        val bytes = Writer().apply { bytes(8, value) }.toByteArray()
        val reader = Reader(bytes)
        assertContentEquals(value, reader.readBytes(reader.readTag()))
    }

    @Test
    fun nestedMessageRoundTrips() {
        val inner = Writer().apply { uint32(1, 7) }
        val bytes = Writer().apply { message(6, inner) }.toByteArray()
        val reader = Reader(bytes)
        val sub = reader.readMessage(reader.readTag())
        val subTag = sub.readTag()
        assertEquals(7, sub.readUint32(subTag))
        assertTrue(!sub.hasMore)
        assertTrue(!reader.hasMore)
    }

    @Test
    fun anEmptyNestedMessageStillAppearsOnTheWire() {
        val bytes = Writer().apply { message(6, Writer()) }.toByteArray()
        assertContentEquals(byteArrayOf(0x32, 0x00), bytes)
    }

    // ---- malformed input ---------------------------------------------------------------

    @Test
    fun fieldNumberZeroThrows() {
        val error = assertFailsWith<ProtoError> { Reader(byteArrayOf(0x00)).readTag() }
        assertEquals(ProtoErrorReason.FIELD_NUMBER_ZERO, error.reason)
    }

    @Test
    fun lengthBeyondTheFrameThrowsBeforeAllocating() {
        val reader = Reader(byteArrayOf(0x0A, 0x05, 0x01))
        val tag = reader.readTag()
        val error = assertFailsWith<ProtoError> { reader.readBytes(tag) }
        assertEquals(ProtoErrorReason.LENGTH_EXCEEDS_FRAME, error.reason)
    }

    @Test
    fun anAbsurdLengthThrowsInsteadOfAllocating() {
        val bytes = Writer().apply {
            putTag(1, WireType.LEN)
            putVarint(0xFFFF_FFFFL)
        }.toByteArray()
        val reader = Reader(bytes)
        val tag = reader.readTag()
        assertEquals(
            ProtoErrorReason.LENGTH_EXCEEDS_FRAME,
            assertFailsWith<ProtoError> { reader.readString(tag) }.reason,
        )
    }

    @Test
    fun groupWireTypesThrow() {
        for (wireType in intArrayOf(3, 4, 6, 7)) {
            val bytes = Writer().apply { putTag(1, wireType) }.toByteArray()
            val error = assertFailsWith<ProtoError> { Reader(bytes).readTag() }
            assertEquals(ProtoErrorReason.UNKNOWN_WIRE_TYPE, error.reason, "wire type $wireType")
        }
    }

    @Test
    fun tagAboveTheFieldNumberLimitThrows() {
        val bytes = Writer().apply { putVarint(Long.MAX_VALUE) }.toByteArray()
        assertEquals(ProtoErrorReason.MALFORMED_TAG, assertFailsWith<ProtoError> { Reader(bytes).readTag() }.reason)
    }

    @Test
    fun raggedTagBitesThrow() {
        val negative = Writer().apply { putVarint(-1L) }.toByteArray()
        assertEquals(ProtoErrorReason.MALFORMED_TAG, assertFailsWith<ProtoError> { Reader(negative).readTag() }.reason)
    }

    @Test
    fun aKnownFieldWithTheWrongWireTypeThrows() {
        val bytes = Writer().apply { putTag(1, WireType.LEN) }.toByteArray() + byteArrayOf(0x00)
        val reader = Reader(bytes)
        val tag = reader.readTag()
        assertEquals(
            ProtoErrorReason.FIELD_WIRE_TYPE_MISMATCH,
            assertFailsWith<ProtoError> { reader.readUint32(tag) }.reason,
        )
    }

    // ---- forward compatibility ---------------------------------------------------------

    @Test
    fun skipUnknownFieldHandlesEveryWireType() {
        val cases = listOf(
            Writer().apply { putTag(1, WireType.VARINT); putVarint(999_999L) },
            Writer().apply { putTag(2, WireType.I64); putByte(0); putByte(0); putByte(0); putByte(0); putByte(0); putByte(0); putByte(0); putByte(0) },
            Writer().apply { putTag(3, WireType.LEN); putVarint(3); putRaw(byteArrayOf(1, 2, 3)) },
            Writer().apply { putTag(4, WireType.I32); putFixed32(42) },
        )
        for (writer in cases) {
            val bytes = writer.toByteArray()
            val reader = Reader(bytes)
            reader.skipUnknownField(reader.readTag())
            assertTrue(!reader.hasMore, "skipped exactly one field")
        }
    }

    @Test
    fun skipUnknownFieldPastTheEndThrows() {
        val bytes = Writer().apply { putTag(2, WireType.I64); putByte(0) }.toByteArray()
        val reader = Reader(bytes)
        val tag = reader.readTag()
        assertEquals(ProtoErrorReason.TRUNCATED, assertFailsWith<ProtoError> { reader.skipUnknownField(tag) }.reason)
    }

    @Test
    fun skipUnknownFieldWithALengthBeyondTheFrameThrows() {
        val reader = Reader(byteArrayOf(0x1A, 0x7F))
        val tag = reader.readTag()
        assertEquals(
            ProtoErrorReason.LENGTH_EXCEEDS_FRAME,
            assertFailsWith<ProtoError> { reader.skipUnknownField(tag) }.reason,
        )
    }

    // ---- tags --------------------------------------------------------------------------

    @Test
    fun tagIsTheFieldNumberShiftedLeftThreeAndOredWithTheWireType() {
        for (field in intArrayOf(1, 2, 15, 16, 99, 1000)) {
            for (wireType in intArrayOf(WireType.VARINT, WireType.I64, WireType.LEN, WireType.I32)) {
                val bytes = Writer().apply { putTag(field, wireType) }.toByteArray()
                val tag = Reader(bytes).readTag()
                assertEquals(field, tag.number)
                assertEquals(wireType, tag.wireType)
            }
        }
    }

    @Test
    fun tagBytesForTheFirstFieldsAreTheContractOnes() {
        assertContentEquals(byteArrayOf(0x08), Writer().apply { putTag(1, WireType.VARINT) }.toByteArray())
        assertContentEquals(byteArrayOf(0x12), Writer().apply { putTag(2, WireType.LEN) }.toByteArray())
        assertContentEquals(byteArrayOf(0x20), Writer().apply { putTag(4, WireType.VARINT) }.toByteArray())
        assertContentEquals(
            byteArrayOf(0x80.toByte(), 0x01),
            Writer().apply { putTag(16, WireType.VARINT) }.toByteArray(),
        )
    }

    @Test
    fun aPositiveFieldNumberIsRequired() {
        assertFailsWith<IllegalArgumentException> { Writer().putTag(0, WireType.VARINT) }
    }
}
