package com.perfmon

import android.net.TrafficStats
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import com.perfmon.core.CpuUsageMeter
import com.perfmon.core.DeviceSnapshot
import com.perfmon.core.GpuBusyParser
import com.perfmon.core.MemInfoParser
import com.perfmon.core.ProcStatParser
import com.perfmon.core.RateMeter
import com.perfmon.core.StorageStatParser
import java.io.File

/**
 * Whole-device sampler.
 *
 * Network, memory and storage are readable by an ordinary app. CPU and GPU are not: SELinux
 * denies `/proc/stat` and the KGSL busy counter to untrusted apps, so those fall back to the
 * Shizuku-backed shell process. A direct file read is always attempted first because it is free.
 *
 * Whether a GPU exists is decided by the sysfs *directory*, never by whether this app can read
 * individual nodes — the nodes are exactly what get denied, and treating that denial as "no GPU"
 * would silently disable the privileged fallback.
 */
class AndroidProbe {

    private val cpuMeter = CpuUsageMeter()
    private val rxMeter = RateMeter()
    private val txMeter = RateMeter()

    private val cores: Int = Runtime.getRuntime().availableProcessors()
    private val coreFreqPaths: List<String> =
        (0 until cores).map { "/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq" }

    val gpuSource: GpuSource = GpuSource.detect()

    fun helloModel(): String = "${Build.BRAND} ${Build.MODEL}"

    fun sample(): DeviceSnapshot {
        val now = SystemClock.elapsedRealtime()

        var statText = readText(PROC_STAT)
        var busyText = if (gpuSource.present) readText(Kgsl.BUSY) else null
        var percentText = if (gpuSource.present) readText(Kgsl.PERCENT) else null
        var loadText = if (gpuSource.present) readText(Kgsl.LOAD) else null
        var clockText = gpuSource.clockPath?.let(::readText)

        val cpuMissing = statText == null
        val gpuMissing = gpuSource.present && busyText == null && percentText == null && loadText == null
        if ((cpuMissing || gpuMissing) && ShizukuShell.isReady) {
            ShizukuShell.readProbeBundle()?.let { remote ->
                if (statText == null) statText = remote.cpuStat
                if (busyText == null) busyText = remote.gpuBusy
                if (percentText == null) percentText = remote.gpuPercent
                if (loadText == null) loadText = remote.gpuLoad
                if (clockText == null) clockText = remote.gpuClock
            }
        }

        val cpuPercent = statText
            ?.let(ProcStatParser::parseAggregate)
            ?.let(cpuMeter::update)
        val cpuCount = statText?.let(ProcStatParser::coreCount) ?: cores
        val freqs = readCoreFrequencies()

        val mem = readText(PROC_MEMINFO)?.let(MemInfoParser::parse)

        val rxTotal = TrafficStats.getTotalRxBytes()
        val txTotal = TrafficStats.getTotalTxBytes()
        val rxRate = if (rxTotal >= 0) rxMeter.update(rxTotal, now) else null
        val txRate = if (txTotal >= 0) txMeter.update(txTotal, now) else null

        val storage = runCatching { StatFs("/data") }.getOrNull()?.let {
            StorageStatParser.fromBytes(it.totalBytes, it.availableBytes)
        }

        val gpuPercent = when {
            busyText != null -> GpuBusyParser.parse(busyText)?.percent
            percentText != null -> GpuBusyParser.parsePercentage(percentText)
            loadText != null -> GpuBusyParser.parsePercentage(loadText)
            else -> null
        }
        val gpuFreq = clockText?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { (it / 1000L).toInt() }

        val mode = when {
            gpuPercent != null && cpuPercent != null -> DeviceSnapshot.MODE_FULL
            cpuPercent != null || mem != null -> DeviceSnapshot.MODE_NO_GPU
            else -> DeviceSnapshot.MODE_DEGRADED
        }

        return DeviceSnapshot(
            ts = now,
            wallTs = System.currentTimeMillis(),
            cpuPercent = cpuPercent,
            cpuCount = cpuCount,
            cpuFreqKhz = freqs,
            ramTotalMb = mem?.totalMb,
            ramUsedMb = mem?.usedMb,
            netRxKbS = rxRate,
            netTxKbS = txRate,
            netRxTotal = rxTotal.takeIf { it >= 0 },
            netTxTotal = txTotal.takeIf { it >= 0 },
            gpuPercent = gpuPercent,
            gpuFreqKhz = gpuFreq,
            gpuModel = gpuSource.model,
            storageTotalMb = storage?.totalMb,
            storageUsedMb = storage?.usedMb,
            samplingMode = mode,
        )
    }

    private fun readCoreFrequencies(): List<Int>? {
        val values = coreFreqPaths.map { path ->
            readText(path)?.trim()?.toIntOrNull() ?: return null
        }
        return values.takeIf { it.any { khz -> khz > 0 } }
    }

    private fun readText(path: String): String? =
        runCatching { File(path).readText() }.getOrNull()

    companion object {
        private const val PROC_STAT = "/proc/stat"
        private const val PROC_MEMINFO = "/proc/meminfo"
    }
}

/** Qualcomm KGSL sysfs layout. Existence is checked on the directory, not on each node. */
internal object Kgsl {
    const val DIR = "/sys/class/kgsl/kgsl-3d0"
    const val BUSY = "$DIR/gpubusy"
    const val PERCENT = "$DIR/gpu_busy_percentage"
    const val LOAD = "$DIR/devfreq/gpu_load"
    const val MODEL = "$DIR/gpu_model"
    val CLOCK_CANDIDATES = listOf(
        "$DIR/gpuclk",
        "$DIR/devfreq/cur_freq",
        "$DIR/gpu_clock",
    )
}

data class GpuSource(
    val present: Boolean,
    val clockPath: String?,
    val model: String?,
) {
    companion object {
        fun detect(): GpuSource {
            val present = runCatching { File(Kgsl.DIR).exists() }.getOrDefault(false)
            val model = runCatching { File(Kgsl.MODEL).readText().trim() }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
            val clock = if (!present) null else {
                Kgsl.CLOCK_CANDIDATES.firstOrNull { runCatching { File(it).exists() }.getOrDefault(false) }
            }
            return GpuSource(present, clock, model)
        }
    }
}
