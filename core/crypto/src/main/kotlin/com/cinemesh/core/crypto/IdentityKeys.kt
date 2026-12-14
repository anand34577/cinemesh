package com.cinemesh.core.crypto

import com.cinemesh.core.model.DeviceId
import java.math.BigInteger
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.SignatureException
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The long-lived identity of one installation: a P-256 key that signs pairing transcripts
 * (contract 1).
 *
 * Only the public half and the signing operation are exposed, because that is all the protocol
 * ever needs: room commands and election claims ride a socket whose peer already proved this key,
 * so nothing else is signed with it.
 */
interface IdentityKey {

    /** The public key as the 65-byte uncompressed P-256 point (`0x04 || X || Y`). */
    val publicKeyEncoded: ByteArray

    /** Signs [message] with `SHA256withECDSA`, ASN.1 DER encoded (contract 10.1). */
    fun sign(message: ByteArray): ByteArray
}

/**
 * A software identity key for JVM tests and the desktop harness.
 *
 * The production implementation is Keystore backed and non-exportable; it belongs in a later
 * adapter, and this class exists so the transcript and pin logic can be exercised without Android.
 */
class JvmIdentityKey private constructor(private val keyPair: KeyPair) : IdentityKey {

    override val publicKeyEncoded: ByteArray = uncompressedPoint(keyPair.public as ECPublicKey)

    /**
     * `deviceId` is `SHA-256` of the uncompressed point, truncated to 128 bits (contract 1), so it
     * is stable for as long as the key is and survives address changes and reinstalls of this key.
     */
    val deviceId: DeviceId = DeviceId.of(
        MessageDigest.getInstance("SHA-256").digest(publicKeyEncoded).copyOf(DEVICE_ID_BYTES),
    )

    override fun sign(message: ByteArray): ByteArray =
        Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(keyPair.private)
            update(message)
            sign()
        }

    /**
     * Verifies [signature] over [message] against this key's own public half.
     *
     * A signature that is not valid DER raises [java.security.SignatureException] from the provider;
     * a peer's bytes must fail closed here rather than crash the handshake, so it becomes `false`.
     */
    fun verify(message: ByteArray, signature: ByteArray): Boolean =
        try {
            Signature.getInstance(SIGNATURE_ALGORITHM).run {
                initVerify(keyPair.public)
                update(message)
                verify(signature)
            }
        } catch (failure: SignatureException) {
            false
        }

    /**
     * Self-check used by tests and the harness: signs [message] and verifies the result against
     * the public half, which fails if the key material is unusable. A peer's signature is checked
     * with the two-argument form.
     */
    fun verify(message: ByteArray): Boolean = verify(message, sign(message))

    /**
     * The raw key pair, used to build this installation's TLS identity certificate.
     *
     * The TLS certificate is signed by the same P-256 key that signs transcripts, so re-issuing a
     * certificate (expiry, rotation) keeps [deviceId] and the pin stable. A *new* identity key is
     * the only thing that makes a new device (contract `R3`).
     */
    internal fun keyPairForTls(): KeyPair = keyPair

    /** PKCS#8 encoding of the private half, for app-private storage. Never leaves the device. */
    fun privateKeyPkcs8(): ByteArray = keyPair.private.encoded

    companion object {

        private const val CURVE = "secp256r1"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
        private const val COORDINATE_BYTES = 32
        private const val UNCOMPRESSED_POINT_BYTES = 1 + 2 * COORDINATE_BYTES
        private const val DEVICE_ID_BYTES = 16

        /**
         * Rebuilds a key from stored material, which is what makes `deviceId` stable across
         * launches: the identity key never changes for the life of an installation (contract `R3`).
         */
        fun of(privateKey: PrivateKey, publicKey: PublicKey): JvmIdentityKey =
            JvmIdentityKey(KeyPair(publicKey, privateKey))

        /** Creates a fresh P-256 identity key. */
        fun generate(): JvmIdentityKey {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec(CURVE))
            return JvmIdentityKey(generator.generateKeyPair())
        }
    }
}

/** Encodes a P-256 public key as the wire form the contract uses: `0x04 || X || Y`. */
private fun uncompressedPoint(key: ECPublicKey): ByteArray {
    val point = ByteArray(65)
    point[0] = 0x04
    val x = fixedLength(key.w.affineX)
    val y = fixedLength(key.w.affineY)
    x.copyInto(point, 1)
    y.copyInto(point, 33)
    return point
}

/**
 * Renders an EC coordinate as exactly 32 big-endian bytes. `BigInteger.toByteArray` left-pads small
 * values and adds a sign byte for values whose top bit is set, and both would otherwise break the
 * fixed-width point encoding.
 */
private fun fixedLength(coordinate: BigInteger): ByteArray {
    val raw = coordinate.toByteArray()
    var start = 0
    while (start < raw.size - 1 && raw[start] == 0.toByte()) start++
    val significant = raw.copyOfRange(start, raw.size)
    require(significant.size <= 32) { "a P-256 coordinate is at most 32 bytes, was ${significant.size}" }
    return ByteArray(32 - significant.size) + significant
}
