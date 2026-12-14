package com.cinemesh.core.crypto

import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.toLowerHex
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The JVM identity key: P-256 point encoding, the derived `deviceId`, and the signatures the
 * transcripts are signed with.
 */
class IdentityKeysTest {

    @Test
    fun publicKeyIsTheUncompressedPoint() {
        val key = JvmIdentityKey.generate()
        val point = key.publicKeyEncoded

        assertEquals(65, point.size)
        assertEquals(0x04.toByte(), point[0], "an uncompressed point starts with 0x04")
        // Both 32-byte coordinates must be present, so no coordinate lost its leading zeros.
        assertTrue(point.copyOfRange(1, 33).any { it != 0.toByte() })
        assertTrue(point.copyOfRange(33, 65).any { it != 0.toByte() })
    }

    @Test
    fun deviceIdIs26CharactersAndDerivedFromTheHashedPoint() {
        val key = JvmIdentityKey.generate()
        val deviceId = key.deviceId

        assertEquals(DeviceId.LENGTH, deviceId.value.length)
        assertEquals(26, deviceId.value.length)
        assertTrue(
            deviceId.value.all { it in "0123456789abcdefghjkmnpqrstuvwxyz" },
            "deviceId '${deviceId}' is not Crockford base32",
        )

        // The derivation is SHA-256 of the 65-byte point, truncated to 16 bytes (contract 1).
        val expected = DeviceId.of(
            MessageDigest.getInstance("SHA-256").digest(key.publicKeyEncoded).copyOf(16),
        )
        assertEquals(expected, deviceId)
    }

    @Test
    fun deviceIdIsStableForTheSameKey() {
        val key = JvmIdentityKey.generate()
        assertEquals(key.deviceId, key.deviceId)
        assertEquals(key.publicKeyEncoded.toLowerHex(), key.publicKeyEncoded.toLowerHex())
    }

    @Test
    fun twoGeneratedKeysDiffer() {
        val first = JvmIdentityKey.generate()
        val second = JvmIdentityKey.generate()

        assertNotEquals(first.publicKeyEncoded.toLowerHex(), second.publicKeyEncoded.toLowerHex())
        assertNotEquals(first.deviceId, second.deviceId)
    }

    @Test
    fun signAndVerifyRoundTrip() {
        val key = JvmIdentityKey.generate()
        val message = "CM-HELLO".toByteArray(Charsets.US_ASCII) + ByteArray(26) { it.toByte() }

        val signature = key.sign(message)

        assertEquals(0x30.toByte(), signature[0], "a DER signature starts with a SEQUENCE tag")
        assertTrue(key.verify(message, signature))
        assertTrue(key.verify(message.copyOf()))
    }

    @Test
    fun tamperedMessageFailsVerification() {
        val key = JvmIdentityKey.generate()
        val message = "CM-JOIN".toByteArray(Charsets.US_ASCII) + ByteArray(32) { it.toByte() }
        val signature = key.sign(message)

        val tamperedMessage = message.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertFalse(key.verify(tamperedMessage, signature))
        assertFalse(key.verify(message + 0x00.toByte(), signature))
        assertFalse(key.verify(ByteArray(0), signature))

        val tamperedSignature = signature.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertFalse(key.verify(message, tamperedSignature))
        assertFalse(key.verify(message, ByteArray(0)))
    }

    @Test
    fun anotherKeysSignatureDoesNotVerify() {
        val signer = JvmIdentityKey.generate()
        val other = JvmIdentityKey.generate()
        val message = "CM-HELLO".toByteArray(Charsets.US_ASCII)

        assertFalse(other.verify(message, signer.sign(message)))
    }

    @Test
    fun signatureOfTheSameTranscriptIsNotFixedBytes() {
        // ECDSA uses a random nonce, so two signatures over one message differ and both verify.
        val key = JvmIdentityKey.generate()
        val message = "CM-SAS".toByteArray(Charsets.US_ASCII)

        val first = key.sign(message)
        val second = key.sign(message)

        assertNotEquals(first.toLowerHex(), second.toLowerHex())
        assertTrue(key.verify(message, first))
        assertTrue(key.verify(message, second))
    }
}
