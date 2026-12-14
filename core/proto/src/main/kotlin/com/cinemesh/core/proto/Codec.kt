package com.cinemesh.core.proto

/**
 * The only entry point to the control wire format: one frame in, one frame out.
 *
 * Parsing is total and blind to policy: a frame is bounded by
 * `Cinemesh.MAX_CONTROL_FRAME_BYTES` in `core:transport`, which closes the socket before the
 * bytes ever reach here. This object only guarantees that whatever bytes it is handed either
 * produce an [Envelope] or raise [ProtoError].
 */
object Codec {

    /**
     * Encodes a frame. Fields holding their proto3 default are omitted, which keeps a small
     * message small; the encoding is deterministic, so the same envelope always yields the same
     * bytes.
     */
    fun encode(envelope: Envelope): ByteArray = envelope.toWriter().toByteArray()

    /**
     * Decodes a frame. A frame with no `protocol` field is rejected: every message on this
     * channel is wrapped by the envelope, and a peer that omits the wrapper version is not
     * speaking v1 (contract section 3).
     */
    fun decode(bytes: ByteArray): Envelope = Envelope.read(Reader(bytes))
}
