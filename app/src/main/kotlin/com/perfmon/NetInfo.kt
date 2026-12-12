package com.perfmon

import java.net.Inet4Address
import java.net.NetworkInterface

/** Best-effort LAN IPv4 for display only; the socket itself binds to every interface. */
object NetInfo {

    fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}
