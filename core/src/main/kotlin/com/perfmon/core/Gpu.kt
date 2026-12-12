package com.perfmon.core

/**
 * Cumulative GPU busy accounting as exposed by Qualcomm's KGSL driver:
 * `/sys/class/kgsl/kgsl-3d0/gpubusy` prints "<busy> <total>".
 *
 * Important: the pair is **not** a lifetime counter. KGSL recomputes the window on every read,
 * so each read already describes "busy time vs elapsed time since the previous read". Diffing
 * two reads therefore produces negative deltas and no data — the value is a direct ratio.
 */
data class GpuBusy(val busy: Long, val total: Long) {

    val percent: Double
        get() = if (total == 0L) 0.0 else (busy.toDouble() / total * 100.0).coerceIn(0.0, 100.0)
}

object GpuBusyParser {

    fun parse(text: String): GpuBusy? {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size < 2) return null
        val busy = parts[0].toLongOrNull() ?: return null
        val total = parts[1].toLongOrNull() ?: return null
        // An idle GPU reports "0 0": no elapsed window means no work, i.e. 0%, not missing data.
        if (total < 0L || busy < 0L || busy > total) return null
        return GpuBusy(busy, total)
    }

    /** Some kernels expose an instantaneous 0-100 value instead of the counter pair. */
    fun parsePercentage(text: String): Double? =
        text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
}
