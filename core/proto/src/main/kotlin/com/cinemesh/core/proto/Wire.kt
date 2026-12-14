package com.cinemesh.core.proto

import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.ControlPolicy
import com.cinemesh.core.model.GrantScope
import com.cinemesh.core.model.MemberState
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.ThermalState
import com.cinemesh.core.model.TitleKind
import com.cinemesh.core.model.TitleSource

/**
 * Hand-written protobuf (proto3) wire format, because `core:proto` carries no protobuf runtime.
 *
 * The bytes produced here must be interchangeable with the `.proto` in appendix A of
 * `docs/02-control-protocol.md`: varint for int32/int64/uint32/uint64/sint32/sint64/bool/enum,
 * 32-bit little endian for float, length-delimited for string/bytes/message, and a tag of
 * `field_number << 3 | wire_type` in front of every field.
 *
 * Nothing here validates the *meaning* of a message. Parsing is total: any byte string either
 * decodes or raises [ProtoError], and nothing allocates from a length that the frame cannot
 * back.
 */

/** The four wire types proto3 can produce. Groups (3 and 4) and 6 and 7 are illegal. */
object WireType {
    const val VARINT = 0
    const val I64 = 1
    const val LEN = 2
    const val I32 = 5
}

/**
 * Why a byte string could not be read. Callers switch on this rather than on a message string,
 * so a transport can answer `Bye(PROTOCOL_ERROR)` with the same reason a log line shows.
 */
enum class ProtoErrorReason {
    /** The buffer ended inside a value. */
    TRUNCATED,

    /** A length prefix claims more bytes than the frame still holds. Rejected before allocating. */
    LENGTH_EXCEEDS_FRAME,

    /** Field number 0, which proto3 reserves and no encoder may emit. */
    FIELD_NUMBER_ZERO,

    /** A varint of more than ten bytes; no 64-bit value needs that many. */
    VARINT_TOO_LONG,

    /** Wire type 3, 4, 6 or 7: groups, or values that were never defined. */
    UNKNOWN_WIRE_TYPE,

    /** Tag bits above the largest field number, i.e. a tag no schema can produce. */
    MALFORMED_TAG,

    /** A known field arrived with a wire type its schema does not use. */
    FIELD_WIRE_TYPE_MISMATCH,

    /** The envelope carried no `protocol` field; contract section 3 requires it on every frame. */
    MISSING_PROTOCOL,
}

/** Raised for every malformed input. Never `OutOfMemoryError`, never an unbounded loop. */
class ProtoError(val reason: ProtoErrorReason, detail: String) :
    Exception("${reason.name}: $detail")

/** A decoded field tag: the field number and the wire type that followed it. */
data class Tag(val number: Int, val wireType: Int)

/**
 * An enum field as it travels: the member we understand plus the exact number the peer sent.
 *
 * Proto3 enums are open (contract rule R4), so an unrecognised number must map to the zero
 * member for logic *and* survive a round trip. [raw] is the number that [value] was derived
 * from, and encoding writes [raw] back, which is what makes forwarding a peer's message
 * lossless even when its schema is newer than ours.
 */
data class WireEnum<T>(val value: T, val raw: Int)

fun ReasonCode.asWire(): WireEnum<ReasonCode> = WireEnum(this, wire)

fun NoticeCode.asWire(): WireEnum<NoticeCode> = WireEnum(this, wire)

fun ActionHint.asWire(): WireEnum<ActionHint> = WireEnum(this, wire)

fun ThermalState.asWire(): WireEnum<ThermalState> = WireEnum(this, wire)

fun TitleKind.asWire(): WireEnum<TitleKind> = WireEnum(this, wire)

fun TitleSource.asWire(): WireEnum<TitleSource> = WireEnum(this, wire)

fun GrantScope.asWire(): WireEnum<GrantScope> = WireEnum(this, wire)

fun StreamPurpose.asWire(): WireEnum<StreamPurpose> = WireEnum(this, wire)

fun PairingMethod.asWire(): WireEnum<PairingMethod> = WireEnum(this, wire)

fun ControlPolicy.asWire(): WireEnum<ControlPolicy> = WireEnum(this, wire)

fun CommandAction.asWire(): WireEnum<CommandAction> = WireEnum(this, wire)

fun MemberState.asWire(): WireEnum<MemberState> = WireEnum(this, wire)

/**
 * Appends encoded fields to a growing buffer.
 *
 * The typed field writers (`uint32`, `string`, `float`, ...) follow proto3's rule that a field
 * holding its default value is not written at all, which is what keeps small frames small and
 * what makes an encoded message canonical. Repeated entries use [repeatedString] instead,
 * because an empty element in a list is data, not a default.
 */
class Writer(initialCapacity: Int = 64) {

    private var buffer = ByteArray(if (initialCapacity > 0) initialCapacity else 64)
    private var size = 0

    val length: Int get() = size

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    fun putByte(value: Int) {
        ensure(1)
        buffer[size++] = value.toByte()
    }

    fun putRaw(value: ByteArray) {
        ensure(value.size)
        value.copyInto(buffer, size)
        size += value.size
    }

    fun putTag(fieldNumber: Int, wireType: Int) {
        require(fieldNumber > 0) { "field number must be positive" }
        putVarint((fieldNumber.toLong() shl 3) or wireType.toLong())
    }

    /** Unsigned base-128 varint. A negative Long always takes ten bytes, as proto3 requires. */
    fun putVarint(value: Long) {
        var remaining = value
        while (true) {
            if (remaining and 0x7FL.inv().toLong() == 0L) {
                putByte(remaining.toInt())
                return
            }
            putByte(((remaining and 0x7F) or 0x80).toInt())
            remaining = remaining ushr 7
        }
    }

    fun putFixed32(value: Int) {
        putByte(value)
        putByte(value ushr 8)
        putByte(value ushr 16)
        putByte(value ushr 24)
    }

    fun uint32(field: Int, value: Int) {
        if (value == 0) return
        putTag(field, WireType.VARINT)
        putVarint(value.toLong() and 0xFFFF_FFFFL)
    }

    /** proto3 `int32`: a negative value is sign-extended and costs ten bytes. */
    fun int32(field: Int, value: Int) {
        if (value == 0) return
        putTag(field, WireType.VARINT)
        putVarint(value.toLong())
    }

    fun int64(field: Int, value: Long) {
        if (value == 0L) return
        putTag(field, WireType.VARINT)
        putVarint(value)
    }

    fun uint64(field: Int, value: Long) {
        if (value == 0L) return
        putTag(field, WireType.VARINT)
        putVarint(value)
    }

    fun sint32(field: Int, value: Int) {
        if (value == 0) return
        putTag(field, WireType.VARINT)
        putVarint(((value shl 1) xor (value shr 31)).toLong() and 0xFFFF_FFFFL)
    }

    fun sint64(field: Int, value: Long) {
        if (value == 0L) return
        putTag(field, WireType.VARINT)
        putVarint((value shl 1) xor (value shr 63))
    }

    fun bool(field: Int, value: Boolean) {
        if (!value) return
        putTag(field, WireType.VARINT)
        putByte(1)
    }

    /** proto3 treats `-0.0f` as the default value, so its sign bit does not survive the wire. */
    fun float(field: Int, value: Float) {
        if (value == 0F) return
        putTag(field, WireType.I32)
        putFixed32(value.toRawBits())
    }

    fun string(field: Int, value: String) {
        if (value.isEmpty()) return
        repeatedString(field, value)
    }

    /** One occurrence of a repeated string: always written, even when the element is empty. */
    fun repeatedString(field: Int, value: String) {
        val encoded = value.toByteArray(Charsets.UTF_8)
        putTag(field, WireType.LEN)
        putVarint(encoded.size.toLong())
        putRaw(encoded)
    }

    fun bytes(field: Int, value: ByteArray) {
        if (value.isEmpty()) return
        putTag(field, WireType.LEN)
        putVarint(value.size.toLong())
        putRaw(value)
    }

    /** A nested message is always written, so an empty body still decodes as "arm present". */
    fun message(field: Int, body: Writer) {
        putTag(field, WireType.LEN)
        putVarint(body.size.toLong())
        ensure(body.size)
        body.buffer.copyInto(buffer, size, 0, body.size)
        size += body.size
    }

    private fun ensure(extra: Int) {
        val needed = size + extra
        if (needed <= buffer.size) return
        var newSize = buffer.size * 2
        if (newSize < needed) newSize = needed
        buffer = buffer.copyOf(newSize)
    }
}

/**
 * Walks a frame field by field. Every read checks the remaining bytes first: a truncated value,
 * a length prefix that runs past the frame, a field number of zero, an illegal wire type and an
 * over-long varint each raise [ProtoError] with a reason, so a hostile or buggy peer can only
 * ever cost one frame.
 */
class Reader(
    private val buffer: ByteArray,
    private var position: Int = 0,
    private val limit: Int = buffer.size,
) {

    init {
        require(position >= 0 && limit <= buffer.size && position <= limit) {
            "reader window out of bounds"
        }
    }

    val remaining: Int get() = limit - position

    val hasMore: Boolean get() = position < limit

    fun readByte(): Int {
        if (position >= limit) throw ProtoError(ProtoErrorReason.TRUNCATED, "expected a byte at $position")
        return buffer[position++].toInt() and 0xFF
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        for (index in 0 until MAX_VARINT_BYTES) {
            val byte = readByte()
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
        throw ProtoError(ProtoErrorReason.VARINT_TOO_LONG, "varint longer than $MAX_VARINT_BYTES bytes")
    }

    fun readFixed32(): Int {
        if (remaining < 4) throw ProtoError(ProtoErrorReason.TRUNCATED, "expected 4 bytes, $remaining left")
        val value = (buffer[position].toInt() and 0xFF) or
            ((buffer[position + 1].toInt() and 0xFF) shl 8) or
            ((buffer[position + 2].toInt() and 0xFF) shl 16) or
            ((buffer[position + 3].toInt() and 0xFF) shl 24)
        position += 4
        return value
    }

    fun readTag(): Tag {
        val raw = readVarint()
        if (raw < 0 || raw > MAX_TAG) {
            throw ProtoError(ProtoErrorReason.MALFORMED_TAG, "tag value $raw")
        }
        val number = (raw ushr 3).toInt()
        if (number == 0) throw ProtoError(ProtoErrorReason.FIELD_NUMBER_ZERO, "tag $raw")
        val wireType = (raw and 0x7L).toInt()
        if (wireType != WireType.VARINT && wireType != WireType.I64 &&
            wireType != WireType.LEN && wireType != WireType.I32
        ) {
            throw ProtoError(ProtoErrorReason.UNKNOWN_WIRE_TYPE, "field $number has wire type $wireType")
        }
        return Tag(number, wireType)
    }

    fun readUint32(tag: Tag): Int {
        expect(tag, WireType.VARINT)
        return readVarint().toInt()
    }

    fun readInt32(tag: Tag): Int {
        expect(tag, WireType.VARINT)
        return readVarint().toInt()
    }

    fun readEnum(tag: Tag): Int {
        expect(tag, WireType.VARINT)
        return readVarint().toInt()
    }

    fun readInt64(tag: Tag): Long {
        expect(tag, WireType.VARINT)
        return readVarint()
    }

    fun readUint64(tag: Tag): Long {
        expect(tag, WireType.VARINT)
        return readVarint()
    }

    fun readSint32(tag: Tag): Int {
        expect(tag, WireType.VARINT)
        val zigzag = readVarint().toInt()
        return (zigzag ushr 1) xor -(zigzag and 1)
    }

    fun readSint64(tag: Tag): Long {
        expect(tag, WireType.VARINT)
        val zigzag = readVarint()
        return (zigzag ushr 1) xor -(zigzag and 1L)
    }

    fun readBool(tag: Tag): Boolean {
        expect(tag, WireType.VARINT)
        return readVarint() != 0L
    }

    fun readFloat(tag: Tag): Float {
        expect(tag, WireType.I32)
        return Float.fromBits(readFixed32())
    }

    fun readString(tag: Tag): String {
        expect(tag, WireType.LEN)
        val length = readLength()
        val value = String(buffer, position, length, Charsets.UTF_8)
        position += length
        return value
    }

    fun readBytes(tag: Tag): ByteArray {
        expect(tag, WireType.LEN)
        val length = readLength()
        val value = buffer.copyOfRange(position, position + length)
        position += length
        return value
    }

    /** Opens a length-delimited message as its own window over the same buffer. */
    fun readMessage(tag: Tag): Reader {
        expect(tag, WireType.LEN)
        val length = readLength()
        val sub = Reader(buffer, position, position + length)
        position += length
        return sub
    }

    /**
     * Consumes a field this build does not know, so a peer's newer message still parses
     * (contract rule R7). The bytes are dropped, not preserved: only whole unknown body arms
     * survive a round trip, through `EnvelopeBody.Unknown`.
     */
    fun skipUnknownField(tag: Tag) {
        when (tag.wireType) {
            WireType.VARINT -> readVarint()
            WireType.I64 -> skip(8, tag)
            WireType.LEN -> skip(readLength(), tag)
            WireType.I32 -> skip(4, tag)
            else -> throw ProtoError(ProtoErrorReason.UNKNOWN_WIRE_TYPE, "field ${tag.number}")
        }
    }

    private fun skip(count: Int, tag: Tag) {
        if (remaining < count) {
            throw ProtoError(ProtoErrorReason.TRUNCATED, "field ${tag.number} wants $count bytes, $remaining left")
        }
        position += count
    }

    private fun readLength(): Int {
        val declared = readVarint()
        if (declared < 0 || declared > remaining.toLong()) {
            throw ProtoError(
                ProtoErrorReason.LENGTH_EXCEEDS_FRAME,
                "declared length $declared, $remaining bytes left",
            )
        }
        return declared.toInt()
    }

    private fun expect(tag: Tag, wireType: Int) {
        if (tag.wireType != wireType) {
            throw ProtoError(
                ProtoErrorReason.FIELD_WIRE_TYPE_MISMATCH,
                "field ${tag.number} has wire type ${tag.wireType}, expected $wireType",
            )
        }
    }

    private companion object {
        const val MAX_VARINT_BYTES = 10
        const val MAX_FIELD_NUMBER = (1 shl 29) - 1
        val MAX_TAG = (MAX_FIELD_NUMBER.toLong() shl 3) or 0x7L
    }
}
