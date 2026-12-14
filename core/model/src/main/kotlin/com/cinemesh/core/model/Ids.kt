package com.cinemesh.core.model

import java.io.ByteArrayOutputStream

/**
 * Crockford base32, per the contract: lowercase, no padding, aliases accepted on decode.
 *
 * 16 bytes encode to 26 characters, 8 bytes to 13. See
 * `docs/reference/identifiers-and-contract.md` section 1.
 */
object CrockfordBase32 {

    const val ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz"

    private val DECODE: IntArray = IntArray(128) { -1 }.apply {
        ALPHABET.forEachIndexed { i, c -> this[c.code] = i }
        ALPHABET.uppercase().forEachIndexed { i, c -> this[c.code] = i }
        // Crockford's human-friendly aliases: i and l read as 1, o reads as 0.
        this['i'.code] = 1
        this['I'.code] = 1
        this['l'.code] = 1
        this['L'.code] = 1
        this['o'.code] = 0
        this['O'.code] = 0
    }

    fun encode(bytes: ByteArray): String {
        require(bytes.isNotEmpty()) { "cannot encode an empty array" }
        val out = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(ALPHABET[(buffer shr bits) and 0x1F])
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) {
            out.append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
        }
        return out.toString()
    }

    fun decode(text: String): ByteArray {
        require(text.isNotEmpty()) { "cannot decode an empty string" }
        val out = ByteArrayOutputStream(text.length * 5 / 8 + 1)
        var buffer = 0
        var bits = 0
        for ((index, char) in text.withIndex()) {
            val value = if (char.code < 128) DECODE[char.code] else -1
            require(value >= 0) { "invalid base32 character '$char' at index $index" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        require(bits == 0 || buffer == 0) { "'$text' has non-zero padding bits" }
        return out.toByteArray()
    }
}

private fun bytesToHex(bytes: ByteArray): String =
    bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/**
 * A stable 128-bit identifier for one installation, derived from the identity key
 * (`SHA-256` of the uncompressed P-256 point, truncated). Never a name, never an address.
 */
@JvmInline
value class DeviceId(val value: String) {
    init {
        require(value.length == LENGTH) { "deviceId must be $LENGTH characters, was '${value}'" }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 26

        fun of(bytes: ByteArray): DeviceId {
            require(bytes.size == 16) { "a deviceId derives from 16 bytes, received ${bytes.size}" }
            return DeviceId(CrockfordBase32.encode(bytes))
        }

        fun parse(text: String): DeviceId = DeviceId(text.trim().lowercase())
    }
}

/** The only handle on a file that ever leaves its owning device (contract `R1`). */
@JvmInline
value class MediaId(val value: String) {
    init {
        require(value.length == LENGTH) { "mediaId must be $LENGTH characters, was '${value}'" }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 26

        fun of(bytes: ByteArray): MediaId {
            require(bytes.size == 16) { "a mediaId derives from 16 bytes, received ${bytes.size}" }
            return MediaId(CrockfordBase32.encode(bytes))
        }

        fun parse(text: String): MediaId = MediaId(text.trim().lowercase())
    }
}

@JvmInline
value class RoomId(val value: String) {
    init {
        require(value.length == LENGTH) { "roomId must be $LENGTH characters, was '${value}'" }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 13

        fun of(bytes: ByteArray): RoomId {
            require(bytes.size == 8) { "a roomId derives from 8 bytes, received ${bytes.size}" }
            return RoomId(CrockfordBase32.encode(bytes))
        }

        fun parse(text: String): RoomId = RoomId(text.trim().lowercase())
    }
}

@JvmInline
value class GroupId(val value: String) {
    init {
        require(value.length == LENGTH) { "groupId must be $LENGTH characters, was '${value}'" }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 13

        fun of(bytes: ByteArray): GroupId {
            require(bytes.size == 8) { "a groupId derives from 8 bytes, received ${bytes.size}" }
            return GroupId(CrockfordBase32.encode(bytes))
        }

        fun parse(text: String): GroupId = GroupId(text.trim().lowercase())
    }
}

@JvmInline
value class JoinSecretId(val value: String) {
    init {
        require(value.isEmpty() || value.length == LENGTH) {
            "joinSecretId is empty (code mode) or $LENGTH characters, was '${value}'"
        }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 13

        /** An empty id means the joiner is using the six-digit code path (contract 10.1). */
        val CODE_MODE: JoinSecretId = JoinSecretId("")

        fun of(bytes: ByteArray): JoinSecretId {
            require(bytes.size == 8) { "a joinSecretId derives from 8 bytes, received ${bytes.size}" }
            return JoinSecretId(CrockfordBase32.encode(bytes))
        }
    }
}

@JvmInline
value class RelayId(val value: String) {
    init {
        require(value.length == LENGTH) { "relayId must be $LENGTH characters, was '${value}'" }
    }

    override fun toString(): String = value

    companion object {
        const val LENGTH = 13

        fun of(bytes: ByteArray): RelayId {
            require(bytes.size == 8) { "a relayId derives from 8 bytes, received ${bytes.size}" }
            return RelayId(CrockfordBase32.encode(bytes))
        }
    }
}

/** A 32-byte stream token, base64url without padding (contract section 1). */
@JvmInline
value class StreamToken(val value: String) {
    init {
        require(value.isNotBlank()) { "a stream token cannot be blank" }
    }

    override fun toString(): String = value
}

/** Hex helpers kept here so no module has to invent its own spelling of a hash. */
fun ByteArray.toLowerHex(): String = bytesToHex(this)
