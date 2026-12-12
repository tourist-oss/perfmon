package com.perfmon

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import rikka.shizuku.Shizuku

/**
 * Privileged reads through Shizuku.
 *
 * SELinux denies `/proc/stat` and the KGSL GPU counters to ordinary apps, so those two metrics
 * need shell identity. Shizuku already brokers that: it instantiates [ProbeShellService] inside a
 * process it spawned with shell (ADB) uid, and this object talks to it over a binder.
 *
 * Everything else in [AndroidProbe] stays on plain file reads and never touches this object.
 */
object ShizukuShell {

    const val PACKAGE = "moe.shizuku.privileged.api"
    const val PERMISSION_REQUEST_CODE = 1001

    enum class State {
        /** Shizuku app missing, or its service was never started. */
        SERVICE_DOWN,

        /** Service is alive but this app has not been granted access yet. */
        NO_PERMISSION,

        /** Granted, waiting for the shell process to come up. */
        BINDING,

        /** Binding started but never completed; [detail] explains why. */
        FAILED,

        READY,
    }

    @Volatile
    private var remote: IProbeShell? = null

    @Volatile
    private var bindStartedAt = 0L

    @Volatile
    var detail: String? = null
        private set

    /** Last raw payload from the shell process, kept for on-screen diagnostics. */
    @Volatile
    var lastRaw: String? = null
        private set

    /** The GPU segments of the last payload: busy | clock | percent. */
    @Volatile
    var lastGpuSegments: String? = null
        private set

    private var appContext: Context? = null
    private var listenersAttached = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remote = service?.let(IProbeShell.Stub::asInterface)
            bindStartedAt = 0L
            if (remote == null) detail = "绑定返回了空 binder" else detail = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            detail = "shell 进程已断开"
        }
    }

    val isReady: Boolean
        get() = remote != null

    fun state(): State = runCatching {
        when {
            !Shizuku.pingBinder() -> State.SERVICE_DOWN
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
            remote != null -> State.READY
            bindStartedAt != 0L && SystemClock.elapsedRealtime() - bindStartedAt > BIND_TIMEOUT_MS -> State.FAILED
            else -> State.BINDING
        }
    }.getOrDefault(State.SERVICE_DOWN)

    /** Idempotent; call on every screen resume and service start. */
    fun attach(context: Context) {
        appContext = context.applicationContext
        attachListeners()
        bind()
    }

    fun requestPermission(requestCode: Int = PERMISSION_REQUEST_CODE) {
        runCatching { Shizuku.requestPermission(requestCode) }
    }

    fun bind() {
        val context = appContext ?: return
        if (remote != null) return
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            detail = "Shizuku 服务未运行"
            return
        }
        if (runCatching { Shizuku.getVersion() }.getOrDefault(0) < MIN_SERVICE_VERSION) {
            detail = "Shizuku 版本过低，需要 API 10+"
            return
        }
        if (runCatching { Shizuku.checkSelfPermission() }.getOrDefault(-1) != PackageManager.PERMISSION_GRANTED) {
            detail = "尚未授权"
            return
        }
        // Avoid stacking binds while one is still in flight.
        if (bindStartedAt != 0L &&
            SystemClock.elapsedRealtime() - bindStartedAt < REBIND_INTERVAL_MS
        ) return

        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ProbeShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix(ProbeShellService.PROCESS_SUFFIX)
            .version(7)
            .tag("perfmon")

        bindStartedAt = SystemClock.elapsedRealtime()
        runCatching { Shizuku.bindUserService(args, connection) }
            .onFailure {
                bindStartedAt = 0L
                detail = "绑定失败：${it.message ?: it.javaClass.simpleName}"
            }
    }

    fun readProbeBundle(): Bundle? {
        val service = remote ?: return null
        val raw = runCatching { service.readProbe() }.getOrNull() ?: return null
        lastRaw = raw
        val parts = raw.split(ProbeShellService.SEPARATOR)
        if (parts.size < 4) return null
        lastGpuSegments = parts.drop(1).joinToString(" | ") { it.trim().ifEmpty { "(空)" } }
        return Bundle(
            cpuStat = parts[0].trim().takeIf { it.startsWith("cpu ") },
            gpuBusy = parts[1].trim().takeIf { it.isNotEmpty() && it.first().isDigit() },
            gpuClock = parts[2].trim().takeIf { it.isNotEmpty() && it.first().isDigit() },
            gpuPercent = parts[3].trim().takeIf { it.isNotEmpty() && it.first().isDigit() },
            gpuLoad = parts.getOrNull(4)?.trim()?.takeIf { it.isNotEmpty() && it.first().isDigit() },
        )
    }

    private fun attachListeners() {
        if (listenersAttached) return
        listenersAttached = true
        runCatching {
            // Sticky so a service that starts later still triggers a bind.
            Shizuku.addBinderReceivedListenerSticky { bind() }
            Shizuku.addBinderDeadListener { remote = null }
        }
    }

    data class Bundle(
        val cpuStat: String?,
        val gpuBusy: String?,
        val gpuClock: String?,
        val gpuPercent: String?,
        val gpuLoad: String?,
    )

    fun kgslInfo(): String? {
        val service = remote ?: return null
        return runCatching { service.kgslInfo() }.getOrNull()
    }

    /** Writes the doze whitelist with shell identity; null when the shell is not bound. */
    fun whitelistBattery(): String? {
        val service = remote ?: return null
        return runCatching { service.whitelistBattery() }.getOrNull()
    }

    private const val MIN_SERVICE_VERSION = 10
    private const val BIND_TIMEOUT_MS = 8_000L
    private const val REBIND_INTERVAL_MS = 3_000L
}
