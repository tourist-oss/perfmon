package com.perfmon.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Whole-device sample. Every field except [ts] and [wallTs] is nullable on purpose:
 * a metric the platform refuses to expose must stay absent instead of being reported as 0.
 */
@Serializable
data class DeviceSnapshot(
    val type: String = TYPE,
    val ts: Long,
    val wallTs: Long,
    val cpuPercent: Double? = null,
    val cpuCount: Int? = null,
    val cpuFreqKhz: List<Int>? = null,
    val ramTotalMb: Long? = null,
    val ramUsedMb: Long? = null,
    val netRxKbS: Double? = null,
    val netTxKbS: Double? = null,
    val netRxTotal: Long? = null,
    val netTxTotal: Long? = null,
    val gpuPercent: Double? = null,
    val gpuFreqKhz: Int? = null,
    val gpuModel: String? = null,
    val storageTotalMb: Long? = null,
    val storageUsedMb: Long? = null,
    /** "full" when every probe worked, "no_gpu" / "degraded" otherwise. */
    val samplingMode: String = MODE_FULL,
) {
    companion object {
        const val TYPE = "sample"
        const val MODE_FULL = "full"
        const val MODE_NO_GPU = "no_gpu"
        const val MODE_DEGRADED = "degraded"
    }
}

/** First line of every connection, so the receiver can label the stream before data arrives. */
@Serializable
data class HelloFrame(
    val type: String = TYPE,
    val v: Int = PROTOCOL_VERSION,
    val device: String,
    val model: String,
    val sdk: Int,
    val cores: Int,
    val intervalMs: Int,
    val gpuPath: String? = null,
) {
    companion object {
        const val TYPE = "hello"
        const val PROTOCOL_VERSION = 1
    }
}

/**
 * Wire format is newline-delimited JSON: one plain-TCP connection, one frame per line.
 * At 1 Hz with five metrics this costs roughly 200 bytes per second, so binary encoding
 * would only add a dependency without solving a real problem.
 */
object Wire {

    val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    fun encode(snapshot: DeviceSnapshot): String = json.encodeToString(snapshot)

    fun encode(hello: HelloFrame): String = json.encodeToString(hello)

    fun decodeSnapshot(line: String): DeviceSnapshot? =
        runCatching { json.decodeFromString<DeviceSnapshot>(line) }.getOrNull()
}
