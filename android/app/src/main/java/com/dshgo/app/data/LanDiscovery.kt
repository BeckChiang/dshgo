package com.dshgo.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 局域网内「主动向电脑要地址」（UDP 广播 → 电脑端 discovery 应答器）。
 *
 * 为什么需要它：以前「获取电脑端局域网地址」只能通过一条**已经连上**的连接
 * （通常是 Tailscale）去问电脑；如果当时只有过期的局域网地址、隧道又没起来，
 * 就没有任何路能问到新地址。UDP 广播不依赖先连上谁 —— 同一网段里电脑听见就回。
 *
 * 实现要点：
 * - 每张物理 Wi‑Fi/以太网网卡单独一个 DatagramSocket，并用 `network.bindSocket`
 *   把它钉在物理网卡上，避免内嵌 Tailscale 把广播吞进 tun。
 * - 同时发受限广播 255.255.255.255 与按 IPv4/前缀算出的子网定向广播。
 * - 请求带随机 nonce；只认 nonce 对得上的 `discover-reply`，不认其它广播包。
 * - 150ms 后重发一次（UDP 不可靠）；收到首个应答后再等 ~250ms 收集同网段的其它电脑。
 */
object LanDiscovery {

    const val UDP_PORT = 3081
    private const val PROTO = 1
    private const val REQUEST_TIMEOUT_MS = 1_500L

    data class Found(
        val deviceId: String,
        val deviceName: String,
        val lanUrls: List<String>,
        val tailUrls: List<String>,
        /** 来源地址拼出的入口，如 http://192.168.31.221:3081 */
        val sourceUrl: String,
        val listening: Boolean,
        val upstreamReachable: Boolean,
        val via: String = "udp",
    ) {
        val usable: Boolean get() = listening && upstreamReachable
        val candidateUrls: List<String>
            get() = (lanUrls + tailUrls + sourceUrl).mapNotNull { normalizeUrl(it) }.distinct()
        val key: String get() = deviceId.ifBlank { sourceUrl }
    }

    fun normalizeUrl(raw: String): String? {
        val t = raw.trim().trimEnd('/')
        if (t.startsWith("http://") || t.startsWith("https://")) return t.takeIf { it.length > 8 }
        return null
    }

    fun buildRequest(nonce: String): ByteArray = JSONObject()
        .put("name", "dshgo")
        .put("type", "discover")
        .put("proto", PROTO)
        .put("nonce", nonce)
        .toString()
        .toByteArray(Charsets.UTF_8)

    /** 解析并校验一条应答；格式不对、nonce 不符一律返回 null。 */
    fun parseReply(text: String, expectedNonce: String, sourceAddress: String): Found? {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (o.optString("name") != "dshgo") return null
        if (o.optString("type") != "discover-reply") return null
        if (o.optInt("proto", -1) != PROTO) return null
        if (o.optString("nonce") != expectedNonce) return null
        val port = o.optInt("port", -1).takeIf { it in 1..65535 } ?: return null
        val source = normalizeUrl("http://$sourceAddress:$port") ?: return null
        val addrs = o.optJSONObject("addrs")
        fun list(key: String): List<String> {
            val arr = addrs?.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> normalizeUrl(arr.optString(i)) }
        }
        return Found(
            deviceId = if (o.isNull("deviceId")) "" else o.optString("deviceId"),
            deviceName = if (o.isNull("deviceName")) "" else o.optString("deviceName"),
            lanUrls = list("lan"),
            tailUrls = list("tail"),
            sourceUrl = source,
            listening = o.optBoolean("listening", false),
            upstreamReachable = o.optBoolean("upstreamReachable", true),
        )
    }

    /** 在所有物理局域网网卡上广播询问，返回去重后的应答。 */
    suspend fun ask(ctx: Context, timeoutMs: Long = REQUEST_TIMEOUT_MS): List<Found> =
        withContext(Dispatchers.IO) {
            val app = ctx.applicationContext
            val ifaces = PhysicalNet.lanNetworks(app)
            if (ifaces.isEmpty()) return@withContext emptyList()
            val nonce = UUID.randomUUID().toString().replace("-", "").take(24)
            val request = buildRequest(nonce)
            val manager = app.getSystemService(ConnectivityManager::class.java)
            val found = ConcurrentHashMap<String, Found>()
            coroutineScope {
                for (iface in ifaces) {
                    launch(Dispatchers.IO) {
                        runCatching {
                            askOnIface(app, manager, iface, request, nonce, timeoutMs, found)
                        }.onFailure {
                            EventLog.event(app, "discover", "udp error ${iface.interfaceName}: ${it.message}")
                        }
                    }
                }
            }
            found.values.sortedWith(
                compareByDescending<Found> { it.usable }
                    .thenBy { it.deviceName.ifBlank { it.sourceUrl } },
            )
        }

    private fun askOnIface(
        app: Context,
        @Suppress("UNUSED_PARAMETER") manager: ConnectivityManager?,
        iface: PhysicalNet.Iface,
        request: ByteArray,
        nonce: String,
        timeoutMs: Long,
        found: MutableMap<String, Found>,
    ) {
        val targets = LinkedHashSet<InetAddress>()
        targets.add(InetAddress.getByName("255.255.255.255"))
        for ((address, prefix) in iface.ipv4) {
            directedBroadcast(address, prefix)?.let { targets.add(it) }
        }
        val socket = DatagramSocket(null)
        try {
            socket.reuseAddress = true
            socket.broadcast = true
            socket.bind(InetSocketAddress(0))
            var pinned = true
            runCatching { iface.network.bindSocket(socket) }.onFailure { pinned = false }
            // 第二轮只在确实钉在物理网卡上时重发；没钉上的 socket 默认走系统路由（可能落进 VPN）。
            val sendTargets = if (pinned) targets else listOf(InetAddress.getByName("255.255.255.255"))
            fun fire() {
                for (target in sendTargets) {
                    runCatching {
                        socket.send(DatagramPacket(request, request.size, target, UDP_PORT))
                    }
                }
            }
            fire()
            val started = System.currentTimeMillis()
            val deadline = started + timeoutMs
            var resent = false
            var firstReplyAt = 0L
            val buf = ByteArray(4096)
            while (true) {
                val now = System.currentTimeMillis()
                if (now >= deadline) break
                if (!resent && now - started >= 150) {
                    resent = true
                    fire()
                }
                if (firstReplyAt > 0 && now - firstReplyAt >= 250) break
                val slice = minOf(120L, deadline - now).coerceAtLeast(1L)
                socket.soTimeout = slice.toInt()
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Throwable) {
                    break
                }
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val addr = packet.address?.hostAddress ?: continue
                val reply = parseReply(text, nonce, addr) ?: continue
                if (found.putIfAbsent(reply.key, reply) == null) {
                    if (firstReplyAt == 0L) firstReplyAt = System.currentTimeMillis()
                    EventLog.event(
                        app,
                        "discover",
                        "udp reply from ${reply.sourceUrl} device=${reply.deviceId.ifEmpty { "-" }}",
                    )
                }
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    /** 由 IPv4 与前缀长度算子网定向广播地址，如 192.168.31.221/24 → 192.168.31.255。 */
    fun directedBroadcast(address: java.net.Inet4Address, prefix: Int): InetAddress? {
        if (prefix !in 1..30) return null
        val ip = address.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }
        val mask = -1 shl (32 - prefix)
        val bcast = ip or mask.inv()
        val bytes = byteArrayOf(
            (bcast ushr 24).toByte(),
            (bcast ushr 16).toByte(),
            (bcast ushr 8).toByte(),
            bcast.toByte(),
        )
        return runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
    }
}
