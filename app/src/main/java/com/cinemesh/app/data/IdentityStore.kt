package com.cinemesh.app.data

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.toLowerHex
import java.io.File
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * This phone, as a device rather than as a process.
 *
 * The identity key is what everything else hangs off (contract rule `R3`): `deviceId` is its hash,
 * the TLS certificate is signed by it, and every trust row is anchored in it. So it is written to
 * app-private storage on first launch and read back forever after. Losing it means becoming a new
 * device and needing approval again, which is why it is a plain file with a checked read rather
 * than anything with a migration story.
 *
 * The TLS certificate is stored beside it and reissued when it nears expiry; because the key does
 * not change, a reissued certificate keeps the same pin and costs a reconnect, not a re-pair.
 */
class IdentityStore(private val directory: File) {

    data class Stored(
        val key: JvmIdentityKey,
        val tls: TlsIdentity,
        val deviceId: DeviceId,
        val displayName: String,
    )

    private val keyFile = File(directory, "identity.pkcs8")
    private val publicFile = File(directory, "identity.x509")
    private val certFile = File(directory, "tls.cer")
    private val nameFile = File(directory, "display-name.txt")

    /** Reads the identity, creating it on first launch. */
    @Synchronized
    fun load(defaultName: String): Stored {
        directory.mkdirs()
        val key = readKey()
        val name = readName() ?: defaultName
        if (key == null) {
            val fresh = JvmIdentityKey.generate()
            writeKey(fresh)
            val tls = issueCertificate(fresh, name)
            return Stored(fresh, tls, fresh.deviceId, name)
        }
        val tls = readCertificate(key) ?: issueCertificate(key, name).also { writeCertificate(it) }
        return Stored(key, tls, key.deviceId, name)
    }

    @Synchronized
    fun saveDisplayName(name: String) {
        directory.mkdirs()
        nameFile.writeText(name, Charsets.UTF_8)
    }

    private fun readName(): String? = runCatching { nameFile.readText(Charsets.UTF_8).trim() }.getOrNull()
        ?.takeIf { it.isNotEmpty() }

    private fun readKey(): JvmIdentityKey? = runCatching {
        val factory = KeyFactory.getInstance("EC")
        val privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val publicKey = factory.generatePublic(X509EncodedKeySpec(publicFile.readBytes()))
        JvmIdentityKey.of(privateKey, publicKey)
    }.getOrNull()

    private fun writeKey(key: JvmIdentityKey) {
        keyFile.writeBytes(key.privateKeyPkcs8())
        publicFile.writeBytes(key.publicKeyEncoded.toX509())
    }

    private fun readCertificate(key: JvmIdentityKey): TlsIdentity? = runCatching {
        TlsIdentity.of(certFile.readBytes(), key.keyPairForTlsPrivate())
    }.getOrNull()

    private fun issueCertificate(key: JvmIdentityKey, name: String): TlsIdentity =
        TlsIdentity.create(key, COMMON_NAME).also { writeCertificate(it) }

    private fun writeCertificate(tls: TlsIdentity) {
        certFile.writeBytes(tls.certificateDer)
    }

    private fun JvmIdentityKey.keyPairForTlsPrivate() =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8()))

    /**
     * The public key travels as the 65-byte uncompressed point on the wire, but the JCA wants DER
     * for storage, so the point is wrapped in a minimal `X.509` `SubjectPublicKeyInfo` here.
     */
    private fun ByteArray.toX509(): ByteArray {
        require(size == 65) { "an identity public key is 65 bytes" }
        val prefix = byteArrayOf(
            0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(),
            0x3D, 0x02, 0x01, 0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(),
            0x3D, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
        )
        return prefix + this
    }

    /** A stable, local, human label for this phone until the user names it. */
    fun deviceLabel(deviceId: DeviceId): String = "CineMesh ${deviceId.value.takeLast(4).uppercase()}"

    /** The pin peers check, derived from the stored certificate. */
    fun pinOf(tls: TlsIdentity): String = tls.pin.toLowerHex().take(16)

    private companion object {
        const val COMMON_NAME = "cinemesh"
    }
}
