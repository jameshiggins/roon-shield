package com.roonshield.roon

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.UUID

/** A Roon Core found on the LAN via SOOD. */
data class DiscoveredCore(
    val host: String,
    val port: Int,
    val coreId: String,
    val name: String,
    val displayVersion: String,
)

/**
 * SOOD is Roon's UDP multicast discovery protocol. We send a `Query` for the well-known
 * Roon Core service id; Cores reply (unicast) with a `Response` carrying `unique_id` and
 * `http_port`. The WebSocket API is then reachable at `ws://<host>:<http_port>/api`.
 *
 * Like Roon's own node-sood, the query goes to the multicast group *and* to every interface's
 * broadcast address, since many routers/switches (IGMP snooping) silently drop the multicast.
 * Optional [discover] `unicastHosts` (e.g. the last-known Core) are queried directly as well.
 */
class SoodDiscovery(private val context: Context? = null) {

    suspend fun discover(
        timeoutMs: Long = 3000L,
        unicastHosts: List<String> = emptyList(),
    ): List<DiscoveredCore> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        RoonLog.d(AREA, "discover() start, window=${timeoutMs}ms")
        val results = LinkedHashMap<String, DiscoveredCore>()
        val lock = acquireMulticastLock()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = RECV_POLL_MS
                val query = encodeQuery()
                val targets = queryTargets(unicastHosts)
                // Send a couple of times to survive packet loss.
                repeat(2) {
                    for (target in targets) {
                        runCatching {
                            socket.send(DatagramPacket(query, query.size, target, SOOD_PORT))
                        }.onFailure { RoonLog.w(AREA, "query send to ${target.hostAddress} failed: ${it.message}") }
                    }
                }
                RoonLog.v(AREA, "SOOD query sent to ${targets.joinToString { it.hostAddress ?: "?" }} :$SOOD_PORT (${query.size} bytes)")
                var packets = 0
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        packets++
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (e: Exception) {
                        RoonLog.w(AREA, "receive error: ${e.message}")
                        break
                    }
                    val core = parseResponse(packet)
                    if (core != null) {
                        val isNew = !results.containsKey(core.coreId)
                        results[core.coreId] = core
                        if (isNew) RoonLog.i(AREA, "found Core '${core.name}' @ ${core.host}:${core.port} (Roon ${core.displayVersion})")
                    } else {
                        RoonLog.v(AREA, "ignored packet from ${packet.address?.hostAddress} (${packet.length} bytes)")
                    }
                }
                RoonLog.d(AREA, "discover() done in ${System.currentTimeMillis() - started}ms: ${results.size} core(s), $packets packet(s)")
            }
        } catch (e: Exception) {
            RoonLog.e(AREA, "discover() failed: ${e.message}", e)
        } finally {
            runCatching { lock?.release() }
        }
        results.values.toList()
    }

    /** Multicast group, limited broadcast, each up IPv4 interface's subnet broadcast, then any
     *  explicit unicast hosts — de-duplicated, in that order. */
    private fun queryTargets(unicastHosts: List<String>): List<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        targets += InetAddress.getByName(MULTICAST_GROUP)
        targets += InetAddress.getByName("255.255.255.255")
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                nif.interfaceAddresses.mapNotNullTo(targets) { it.broadcast as? Inet4Address }
            }
        }.onFailure { RoonLog.w(AREA, "interface enumeration failed: ${it.message}") }
        for (host in unicastHosts) {
            runCatching { targets += InetAddress.getByName(host) }
                .onFailure { RoonLog.w(AREA, "bad unicast host '$host': ${it.message}") }
        }
        return targets.toList()
    }

    /** Without this, Android's Wi-Fi driver may filter multicast/broadcast frames. No-op on
     *  Ethernet or without a Context (unit tests). */
    private fun acquireMulticastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifi?.createMulticastLock("roonshield-sood")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

    internal fun encodeQuery(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("SOOD".toByteArray(StandardCharsets.US_ASCII))
        out.write(SOOD_VERSION.toInt())
        out.write('Q'.code)
        writeProp(out, "query_service_id", RoonExtension.SOOD_SERVICE_ID)
        writeProp(out, "_tid", UUID.randomUUID().toString())
        return out.toByteArray()
    }

    private fun writeProp(out: ByteArrayOutputStream, name: String, value: String?) {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        out.write(nameBytes.size and 0xFF)
        out.write(nameBytes)
        if (value == null) {
            out.write(0xFF); out.write(0xFF)
        } else {
            val v = value.toByteArray(StandardCharsets.UTF_8)
            out.write((v.size ushr 8) and 0xFF)
            out.write(v.size and 0xFF)
            out.write(v)
        }
    }

    private fun parseResponse(packet: DatagramPacket): DiscoveredCore? =
        parseResponseData(packet.data, packet.length, packet.address.hostAddress)

    /** Pure decoder for a SOOD Response packet — unit-testable without a socket. */
    internal fun parseResponseData(data: ByteArray, len: Int, host: String?): DiscoveredCore? {
        if (len < 6) return null
        if (String(data, 0, 4, StandardCharsets.US_ASCII) != "SOOD") return null
        // data[4] = version, data[5] = type
        if (data[5].toInt().toChar() != 'R') return null

        val props = HashMap<String, String>()
        var i = 6
        while (i < len) {
            val nameLen = data[i].toInt() and 0xFF
            i += 1
            if (i + nameLen > len) break
            val name = String(data, i, nameLen, StandardCharsets.UTF_8)
            i += nameLen
            if (i + 2 > len) break
            val valLen = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
            if (valLen == 0xFFFF) {
                props[name] = ""
                continue
            }
            if (i + valLen > len) break
            props[name] = String(data, i, valLen, StandardCharsets.UTF_8)
            i += valLen
        }

        if (props["service_id"] != RoonExtension.SOOD_SERVICE_ID) return null
        val port = props["http_port"]?.toIntOrNull() ?: return null
        val coreId = props["unique_id"] ?: return null
        return DiscoveredCore(
            host = host ?: return null,
            port = port,
            coreId = coreId,
            name = props["name"] ?: "Roon Core",
            displayVersion = props["display_version"] ?: "",
        )
    }

    companion object {
        private const val AREA = "SOOD"
        private const val MULTICAST_GROUP = "239.255.90.90"
        private const val SOOD_PORT = 9003
        private const val SOOD_VERSION: Byte = 2
        private const val RECV_POLL_MS = 400
    }
}
