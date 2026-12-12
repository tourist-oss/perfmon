package com.perfmon.viewer

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Display-only client.
 *
 * The probe already serves a complete dashboard at `/`, so this app is deliberately a thin shell:
 * discover the probe on the LAN, remember it, and show that page full-screen without browser
 * chrome. Reimplementing the charts natively would mean maintaining two visual designs that drift
 * apart, and the page is already responsive enough for a tablet.
 *
 * The loading overlay stays on top until the page reports success. WebView's own failure screen
 * renders a broken-page illustration and a clipped error string, which is worse than telling the
 * user what actually went wrong.
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var web: WebView
    private lateinit var panel: LinearLayout
    private lateinit var hint: TextView
    private lateinit var found: TextView
    private lateinit var error: TextView
    private lateinit var ipField: EditText

    private var nsdManager: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val discovered = LinkedHashSet<String>()

    @Volatile
    private var loadFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { build() }.onFailure {
            Log.e(TAG, "startup failed", it)
        }
    }

    private fun build() {
        setContentView(R.layout.activity_viewer)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goFullscreen()

        prefs = getSharedPreferences("viewer", Context.MODE_PRIVATE)
        web = findViewById(R.id.web)
        panel = findViewById(R.id.panel)
        hint = findViewById(R.id.hint)
        found = findViewById(R.id.found)
        error = findViewById(R.id.error)
        ipField = findViewById(R.id.ip)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            mediaPlaybackRequiresUserGesture = false
        }
        web.setBackgroundColor(0xFF07080C.toInt())
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                loadFailed = false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // Only treat a clean finish as success; a failed load also reaches this callback.
                if (!loadFailed) {
                    panel.visibility = View.GONE
                    error.text = ""
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                errorInfo: WebResourceError?,
            ) {
                if (request?.isForMainFrame != true) return
                loadFailed = true
                showPanel("连接失败：${errorInfo?.description ?: "未知错误"}\n${request.url}")
            }
        }

        findViewById<Button>(R.id.connect).setOnClickListener {
            val host = ipField.text.toString().trim().ifEmpty { null }
            if (host == null) {
                error.text = "请输入探针 IP"
            } else {
                connect(host)
            }
        }

        startDiscovery()

        val last = prefs.getString(KEY_LAST_HOST, null)
        if (!last.isNullOrBlank()) {
            ipField.setText(last)
            connect(last)
        }
    }

    private fun connect(host: String) {
        val url = "http://$host:$PROBE_PORT/"
        error.text = ""
        hint.text = "正在连接 $url"
        web.visibility = View.VISIBLE
        panel.visibility = View.VISIBLE
        loadFailed = false
        web.loadUrl(url)
        prefs.edit().putString(KEY_LAST_HOST, host).apply()
    }

    private fun showPanel(message: String) {
        error.text = message
        hint.text = getString(R.string.searching)
        panel.visibility = View.VISIBLE
    }

    /** Back returns to the picker instead of leaving the app. */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (panel.visibility == View.GONE) {
            web.loadUrl("about:blank")
            showPanel("")
        } else {
            super.onBackPressed()
        }
    }

    private fun startDiscovery() {
        val manager = getSystemService(Context.NSD_SERVICE) as? NsdManager ?: run {
            hint.text = "此设备不支持自动发现，请手动输入 IP"
            return
        }
        nsdManager = manager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                hint.text = "搜索启动失败（$errorCode），请手动输入 IP"
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.startsWith(PROBE_PREFIX)) return
                runCatching {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val address = ipv4Of(serviceInfo.host) ?: return
                            runOnUiThread { onProbeFound(address) }
                        }
                    })
                }
            }
        }
        discovery = listener
        runCatching {
            manager.discoverServices(PROBE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    /**
     * mDNS often hands back an IPv6 address first, and a link-local one needs a `%wlan0` scope id
     * that a URL cannot express — the WebView then fails with an opaque error. Prefer IPv4.
     */
    private fun ipv4Of(address: InetAddress?): String? = when {
        address is Inet4Address -> address.hostAddress
        address != null && !address.isLinkLocalAddress && address.hostAddress?.contains(':') == false ->
            address.hostAddress
        else -> null
    }

    private fun onProbeFound(address: String) {
        if (!discovered.add(address)) return
        found.text = discovered.joinToString("\n") { "· $it" }
        if (panel.visibility == View.GONE) return
        if (ipField.text.isNullOrBlank()) {
            ipField.setText(address)
            connect(address)
        }
    }

    private fun goFullscreen() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    override fun onDestroy() {
        discovery?.let { runCatching { nsdManager?.stopServiceDiscovery(it) } }
        runCatching { web.destroy() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "perfmon-viewer"
        private const val PROBE_PORT = 8787
        private const val PROBE_SERVICE_TYPE = "_http._tcp."
        private const val PROBE_PREFIX = "PerfMon-"
        private const val KEY_LAST_HOST = "last_host"
    }
}
