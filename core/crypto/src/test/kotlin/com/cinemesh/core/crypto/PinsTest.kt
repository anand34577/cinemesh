package com.cinemesh.core.crypto

import com.cinemesh.core.model.toLowerHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The TLS pin hash and the constant-time verifier that guards it. */
class PinsTest {

    private val publicKey = ByteArray(32) { it.toByte() }
    private val pin = SpkiPin.of(publicKey)

    @Test
    fun pinIsSha256OfTheEncodedKey() {
        assertEquals(SpkiPin.BYTES, pin.size)
        assertEquals("630dcd2966c4336691125448bbb25b4ff412a49c732db2c8abc1b8581bd710dd", pin.toLowerHex())
    }

    @Test
    fun pinIsDeterministicAndKeyDependent() {
        assertContentEquals(pin, SpkiPin.of(publicKey.copyOf()))
        assertFalse(pin.contentEquals(SpkiPin.of(ByteArray(32) { (it + 1).toByte() })))
    }

    @Test
    fun pinRejectsAnEmptyKey() {
        assertFailsWith<IllegalArgumentException> { SpkiPin.of(ByteArray(0)) }
    }

    @Test
    fun verifierAcceptsTheExactPin() {
        val verifier = PinVerifier(pin)
        assertTrue(verifier.isWellFormed())
        assertTrue(verifier.matches(pin))
        // The caller's array is not aliased: rotation must go through a new verifier.
        assertTrue(verifier.matches(pin.copyOf()))
    }

    @Test
    fun verifierRejectsAOneBitDifference() {
        val verifier = PinVerifier(pin)
        for (index in pin.indices) {
            val tampered = pin.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            assertFalse(verifier.matches(tampered), "pin differing in bit 0 of byte $index was accepted")
        }
        // The high bit of the last byte, the case a signed-byte comparison would mis-handle.
        val highBit = pin.copyOf().also { it[pin.lastIndex] = (it[pin.lastIndex].toInt() xor 0x80).toByte() }
        assertFalse(verifier.matches(highBit))
    }

    @Test
    fun verifierRejectsAWrongLengthPin() {
        val verifier = PinVerifier(pin)
        val shorter = pin.copyOfRange(0, pin.size - 1)
        val longer = pin + 0x00.toByte()

        assertFalse(verifier.matches(shorter))
        assertFalse(verifier.matches(longer))
        assertFalse(verifier.matches(ByteArray(0)))
    }

    @Test
    fun verifierReportsAMalformedExpectation() {
        assertFalse(PinVerifier(ByteArray(31)).isWellFormed())
        assertFalse(PinVerifier(ByteArray(33)).isWellFormed())
        assertFalse(PinVerifier(ByteArray(0)).isWellFormed())
        assertTrue(PinVerifier(ByteArray(SpkiPin.BYTES)).isWellFormed())
    }

    @Test
    fun verifierKeepsItsOwnCopyOfTheExpectation() {
        val mutable = pin.copyOf()
        val verifier = PinVerifier(mutable)
        mutable[0] = (mutable[0].toInt() xor 0xFF).toByte()

        assertTrue(verifier.matches(pin))
        assertFalse(verifier.matches(mutable))
    }
}
