package com.cinemesh.core.crypto

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * This phone's TLS identity: a self-signed certificate and the key behind it.
 *
 * The certificate is *not* what peers trust. They trust the pin — the SHA-256 of the key inside
 * it — which reaches them inside a transcript signed by the identity key (contract 10.1). That is
 * why re-issuing this certificate keeps the same pin: the key does not change, only the wrapper.
 */
class TlsIdentity private constructor(
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
) {
    /** The address a viewer pins: SHA-256 of the DER `SubjectPublicKeyInfo`. */
    val pin: ByteArray by lazy { SpkiPin.of(certificate.publicKey.encoded) }

    val certificateDer: ByteArray get() = certificate.encoded

    fun chain(): Array<Certificate> = arrayOf(certificate)

    /**
     * A server context that presents this identity. TLS 1.3 only, per the contract: Android 10
     * supports it, and a 1.2 fallback would quietly change the cipher story.
     */
    fun serverContext(): SSLContext {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, privateKey, PASSWORD, chain())
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(store, PASSWORD) }
        return SSLContext.getInstance("TLS").apply {
            init(keyManagers.keyManagers, null, SecureRandom())
        }
    }

    companion object {
        private const val ALIAS = "cinemesh"
        private val PASSWORD = "cinemesh".toCharArray()

        /** Issues a fresh certificate for [identity]. */
        fun create(
            identity: JvmIdentityKey,
            commonName: String,
            validityDays: Long = com.cinemesh.core.model.Cinemesh.TLS_CERT_VALIDITY_DAYS,
            nowMs: Long = System.currentTimeMillis(),
        ): TlsIdentity {
            val certificate = SelfSignedCertificate.create(
                identity = identity,
                commonName = commonName,
                validityDays = validityDays,
                nowMs = nowMs,
            )
            return TlsIdentity(certificate, identity.keyPairForTls().private)
        }

        /** Wraps an existing certificate, for tests and for reading a stored identity back. */
        fun of(certificateDer: ByteArray, privateKey: PrivateKey): TlsIdentity {
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate
            return TlsIdentity(certificate, privateKey)
        }
    }
}

/**
 * Client-side TLS that trusts exactly one key.
 *
 * Two things here are deliberate and must not be "fixed" by a well-meaning refactor:
 *
 * 1. There is no hostname verification anywhere, because there are no hostnames. Peers are
 *    addressed by IP and identified by key. The pin is the identity check; an implementation that
 *    re-enables hostname verification would break every connection, and one that replaces the pin
 *    with default CA validation would accept any certificate on the network.
 * 2. The comparison is over the DER `SubjectPublicKeyInfo`, the same bytes the pairing ticket
 *    carries, not the whole certificate — so a renewed certificate for the same key still matches.
 */
object PinnedTls {

    fun clientContext(expectedPin: ByteArray): SSLContext {
        require(expectedPin.size == SpkiPin.BYTES) { "a pin is ${SpkiPin.BYTES} bytes, was ${expectedPin.size}" }
        val trustManager = PinnedTrustManager(expectedPin)
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
    }

    /**
     * Client context for a peer we have not pinned yet, used by the reachability probe and the
     * first leg of a join.
     *
     * It accepts any leaf and hands the observed pin to [record] instead of comparing it, because
     * there is nothing to compare against yet: a probe exists to learn the pin, and a join learns
     * it from the ticket before it sends anything. Identity is proved afterwards, by the signed
     * `Hello` transcript or by the ticket's own pin (`docs/03` sections 1.4 and 5).
     */
    fun trustOnFirstUseContext(record: (ByteArray) -> Unit = {}): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(RecordingTrustManager(record)), SecureRandom())
        }

    /** Accepts, records, and refuses only a peer that presented no certificate at all. */
    private class RecordingTrustManager(private val record: (ByteArray) -> Unit) : X509TrustManager {

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("this context is for clients only")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull()
                ?: throw CertificateException("the peer presented no certificate")
            record(SpkiPin.of(leaf.publicKey.encoded))
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class PinnedTrustManager(private val expectedPin: ByteArray) : X509TrustManager {

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("this context is for clients only")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull()
                ?: throw CertificateException("the peer presented no certificate")
            val actual = SpkiPin.of(leaf.publicKey.encoded)
            if (!PinVerifier(expectedPin).matches(actual)) {
                throw CertificateException("the peer's key is not the one this device trusts")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
