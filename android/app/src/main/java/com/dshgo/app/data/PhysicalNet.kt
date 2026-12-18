package com.dshgo.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import okhttp3.OkHttpClient
import java.net.Inet4Address

/**
 * 物理网络视图（Wi‑Fi / 以太网 / 蜂窝），**一律排除 VPN**。
 *
 * 内嵌 Tailscale 的 VPN 会把默认路由全量接管：不显式绑定物理网卡时，
 * 发往 192.168.x.x 的探测、TCP 扫描、UDP 广播都可能被塞进 tun 沉底。
 * 这里集中选网卡、算网络指纹、给 OkHttp 绑 socketFactory，探测与发现共用一份。
 *
 * 网络指纹只包含「哪张物理网卡、什么地址」，刻意不含信号强度 / DNS / 验证状态，
 * 否则 Wi‑Fi 信号抖动或捕获门户探测完成都会误判成换了网、反复重连。
 */
object PhysicalNet {

    data class Iface(
        val network: Network,
        val interfaceName: String,
        val transport: String,
        /** 本网卡上的 IPv4 地址与前缀长度（已排除回环与 169.254）。 */
        val ipv4: List<Pair<Inet4Address, Int>>,
    ) {
        val key: String
            get() {
                val addrs = ipv4.joinToString(",") { (a, p) -> "${a.hostAddress}/$p" }
                return "$transport:${interfaceName.ifBlank { network.toString() }}:$addrs"
            }
    }

    private fun cm(ctx: Context): ConnectivityManager? =
        ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /** 所有可用（有 INTERNET 能力）的非 VPN Wi‑Fi / 以太网网卡，Wi‑Fi 在前。 */
    fun lanNetworks(ctx: Context): List<Iface> {
        val manager = cm(ctx) ?: return emptyList()
        val out = ArrayList<Iface>()
        runCatching { manager.allNetworks }.getOrNull()?.forEach { network ->
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@forEach
            val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val eth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!wifi && !eth) return@forEach
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@forEach
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@forEach
            val lp = runCatching { manager.getLinkProperties(network) }.getOrNull()
            val addrs = lp?.linkAddresses.orEmpty().mapNotNull { la ->
                val a = la.address as? Inet4Address ?: return@mapNotNull null
                if (a.isLoopbackAddress || a.isLinkLocalAddress) return@mapNotNull null
                a to la.prefixLength
            }
            out.add(
                Iface(
                    network = network,
                    interfaceName = lp?.interfaceName.orEmpty(),
                    transport = if (wifi) "wifi" else "eth",
                    ipv4 = addrs,
                ),
            )
        }
        return out.sortedWith(compareBy({ if (it.transport == "wifi") 0 else 1 }, { it.interfaceName }))
    }

    /** 首选物理网络（局域网探测绑它）；没有 Wi‑Fi/以太网时退到非 VPN 蜂窝，用于网络指纹。 */
    fun preferredNetwork(ctx: Context): Network? {
        lanNetworks(ctx).firstOrNull()?.let { return it.network }
        val manager = cm(ctx) ?: return null
        return runCatching { manager.allNetworks }.getOrNull()?.firstOrNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    /** 首选局域网网卡；只用于绑需要直连局域网的请求。 */
    fun lanNetwork(ctx: Context): Network? = lanNetworks(ctx).firstOrNull()?.network

    /**
     * 物理链路指纹：优先取 Wi‑Fi/以太网；没有则取非 VPN 蜂窝；否则 none。
     * 同一传输层换了路由器 / 换了网段 / 换了网卡句柄都会变。
     */
    fun fingerprint(ctx: Context): String {
        val lan = lanNetworks(ctx)
        if (lan.isNotEmpty()) {
            return "lan:" + lan.map { it.key }.sorted().joinToString("|")
        }
        val manager = cm(ctx) ?: return "none"
        val cells = runCatching { manager.allNetworks }.getOrNull().orEmpty().mapNotNull { network ->
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            network.toString()
        }
        return if (cells.isEmpty()) "none" else "cell:" + cells.sorted().joinToString("|")
    }

    /** 把 OkHttp 客户端绑到某张物理网卡（绕开 VPN tun）。 */
    fun boundClient(base: OkHttpClient, network: Network?): OkHttpClient =
        if (network == null) base
        else base.newBuilder().socketFactory(network.socketFactory).build()
}
