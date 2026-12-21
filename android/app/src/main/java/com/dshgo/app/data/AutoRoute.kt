package com.dshgo.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.dshgo.app.Prefs

/**
 * 自动选路：只有「确认自己在同一个局域网里」才用局域网地址，其余一律用 Tailscale 地址。
 *
 * 判定顺序（都无网络 IO，纯本地判断，可在网络回调里直接调）：
 * 1. 当前网络不是 Wi-Fi/以太网 → 一定走隧道地址。
 * 2. 是 Wi-Fi，但当前地址是 100.x（Tailscale）而列表里有局域网地址 → 换回局域网。
 * 3. 是 Wi-Fi，但当前地址是局域网地址 → 保持（真正的可达性由页面自己报错，探测交给用户点「检查」）。
 */
object AutoRoute {

    fun isTailscaleUrl(url: String): Boolean = host(url).startsWith("100.")

    fun isLanUrl(url: String): Boolean {
        val h = host(url)
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true
        val parts = h.split('.')
        return parts.size == 4 && parts[0] == "172" && (parts[1].toIntOrNull() ?: -1) in 16..31
    }

    /** 自动选路开关。默认关闭；只有用户在添加/编辑页明确开启过才为 true。 */
    fun isAutoRouteEnabled(context: Context): Boolean =
        context.getSharedPreferences("dshgo_connect", Context.MODE_PRIVATE)
            .getBoolean("auto_route", false)

    fun onWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        fun usable(caps: NetworkCapabilities?): Boolean =
            caps != null &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

        // Tailscale 的 VPN 成为 activeNetwork 时，直接看 activeNetwork 会把「明明连着 Wi-Fi」
        // 误判成非 Wi-Fi，于是自动选路永远只走隧道。这里扫一遍所有网络找底层 Wi-Fi/以太网。
        runCatching {
            for (n in cm.allNetworks) {
                if (usable(cm.getNetworkCapabilities(n))) return true
            }
        }
        val network = cm.activeNetwork ?: return false
        return usable(cm.getNetworkCapabilities(network))
    }

    /** 返回应当使用的地址；null 表示保持不变。 */
    fun pick(context: Context, connections: List<Connection>, current: String?): String? {
        if (connections.isEmpty()) return null
        if (!isAutoRouteEnabled(context)) return null

        // 只考虑当前这台电脑的地址：多台电脑混在一起时，pick 到另一台的地址会让
        // 页面突然跳到别的电脑。
        val cur = Prefs.normalize(current.orEmpty())
        val currentDevice = connections.firstOrNull { Prefs.normalize(it.url) == cur }?.deviceId
        val pool = if (!currentDevice.isNullOrBlank()) {
            connections.filter { it.deviceId == currentDevice }
        } else {
            connections
        }
        if (pool.isEmpty()) return null
        val lan = pool.firstOrNull { it.channelRole() == KIND_LAN }?.url
        val tail = pool.firstOrNull { it.channelRole() == KIND_TUNNEL }?.url
        return when {
            // 不在 Wi-Fi 上：一定走隧道；没有隧道地址就保持原样（让页面自己报错更诚实）
            !onWifi(context) -> tail?.takeIf { cur.isEmpty() || Prefs.normalize(it) != cur }
            // 在同一局域网：优先局域网地址，没有就用隧道
            lan != null && cur.isNotEmpty() &&
                (pool.firstOrNull { Prefs.normalize(it.url) == cur }?.channelRole()
                    ?: inferChannelKind(cur)) == KIND_TUNNEL -> lan
            lan == null -> tail?.takeIf { cur.isEmpty() || Prefs.normalize(it) != cur }
            else -> null
        }
    }

    private fun host(url: String): String =
        url.removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore(':')
}
