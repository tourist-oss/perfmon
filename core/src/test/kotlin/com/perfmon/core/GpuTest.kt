package com.perfmon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GpuTest {

    @Test
    fun `parses the kgsl counter pair`() {
        val busy = GpuBusyParser.parse("  1450000 8000000\n")!!
        assertEquals(1450000L, busy.busy)
        assertEquals(8000000L, busy.total)
    }

    @Test
    fun `rejects nonsense counters`() {
        assertNull(GpuBusyParser.parse("900 100"))
        assertNull(GpuBusyParser.parse("busy"))
    }

    @Test
    fun `idle gpu reports zero rather than missing`() {
        // KGSL prints "0 0" when nothing ran since the previous read.
        assertEquals(0.0, GpuBusyParser.parse("0      0")!!.percent, 0.001)
    }

    @Test
    fun `accepts the instantaneous percentage variant`() {
        assertEquals(63.0, GpuBusyParser.parsePercentage("63\n")!!, 0.001)
        assertNull(GpuBusyParser.parsePercentage("off"))
        assertNull(GpuBusyParser.parsePercentage("140"))
    }

    @Test
    fun `ratio is direct because kgsl resets the window on every read`() {
        // Real capture from an idle Adreno 620: 10514 / 1019175
        assertEquals(1.03, GpuBusyParser.parse("10514 1019175")!!.percent, 0.01)
        // A saturated GPU reports near 100%
        assertEquals(100.0, GpuBusyParser.parse("5000 5000")!!.percent, 0.001)
    }

    @Test
    fun `percent never exceeds one hundred`() {
        assertEquals(0.0, GpuBusyParser.parse("0 1000000")!!.percent, 0.001)
    }
}
