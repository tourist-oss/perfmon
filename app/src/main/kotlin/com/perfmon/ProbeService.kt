package com.perfmon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import com.perfmon.core.DeviceSnapshot
import com.perfmon.core.HelloFrame
import com.perfmon.core.Wire
import com.perfmon.core.net.DashboardServer

/**
 * Foreground service so the sampler survives the screen going off.
 * realme/ColorOS will still freeze it unless the app is whitelisted by the user:
 * background activity, autostart, app freeze off, and a locked recents card.
 */
class ProbeService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var probe: AndroidProbe
    private var server: DashboardServer? = null
    private var nsd: NsdRegistrar? = null
    private var intervalMs = DEFAULT_INTERVAL_MS

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("perfmon-sampler").also { it.start() }
        handler = Handler(thread.looper)
        probe = AndroidProbe()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        intervalMs = intent?.getLongExtra(EXTRA_INTERVAL_MS, DEFAULT_INTERVAL_MS)
            ?.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS) ?: DEFAULT_INTERVAL_MS
        activeIntervalMs = intervalMs

        startForegroundCompat()
        if (server == null) startServer()
        ShizukuShell.attach(this)
        isRunning = true
        handler.removeCallbacksAndMessages(null)
        handler.post(tick)
        return START_STICKY
    }

    private fun startServer() {
        val dashboard = DashboardServer(
            port = PORT,
            page = ::readDashboardPage,
            greeting = {
                Wire.encode(
                    HelloFrame(
                        device = probe.helloModel(),
                        model = Build.MODEL,
                        sdk = Build.VERSION.SDK_INT,
                        cores = Runtime.getRuntime().availableProcessors(),
                        intervalMs = intervalMs.toInt(),
                        gpuPath = probe.gpuSource.model,
                    )
                )
            },
            onClientCountChanged = { clientCount = it },
        )
        if (dashboard.start()) {
            server = dashboard
            lastError = null
        } else {
            lastError = "cannot bind port $PORT"
        }
        nsd = NsdRegistrar(this, PORT, "_http._tcp").also { it.register(Build.MODEL) }
    }

    /** Bundled into the APK as an asset so the dashboard needs no network install step. */
    private fun readDashboardPage(): String =
        runCatching {
            assets.open("dashboard.html").bufferedReader().use { it.readText() }
        }.getOrElse { "<h1>dashboard.html missing</h1>" }

    private val tick = object : Runnable {
        override fun run() {
            runCatching {
                val snapshot = probe.sample()
                latest = snapshot
                gpuPresent = probe.gpuSource.present
                server?.broadcast(Wire.encode(snapshot))
            }.onFailure { lastError = it.message }
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        server?.stop()
        server = null
        nsd?.unregister()
        nsd = null
        thread.quitSafely()
        latest = null
        clientCount = 0
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.notification_title))
            .setContentText("listening on ${NetInfo.localIpv4() ?: "?"}:$PORT")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_STOP = "com.perfmon.STOP"
        const val EXTRA_INTERVAL_MS = "interval_ms"
        const val PORT = 8787
        const val DEFAULT_INTERVAL_MS = 200L
        const val MIN_INTERVAL_MS = 100L
        const val MAX_INTERVAL_MS = 30_000L
        private const val CHANNEL_ID = "probe"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var latest: DeviceSnapshot? = null

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var clientCount: Int = 0

        @Volatile
        var lastError: String? = null

        @Volatile
        var gpuPresent: Boolean = false

        @Volatile
        var activeIntervalMs: Long = DEFAULT_INTERVAL_MS
    }
}
