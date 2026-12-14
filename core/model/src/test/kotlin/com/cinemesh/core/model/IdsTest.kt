package com.cinemesh.core.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.random.Random

class CrockfordBase32Test {

    @Test
    fun `sixteen bytes encode to twenty-six characters`() {
        val bytes = ByteArray(16) { (it + 1).toByte() }
        assertEquals(26, CrockfordBase32.encode(bytes).length)
    }

    @Test
    fun `eight bytes encode to thirteen characters`() {
        assertEquals(13, CrockfordBase32.encode(ByteArray(8) { 0x7F }).length)
    }

    @Test
    fun `round trip holds for random payloads`() {
        val random = Random(20_240_614)
        repeat(1_000) {
            val bytes = random.nextBytes(16)
            assertContentEquals(bytes, CrockfordBase32.decode(CrockfordBase32.encode(bytes)))
        }
    }

    @Test
    fun `zero bytes encode to zeros`() {
        assertEquals("0".repeat(26), CrockfordBase32.encode(ByteArray(16)))
        assertContentEquals(ByteArray(16), CrockfordBase32.decode("0".repeat(26)))
    }

    @Test
    fun `human aliases decode as the contract says`() {
        val one = "1" + "0".repeat(25)
        val expected = CrockfordBase32.decode(one)
        for (alias in listOf("i", "l", "I", "L")) {
            assertContentEquals(expected, CrockfordBase32.decode(alias + "0".repeat(25)), "alias $alias")
        }
        val zeros = CrockfordBase32.decode("0".repeat(26))
        for (alias in listOf("o", "O")) {
            assertContentEquals(zeros, CrockfordBase32.decode(alias + "0".repeat(25)), "alias $alias")
        }
        assertContentEquals(zeros, CrockfordBase32.decode("O".repeat(26)))
    }

    @Test
    fun `an excluded letter is rejected`() {
        assertFailsWith<IllegalArgumentException> { CrockfordBase32.decode("9u9") }
    }

    @Test
    fun `non-zero padding bits are rejected`() {
        // 26 characters carry 130 bits; the trailing 2 must be zero.
        assertFailsWith<IllegalArgumentException> { CrockfordBase32.decode("0".repeat(25) + "z") }
    }

    @Test
    fun `random round trip for every length from one to thirty-two bytes`() {
        val random = Random(7)
        for (size in 1..32) {
            val bytes = random.nextBytes(size)
            assertContentEquals(bytes, CrockfordBase32.decode(CrockfordBase32.encode(bytes)), "size $size")
        }
    }
}

class IdsTest {

    @Test
    fun `device id from sixteen bytes has the documented length`() {
        val id = DeviceId.of(ByteArray(16) { it.toByte() })
        assertEquals(DeviceId.LENGTH, id.value.length)
        assertEquals(id.value, id.toString())
    }

    @Test
    fun `room and group ids are thirteen characters`() {
        assertEquals(RoomId.LENGTH, RoomId.of(ByteArray(8)).value.length)
        assertEquals(GroupId.LENGTH, GroupId.of(ByteArray(8)).value.length)
    }

    @Test
    fun `wrong byte counts are refused rather than truncated`() {
        assertFailsWith<IllegalArgumentException> { DeviceId.of(ByteArray(15)) }
        assertFailsWith<IllegalArgumentException> { MediaId.of(ByteArray(17)) }
        assertFailsWith<IllegalArgumentException> { RoomId.of(ByteArray(16)) }
    }

    @Test
    fun `a malformed id cannot be constructed`() {
        assertFailsWith<IllegalArgumentException> { MediaId("tooshort") }
    }

    @Test
    fun `an empty join secret id means code mode`() {
        assertEquals("", JoinSecretId.CODE_MODE.value)
        assertEquals(JoinSecretId.LENGTH, JoinSecretId.of(ByteArray(8)).value.length)
        assertTrue(JoinSecretId.CODE_MODE.value.isEmpty())
    }

    @Test
    fun `parsing normalises case and whitespace`() {
        val text = CrockfordBase32.encode(ByteArray(16) { 0x2A })
        assertEquals(text, DeviceId.parse("  ${text.uppercase()}  ").value)
    }
}
