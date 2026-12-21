package com.dshgo.app.tunnel

import android.content.Context
import com.dsh.remote.Prefs
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Process
import android.util.Log
import com.dsh.remote.TailscaleVpnService
import com.dsh.remote.Tunnel

/**
 * 内嵌 Tailscale 的薄封装。
 *
 * 引擎（libtailscale）跑在本进程里，隧道由我们自己的 [TailscaleVpnService]
 * 建立，并且只把本应用放进隧道（见它的 addAllowedApplication 调用）——
 * 手机其它 App 的路由不受影响，也不需要装官方 Tailscale。
 */
object TsTunnel {

    private const val TAG = "TsTunnel"

    /** Tailscale 账号登录状态；与「隧道是否建立」分开显示。 */
    enum class LoginState { LoggedIn, LoggedOut, Unknown }

    /** 「用户想要隧道」的持久标记。引擎状态不等于隧道状态，重建靠它判断该不该动手。 */
    private const val PREF_WANT = "ts_want"
    private const val PREF_REBUILD = "ts_last_rebuild"

    /** 上一次「自动拉起」的时间（60 s 节流，避免和系统回收打架）。 */
    private const val PREF_AUTOSTART = "ts_last_autostart"

    /** 见过一次隧道真正建立 —— 之后才允许自动拉起。 */
    private const val PREF_EVER = "ts_ever"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("dshgo_tunnel", Context.MODE_PRIVATE)

    /** 用户开过隧道、且没关过。只有它为 true，看门狗才允许重建。 */
    fun wantsTunnel(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_WANT, false)

    /** 上一次建隧道失败的原因（由 TailscaleVpnService.TsBuilder.establish 写入，成功后自动清空）。 */
    fun lastError(ctx: Context): String {
        // 隧道已经建起来了就别再挂着上一次的失败原因 —— 用户看到「隧道建不起来」
        // 而设置里同时显示已连接，会以为是两个 bug（反馈里出现过）。
        if (runCatching { tunUp() }.getOrDefault(false)) return ""
        return runCatching { Prefs.get(ctx).getString("ts_error", "").orEmpty() }.getOrDefault("")
    }

    /** 隧道恢复正常后把失败的痕迹擦掉。 */
    fun clearError(ctx: Context) {
        runCatching { Prefs.get(ctx).edit().remove("ts_error").apply() }
    }

    // commit() 而不是 apply()：停用后要立刻落盘，避免紧接着的网络回调/看门狗
    // 读到旧的 wants=true 又把隧道拉起来（beck.131 停用后自启的根因之一）。
    private fun setWants(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(PREF_WANT, on).commit()

    /**
     * 另一个 VPN（如 Clash）接管了系统唯一的 VPN 槽位 —— 系统回调 onRevoke。
     *
     * 此时必须退让并撤销「用户想连隧道」的意图：否则下一次网络回调 / 看门狗
     * 看到 wants=true 会立刻回头把槽位抢回来，表现为两个 VPN 互相顶（beck.131）。
     * 用户想再用隧道时回到隧道页重新点「启用」即可。
     */
    fun onRevoked(ctx: Context) {
        setWants(ctx, false)
        clearError(ctx)
        com.dshgo.app.data.EventLog.event(ctx, "tunnel", "revoked: yielded to other VPN, wants=false")
    }

    /** VPN 授权是否已经给过；没给过时要走 [VpnService.prepare]。 */
    fun needsConsent(ctx: Context): Intent? = try {
        VpnService.prepare(ctx)
    } catch (t: Throwable) {
        Log.w(TAG, "prepare: ${t.message}")
        null
    }

    /** 引擎有没有起来（不代表隧道已连上）。 */
    fun engineUp(ctx: Context): Boolean = try {
        Tunnel.get(ctx).isEngineUp
    } catch (t: Throwable) {
        false
    }

    /** Tailscale 后端状态：NoState / NeedsLogin / Starting / Running / Stopped … */
    fun state(ctx: Context): String = try {
        Tunnel.get(ctx).backendState().ifBlank { "" }
    } catch (t: Throwable) {
        ""
    }

    fun isRunning(ctx: Context): Boolean = state(ctx) == "Running"

    /**
     * Tailscale 登录态。
     *
     * 引擎还没报过任何状态时返回 [LoginState.Unknown]（检测中），
     * 避免界面一打开就闪一下「未登录」。
     */
    fun loginState(ctx: Context): LoginState = try {
        val t = Tunnel.get(ctx)
        when {
            !t.statusEverOk() -> LoginState.Unknown
            t.needsLogin() -> LoginState.LoggedOut
            t.isLoggedIn() -> LoginState.LoggedIn
            else -> LoginState.LoggedOut
        }
    } catch (t: Throwable) {
        Log.w(TAG, "loginState: ${t.message}")
        LoginState.Unknown
    }

    fun loginStateText(state: LoginState): String = when (state) {
        LoginState.LoggedIn -> "已登录"
        LoginState.LoggedOut -> "未登录"
        LoginState.Unknown -> "登录状态检测中…"
    }

    fun loginStateText(ctx: Context): String = loginStateText(loginState(ctx))

    /**
     * 本应用自己的隧道是否真的建立（我们的 VpnService 拿到了 TUN fd）。
     *
     * ★ 不能扫系统里有没有 `tun*` 接口：Clash 等其它 VPN 也有 `tun0`，那样会把
     * 别人的 VPN 当成自己的「已建立」，导致界面显示已连接、按钮状态卡死（beck.67）。
     * 也不能只看后端 [state]：后端可以一直 Running，而我们的 VpnService 早就没了
     * （切换网络、省电、系统回收都会把它干掉）。
     */
    fun tunUp(): Boolean = try {
        TailscaleVpnService.isTunnelEstablished()
    } catch (t: Throwable) {
        Log.w(TAG, "tunUp: ${t.message}")
        false
    }

    /** 是否处于「只拉起引擎做交互登录」模式（不建隧道）。 */
    fun foregroundOnly(): Boolean = try {
        TailscaleVpnService.isForegroundOnly()
    } catch (t: Throwable) {
        false
    }

    /**
     * 手机上是否有**别的** VPN 正在占用系统唯一的 VPN 槽位（常见如 Clash）。
     *
     * 注意：我们自己的隧道建立后默认网络本身也带 TRANSPORT_VPN，所以先排除 [tunUp]。
     * 其它 VPN 在跑时 `VpnService.Builder.establish()` 会返回 null，隧道建不起来，
     * 界面应明确告知原因，而不是继续尝试启动或显示已建立。
     */
    fun otherVpnActive(ctx: Context): Boolean {
        if (runCatching { tunUp() }.getOrDefault(false)) return false
        return try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
            val self = Process.myUid()
            val oursAlive = runCatching { TailscaleVpnService.isServiceAlive() }.getOrDefault(false)
            // 不能只看 activeNetwork：网络切换瞬间旧 VPN 可能还挂在其它 network 上；
            // 也不能把我们自己尚未建立 TUN 的 VpnService 当成「别人的 VPN」。
            val checked = HashSet<Network>()
            fun isOtherVpn(network: Network?): Boolean {
                if (network == null || !checked.add(network)) return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
                // ownerUid 在 API 29+ 为公开字段；低版本没有归属信息，只能以服务存活近似。
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) caps.ownerUid != self else !oursAlive
            }
            // 有些 ROM 的 allNetworks 不包含已经不再默认的 VPN，但 activeNetwork /
            // 默认网络仍会短暂指向它。逐个补查并去重，避免漏判后去抢别人的 VPN 槽位。
            if (isOtherVpn(cm.activeNetwork)) return true
            cm.allNetworks.any { isOtherVpn(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "otherVpnActive: ${t.message}")
            false
        }
    }

    /**
     * 该有隧道却没有 → 重建一次。返回是否真的发起了重建。
     *
     * 只在「用户要过隧道 + 后端在跑 + TUN 不存在」时动手：后端没跑说明用户根本没要，
     * 这时候去 start 会把一个没登录过的引擎拉起来，白白耗电。
     */
    fun ensureTunnel(ctx: Context): Boolean {
        val want = wantsTunnel(ctx)
        if (!want) return false
        if (runCatching { tunUp() }.getOrDefault(false)) {
            clearError(ctx)
            markEverConnected(ctx)
            return false
        }
        // 别的 VPN 占着槽位时启动也只会 establish 失败；交给看门狗在对方停掉后再拉起。
        if (otherVpnActive(ctx)) return false
        // 不能拿「引擎状态」当门槛：VpnService 被系统单独回收时引擎往往还活着，
        // 状态甚至是 Running —— 旧逻辑正是因此在 Running 下拒绝重建，隧道一死就一直死。
        // 现在只要「想连 + 没有 tun」就重建，只做 30 s 节流，避免和自身的启动流程抢。
        val now = System.currentTimeMillis()
        val last = prefs(ctx).getLong(PREF_REBUILD, 0L)
        if (now - last < 30_000L) return false
        prefs(ctx).edit().putLong(PREF_REBUILD, now).putLong(PREF_AUTOSTART, now).apply()
        val st = state(ctx)
        com.dshgo.app.data.EventLog.event(ctx, "tunnel", "rebuild: tun missing, state=$st")
        return start(ctx)
    }

    /** 记下「这台手机上隧道真的连通过」——自动拉起只对这类设备生效。 */
    fun markEverConnected(ctx: Context) {
        if (!prefs(ctx).getBoolean(PREF_EVER, false)) {
            prefs(ctx).edit().putBoolean(PREF_EVER, true).apply()
        }
    }

    fun everConnected(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_EVER, false)

    /**
     * 该有隧道却没有 → 自己拉起来（60 s 节流）。
     *
     * 场景（用户 2026-11-12 报的第 4 条）：出门切到蜂窝，或者先用过别的 VPN，
     * 系统的 VpnService 被顶掉/回收；只靠 15 s 看门狗不够 —— 进程被杀后
     * 看门狗也不在，回到 App 时隧道还是「没启动」。
     *
     * 唯一门槛是 [wantsTunnel]（用户明确点过启用且没点停用）。旧版本用
     *「曾经连通过就允许自动拉起」兜底，结果用户点停用后 wants=false，但只要
     * everConnected=true，网络回调/看门狗照样把隧道拉起来（beck.131）。
     */
    fun autostart(ctx: Context): Boolean {
        if (runCatching { tunUp() }.getOrDefault(false)) {
            clearError(ctx)
            markEverConnected(ctx)
            return false
        }
        if (otherVpnActive(ctx)) return false
        if (!wantsTunnel(ctx)) return false
        val now = System.currentTimeMillis()
        if (now - prefs(ctx).getLong(PREF_AUTOSTART, 0L) < 60_000L) return false
        prefs(ctx).edit().putLong(PREF_AUTOSTART, now).putLong(PREF_REBUILD, now).apply()
        com.dshgo.app.data.EventLog.event(
            ctx, "tunnel", "autostart: tun missing (engine=${engineUp(ctx)})",
        )
        return start(ctx)
    }

    /**
     * 网络环境变化（切 Wi-Fi/蜂窝、VPN 让出槽位、其它 VPN 关闭）时主动补检。
     *
     * 比看门狗（最长 60s）更快，同时用两个时间戳共同节流，避免同一拍被
     * recover/ensure/autostart 各启动一次。返回是否真的发起了启动。
     */
    fun recoverOnNetworkChange(ctx: Context, reason: String): Boolean {
        if (runCatching { tunUp() }.getOrDefault(false)) {
            clearError(ctx)
            markEverConnected(ctx)
            return false
        }
        if (!wantsTunnel(ctx)) return false
        if (needsConsent(ctx) != null) return false
        if (otherVpnActive(ctx)) return false
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val last = maxOf(p.getLong(PREF_REBUILD, 0L), p.getLong(PREF_AUTOSTART, 0L))
        if (now - last < 4_000L) return false
        p.edit().putLong(PREF_REBUILD, now).putLong(PREF_AUTOSTART, now).apply()
        com.dshgo.app.data.EventLog.event(
            ctx, "tunnel", "recover($reason): tun missing, engine=${engineUp(ctx)}",
        )
        return start(ctx)
    }

    /**
     * 隧道状态的人话版，**三分**：没启动 / 连不上 / 已连接。
     *
     * 以前设置里只把后端状态（Running/Stopped…）和 tunUp 混在一起说，
     * 用户看不出「隧道根本没起」和「起了但没连上」的区别（bug 4）。
     */
    fun statusText(ctx: Context): String {
        val st = state(ctx)
        val tun = runCatching { tunUp() }.getOrDefault(false)
        return when {
            tun && st == "Running" -> "已连接"
            tun && st == "Starting" -> "隧道已建立，正在连后端"
            tun -> "隧道已建立，后端未连接"
            otherVpnActive(ctx) -> "未连接 · 其它 VPN 正在运行（如 Clash）"
            !wantsTunnel(ctx) -> "未启用"
            needsConsent(ctx) != null -> "未连接 · 需要重新授权"
            !engineUp(ctx) -> "未启动"
            st == "NeedsLogin" -> "未连接 · 需要登录"
            st == "Starting" -> "未连接 · 正在启动"
            st.isNotBlank() -> "未连接 · $st"
            else -> "未连接"
        }
    }

    /** 设置里第二行的说明 —— 按当前卡在哪一步给下一步动作。 */
    fun hint(ctx: Context): String {
        val tun = runCatching { tunUp() }.getOrDefault(false)
        return when {
            tun -> "隧道只接入本应用，不影响其它 App；与系统 Tailscale 不能同时开。"
            otherVpnActive(ctx) ->
                "本应用不会抢占其它 VPN：手机已有其它 VPN（如 Clash）占用唯一的 VPN 通道，隧道不会启动或重建。Android 同一时间只允许一条 VpnService；要共存请让其它代理改用代理模式（HTTP/SOCKS，不走 VPN）或把 Tailscale 放到路由器上。停用其它 VPN 后回到这里点「启用」即可。"
            !wantsTunnel(ctx) ->
                "隧道已停用，不会自动重连。需要时点「管理」进入隧道页，再点「启用隧道」。"
            needsConsent(ctx) != null ->
                "隧道没启动：Android 只允许一个 VPN，用过别的 VPN 后要把授权还回来。点「管理」授权，之后会自动重连。"
            !engineUp(ctx) -> "隧道没启动。出门（蜂窝 / 别人的 Wi-Fi）时点「管理」启动；同一网段可不用。"
            state(ctx) == "NeedsLogin" -> "隧道进程在，但还没登录 Tailscale。点「管理」登录一次即可。"
            else -> "隧道进程在，但没连上后端（登录过期或网络不通）。点「管理」重建。"
        }
    }

    /** 交互式登录地址（登录后引擎会自己拿到节点）。 */
    fun loginUrl(ctx: Context): String = try {
        val t = Tunnel.get(ctx)
        // 引擎有时会把空值序列化成字符串 "null"，别原样摆到界面上
        listOf(t.authURL().orEmpty(), t.browseURL().orEmpty())
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.equals("null", true) }
            ?: ""
    } catch (t: Throwable) {
        ""
    }

    /** 发起一次交互式登录，返回跳转地址。 */
    fun startLogin(ctx: Context): String = try {
        Tunnel.get(ctx).startLogin().ifBlank { loginUrl(ctx) }
    } catch (t: Throwable) {
        ""
    }

    /**
     * 返回是否真的向系统发起了启动。
     *
     * Android 同一时刻只允许一条 VPN。即使只是 startService 再等 establish()
     * 失败，系统也可能在授权/建立阶段把用户已经开着的 VPN 顶掉，所以这里在
     * 发起前就拒绝；用户的「想连隧道」意图仍然记下来，等对方关闭或网络恢复
     * 后由 ensureTunnel / recoverOnNetworkChange 自动拉起。
     */
    fun start(ctx: Context): Boolean {
        if (otherVpnActive(ctx)) {
            com.dshgo.app.data.EventLog.event(ctx, "tunnel", "start deferred: other VPN active")
            return false
        }
        // 只有在真正放行后才记下「用户想连」：被其它 VPN 挡下时不留下 wants=true，
        // 否则对方一关闭，看门狗就会未经用户同意自动接管槽位。
        setWants(ctx, true)
        clearError(ctx)
        // 记下这次用户发起的启动时间：隧道页 1.2s 轮询里的 ensureTunnel() 只在
        // 30s 没有重建记录时才会补发 startService，不记的话点一次「启用」会紧接着
        // 被轮询再发一次 START，导致引擎刚 Established 就被停掉重建（tun0→tun1 抖动）。
        val now = System.currentTimeMillis()
        prefs(ctx).edit().putLong(PREF_REBUILD, now).putLong(PREF_AUTOSTART, now).apply()
        // 事件流水：崩在哪一步全靠它 —— 服务启动、引擎启动、VPN 建立是三个不同的位置。
        com.dshgo.app.data.EventLog.event(ctx, "tunnel", "start requested")
        val intent = Intent(ctx, TailscaleVpnService::class.java)
            .setAction(TailscaleVpnService.ACTION_START)
        // 隧道不再单独占用一条前台通知：用普通服务启动，隧道状态并入主常驻通知。
        // 调用方都在前台（Activity）或已持有前台服务（WatchService），系统允许启动。
        val started = runCatching { ctx.startService(intent) }
        val err = started.exceptionOrNull()
        if (err != null) {
            com.dshgo.app.data.EventLog.event(ctx, "tunnel", "start failed: ${err.javaClass.simpleName}")
            return false
        }
        return true
    }

    /** 只把引擎拉起来（登录期间不建隧道）。 */
    fun startForegroundOnly(ctx: Context) {
        val intent = Intent(ctx, TailscaleVpnService::class.java)
            .setAction(TailscaleVpnService.ACTION_START_FOREGROUND_ONLY)
        runCatching { ctx.startService(intent) }
    }

    fun stop(ctx: Context) {
        setWants(ctx, false)
        clearError(ctx)
        val stopIntent = Intent(ctx, TailscaleVpnService::class.java)
            .setAction(TailscaleVpnService.ACTION_STOP)
        val alive = runCatching { TailscaleVpnService.isServiceAlive() }.getOrDefault(false)
        if (alive) {
            val delivered = runCatching { ctx.startService(stopIntent) }
            if (delivered.isSuccess) return
            Log.w(TAG, "stop: startService failed: ${delivered.exceptionOrNull()?.message}")
        }
        // 服务不在（或系统拒绝送达 STOP）：不要为了停用把服务重新拉起来。
        // 退到后台线程直接把引擎的 WantRunning 复位，并兜底 stopService。
        Thread {
            runCatching {
                // 只有引擎已在本进程里活着才去改它；引擎没起来就没什么要停的。
                if (Tunnel.get(ctx).isEngineUp) Tunnel.get(ctx).setWantRunning(false)
            }.onFailure { Log.w(TAG, "stop: setWantRunning(false): ${it.message}") }
            runCatching { ctx.stopService(Intent(ctx, TailscaleVpnService::class.java)) }
        }.apply { isDaemon = true }.start()
    }

    /** 本节点的 tailnet 地址（100.x.y.z），拿不到时返回空串。 */
    fun selfAddress(ctx: Context): String = try {
        val t = Tunnel.get(ctx)
        val self = t.status().optJSONObject("Self")
        val ips = self?.optJSONArray("TailscaleIPs")
        if (ips != null && ips.length() > 0) ips.optString(0, "") else ""
    } catch (t: Throwable) {
        ""
    }
}
