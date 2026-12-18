package com.dshgo.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties
import android.util.Log

/**
 * 网络切换看门狗。
 *
 * 手机从家里 Wi-Fi 走到 4G、或者从 4G 回到 Wi-Fi 时，页面里那条 TCP/WS 已经死了，
 * 但 WebView 自己不会重连 —— 表现为" App 开着但一直转圈"。
 * 这里只在**网络实际换了**之后回调一次，由 MainActivity 决定要不要 reload。
 */
object NetWatcher {
    private const val TAG = "dshgo-net"

    private var cm: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    /**
     * 上一次判定出的「物理链路」。**不把 VPN 算进去** ——
     *
     * 本应用自己会在任何网络之上挂一条 tun（内嵌 Tailscale）。隧道建起来/断掉的
     * 那一刻 `activeNetwork` 会切成 VPN，若按 activeNetwork 判 Wi-Fi，就会得出
     * 「刚才在家网络、现在不是」的假结论，于是页面自己重载一次 ——
     * 用户看到的就是「DSH 界面明明已经出来了，却又自己刷新了一次」。
     */
    private var lastFingerprint: String? = null
    private var appContext: Context? = null

    private const val PREFS = "dshgo_net"
    private const val KEY_FP = "last_fp"

    private fun save(ctx: Context, fp: String) {
        runCatching { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FP, fp).apply() }
    }

    fun attach(context: Context, onSwitch: () -> Unit) {
        if (callback != null) return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        cm = manager
        val app = context.applicationContext
        appContext = app
        val now = PhysicalNet.fingerprint(app)
        // 记住上一次看到过的网络：App 在后台时回调已注销，但期间从 Wi-Fi 换到蜂窝、
        // 或回到另一个 Wi-Fi，重新 attach 时靠持久化的指纹发现「网络已经变了」。
        val saved = runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FP, null)
        }.getOrNull()
        lastFingerprint = saved ?: now
        save(app, now)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = handle(onSwitch)
            override fun onLost(network: Network) = handle(onSwitch)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                handle(onSwitch)
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) =
                handle(onSwitch)
        }
        runCatching {
            manager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                cb,
            )
            callback = cb
        }.onFailure { Log.w(TAG, "register failed", it) }
        if (saved != null && saved != now) {
            Log.i(TAG, "network changed while detached: $saved -> $now")
            EventLog.event(app, "net", "path changed (background) -> ${if (now.startsWith("lan:")) "lan" else if (now == "none") "none" else "cell"}")
            runCatching { onSwitch() }
        }
    }

    fun detach() {
        val manager = cm
        val cb = callback
        if (manager != null && cb != null) runCatching { manager.unregisterNetworkCallback(cb) }
        callback = null
        cm = null
        lastFingerprint = null
        appContext = null
    }

    /**
     * 物理链路指纹真的变了才回调。指纹包含网卡句柄与 IPv4/前缀，所以
     * 「Wi‑Fi A → Wi‑Fi B」「同一 Wi‑Fi 换网段（重新拿 DHCP）」「Wi‑Fi ↔ 蜂窝」
     * 都会触发；VPN 建立/消失、信号强度变化、DNS 变化不会。
     */
    private fun handle(onSwitch: () -> Unit) {
        val ctx = appContext ?: return
        val now = PhysicalNet.fingerprint(ctx)
        val before = lastFingerprint
        lastFingerprint = now
        if (before == null || before == now) return
        save(ctx, now)
        Log.i(TAG, "network fingerprint changed: $before -> $now")
        EventLog.event(ctx, "net", "path changed -> ${if (now.startsWith("lan:")) "lan" else if (now == "none") "none" else "cell"}")
        runCatching { onSwitch() }
    }

    /** 当前有没有可用的物理链路（Wi‑Fi/以太网/蜂窝，不算纯 VPN）。 */
    fun hasUsableNetwork(context: Context): Boolean =
        PhysicalNet.fingerprint(context.applicationContext) != "none"
}
