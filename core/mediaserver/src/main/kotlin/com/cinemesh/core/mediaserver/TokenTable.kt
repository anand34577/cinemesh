package com.cinemesh.core.mediaserver

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.StreamToken
import java.security.SecureRandom
import java.util.Base64

enum class TokenCheck {
    VALID,

    /** Never issued here, or forgotten after a restart. */
    UNKNOWN,

    /** Past its expiry; the viewer should renew over the control channel and retry once. */
    EXPIRED,

    /** A real token, but not for this title or this viewer. */
    WRONG_BINDING,

    /** Deliberately killed by the owner, a revocation, or a policy change. */
    REVOKED,
}

data class StreamGrant(
    val token: StreamToken,
    val mediaId: MediaId,
    val viewer: DeviceId,
    val purpose: StreamPurpose,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
)

/**
 * The token table (contract rules `R2` and section 4.6).
 *
 * A token is a *narrowing* of a request, never a permission: it binds one viewer to one title
 * for a short life, and every use is still checked against the current grant table by the
 * caller. That is what lets a revocation stop an in-flight stream — the grant check fails even
 * though the token is unexpired.
 *
 * The table lives in memory and dies with the process. A restart therefore invalidates every
 * token, which is safe: a viewer that loses its stream reopens one, and a token that outlived
 * a restart would be a token nobody is watching for.
 */
class TokenTable(
    private val nowMs: () -> Long,
    private val ttlMs: Long = Cinemesh.STREAM_TOKEN_TTL_MS,
    private val random: SecureRandom = SecureRandom(),
) {
    private val grants = HashMap<String, StreamGrant>()
    private val revoked = HashSet<String>()

    @Synchronized
    fun issue(
        mediaId: MediaId,
        viewer: DeviceId,
        purpose: StreamPurpose,
    ): StreamGrant {
        val now = nowMs()
        val grant = StreamGrant(
            token = StreamToken(newToken()),
            mediaId = mediaId,
            viewer = viewer,
            purpose = purpose,
            issuedAtMs = now,
            expiresAtMs = now + ttlMs,
        )
        grants[grant.token.value] = grant
        return grant
    }

    @Synchronized
    fun check(token: StreamToken, mediaId: MediaId, viewer: DeviceId): TokenCheck {
        // Revocation is checked first: a revoked token must read as REVOKED, not as UNKNOWN,
        // because the two mean different things to the viewer's player (stop vs renegotiate).
        if (token.value in revoked) return TokenCheck.REVOKED
        val grant = grants[token.value] ?: return TokenCheck.UNKNOWN
        if (grant.viewer != viewer || grant.mediaId != mediaId) return TokenCheck.WRONG_BINDING
        if (nowMs() >= grant.expiresAtMs) return TokenCheck.EXPIRED
        return TokenCheck.VALID
    }

    /**
     * The same check for an HTTP request, where the viewer is not in the URL.
     *
     * The token was handed to exactly one viewer over that viewer's own TLS connection, so
     * "which viewer is this" is answered by the socket rather than by a parameter. What this
     * method enforces is the part that still matters per request: the token is for this title,
     * alive, and not killed.
     */
    @Synchronized
    fun checkForMedia(token: StreamToken, mediaId: MediaId): TokenCheck {
        if (token.value in revoked) return TokenCheck.REVOKED
        val grant = grants[token.value] ?: return TokenCheck.UNKNOWN
        if (grant.mediaId != mediaId) return TokenCheck.WRONG_BINDING
        if (nowMs() >= grant.expiresAtMs) return TokenCheck.EXPIRED
        return TokenCheck.VALID
    }

    /**
     * Extends a live token. A token that has already expired cannot be renewed: the viewer must
     * ask for a new one, which re-runs the permission check that a bare extension would skip.
     */
    @Synchronized
    fun renew(token: StreamToken, mediaId: MediaId, viewer: DeviceId): StreamGrant? {
        if (check(token, mediaId, viewer) != TokenCheck.VALID) return null
        val existing = grants.getValue(token.value)
        val renewed = existing.copy(expiresAtMs = nowMs() + ttlMs)
        grants[token.value] = renewed
        return renewed
    }

    /** Ends one stream now: the next request with this token is refused. */
    @Synchronized
    fun revoke(token: StreamToken): Boolean {
        val removed = grants.remove(token.value)
        if (removed != null) revoked += token.value
        return removed != null
    }

    /** Ends every stream belonging to one device: "remove this person" (M2). */
    @Synchronized
    fun revokeAllFor(viewer: DeviceId): Int {
        val doomed = grants.values.filter { it.viewer == viewer }.map { it.token.value }
        doomed.forEach {
            grants.remove(it)
            revoked += it
        }
        return doomed.size
    }

    /** Tears down everything: "stop sharing" (M2). */
    @Synchronized
    fun revokeAll(): Int {
        val count = grants.size
        revoked += grants.keys
        grants.clear()
        return count
    }

    /**
     * Ends every stream of one title, whoever is watching it.
     *
     * This is the owner's "unshare" reaching someone who is already watching. The grant row is gone,
     * so the next request would be refused anyway, but a player holding an open connection would
     * keep reading the bytes it had already negotiated. Revoking the token turns the next request
     * into a `403 TOKEN_REVOKED`, which is a stop with the right sentence on the other phone.
     *
     * @return how many streams were live when the title was withdrawn.
     */
    @Synchronized
    fun revokeForMedia(mediaId: MediaId): Int {
        val doomed = grants.values.filter { it.mediaId == mediaId }.map { it.token.value }
        doomed.forEach {
            grants.remove(it)
            revoked += it
        }
        return doomed.size
    }

    /**
     * Drops grants that expired long ago, so a host that shares for hours does not accumulate
     * them. The grace period matters: a player that renews a little late must still see
     * `EXPIRED` (and so retry once) rather than `UNKNOWN` (and so give up).
     */
    @Synchronized
    fun sweep(graceMs: Long = ttlMs * 10): Int {
        val cutoff = nowMs() - graceMs
        val stale = grants.values.filter { it.expiresAtMs < cutoff }.map { it.token.value }
        stale.forEach { grants.remove(it) }
        return stale.size
    }

    @Synchronized
    fun activeCount(): Int = grants.size

    @Synchronized
    fun grantFor(token: StreamToken): StreamGrant? = grants[token.value]

    @Synchronized
    fun millisRemaining(token: StreamToken): Long? {
        val grant = grants[token.value] ?: return null
        return (grant.expiresAtMs - nowMs()).coerceAtLeast(0)
    }

    /** True when the viewer should start renewing, per `STREAM_TOKEN_RENEW_AT_MS`. */
    @Synchronized
    fun needsRenewal(token: StreamToken): Boolean {
        val remaining = millisRemaining(token) ?: return false
        return remaining <= Cinemesh.STREAM_TOKEN_RENEW_AT_MS
    }

    private fun newToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
