package com.perfmon.core

/**
 * Converts a monotonic byte counter into a per-second rate.
 * Used for both directions of TrafficStats; a counter reset yields null rather than a spike.
 */
class RateMeter {

    private var lastValue: Long? = null
    private var lastAtMs: Long = 0L

    /** @return KiB per second, or null when no comparable previous sample exists. */
    fun update(valueBytes: Long, atMs: Long): Double? {
        val prevValue = lastValue
        val prevAt = lastAtMs
        lastValue = valueBytes
        lastAtMs = atMs
        if (prevValue == null) return null
        val elapsedMs = atMs - prevAt
        val deltaBytes = valueBytes - prevValue
        if (elapsedMs <= 0L || deltaBytes < 0L) return null
        return deltaBytes.toDouble() * 1000.0 / elapsedMs / 1024.0
    }

    fun reset() {
        lastValue = null
    }
}
