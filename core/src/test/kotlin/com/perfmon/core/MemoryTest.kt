package com.perfmon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MemoryTest {

    @Test
    fun `reads MemTotal and MemAvailable`() {
        val text = """
            MemTotal:        7820544 kB
            MemFree:          402160 kB
            MemAvailable:    2984816 kB
            Buffers:           12044 kB
            Cached:          1900128 kB
        """.trimIndent()

        val info = MemInfoParser.parse(text)!!
        assertEquals(7820544L, info.totalKb)
        assertEquals(2984816L, info.availableKb)
        assertEquals(4835728L, info.usedKb)
        assertEquals(7637L, info.totalMb)
        assertEquals(4722L, info.usedMb)
    }

    @Test
    fun `falls back to free plus buffers plus cached when MemAvailable is absent`() {
        val text = """
            MemTotal:        1000000 kB
            MemFree:          100000 kB
            Buffers:           50000 kB
            Cached:           150000 kB
        """.trimIndent()

        assertEquals(300000L, MemInfoParser.parse(text)!!.availableKb)
    }

    @Test
    fun `missing total cannot be guessed`() {
        assertNull(MemInfoParser.parse("MemFree: 42 kB"))
    }

    @Test
    fun `storage converts bytes to mebibytes`() {
        val stat = StorageStatParser.fromBytes(128_000_000_000L, 32_000_000_000L)!!
        assertEquals(122070L, stat.totalMb)
        assertEquals(91552L, stat.usedMb)
    }

    @Test
    fun `storage rejects a zero total`() {
        assertNull(StorageStatParser.fromBytes(0L, 0L))
    }
}
