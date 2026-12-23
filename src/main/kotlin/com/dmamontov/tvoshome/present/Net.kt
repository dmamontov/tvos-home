// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.ArrayList
import java.util.Collections

/** Local admin URLs (port of NetworkUtils.kt): one per non-loopback IPv4 address. */
object Net {

    fun urls(port: Int): List<String> {
        val out = ArrayList<String>()
        try {
            for (ni in Collections.list<NetworkInterface>(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue
                for (a in Collections.list<InetAddress>(ni.getInetAddresses())) {
                    if (a is Inet4Address && !a.isLoopbackAddress()) {
                        val u = "http://" + a.getHostAddress() + ":" + port
                        if (!out.contains(u)) out.add(u)
                    }
                }
            }
        } catch (ignored: Exception) {}

        if (out.isEmpty()) out.add("http://127.0.0.1:" + port)
        return out
    }
}
