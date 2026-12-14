package com.cinemesh.core.crypto

import com.cinemesh.core.model.Cinemesh
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Builds the self-signed X.509 certificate that carries a phone's TLS identity.
 *
 * There is no CA in this system (contract section 7, ADR-0005): the certificate exists to hold a
 * public key and a validity window, and trust comes from pinning the key it carries. That means
 * the certificate is not the thing being trusted — the pin is — but it still has to be a valid
 * X.509v3 structure, because `SSLContext` will not accept anything else.
 *
 * Written by hand rather than with BouncyCastle because the same code must run on a phone and in
 * the JVM harness, and because a DER encoder we test ourselves is cheaper than a dependency that
 * behaves differently on Android.
 */
object SelfSignedCertificate {

    private const val OID_COMMON_NAME = "2.5.4.3"
    private const val OID_ORGANISATION = "2.5.4.10"
    private const val OID_ECDSA_WITH_SHA256 = "1.2.840.10045.4.3.2"
    private const val OID_BASIC_CONSTRAINTS = "2.5.29.19"
    private const val OID_KEY_USAGE = "2.5.29.15"
    private const val OID_EXTENDED_KEY_USAGE = "2.5.29.37"
    private const val OID_SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private const val CLOCK_SKEW_ALLOWANCE_MS = 3_600_000L
    private const val MILLIS_PER_DAY = 86_400_000L

    /**
     * Issues a certificate for [identity], valid from an hour ago (so a peer whose clock is
     * slightly behind does not reject it) to [validityDays] from now.
     */
    fun create(
        identity: JvmIdentityKey,
        commonName: String,
        validityDays: Long = Cinemesh.TLS_CERT_VALIDITY_DAYS,
        nowMs: Long = System.currentTimeMillis(),
        random: SecureRandom = SecureRandom(),
    ): X509Certificate {
        require(commonName.isNotBlank()) { "a certificate needs a common name" }
        require(commonName.length <= 64) { "the common name is limited to 64 characters" }
        require(validityDays in 1..(365L * 20)) { "validityDays out of range: $validityDays" }

        val keyPair = identity.keyPairForTls()
        val serial = BigInteger(128, random).abs().coerceAtLeast(BigInteger.ONE)
        val notBefore = Date(nowMs - CLOCK_SKEW_ALLOWANCE_MS)
        val notAfter = Date(nowMs + validityDays * MILLIS_PER_DAY)

        val algorithm = Der.sequence(Der.oid(OID_ECDSA_WITH_SHA256))
        val subject = Der.sequence(
            listOf(
                Der.set(Der.sequence(Der.oid(OID_COMMON_NAME), Der.utf8(commonName))),
                Der.set(Der.sequence(Der.oid(OID_ORGANISATION), Der.utf8("CineMesh"))),
            ),
        )

        val extensions = Der.explicit(
            3,
            Der.sequence(
                listOf(
                    // basicConstraints: not a CA. Critical, because a peer must not build chains.
                    Der.sequence(
                        Der.oid(OID_BASIC_CONSTRAINTS),
                        Der.boolean(true),
                        Der.octetString(Der.sequence(emptyList())),
                    ),
                    // keyUsage: digitalSignature only.
                    Der.sequence(
                        Der.oid(OID_KEY_USAGE),
                        Der.boolean(true),
                        Der.octetString(Der.bitString(byteArrayOf(0x80.toByte()), unusedBits = 7)),
                    ),
                    // extendedKeyUsage: serverAuth, so the certificate is honest about its job.
                    Der.sequence(
                        Der.oid(OID_EXTENDED_KEY_USAGE),
                        Der.octetString(Der.sequence(listOf(Der.oid(OID_SERVER_AUTH)))),
                    ),
                ),
            ),
        )

        val tbs = Der.sequence(
            listOf(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // v3
                Der.integer(serial),
                algorithm,
                subject, // issuer
                Der.sequence(listOf(Der.utcTime(notBefore), Der.utcTime(notAfter))),
                subject, // subject
                keyPair.public.encoded, // SubjectPublicKeyInfo, already DER
                extensions,
            ),
        )

        val signature = Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }

        val der = Der.sequence(listOf(tbs, algorithm, Der.bitString(signature)))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }
}

/**
 * Minimal DER writer: just the structures a certificate needs.
 *
 * Every method returns a complete tag/length/value triplet so the callers compose outward, which
 * keeps the certificate readable as the ASN.1 it is.
 */
internal object Der {

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 0x80) {
            out.write(length)
            return
        }
        val bytes = ArrayList<Int>(4)
        var remaining = length
        while (remaining > 0) {
            bytes.add(0, remaining and 0xFF)
            remaining = remaining shr 8
        }
        out.write(0x80 or bytes.size)
        bytes.forEach { out.write(it) }
    }

    fun sequence(parts: List<ByteArray>): ByteArray =
        tlv(0x30, parts.fold(ByteArray(0)) { acc, part -> acc + part })

    fun sequence(vararg parts: ByteArray): ByteArray = sequence(parts.toList())

    fun set(part: ByteArray): ByteArray = tlv(0x31, part)

    fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

    fun boolean(value: Boolean): ByteArray = tlv(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

    fun octetString(value: ByteArray): ByteArray = tlv(0x04, value)

    fun bitString(value: ByteArray, unusedBits: Int = 0): ByteArray =
        tlv(0x03, byteArrayOf(unusedBits.toByte()) + value)

    fun utf8(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

    fun explicit(number: Int, content: ByteArray): ByteArray = tlv(0xA0 + number, content)

    fun utcTime(date: Date): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, format.format(date).toByteArray(Charsets.US_ASCII))
    }

    /** Encodes a dotted OID: the first two arcs share a byte, the rest are base-128 varints. */
    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map {
            requireNotNull(it.toIntOrNull()) { "bad OID arc in '$dotted'" }
        }
        require(arcs.size >= 2) { "an OID needs at least two arcs: '$dotted'" }
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (arc in arcs.drop(2)) {
            var value = arc
            val chunk = ArrayList<Int>()
            chunk.add(value and 0x7F)
            value = value shr 7
            while (value > 0) {
                chunk.add(0, (value and 0x7F) or 0x80)
                value = value shr 7
            }
            chunk.forEach { out.write(it) }
        }
        return tlv(0x06, out.toByteArray())
    }
}
