package com.cinemesh.core.crypto

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/**
 * Verifying a signature made by a peer's identity key, given only the public half.
 *
 * The listener side needs this: it holds a peer's public key in its trust store, receives a
 * `Hello` carrying a signature, and has to decide whether the phone on the socket is the phone it
 * thinks it is.
 *
 * Every failure here returns `false` rather than throwing. A verifier that throws on malformed DER
 * invites a caller to `catch` it and carry on, and a half-finished handshake that continues is worse
 * than a refused one (contract `R11`).
 */
object IdentitySignatures {

    private const val CURVE = "secp256r1"
    private const val ALGORITHM = "SHA256withECDSA"
    private const val UNCOMPRESSED_PREFIX: Byte = 0x04
    private const val PUBLIC_KEY_BYTES = 65
    private const val COORDINATE_BYTES = 32

    fun verify(publicKeyEncoded: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKeyEncoded.size != PUBLIC_KEY_BYTES) return false
        if (publicKeyEncoded[0] != UNCOMPRESSED_PREFIX) return false
        if (signature.isEmpty() || message.isEmpty()) return false

        return try {
            val x = BigInteger(1, publicKeyEncoded.copyOfRange(1, 1 + COORDINATE_BYTES))
            val y = BigInteger(1, publicKeyEncoded.copyOfRange(1 + COORDINATE_BYTES, PUBLIC_KEY_BYTES))
            val parameters = AlgorithmParameters.getInstance("EC")
                .apply { init(ECGenParameterSpec(CURVE)) }
                .getParameterSpec(ECParameterSpec::class.java)
            val publicKey = KeyFactory.getInstance("EC")
                .generatePublic(ECPublicKeySpec(ECPoint(x, y), parameters))
            Signature.getInstance(ALGORITHM).run {
                initVerify(publicKey)
                update(message)
                verify(signature)
            }
        } catch (rejected: Exception) {
            false
        }
    }
}
