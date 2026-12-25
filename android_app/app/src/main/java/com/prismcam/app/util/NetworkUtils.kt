package com.prismcam.app.util

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

object NetworkUtils {

    fun getLocalIpAddress(): String {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            var fallbackIp: String? = null

            for (netInterface in interfaces) {
                if (!netInterface.isUp || netInterface.isLoopback || netInterface.isVirtual) {
                    continue
                }
                val name = netInterface.name.lowercase()
                val addresses = Collections.list(netInterface.inetAddresses)
                for (address in addresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        val hostAddress = address.hostAddress ?: continue
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) {
                            return hostAddress
                        }
                        if (address.isSiteLocalAddress && fallbackIp == null) {
                            fallbackIp = hostAddress
                        }
                    }
                }
            }
            fallbackIp ?: "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }
}
