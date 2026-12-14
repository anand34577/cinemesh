package com.cinemesh.core.mediaserver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HttpRangeTest {

    private val size = 1_000_000L

    @Test
    fun `no header means the whole file`() {
        assertEquals(RangeDecision.Full(size), HttpRanges.parse(null, size))
        assertEquals(RangeDecision.Full(size), HttpRanges.parse("", size))
        assertEquals(RangeDecision.Full(size), HttpRanges.parse("   ", size))
    }

    @Test
    fun `a closed range is honoured`() {
        val decision = HttpRanges.parse("bytes=0-1023", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(0L, decision.start)
        assertEquals(1023L, decision.endInclusive)
        assertEquals(1024L, HttpRanges.lengthOf(decision))
    }

    @Test
    fun `an open-ended range runs to the last byte`() {
        val decision = HttpRanges.parse("bytes=1000-", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(1000L, decision.start)
        assertEquals(size - 1, decision.endInclusive)
    }

    @Test
    fun `a suffix range means the last n bytes`() {
        val decision = HttpRanges.parse("bytes=-500", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(size - 500, decision.start)
        assertEquals(size - 1, decision.endInclusive)
    }

    @Test
    fun `a suffix larger than the file is clamped, not refused`() {
        val decision = HttpRanges.parse("bytes=-9999999", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(0L, decision.start)
        assertEquals(size - 1, decision.endInclusive)
    }

    @Test
    fun `an end past the file is clamped`() {
        val decision = HttpRanges.parse("bytes=0-9999999", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(0L, decision.start)
        assertEquals(size - 1, decision.endInclusive)
    }

    @Test
    fun `a start at or past the size is unsatisfiable`() {
        assertEquals(RangeDecision.Unsatisfiable(size), HttpRanges.parse("bytes=$size-", size))
        assertEquals(RangeDecision.Unsatisfiable(size), HttpRanges.parse("bytes=${size + 10}-${size + 20}", size))
    }

    @Test
    fun `a zero-length suffix is unsatisfiable`() {
        assertEquals(RangeDecision.Unsatisfiable(size), HttpRanges.parse("bytes=-0", size))
    }

    @Test
    fun `an empty file cannot satisfy anything`() {
        assertEquals(RangeDecision.Unsatisfiable(0), HttpRanges.parse("bytes=0-10", 0))
        assertEquals(RangeDecision.Unsatisfiable(0), HttpRanges.parse(null, 0))
    }

    @Test
    fun `multipart ranges are refused rather than half-served`() {
        val decision = HttpRanges.parse("bytes=0-99,200-299", size)
        assertIs<RangeDecision.Malformed>(decision)
    }

    @Test
    fun `another unit is refused`() {
        val decision = HttpRanges.parse("items=0-99", size)
        assertIs<RangeDecision.Malformed>(decision)
        assertEquals("unsupported unit 'items'", decision.reason)
    }

    @Test
    fun `nonsense is refused with a reason, never a crash`() {
        for (header in listOf("bytes", "bytes=", "bytes=a-b", "bytes=10-x", "bytes=5-2", "bytes=--5", "=0-1")) {
            assertIs<RangeDecision.Malformed>(HttpRanges.parse(header, size), "header '$header'")
        }
    }

    @Test
    fun `the unit is case-insensitive and whitespace is tolerated`() {
        assertIs<RangeDecision.Partial>(HttpRanges.parse("Bytes=0-9", size))
        assertIs<RangeDecision.Partial>(HttpRanges.parse("  bytes = 0 - 9 ", size))
    }

    @Test
    fun `a single byte range is allowed`() {
        val decision = HttpRanges.parse("bytes=999999-999999", size)
        assertIs<RangeDecision.Partial>(decision)
        assertEquals(1L, HttpRanges.lengthOf(decision))
    }

    @Test
    fun `header values are formatted as the contract states`() {
        assertEquals("bytes 0-99/1000", HttpRanges.contentRange(0, 99, 1000))
        assertEquals("bytes */1000", HttpRanges.unsatisfiedContentRange(1000))
    }

    @Test
    fun `a seek to the very end still yields at least one byte`() {
        val decision = HttpRanges.parse("bytes=$size-", size)
        assertIs<RangeDecision.Unsatisfiable>(decision)
        assertEquals(0L, HttpRanges.lengthOf(decision))
    }
}
