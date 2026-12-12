package com.perfmon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CpuTest {

    private val sample = """
        cpu  1200 340 780 98000 120 30 40 0 0 0
        cpu0 300 80 200 24000 30 10 12 0 0 0
        cpu1 300 90 190 24500 30 8 10 0 0 0
        cpu2 300 85 200 24500 30 6 9 0 0 0
        cpu3 300 85 190 25000 30 6 9 0 0 0
        intr 12345678
        ctxt 87654321
    """.trimIndent()

    @Test
    fun `parses aggregate line and ignores per-core lines`() {
        val times = ProcStatParser.parseAggregate(sample)!!
        assertEquals(1200L, times.user)
        assertEquals(340L, times.nice)
        assertEquals(98000L, times.idle)
        assertEquals(120L, times.iowait)
        assertEquals(100510L, times.total)
        assertEquals(98120L, times.idleTotal)
    }

    @Test
    fun `counts cores from cpuN lines`() {
        assertEquals(4, ProcStatParser.coreCount(sample))
    }

    @Test
    fun `short kernel line without iowait still parses`() {
        val times = ProcStatParser.parseLine("cpu  100 0 50 850")!!
        assertEquals(1000L, times.total)
        assertEquals(850L, times.idleTotal)
        assertEquals(0L, times.steal)
    }

    @Test
    fun `first sample yields no percentage`() {
        assertNull(CpuUsageMeter().update(ProcStatParser.parseAggregate(sample)!!))
    }

    @Test
    fun `usage is derived from the idle delta`() {
        val meter = CpuUsageMeter()
        meter.update(CpuTimes(0, 0, 0, 1000, 0, 0, 0, 0))
        // 200 jiffies of busy work against 800 of idle => 20%
        val percent = meter.update(CpuTimes(150, 0, 50, 1800, 0, 0, 0, 0))
        assertEquals(20.0, percent!!, 0.001)
    }

    @Test
    fun `counter reset is rejected instead of reported`() {
        val meter = CpuUsageMeter()
        meter.update(CpuTimes(500, 0, 500, 5000, 0, 0, 0, 0))
        assertNull(meter.update(CpuTimes(10, 0, 10, 100, 0, 0, 0, 0)))
    }

    @Test
    fun `usage never exceeds one hundred percent`() {
        val meter = CpuUsageMeter()
        meter.update(CpuTimes(0, 0, 0, 0, 0, 0, 0, 0))
        val percent = meter.update(CpuTimes(100, 0, 100, 0, 0, 0, 0, 0))
        assertTrue(percent!! <= 100.0)
    }
}
