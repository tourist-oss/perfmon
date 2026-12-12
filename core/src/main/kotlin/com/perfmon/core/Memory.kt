package com.perfmon.core

/** Values come from /proc/meminfo and are expressed in kB (really KiB). */
data class MemInfo(val totalKb: Long, val availableKb: Long) {

    val usedKb: Long get() = (totalKb - availableKb).coerceAtLeast(0L)

    val totalMb: Long get() = totalKb / 1024L

    val usedMb: Long get() = usedKb / 1024L
}

object MemInfoParser {

    /**
     * MemAvailable is missing before Linux 3.14, so fall back to MemFree + Buffers + Cached,
     * which is what the kernel itself uses to compute MemAvailable.
     */
    fun parse(text: String): MemInfo? {
        var total: Long? = null
        var available: Long? = null
        var free: Long? = null
        var buffers: Long? = null
        var cached: Long? = null

        for (line in text.lineSequence()) {
            val key = line.substringBefore(':', "")
            val value = line.substringAfter(':', "").trim().substringBefore(' ').toLongOrNull() ?: continue
            when (key) {
                "MemTotal" -> total = value
                "MemAvailable" -> available = value
                "MemFree" -> free = value
                "Buffers" -> buffers = value
                "Cached" -> cached = value
            }
        }

        val totalKb = total ?: return null
        val availableKb = available
            ?: free?.let { it + (buffers ?: 0L) + (cached ?: 0L) }
            ?: return null
        if (totalKb <= 0L) return null
        return MemInfo(totalKb, availableKb.coerceIn(0L, totalKb))
    }
}

/** Total and used bytes of a filesystem, typically /data. */
data class StorageStat(val totalMb: Long, val usedMb: Long)

object StorageStatParser {

    fun fromBytes(totalBytes: Long, availableBytes: Long): StorageStat? {
        if (totalBytes <= 0L) return null
        val totalMb = totalBytes / MEBIBYTE
        val usedMb = (totalBytes - availableBytes.coerceAtLeast(0L)) / MEBIBYTE
        return StorageStat(totalMb, usedMb.coerceIn(0L, totalMb))
    }

    private const val MEBIBYTE = 1024L * 1024L
}
