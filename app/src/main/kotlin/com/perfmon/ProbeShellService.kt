package com.perfmon

import java.io.File

/**
 * Runs inside a process that Shizuku spawned with shell (ADB) identity.
 *
 * Shizuku instantiates this class directly through its no-arg constructor and binds the returned
 * binder; it is deliberately NOT an `android.app.Service` and must not be declared in the
 * manifest. Reading the files here rather than executing `sh -c cat ...` means a sample costs one
 * binder call instead of forking a process every second, which would otherwise show up in the
 * very CPU numbers this app reports.
 */
class ProbeShellService : IProbeShell.Stub() {

    override fun readProbe(): String = buildString {
        append(read(PROC_STAT))
        append(SEPARATOR)
        append(read(Kgsl.BUSY))
        append(SEPARATOR)
        append(readFirstNonBlank(Kgsl.CLOCK_CANDIDATES))
        append(SEPARATOR)
        append(read(Kgsl.PERCENT))
        append(SEPARATOR)
        append(read(Kgsl.LOAD))
    }

    /**
     * Enumerates the KGSL nodes from the privileged process. A node missing here means the kernel
     * does not expose it; a node present but unreadable means SELinux denied even the shell uid.
     * The two cases need completely different fixes, and only this dump can tell them apart.
     */
    override fun kgslInfo(): String = buildString {
        val dir = File(Kgsl.DIR)
        append("dir=${dir.exists()} list=${dir.canRead()}\n")
        // Directory listing is denied on this SELinux policy, so probe the known node names.
        for (name in PROBE_NODES) {
            val value = runCatching { File(Kgsl.DIR, name).readText().trim().replace('\n', ' ') }.getOrNull()
            append(name).append('=').append(value?.take(32) ?: "ERR").append('\n')
        }
    }

    private fun read(path: String): String =
        runCatching { File(path).readText() }.getOrDefault("")

    /**
     * Doze whitelist and the background app-ops, written with shell identity.
     *
     * `cmd deviceidle whitelist +pkg` is exactly what `PowerManager.isIgnoringBatteryOptimizations`
     * reads, so this is the same state the system dialog would set — without the dialog, and
     * without ColorOS rewriting its wording. The app-ops lines cover Android 12+ where background
     * execution is gated separately from the doze list.
     *
     * Both commands are idempotent, so calling this repeatedly is harmless.
     */
    override fun whitelistBattery(): String = buildString {
        append(exec("cmd deviceidle whitelist +$PACKAGE"))
        append('\n')
        append(exec("cmd appops set $PACKAGE RUN_ANY_IN_BACKGROUND allow 2>&1 || true"))
        append('\n')
        append(exec("cmd appops set $PACKAGE RUN_IN_BACKGROUND allow 2>&1 || true"))
        append('\n')
        append("state=").append(exec("dumpsys deviceidle whitelist | grep -c $PACKAGE || true"))
    }

    /** One shell hop, merged stdout/stderr, never throwing: the caller only needs a report. */
    private fun exec(command: String): String = runCatching {
        val process = ProcessBuilder("/system/bin/sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val text = process.inputStream.bufferedReader().use { it.readText() }.trim()
        process.waitFor()
        text.ifEmpty { "ok" }
    }.getOrElse { "ERR ${it.message ?: it.javaClass.simpleName}" }

    private fun readFirstNonBlank(paths: List<String>): String {
        for (path in paths) {
            val value = read(path)
            if (value.isNotBlank()) return value
        }
        return ""
    }

    companion object {
        const val SEPARATOR = "@@@perfmon@@@"
        const val PROC_STAT = "/proc/stat"
        const val PROCESS_SUFFIX = "probe"
        private const val PACKAGE = "com.perfmon"

        private val PROBE_NODES = listOf(
            "gpubusy",
            "gpu_busy_percentage",
            "devfreq/gpu_load",
            "gpuclk",
            "devfreq/cur_freq",
            "gpu_clock",
            "gpu_model",
        )
    }
}
