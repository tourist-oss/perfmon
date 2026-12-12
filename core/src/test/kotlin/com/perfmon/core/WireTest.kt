package com.perfmon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireTest {

    @Test
    fun `rate needs two samples`() {
        val meter = RateMeter()
        assertNull(meter.update(1_000_000L, 0L))
        // 1 MiB over one second => 1024 KiB/s
        assertEquals(1024.0, meter.update(2_048_576L, 1000L)!!, 0.001)
    }

    @Test
    fun `rate accounts for a non one second interval`() {
        val meter = RateMeter()
        meter.update(0L, 0L)
        assertEquals(512.0, meter.update(1_048_576L, 2000L)!!, 0.001)
    }

    @Test
    fun `counter reset yields no rate`() {
        val meter = RateMeter()
        meter.update(5_000_000L, 0L)
        assertNull(meter.update(10L, 1000L))
    }

    @Test
    fun `snapshot omits absent metrics instead of sending zero`() {
        val line = Wire.encode(DeviceSnapshot(ts = 1234L, wallTs = 5678L))
        assertTrue(line.contains("\"ts\":1234"))
        assertTrue(!line.contains("gpuPercent"))
        assertTrue(line.contains("\"samplingMode\":\"full\""))
    }

    @Test
    fun `snapshot round trips`() {
        val original = DeviceSnapshot(
            ts = 1L,
            wallTs = 2L,
            cpuPercent = 37.5,
            cpuCount = 8,
            cpuFreqKhz = listOf(2803200, 2400000, 1804800),
            ramTotalMb = 7637L,
            ramUsedMb = 4722L,
            netRxKbS = 12.5,
            netTxKbS = 3.25,
            netRxTotal = 900L,
            netTxTotal = 100L,
            gpuPercent = 41.0,
            gpuFreqKhz = 578000,
            gpuModel = "Adreno620",
            storageTotalMb = 122070L,
            storageUsedMb = 91552L,
            samplingMode = DeviceSnapshot.MODE_FULL,
        )
        val decoded = Wire.decodeSnapshot(Wire.encode(original))!!
        assertEquals(original, decoded)
    }

    @Test
    fun `hello frame carries protocol version`() {
        val line = Wire.encode(
            HelloFrame(device = "realme", model = "RMX3370", sdk = 31, cores = 8, intervalMs = 1000)
        )
        assertTrue(line.contains("\"v\":1"))
        assertTrue(line.contains("\"type\":\"hello\""))
    }
}
