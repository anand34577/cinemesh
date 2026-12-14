package com.cinemesh.core.domain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InviteLinkTest {

    private val pin = ByteArray(32) { it.toByte() }

    @Test
    fun `a formatted invite parses back`() {
        val link = InviteLink.format("123456", "192.168.1.5", pin, "Priya%27s+Pad")
        val invite = InviteLink.parse(link)!!
        assertEquals("123456", invite.code)
        assertEquals("192.168.1.5", invite.host)
        assertArrayEquals(pin, invite.pin)
        assertEquals("Priya's Pad", invite.hostName)
    }

    @Test
    fun `anything that is not an invite is refused`() {
        assertNull(InviteLink.parse("https://example.com/join?c=123456&h=1.2.3.4"))
        assertNull(InviteLink.parse("cinemesh://join?c=12345&h=1.2.3.4"))
        assertNull(InviteLink.parse("cinemesh://join?c=123456"))
        assertNull(InviteLink.parse("cinemesh://join?c=123456&h=evil.example.com/x"))
        assertNull(InviteLink.parse("not a link at all"))
    }

    @Test
    fun `a broken pin is dropped rather than trusted`() {
        val invite = InviteLink.parse("cinemesh://join?c=123456&h=10.0.0.2&p=zz")!!
        assertNull(invite.pin)
    }
}
