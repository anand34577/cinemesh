package com.cinemesh.core.mediaserver

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.StreamToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TokenTableTest {

    private var now = 1_000_000L
    private val table = TokenTable(nowMs = { now })

    private val viewer = DeviceId.of(ByteArray(16) { 0x0A })
    private val otherViewer = DeviceId.of(ByteArray(16) { 0x0B })
    private val media = MediaId.of(ByteArray(16) { 0x0C })
    private val otherMedia = MediaId.of(ByteArray(16) { 0x0D })

    private fun issue(viewer: DeviceId = this.viewer, media: MediaId = this.media) =
        table.issue(media, viewer, StreamPurpose.IN_APP)

    @Test
    fun `a fresh token is valid for its own title and viewer`() {
        val grant = issue()
        assertEquals(TokenCheck.VALID, table.check(grant.token, media, viewer))
        assertEquals(Cinemesh.STREAM_TOKEN_TTL_MS, grant.expiresAtMs - grant.issuedAtMs)
        assertEquals(1, table.activeCount())
    }

    @Test
    fun `tokens are 32 random bytes in base64url, so two never collide`() {
        val a = issue().token.value
        val b = issue().token.value
        assertEquals(43, a.length)
        assertFalse(a.contains('+'))
        assertFalse(a.contains('/'))
        assertTrue(a != b)
    }

    @Test
    fun `a token does not transfer between titles or viewers`() {
        val grant = issue()
        assertEquals(TokenCheck.WRONG_BINDING, table.check(grant.token, otherMedia, viewer))
        assertEquals(TokenCheck.WRONG_BINDING, table.check(grant.token, media, otherViewer))
    }

    @Test
    fun `an invented token is unknown`() {
        assertEquals(TokenCheck.UNKNOWN, table.check(StreamToken("not-a-real-token"), media, viewer))
    }

    @Test
    fun `a token expires on schedule and says so distinctly`() {
        val grant = issue()
        now += Cinemesh.STREAM_TOKEN_TTL_MS - 1
        assertEquals(TokenCheck.VALID, table.check(grant.token, media, viewer))
        now += 1
        assertEquals(TokenCheck.EXPIRED, table.check(grant.token, media, viewer))
    }

    @Test
    fun `renewal extends a live token`() {
        val grant = issue()
        now += Cinemesh.STREAM_TOKEN_TTL_MS / 2
        assertTrue(table.needsRenewal(grant.token))

        val renewed = table.renew(grant.token, media, viewer)
        assertNotNull(renewed)
        assertEquals(now + Cinemesh.STREAM_TOKEN_TTL_MS, renewed.expiresAtMs)
        assertEquals(TokenCheck.VALID, table.check(grant.token, media, viewer))
    }

    @Test
    fun `an expired token cannot be renewed, so permission is checked again`() {
        val grant = issue()
        now += Cinemesh.STREAM_TOKEN_TTL_MS + 1
        assertNull(table.renew(grant.token, media, viewer))
        assertEquals(TokenCheck.EXPIRED, table.check(grant.token, media, viewer))
    }

    @Test
    fun `renewal is refused for the wrong viewer`() {
        val grant = issue()
        assertNull(table.renew(grant.token, media, otherViewer))
    }

    @Test
    fun `renewal is offered only inside the renewal window`() {
        val grant = issue()
        assertFalse(table.needsRenewal(grant.token))
        now += Cinemesh.STREAM_TOKEN_TTL_MS - Cinemesh.STREAM_TOKEN_RENEW_AT_MS
        assertTrue(table.needsRenewal(grant.token))
    }

    @Test
    fun `a revoked token reads as revoked, not unknown`() {
        val grant = issue()
        assertTrue(table.revoke(grant.token))
        assertEquals(TokenCheck.REVOKED, table.check(grant.token, media, viewer))
        assertEquals(0, table.activeCount())
        assertFalse(table.revoke(grant.token))
    }

    @Test
    fun `removing a person kills every stream of theirs and nobody else's`() {
        val mine = issue()
        val mineAgain = issue()
        val theirs = issue(viewer = otherViewer)

        assertEquals(2, table.revokeAllFor(viewer))
        assertEquals(TokenCheck.REVOKED, table.check(mine.token, media, viewer))
        assertEquals(TokenCheck.REVOKED, table.check(mineAgain.token, media, viewer))
        assertEquals(TokenCheck.VALID, table.check(theirs.token, media, otherViewer))
    }

    @Test
    fun `stopping all sharing empties the table`() {
        issue()
        issue(viewer = otherViewer)
        assertEquals(2, table.revokeAll())
        assertEquals(0, table.activeCount())
    }

    @Test
    fun `sweeping keeps recent expiries distinguishable`() {
        val grant = issue()
        now += Cinemesh.STREAM_TOKEN_TTL_MS + 1
        assertEquals(0, table.sweep())
        // Still EXPIRED, because a player renewing late deserves a retry rather than a dead end.
        assertEquals(TokenCheck.EXPIRED, table.check(grant.token, media, viewer))

        now += Cinemesh.STREAM_TOKEN_TTL_MS * 10
        assertEquals(1, table.sweep())
        assertEquals(TokenCheck.UNKNOWN, table.check(grant.token, media, viewer))
    }

    @Test
    fun `millis remaining never goes negative`() {
        val grant = issue()
        assertEquals(Cinemesh.STREAM_TOKEN_TTL_MS, table.millisRemaining(grant.token))
        now += Cinemesh.STREAM_TOKEN_TTL_MS * 5
        assertEquals(0L, table.millisRemaining(grant.token))
        assertNull(table.millisRemaining(StreamToken("unknown")))
    }

    @Test
    fun `the grant can be looked up for reporting`() {
        val grant = issue()
        val found = table.grantFor(grant.token)
        assertNotNull(found)
        assertEquals(viewer, found.viewer)
        assertEquals(StreamPurpose.IN_APP, found.purpose)
    }
}
