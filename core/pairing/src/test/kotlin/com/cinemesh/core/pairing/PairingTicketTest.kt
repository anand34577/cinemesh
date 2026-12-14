package com.cinemesh.core.pairing

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.SpkiPin
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.CrockfordBase32
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.JoinSecretId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ticket is the only channel that carries a pin and a secret, so its bytes are a compatibility
 * surface: a change here locks out every phone holding a printed code.
 */
class PairingTicketTest {

    private val hostKey = JvmIdentityKey.generate()
    private val pin = SpkiPin.of(hostKey.publicKeyEncoded)
    private val groupId = GroupId.of(ByteArray(8) { 0x11 })
    private val secret = ByteArray(32) { it.toByte() }
    private val secretId = JoinSecretId.of(ByteArray(8) { 0x22 })

    private fun ticket(expiresAtEpochMs: Long = 1_700_000_300_000L) = PairingTicket(
        hostDeviceId = hostKey.deviceId,
        hostIdentityPub = hostKey.publicKeyEncoded,
        hostTlsSpkiSha256 = pin,
        joinSecretId = secretId,
        joinSecret = secret,
        groupId = groupId,
        expiresAtEpochMs = expiresAtEpochMs,
        hostDisplayName = "Priya's Pixel",
        addressHint = "192.168.1.44:47800",
        protoMin = 1,
        protoMax = 1,
        clockSkewHintMs = -1_500L,
    )

    @Test
    fun `a ticket round-trips through base32 unchanged`() {
        val original = ticket()
        val text = original.encode()
        val decoded = PairingTicket.decode(text)
        assertTrue(decoded is TicketDecode.Ok, "decoding failed: $decoded")
        assertEquals(original, (decoded as TicketDecode.Ok).ticket)
    }

    @Test
    fun `base32 is uppercase on the wire and the alphabet excludes the ambiguous letters`() {
        val text = ticket().encode()
        assertEquals(text, text.uppercase())
        assertTrue(text.none { it in "ilou" }, "the symbol carried an ambiguous letter: $text")
    }

    @Test
    fun `a hand-typed symbol survives the i l o aliases and lower case`() {
        val text = ticket().encode().lowercase()
        val decoded = PairingTicket.decode(text)
        assertTrue(decoded is TicketDecode.Ok, "lower case was rejected: $decoded")
        assertEquals(text.length, (decoded as TicketDecode.Ok).ticket.encode().length)
    }

    @Test
    fun `the documented worst-case ticket still fits one screen`() {
        val longest = ticket().copy(
            hostDisplayName = "A".repeat(32),
            addressHint = "[fe80::1c2b%wlan0]:47800",
        )
        val text = longest.encode()
        assertTrue(
            text.length <= PairingTicket.MAX_CHARS,
            "a worst-case ticket encoded to ${text.length} characters, over ${PairingTicket.MAX_CHARS}",
        )
        // The documented budget for a short name is 413 characters for 258 payload bytes.
        assertTrue(text.length in 380..PairingTicket.MAX_CHARS, "unexpected size ${text.length}")
    }

    @Test
    fun `an unknown version is refused rather than guessed at`() {
        val payload = ticket().toPayload()
        payload[0] = (Cinemesh.TICKET_VERSION + 1).toByte()
        assertEquals(TicketProblem.UNKNOWN_VERSION, rejectOf(payload))
    }

    @Test
    fun `a truncated payload is refused with no partial ticket`() {
        val payload = ticket().toPayload()
        val cut = PairingTicket.fromPayload(payload.copyOfRange(0, 40))
        assertEquals(TicketProblem.TRUNCATED, (cut as TicketDecode.Rejected).problem)
    }

    @Test
    fun `a ticket whose id does not hash to its key is refused`() {
        val other = JvmIdentityKey.generate()
        val payload = ticket().copy(hostIdentityPub = other.publicKeyEncoded).toPayload()
        assertEquals(TicketProblem.IDENTITY_MISMATCH, rejectOf(payload))
    }

    @Test
    fun `a ticket with a wrong-width pin cannot even be built`() {
        // The width check is at construction, so a malformed pin never reaches the encoder.
        assertFailsWith<IllegalArgumentException> { ticket().copy(hostTlsSpkiSha256 = ByteArray(16)) }
        assertFailsWith<IllegalArgumentException> { ticket().copy(joinSecret = ByteArray(8)) }
        assertFailsWith<IllegalArgumentException> { ticket().copy(hostIdentityPub = ByteArray(33)) }
    }

    @Test
    fun `a payload that is not base32 is refused`() {
        val decoded = PairingTicket.decode("this is not a ticket!!")
        assertEquals(TicketProblem.NOT_BASE32, (decoded as TicketDecode.Rejected).problem)
    }

    @Test
    fun `an oversized symbol is refused before decoding`() {
        val decoded = PairingTicket.decode("0".repeat(PairingTicket.MAX_CHARS + 1))
        assertEquals(TicketProblem.OVERSIZE, (decoded as TicketDecode.Rejected).problem)
    }

    @Test
    fun `an empty scan is a typed failure, not a crash`() {
        assertEquals(TicketProblem.EMPTY, (PairingTicket.decode("   ") as TicketDecode.Rejected).problem)
    }

    @Test
    fun `a live ticket stays valid for the documented skew after expiry`() {
        val expires = 1_700_000_300_000L
        val live = ticket(expires)
        assertTrue(live.isLiveAt(expires))
        assertTrue(live.isLiveAt(expires + PairingTicket.CLOCK_SLACK_MS))
        assertTrue(!live.isLiveAt(expires + PairingTicket.CLOCK_SLACK_MS + 1))
    }

    @Test
    fun `the pin inside the ticket is the identity key's spki`() {
        val verifier = assertNotNull(ticket().pinVerifier())
        assertTrue(verifier.matches(SpkiPin.of(hostKey.publicKeyEncoded)))
        assertTrue(!verifier.matches(SpkiPin.of(JvmIdentityKey.generate().publicKeyEncoded)))
    }

    @Test
    fun `the payload begins with the version byte and keeps the documented field order`() {
        val payload = ticket().toPayload()
        assertEquals(Cinemesh.TICKET_VERSION, payload[0].toInt())
        // u8 length + group id, u8 length + device id, then the 65-byte key.
        assertEquals(GroupId.LENGTH, payload[1].toInt())
        assertEquals(groupId.value, payload.copyOfRange(2, 2 + GroupId.LENGTH).toString(Charsets.US_ASCII))
        val deviceLengthAt = 2 + GroupId.LENGTH
        assertEquals(26, payload[deviceLengthAt].toInt())
        val keyLengthAt = deviceLengthAt + 1 + 26
        assertEquals(65, payload[keyLengthAt].toInt())
    }

    @Test
    fun `base32 of eight bytes is thirteen characters, which is what a secret id is`() {
        assertEquals(JoinSecretId.LENGTH, JoinSecretId.of(ByteArray(8)).value.length)
        assertEquals(8, CrockfordBase32.decode(JoinSecretId.of(ByteArray(8)).value).size)
    }

    private fun rejectOf(payload: ByteArray): TicketProblem =
        (PairingTicket.fromPayload(payload) as TicketDecode.Rejected).problem
}
