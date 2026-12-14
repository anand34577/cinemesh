package com.cinemesh.core.crypto

import java.security.MessageDigest

/**
 * The TLS pin: `SHA-256` of the DER `SubjectPublicKeyInfo` of a device's certificate
 * (contract 1, `tlsSpkiSha256`).
 *
 * Certificates may be re-issued, so the pin is not the anchor of trust — the identity key is. The
 * pin is simply delivered inside a transcript the identity key signs, which is why hashing the
 * public key is enough here.
 */
object SpkiPin {

    /** A pin is a raw SHA-256 digest. */
    const val BYTES = 32

    fun of(encodedPublicKey: ByteArray): ByteArray {
        require(encodedPublicKey.isNotEmpty()) { "a pin hashes a public key, not an empty array" }
        return MessageDigest.getInstance("SHA-256").digest(encodedPublicKey)
    }
}

/**
 * Compares an observed pin against the one recorded for a peer.
 *
 * The comparison folds every byte instead of returning on the first difference: a pinned endpoint
 * is exactly the place where a byte-position oracle would matter.
 */
class PinVerifier(expected: ByteArray) {

    private val expected: ByteArray = expected.copyOf()

    /** True only when [expected] is exactly one SHA-256 digest long. */
    fun isWellFormed(): Boolean = expected.size == SpkiPin.BYTES

    /**
     * Constant-time equality over both arrays. The length difference is folded into the same
     * accumulator, so a pin of the wrong length is rejected without an early return.
     */
    fun matches(actual: ByteArray): Boolean {
        var difference = expected.size xor actual.size
        val length = maxOf(expected.size, actual.size)
        for (index in 0 until length) {
            val left = if (index < expected.size) expected[index].toInt() and 0xFF else 0
            val right = if (index < actual.size) actual[index].toInt() and 0xFF else 0
            difference = difference or (left xor right)
        }
        return difference == 0
    }
}
