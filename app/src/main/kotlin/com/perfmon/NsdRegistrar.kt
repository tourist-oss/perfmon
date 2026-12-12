package com.perfmon

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/** Advertises the dashboard so any receiver on the LAN can find the probe without typing IPs. */
class NsdRegistrar(
    private val context: Context,
    private val port: Int,
    private val serviceType: String = SERVICE_TYPE,
) {

    private var listener: NsdManager.RegistrationListener? = null

    fun register(deviceLabel: String) {
        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        if (listener != null) return
        val info = NsdServiceInfo().apply {
            serviceName = "PerfMon-$deviceLabel"
            serviceType = this@NsdRegistrar.serviceType
            setPort(port)
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration) }
            .onSuccess { listener = registration }
    }

    fun unregister() {
        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        listener?.let { runCatching { manager.unregisterService(it) } }
        listener = null
    }

    companion object {
        const val SERVICE_TYPE = "_perfmon._tcp."
    }
}
