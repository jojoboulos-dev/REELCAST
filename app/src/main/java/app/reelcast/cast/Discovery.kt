package app.reelcast.cast

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Finds TVs three ways, because multicast often does not cross between Wi-Fi access points:
 *  1. Normal SSDP multicast search.
 *  2. Unicast SSDP search and direct probes to TVs we already know (by saved address).
 *  3. A sweep of the local /24 subnet: unicast SSDP to every host plus a probe of the
 *     Samsung renderer address (port 9197, path /dmr).
 */
class Discovery(private val context: Context) {

    private val searchTargets = listOf(
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        "urn:schemas-upnp-org:service:AVTransport:1",
    )

    /** Samsung and a few other common description addresses, tried when probing a single IP. */
    private val probePaths = listOf(
        ":9197/dmr",
        ":7676/smp_2_",
        ":7676/smp_14_",
    )

    suspend fun multicastSearch(timeoutMs: Int = 3500, onFound: suspend (String) -> Unit) = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("reelcast-ssdp").apply { setReferenceCounted(false); acquire() }
        try {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(0))
                socket.soTimeout = 400
                val group = InetAddress.getByName("239.255.255.250")
                repeat(3) {
                    for (st in searchTargets) {
                        val msg = mSearch(st, "239.255.255.250:1900").toByteArray()
                        runCatching { socket.send(DatagramPacket(msg, msg.size, group, 1900)) }
                    }
                }
                receiveLoop(socket, timeoutMs, onFound)
            }
        } finally {
            runCatching { lock.release() }
        }
    }

    /** Sends a unicast M-SEARCH to each address and probes known description URLs. */
    suspend fun probeHosts(hosts: List<String>, timeoutMs: Int = 2500, onFound: suspend (String) -> Unit) = coroutineScope {
        // Unicast SSDP to all hosts from one socket.
        launch(Dispatchers.IO) {
            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 400
                    for (h in hosts) {
                        val addr = runCatching { InetAddress.getByName(h) }.getOrNull() ?: continue
                        for (st in searchTargets) {
                            val msg = mSearch(st, "$h:1900").toByteArray()
                            runCatching { socket.send(DatagramPacket(msg, msg.size, addr, 1900)) }
                        }
                    }
                    receiveLoop(socket, timeoutMs, onFound)
                }
            }
        }
        // Direct HTTP probes of common renderer description URLs.
        val gate = Semaphore(48)
        hosts.map { h ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    for (p in probePaths) {
                        val url = "http://$h$p"
                        if (fetchText(url, connectMs = 350, readMs = 1500) != null) {
                            onFound(url); break
                        }
                    }
                }
            }
        }.awaitAll()
    }

    /** All other addresses in the phone's own /24 network. */
    fun subnetHosts(): List<String> {
        val own = localIpv4() ?: return emptyList()
        val parts = own.hostAddress!!.split('.')
        val prefix = parts.take(3).joinToString(".")
        return (1..254).map { "$prefix.$it" }.filter { it != own.hostAddress }
    }

    private suspend fun receiveLoop(socket: DatagramSocket, timeoutMs: Int, onFound: suspend (String) -> Unit) {
        val buf = ByteArray(4096)
        val end = System.currentTimeMillis() + timeoutMs
        val seen = HashSet<String>()
        while (System.currentTimeMillis() < end) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                socket.receive(packet)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                break
            }
            val text = String(packet.data, 0, packet.length)
            val location = text.lineSequence()
                .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            if (location != null && seen.add(location)) onFound(location)
        }
    }

    private fun mSearch(st: String, host: String) =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $host\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $st\r\n" +
            "USER-AGENT: Android UPnP/1.1 Reelcast/0.1\r\n\r\n"

    companion object {
        fun fetchText(url: String, connectMs: Int = 2000, readMs: Int = 4000): String? = try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.setRequestProperty("User-Agent", "Android UPnP/1.1 Reelcast/0.1")
            try {
                if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            null
        }

        /** The phone's Wi-Fi IPv4 address, or the first site-local IPv4 address. */
        fun localIpv4(): Inet4Address? {
            val candidates = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (ni in candidates) {
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) return addr
                }
            }
            return null
        }

        /** The local address the phone would use to reach [host]; picks the right interface. */
        fun localAddressFor(host: String): String? = try {
            DatagramSocket().use { s ->
                s.connect(InetAddress.getByName(host), 9)
                s.localAddress?.hostAddress?.takeIf { it != "0.0.0.0" }
            }
        } catch (e: Exception) {
            null
        } ?: localIpv4()?.hostAddress
    }
}
