package com.cinemesh.core.crypto

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.toLowerHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Pins the byte layout of `CM-HELLO`, `CM-JOIN` and the SAS to the literals in contract 10.1/10.2.
 *
 * The golden hex below was produced from the contract text, not from this implementation, so a
 * refactor that quietly changes a prefix, an order or a domain separator fails here instead of
 * failing against a second implementation on a LAN.
 */
class TranscriptsTest {

    private val initiatorId = "a".repeat(26)
    private val responderId = "b".repeat(26)
    private val initiatorSpki = bytes(0x00, 32)
    private val responderSpki = bytes(0x20, 32)
    private val secret = bytes(0x40, 32)
    private val nonce = bytes(0x60, 32)
    private val joinerPub = byteArrayOf(0x04) + bytes(0x00, 64)
    private val hostPub = byteArrayOf(0x04) + bytes(0x40, 64)

    @Test
    fun helloIsDomainThenLengthPrefixedFieldPairs() {
        val bytes = Transcripts.hello(initiatorId, responderId, initiatorSpki, responderSpki)

        assertContentEquals(
            "CM-HELLO".toByteArray(Charsets.US_ASCII),
            bytes.copyOfRange(0, Transcripts.HELLO_DOMAIN.length),
        )

        // Walk the encoding as a peer would: every field is one u8 length then exactly that many bytes.
        var cursor = Transcripts.HELLO_DOMAIN.length
        val fields = listOf(
            "initiatorId" to initiatorId.toByteArray(Charsets.US_ASCII),
            "responderId" to responderId.toByteArray(Charsets.US_ASCII),
            "initiatorSpki" to initiatorSpki,
            "responderSpki" to responderSpki,
        )
        for ((name, expected) in fields) {
            val length = bytes[cursor].toInt() and 0xFF
            assertEquals(expected.size, length, "length prefix of $name")
            cursor += 1
            assertContentEquals(expected, bytes.copyOfRange(cursor, cursor + length), name)
            cursor += length
        }
        assertEquals(bytes.size, cursor, "trailing bytes after the last field")
    }

    @Test
    fun helloLengthIsDomainPlusEveryPrefixAndField() {
        val bytes = Transcripts.hello(initiatorId, responderId, initiatorSpki, responderSpki)
        val expected =
            Transcripts.HELLO_DOMAIN.length +
                1 + initiatorId.length +
                1 + responderId.length +
                1 + initiatorSpki.size +
                1 + responderSpki.size
        assertEquals(expected, bytes.size)
        assertEquals(128, bytes.size)
    }

    @Test
    fun helloGoldenBytes() {
        val bytes = Transcripts.hello(initiatorId, responderId, initiatorSpki, responderSpki)
        assertEquals(
            "434d2d48454c4c4f1a6161616161616161616161616161616161616161616161" +
                "6161611a62626262626262626262626262626262626262626262626262622000" +
                "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20" +
                "202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f",
            bytes.toLowerHex(),
        )
    }

    @Test
    fun joinProofIsDomainThenModeByteThenLengthPrefixedFields() {
        val bytes = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)

        assertEquals(Transcripts.JOIN_DOMAIN.length, 7)
        assertContentEquals(
            "CM-JOIN".toByteArray(Charsets.US_ASCII),
            bytes.copyOfRange(0, Transcripts.JOIN_DOMAIN.length),
        )
        // The mode byte sits immediately after the domain string, before any length prefix.
        assertEquals(Transcripts.MODE_TICKET.toByte(), bytes[Transcripts.JOIN_DOMAIN.length])

        var cursor = Transcripts.JOIN_DOMAIN.length + 1
        for (expected in listOf(secret, nonce, joinerPub, hostPub)) {
            val length = bytes[cursor].toInt() and 0xFF
            assertEquals(expected.size, length)
            cursor += 1
            assertContentEquals(expected, bytes.copyOfRange(cursor, cursor + length))
            cursor += length
        }
        assertEquals(bytes.size, cursor)
    }

    @Test
    fun joinProofTicketLengthIsDomainPlusModePlusEveryPrefixAndField() {
        val bytes = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        val expected =
            Transcripts.JOIN_DOMAIN.length + 1 +
                1 + Transcripts.JOIN_SECRET_BYTES +
                1 + nonce.size +
                1 + joinerPub.size +
                1 + hostPub.size
        assertEquals(expected, bytes.size)
        assertEquals(206, bytes.size)
    }

    @Test
    fun joinProofTicketGoldenBytes() {
        val bytes = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        assertEquals(
            "434d2d4a4f494e0120404142434445464748494a4b4c4d4e4f50515253545556" +
                "5758595a5b5c5d5e5f20606162636465666768696a6b6c6d6e6f707172737475" +
                "767778797a7b7c7d7e7f4104000102030405060708090a0b0c0d0e0f10111213" +
                "1415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f30313233" +
                "3435363738393a3b3c3d3e3f4104404142434445464748494a4b4c4d4e4f5051" +
                "52535455565758595a5b5c5d5e5f606162636465666768696a6b6c6d6e6f7071" +
                "72737475767778797a7b7c7d7e7f",
            bytes.toLowerHex(),
        )
    }

    @Test
    fun joinProofCodeGoldenBytes() {
        val bytes = Transcripts.joinProof(JoinMode.CodeMode("123456"), nonce, joinerPub, hostPub)
        assertEquals(
            "434d2d4a4f494e020631323334353620606162636465666768696a6b6c6d6e6f" +
                "707172737475767778797a7b7c7d7e7f4104000102030405060708090a0b0c0d" +
                "0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d" +
                "2e2f303132333435363738393a3b3c3d3e3f4104404142434445464748494a4b" +
                "4c4d4e4f505152535455565758595a5b5c5d5e5f606162636465666768696a6b" +
                "6c6d6e6f707172737475767778797a7b7c7d7e7f",
            bytes.toLowerHex(),
        )
        assertEquals(180, bytes.size)
        assertEquals(
            Transcripts.JOIN_DOMAIN.length + 1 + 1 + Transcripts.CODE_DIGITS +
                1 + nonce.size + 1 + joinerPub.size + 1 + hostPub.size,
            bytes.size,
        )
    }

    @Test
    fun modeByteSeparatesTheTwoPaths() {
        val ticket = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        val code = Transcripts.joinProof(JoinMode.CodeMode("123456"), nonce, joinerPub, hostPub)

        assertEquals(Transcripts.MODE_TICKET.toByte(), ticket[Transcripts.JOIN_DOMAIN.length])
        assertEquals(Transcripts.MODE_CODE.toByte(), code[Transcripts.JOIN_DOMAIN.length])
        // Same domain, nonce and keys; only the mode byte and the secret slot differ.
        assertNotEquals(ticket.toLowerHex(), code.toLowerHex())
        assertContentEquals(
            ticket.copyOfRange(0, Transcripts.JOIN_DOMAIN.length),
            code.copyOfRange(0, Transcripts.JOIN_DOMAIN.length),
        )
    }

    @Test
    fun sasIsDeterministicAndSixDigits() {
        val transcript = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        val first = Transcripts.sas(transcript)
        val second = Transcripts.sas(transcript.copyOf())

        assertEquals(first, second)
        assertEquals(Cinemesh.SAS_DIGITS, first.length)
        assertTrue(first.all { it in '0'..'9' }, "SAS '$first' is not all digits")
    }

    @Test
    fun sasMatchesTheIndependentVectors() {
        val ticket = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        val code = Transcripts.joinProof(JoinMode.CodeMode("123456"), nonce, joinerPub, hostPub)

        assertEquals("735150", Transcripts.sas(ticket))
        assertEquals("371764", Transcripts.sas(code))
    }

    @Test
    fun sasDiffersForDifferentTranscripts() {
        val first = Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, hostPub)
        val otherNonce = Transcripts.joinProof(
            JoinMode.TicketMode(secret),
            bytes(0x61, 32),
            joinerPub,
            hostPub,
        )
        // A relay changes a public key, so the two sides of one exchange show different codes.
        val otherHost = Transcripts.joinProof(
            JoinMode.TicketMode(secret),
            nonce,
            joinerPub,
            byteArrayOf(0x04) + bytes(0x41, 64),
        )

        assertNotEquals(Transcripts.sas(first), Transcripts.sas(otherNonce))
        assertNotEquals(Transcripts.sas(first), Transcripts.sas(otherHost))
    }

    @Test
    fun helloRejectsFieldsItCannotEncode() {
        assertFailsWith<IllegalArgumentException>("empty initiator id") {
            Transcripts.hello("", responderId, initiatorSpki, responderSpki)
        }
        assertFailsWith<IllegalArgumentException>("empty responder id") {
            Transcripts.hello(initiatorId, "", initiatorSpki, responderSpki)
        }
        assertFailsWith<IllegalArgumentException>("empty initiator spki") {
            Transcripts.hello(initiatorId, responderId, ByteArray(0), responderSpki)
        }
        assertFailsWith<IllegalArgumentException>("empty responder spki") {
            Transcripts.hello(initiatorId, responderId, initiatorSpki, ByteArray(0))
        }
        assertFailsWith<IllegalArgumentException>("a field longer than its u8 prefix") {
            Transcripts.hello(initiatorId, responderId, ByteArray(256) { 0x01 }, responderSpki)
        }
        assertFailsWith<IllegalArgumentException>("a non-ASCII id") {
            Transcripts.hello("é".repeat(26), responderId, initiatorSpki, responderSpki)
        }
    }

    @Test
    fun joinProofRejectsFieldsItCannotEncode() {
        assertFailsWith<IllegalArgumentException>("a 31-byte ticket secret") {
            Transcripts.joinProof(JoinMode.TicketMode(bytes(0x40, 31)), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("a 33-byte ticket secret") {
            Transcripts.joinProof(JoinMode.TicketMode(bytes(0x40, 33)), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("a five-digit code") {
            Transcripts.joinProof(JoinMode.CodeMode("12345"), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("a seven-digit code") {
            Transcripts.joinProof(JoinMode.CodeMode("1234567"), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("a code with a non-digit") {
            Transcripts.joinProof(JoinMode.CodeMode("12345a"), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("a code with an ASCII-space substitution") {
            Transcripts.joinProof(JoinMode.CodeMode("12 456"), nonce, joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("an empty nonce") {
            Transcripts.joinProof(JoinMode.TicketMode(secret), ByteArray(0), joinerPub, hostPub)
        }
        assertFailsWith<IllegalArgumentException>("an empty joiner key") {
            Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, ByteArray(0), hostPub)
        }
        assertFailsWith<IllegalArgumentException>("an empty host key") {
            Transcripts.joinProof(JoinMode.TicketMode(secret), nonce, joinerPub, ByteArray(0))
        }
    }

    @Test
    fun sasRejectsAnEmptyTranscript() {
        assertFailsWith<IllegalArgumentException> { Transcripts.sas(ByteArray(0)) }
    }

    /** A deterministic fixture: [count] bytes starting at [start], wrapping at 0x100. */
    private fun bytes(start: Int, count: Int): ByteArray =
        ByteArray(count) { (start + it).toByte() }
}
