package com.perfmon

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var livePill: TextView
    private lateinit var urlText: TextView
    private lateinit var shizukuDot: View
    private lateinit var shizukuPill: TextView
    private lateinit var batteryDot: View
    private lateinit var batteryPill: TextView
    private lateinit var gpuDot: View
    private lateinit var gpuPill: TextView
    private lateinit var cpuRing: RingView
    private lateinit var cpuPct: TextView
    private lateinit var cpuSub: TextView
    private lateinit var gpuRing: RingView
    private lateinit var gpuPct: TextView
    private lateinit var gpuSub: TextView
    private lateinit var ramValue: TextView
    private lateinit var ramBar: ProgressBar
    private lateinit var ramSub: TextView
    private lateinit var netRx: TextView
    private lateinit var netTx: TextView
    private lateinit var netSub: TextView
    private lateinit var storageBar: ProgressBar
    private lateinit var storageValue: TextView
    private lateinit var diagText: TextView

    private val handler = Handler(Looper.getMainLooper())

    private var kgslInfoCache: String? = null
    private var kgslInfoAt = 0L
    private var batteryReport: String? = null

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                ShizukuShell.attach(this)
            } else {
                toast("未授予 Shizuku 权限，CPU / GPU 将显示 --")
            }
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.statusBarColor = color(R.color.bg)
        window.navigationBarColor = color(R.color.bg)

        livePill = findViewById(R.id.livePill)
        urlText = findViewById(R.id.urlText)
        shizukuDot = findViewById(R.id.shizukuDot)
        shizukuPill = findViewById(R.id.shizukuPill)
        batteryDot = findViewById(R.id.batteryDot)
        batteryPill = findViewById(R.id.batteryPill)
        gpuDot = findViewById(R.id.gpuDot)
        gpuPill = findViewById(R.id.gpuPill)
        cpuRing = findViewById(R.id.cpuRing)
        cpuPct = findViewById(R.id.cpuPct)
        cpuSub = findViewById(R.id.cpuSub)
        gpuRing = findViewById(R.id.gpuRing)
        gpuPct = findViewById(R.id.gpuPct)
        gpuSub = findViewById(R.id.gpuSub)
        ramValue = findViewById(R.id.ramValue)
        ramBar = findViewById(R.id.ramBar)
        ramSub = findViewById(R.id.ramSub)
        netRx = findViewById(R.id.netRx)
        netTx = findViewById(R.id.netTx)
        netSub = findViewById(R.id.netSub)
        storageBar = findViewById(R.id.storageBar)
        storageValue = findViewById(R.id.storageValue)
        diagText = findViewById(R.id.diagText)

        cpuRing.ringColor = color(R.color.accent_cpu)
        gpuRing.ringColor = color(R.color.accent_gpu)

        val url = "http://${NetInfo.localIpv4() ?: "?"}:${ProbeService.PORT}"
        urlText.text = url
        findViewById<TextView>(R.id.copyButton).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("dashboard", url))
            toast("已复制 $url")
        }

        findViewById<View>(R.id.startButton).setOnClickListener {
            requestNotificationPermission()
            startProbe()
        }
        findViewById<View>(R.id.stopButton).setOnClickListener {
            startService(Intent(this, ProbeService::class.java).setAction(ProbeService.ACTION_STOP))
        }
        findViewById<View>(R.id.grantButton).setOnClickListener { requestShell() }
        findViewById<View>(R.id.openShizukuButton).setOnClickListener { openShizuku() }
        findViewById<View>(R.id.batteryButton).setOnClickListener { whitelistBattery() }
    }

    override fun onResume() {
        super.onResume()
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        ShizukuShell.attach(this)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        super.onPause()
    }

    private fun startProbe() {
        val intent = Intent(this, ProbeService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun requestShell() {
        when (ShizukuShell.state()) {
            ShizukuShell.State.READY -> toast("已授权")
            ShizukuShell.State.SERVICE_DOWN -> {
                toast("Shizuku 未运行，请先通过无线调试启动它")
                openShizuku()
            }
            ShizukuShell.State.NO_PERMISSION -> ShizukuShell.requestPermission()
            ShizukuShell.State.BINDING -> {
                ShizukuShell.bind()
                toast("shell 进程启动中，稍等")
            }
            ShizukuShell.State.FAILED -> {
                ShizukuShell.bind()
                toast("重试中：${ShizukuShell.detail ?: "未知原因"}")
            }
        }
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage(ShizukuShell.PACKAGE)
        if (launch == null) {
            toast("未安装 Shizuku")
            return
        }
        runCatching { startActivity(launch) }.onFailure { toast("无法打开 Shizuku") }
    }

    /**
     * Two routes to the same state, in order of reliability:
     *
     * 1. Shizuku already holds shell identity, so `cmd deviceidle whitelist` writes the doze list
     *    directly — no dialog, and ColorOS cannot rewrite the flow.
     * 2. Otherwise fall back to the system dialog, which needs the user to confirm.
     *
     * The result is re-read from PowerManager afterwards rather than trusted from the command
     * output, because that is what the platform actually enforces.
     */
    private fun whitelistBattery() {
        toast("正在写入白名单…")
        // The binder call shells out twice; keep it off the main thread.
        Thread {
            val remote = ShizukuShell.whitelistBattery()
            runOnUiThread { onWhitelistResult(remote) }
        }.start()
    }

    private fun onWhitelistResult(remote: String?) {
        if (!isIgnoringBatteryOptimizations()) {
            if (remote == null) toast("Shizuku 未就绪，改用系统对话框")
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName"),
                    )
                )
            }.onFailure { toast("无法打开电池优化设置：${it.message}") }
            return
        }

        toast("已加入电池白名单")
        // Keep the raw report on screen: it is the only evidence of what the shell actually did.
        if (remote != null) batteryReport = remote
        render()
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return power.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    private fun color(id: Int) = getColor(id)

    private enum class Level { OK, WARN, BAD, IDLE }

    private fun setPill(dot: View, label: TextView, level: Level, text: String) {
        dot.setBackgroundResource(
            when (level) {
                Level.OK -> R.drawable.dot_green
                Level.WARN -> R.drawable.dot_yellow
                Level.BAD -> R.drawable.dot_red
                Level.IDLE -> R.drawable.dot_gray
            }
        )
        label.text = text
        label.setTextColor(
            color(
                when (level) {
                    Level.OK -> R.color.text_primary
                    Level.WARN -> R.color.warn
                    Level.BAD -> R.color.bad
                    Level.IDLE -> R.color.text_muted
                }
            )
        )
    }

    private fun render() {
        val running = ProbeService.isRunning
        val snapshot = ProbeService.latest

        livePill.text = when {
            ProbeService.lastError != null -> "错误：${ProbeService.lastError}"
            running -> "运行中 · ${ProbeService.activeIntervalMs} ms · ${ProbeService.clientCount} 客户端"
            else -> "已停止"
        }
        livePill.setTextColor(
            color(
                when {
                    ProbeService.lastError != null -> R.color.bad
                    running -> R.color.text_primary
                    else -> R.color.text_muted
                }
            )
        )

        when (ShizukuShell.state()) {
            ShizukuShell.State.READY -> setPill(shizukuDot, shizukuPill, Level.OK, "Shizuku 就绪")
            ShizukuShell.State.BINDING -> setPill(shizukuDot, shizukuPill, Level.WARN, "启动中…")
            ShizukuShell.State.FAILED -> setPill(shizukuDot, shizukuPill, Level.BAD, "绑定失败")
            ShizukuShell.State.NO_PERMISSION -> setPill(shizukuDot, shizukuPill, Level.WARN, "未授权")
            ShizukuShell.State.SERVICE_DOWN -> setPill(shizukuDot, shizukuPill, Level.BAD, "未运行")
        }

        if (isIgnoringBatteryOptimizations()) {
            setPill(batteryDot, batteryPill, Level.OK, "白名单已加入")
        } else {
            setPill(batteryDot, batteryPill, Level.WARN, "未加入白名单")
        }

        when {
            snapshot == null -> setPill(gpuDot, gpuPill, Level.IDLE, "GPU 无数据")
            snapshot.gpuPercent != null -> setPill(gpuDot, gpuPill, Level.OK, snapshot.gpuModel ?: "GPU 正常")
            else -> setPill(gpuDot, gpuPill, Level.WARN, "GPU --")
        }

        // CPU
        cpuRing.percent = snapshot?.cpuPercent
        cpuPct.text = snapshot?.cpuPercent?.let { "%.0f%%".format(it) } ?: "--"
        cpuSub.text = snapshot?.let {
            val cores = it.cpuCount?.let { c -> "$c 核" } ?: ""
            val freq = it.cpuFreqKhz?.maxOrNull()?.let { f -> "${f / 1000} MHz" } ?: ""
            listOf(cores, freq).filter { s -> s.isNotEmpty() }.joinToString(" · ").ifEmpty { "--" }
        } ?: "--"

        // GPU
        gpuRing.percent = snapshot?.gpuPercent
        gpuPct.text = snapshot?.gpuPercent?.let { "%.0f%%".format(it) } ?: "--"
        gpuSub.text = snapshot?.let {
            listOfNotNull(it.gpuModel, it.gpuFreqKhz?.let { f -> "$f MHz" })
                .joinToString(" · ").ifEmpty { "--" }
        } ?: "--"

        // RAM
        val ramUsed = snapshot?.ramUsedMb
        val ramTotal = snapshot?.ramTotalMb
        if (ramUsed != null && ramTotal != null && ramTotal > 0) {
            val pct = ramUsed * 100.0 / ramTotal
            ramValue.text = "%.1f / %.1f GB".format(ramUsed / 1024.0, ramTotal / 1024.0)
            ramBar.progress = pct.toInt()
            ramSub.text = "占用 %.0f%%".format(pct)
        } else {
            ramValue.text = "--"
            ramBar.progress = 0
            ramSub.text = "--"
        }

        // NET
        netRx.text = snapshot?.netRxKbS?.let { "↓ %,d KiB/s".format(it.toLong()) } ?: "↓ --"
        netTx.text = snapshot?.netTxKbS?.let { "↑ %,d KiB/s".format(it.toLong()) } ?: "↑ --"
        netSub.text = snapshot?.samplingMode ?: "--"

        // Storage
        val stUsed = snapshot?.storageUsedMb
        val stTotal = snapshot?.storageTotalMb
        if (stUsed != null && stTotal != null && stTotal > 0) {
            storageBar.progress = (stUsed * 100.0 / stTotal).toInt()
            storageValue.text = "%.0f / %.0f GB".format(stUsed / 1024.0, stTotal / 1024.0)
        } else {
            storageBar.progress = 0
            storageValue.text = "--"
        }

        // Diagnostics: only when GPU data is missing or we have a whitelist report to show
        val needGpuDiag = snapshot != null && snapshot.gpuPercent == null
        if (needGpuDiag || batteryReport != null) {
            diagText.visibility = View.VISIBLE
            diagText.text = buildString {
                if (needGpuDiag) {
                    appendLine("— GPU 诊断 —")
                    appendLine("shell 三段  ${ShizukuShell.lastGpuSegments ?: "无"}")
                    val info = kgslInfoCached()
                    if (!info.isNullOrBlank()) appendLine(info.trim())
                    else appendLine("无法取得 kgsl 清单（Shizuku 未就绪？）")
                }
                batteryReport?.let {
                    if (isNotEmpty()) appendLine()
                    appendLine("— 电池白名单 —")
                    append(it)
                }
            }.trim()
        } else {
            diagText.visibility = View.GONE
        }
    }

    /** The sysfs dump only changes on reboot, so a short cache is enough. */
    private fun kgslInfoCached(): String? {
        val now = SystemClock.elapsedRealtime()
        if (kgslInfoAt != 0L && now - kgslInfoAt < KGSL_INFO_TTL_MS) return kgslInfoCache
        kgslInfoCache = ShizukuShell.kgslInfo()
        kgslInfoAt = now
        return kgslInfoCache
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REFRESH_MS = 200L
        private const val KGSL_INFO_TTL_MS = 5_000L
        private const val REQUEST_NOTIFICATIONS = 1
    }
}
