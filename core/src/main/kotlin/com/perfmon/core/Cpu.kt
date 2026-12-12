package com.perfmon.core

/**
 * One `cpu` aggregate line from /proc/stat. All values are USER_HZ jiffies since boot,
 * so every percentage must be derived from a two-point difference.
 */
data class CpuTimes(
    val user: Long,
    val nice: Long,
    val system: Long,
    val idle: Long,
    val iowait: Long,
    val irq: Long,
    val softirq: Long,
    val steal: Long,
) {
    val total: Long get() = user + nice + system + idle + iowait + irq + softirq + steal

    /** Idle time including IO wait, which the kernel does not count as busy. */
    val idleTotal: Long get() = idle + iowait
}

object ProcStatParser {

    private val LINE = Regex(
        "^cpu\\d*\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)" +
            "(?:\\s+(\\d+))?(?:\\s+(\\d+))?(?:\\s+(\\d+))?(?:\\s+(\\d+))?"
    )

    /** Parses the aggregate `cpu ` line only, never `cpu0`. */
    fun parseAggregate(text: String): CpuTimes? =
        text.lineSequence().firstOrNull { it.startsWith("cpu ") }?.let(::parseLine)

    fun parseLine(line: String): CpuTimes? {
        val groups = LINE.find(line.trim())?.groupValues ?: return null
        fun field(index: Int): Long = groups.getOrNull(index)?.toLongOrNull() ?: 0L
        return CpuTimes(field(1), field(2), field(3), field(4), field(5), field(6), field(7), field(8))
    }

    /** Counts per-core lines such as `cpu0`, `cpu1`. */
    fun coreCount(text: String): Int? =
        text.lineSequence().count { it.length > 3 && it.startsWith("cpu") && it[3].isDigit() }
            .takeIf { it > 0 }
}

/** Turns successive [CpuTimes] snapshots into a whole-device utilisation percentage. */
class CpuUsageMeter {

    private var previous: CpuTimes? = null

    fun update(current: CpuTimes): Double? {
        val prev = previous
        previous = current
        if (prev == null) return null
        val totalDelta = current.total - prev.total
        val idleDelta = current.idleTotal - prev.idleTotal
        // A reboot or a wrapped counter invalidates the window instead of producing a fake reading.
        if (totalDelta <= 0L || idleDelta < 0L || idleDelta > totalDelta) return null
        return ((1.0 - idleDelta.toDouble() / totalDelta) * 100.0).coerceIn(0.0, 100.0)
    }

    fun reset() {
        previous = null
    }
}
