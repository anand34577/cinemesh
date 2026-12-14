package com.cinemesh.core.library

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.toLowerHex
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class QuickHashTest {

    /** The whole file in memory, so a test never needs a temporary file. */
    private class InMemoryInput(private val bytes: ByteArray) : SeekableInput {
        override fun size(): Long = bytes.size.toLong()

        override fun read(offset: Long, into: ByteArray): Int {
            if (offset >= bytes.size) return -1
            val count = minOf(into.size.toLong(), bytes.size - offset).toInt()
            System.arraycopy(bytes, offset.toInt(), into, 0, count)
            return count
        }
    }

    /** Deterministic filler, so a failure reproduces on every machine. */
    private fun bytes(size: Int, seed: Long): ByteArray {
        val out = ByteArray(size)
        var state = seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
        for (index in out.indices) {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            out[index] = (state ushr 33).toByte()
        }
        return out
    }

    private fun sha256(vararg chunks: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (chunk in chunks) digest.update(chunk)
        return digest.digest()
    }

    private fun littleEndian64(value: Long): ByteArray =
        ByteArray(Long.SIZE_BYTES) { index -> (value ushr (8 * index)).toByte() }

    private fun hash(input: SeekableInput): ByteArray = QuickHash.compute(input)

    private val edge = Cinemesh.QUICK_HASH_EDGE_BYTES

    @Test
    fun `the same bytes hash the same every time`() {
        val data = bytes(3 * edge + 17, seed = 1)
        assertContentEquals(hash(InMemoryInput(data)), hash(InMemoryInput(data)))
    }

    @Test
    fun `two arrays with identical content hash equally`() {
        val first = bytes(2_048, seed = 2)
        val second = first.copyOf()
        assertContentEquals(hash(InMemoryInput(first)), hash(InMemoryInput(second)))
    }

    @Test
    fun `a difference in the first byte changes the hash`() {
        val original = bytes(3 * edge, seed = 3)
        val altered = original.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertNotEquals(hash(InMemoryInput(original)).toLowerHex(), hash(InMemoryInput(altered)).toLowerHex())
    }

    @Test
    fun `a difference in the last byte changes the hash`() {
        val original = bytes(3 * edge, seed = 4)
        val altered = original.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        assertNotEquals(hash(InMemoryInput(original)).toLowerHex(), hash(InMemoryInput(altered)).toLowerHex())
    }

    @Test
    fun `a difference at the very end of the head edge changes the hash`() {
        val data = bytes(3 * edge, seed = 5)
        val altered = data.copyOf().also { it[edge - 1] = (it[edge - 1] + 1).toByte() }
        assertNotEquals(hash(InMemoryInput(data)).toLowerHex(), hash(InMemoryInput(altered)).toLowerHex())
    }

    @Test
    fun `the unsampled middle is not read, so a middle-only difference matches`() {
        // The documented false positive: this is the price of hashing two edges instead of a file.
        val data = bytes(3 * edge, seed = 6)
        val altered = data.copyOf().also { it[edge + edge / 2] = (it[edge + edge / 2] + 1).toByte() }
        assertContentEquals(hash(InMemoryInput(data)), hash(InMemoryInput(altered)))
    }

    @Test
    fun `a file smaller than two edges is hashed once after the size`() {
        val data = bytes(2 * edge - 1, seed = 7)
        val expected = sha256(littleEndian64(data.size.toLong()), data)
        assertContentEquals(expected, hash(InMemoryInput(data)))
    }

    @Test
    fun `a file larger than two edges hashes the size then the head then the tail`() {
        val data = bytes(3 * edge + 123, seed = 8)
        val expected = sha256(
            littleEndian64(data.size.toLong()),
            data.copyOfRange(0, edge),
            data.copyOfRange(data.size - edge, data.size),
        )
        assertContentEquals(expected, hash(InMemoryInput(data)))
    }

    @Test
    fun `a file of exactly two edges hashes its bytes once`() {
        val data = bytes(2 * edge, seed = 9)
        val expected = sha256(littleEndian64(data.size.toLong()), data)
        assertContentEquals(expected, hash(InMemoryInput(data)))
    }

    @Test
    fun `the sampled ranges follow a non-default edge size`() {
        val data = bytes(64, seed = 10)
        val expected = sha256(
            littleEndian64(data.size.toLong()),
            data.copyOfRange(0, 4),
            data.copyOfRange(60, 64),
        )
        assertContentEquals(expected, QuickHash.compute(InMemoryInput(data), edgeBytes = 4))
    }

    @Test
    fun `the default edge size is the contract constant`() {
        assertEquals(1_048_576, edge)
    }

    @Test
    fun `the output is 32 bytes, which is 64 hex characters`() {
        val hex = hash(InMemoryInput(bytes(1_000, seed = 11))).toLowerHex()
        assertEquals(64, hex.length)
        assertEquals(32, hash(InMemoryInput(bytes(1_000, seed = 11))).size)
    }

    @Test
    fun `an empty file hashes its zero size`() {
        val expected = sha256(littleEndian64(0L))
        assertContentEquals(expected, hash(InMemoryInput(ByteArray(0))))
    }

    @Test
    fun `a size change alone changes the hash`() {
        val shorter = bytes(1_000, seed = 12)
        val longer = bytes(1_001, seed = 12)
        assertNotEquals(hash(InMemoryInput(shorter)).toLowerHex(), hash(InMemoryInput(longer)).toLowerHex())
    }
}
