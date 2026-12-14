package com.cinemesh.core.library

import com.cinemesh.core.model.Cinemesh
import java.io.IOException
import java.security.MessageDigest

/**
 * A random-access byte source, small enough that a file, a `ParcelFileDescriptor` and an in-memory
 * array can all present the same face.
 *
 * [read] fills as much of `into` as it can starting at `offset` and returns how many bytes it
 * wrote. A short read is normal — a caller must never assume the array was filled — and `0` or a
 * negative count means the source ended before `offset` plus `into.size`.
 *
 * A plain interface rather than a `fun interface`: Kotlin allows the SAM form only when there is a
 * single abstract member, and a source needs both a length and a positioned read.
 */
interface SeekableInput {
    fun size(): Long
    fun read(offset: Long, into: ByteArray): Int
}

/**
 * The content identity from the contract: `SHA-256(size_le64 ‖ first 1 MiB ‖ last 1 MiB)`, where a
 * file smaller than two edges is hashed whole, once, after the size.
 *
 * The job is to recognise the same *file* on two phones, not the same film. A copied, renamed or
 * moved file is byte-identical and matches trivially, and the size gate alone rejects almost
 * everything unrelated. A re-encode differs in its head (encoder metadata, muxer tags) and in its
 * tail, so it correctly does not match, and the byte ranges of one would not have been
 * interchangeable with the other anyway.
 *
 * The cost is bounded at two edges per file whatever the file is, and that bound is bought with a
 * blind spot: **two files that differ only in the middle hash the same**. The bytes between the
 * first and last edge are never read, so swapping out a scene while keeping the length produces
 * an identical hash. That is accepted for what this feeds: a false match mis-suggests where a
 * title can be played and merges sources, never two files that both exist on one phone, and it
 * gives up no data. It is also not a security boundary — a peer may advertise any hash it likes
 * for its own file and only mislead the presentation of a title it already owns.
 */
object QuickHash {

    /** One reusable buffer, so hashing a folder allocates nothing per file beyond the digest. */
    private const val BUFFER_BYTES = 64 * 1024

    /**
     * @param edgeBytes bytes taken from each end; the contract constant unless a caller is
     *   deliberately trading accuracy for speed.
     * @return the 32 raw digest bytes. The wire and the local index store them as lowercase hex.
     */
    fun compute(input: SeekableInput, edgeBytes: Int = Cinemesh.QUICK_HASH_EDGE_BYTES): ByteArray {
        require(edgeBytes > 0) { "edgeBytes must be positive, was $edgeBytes" }
        val size = input.size()
        require(size >= 0) { "a SeekableInput cannot have a negative size, was $size" }

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(littleEndian64(size))

        val buffer = ByteArray(BUFFER_BYTES)
        val edge = edgeBytes.toLong()
        if (size <= 2 * edge) {
            // The two edges would overlap, so read the file once: no byte is counted twice.
            feed(digest, input, offset = 0, length = size, buffer = buffer)
        } else {
            feed(digest, input, offset = 0, length = edge, buffer = buffer)
            feed(digest, input, offset = size - edge, length = edge, buffer = buffer)
        }
        return digest.digest()
    }

    /**
     * Feeds [length] bytes starting at [start] into [digest]. Reads may be short and the last read
     * may reach past the sampled range, but only the requested bytes are digested.
     */
    private fun feed(
        digest: MessageDigest,
        input: SeekableInput,
        offset: Long,
        length: Long,
        buffer: ByteArray,
    ) {
        var position = offset
        var remaining = length
        while (remaining > 0) {
            val read = input.read(position, buffer)
            if (read <= 0) {
                throw IOException("input reported $length bytes from $offset but ended early")
            }
            val used = minOf(read.toLong(), remaining).toInt()
            digest.update(buffer, 0, used)
            position += read
            remaining -= used
        }
    }

    /** The size goes in little-endian, the way every device on the mesh reads it. */
    private fun littleEndian64(value: Long): ByteArray =
        ByteArray(Long.SIZE_BYTES) { index -> (value ushr (8 * index)).toByte() }
}
