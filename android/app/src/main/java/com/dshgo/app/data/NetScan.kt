package com.dshgo.app.data

import android.content.Context
import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 局域网自动发现：电脑换了 IP / 路由器换了网段 / 刚从蜂窝切回一个陌生 Wi‑Fi 时，
 * 不靠用户记得地址，自己把同一网段里的 dshgo 电脑找出来。
 *
 * ## 两条路，先轻后重
 *
 * 1. **UDP 主动询问（首选）**：向 UDP 3081 广播 `discover`，新版电脑插件立即回
 *    `discover-reply`（设备身份 + 当前 LAN/Tail 地址 + TCP 端口）。几十毫秒就有结果，
 *    不扫网、不吵醒整个网段。见 [LanDiscovery]。
 * 2. **TCP /24 兜底**：电脑端还是旧版插件（没有 UDP 应答器）时，逐 IP 探
 *    `http://<ip>:3081/__dshgo__/info`，认 `name == "dshgo"`。并发 32、单探 500ms、
 *    总预算 6s；局域网里 ARP 都通时一轮通常 1 秒内扫完。
 *
 * ## 绑定物理网卡
 *
 * 扫描 socket 与请求客户端都绑在非 VPN 的 Wi‑Fi/以太网网卡上（[PhysicalNet]），
 * 否则内嵌 Tailscale 会把 192.168.x.x 全塞进 tun，局域网发现永远为空。
 * 蜂窝下不做局域网发现（运营商内网与电脑无关）。
 *
 * ## 发现即入账
 *
 * 每个命中都交给 [ConnectionStore.adoptDiscovered]：已有设备就地改地址并补齐通道，
 * 新设备直接新建成连接。调用方拿到 Found 列表后只需挑一条探测并自动连接。
 */
object NetScan {

    private const val PORT = 3081

    /** 单个 IP 的探测上限（旧插件 /info 可能还要查一次版本，给足 500ms）。 */
    private const val TIMEOUT_MS = 500L

    /** 并发数。 */
    private const val CONCURRENCY = 32

    /** TCP 扫网的总预算。 */
    private const val BUDGET_MS = 6_000L

    /** UDP 主动询问的等待上限。 */
    private const val UDP_TIMEOUT_MS = 1_500L

    /** 后台（小组件）自动扫描的最小间隔；App 内换网自动连接不受此限。 */
    private const val MIN_INTERVAL_MS = 60_000L

    private const val PREF = "dshgo_netscan"
    private const val KEY_LAST = "last_scan"
    private const val KEY_SIG = "last_sig"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            // 254 个必失败连接不值得重试
            .retryOnConnectionFailure(false)
            .build()
    }

    /** 串行化并发调用：小组件刷新与前台自动连接同时触发时只扫一轮。 */
    private val scanMutex = Mutex()

    @Volatile private var lastSignature: String = ""
    @Volatile private var lastFinishedAt: Long = 0L
    @Volatile private var lastResults: List<LanDiscovery.Found> = emptyList()

    /**
     * 小组件失败后的兜底发现：仅当网络指纹变了（换 Wi‑Fi/换网段）或距上次扫描超过 60s 才真的扫。
     */
    suspend fun scanIfDue(ctx: Context): List<LanDiscovery.Found> {
        val app = ctx.applicationContext
        val sig = PhysicalNet.fingerprint(app)
        if (!sig.startsWith("lan:")) return emptyList()
        val now = System.currentTimeMillis()
        if (sig == lastSignature && now - lastFinishedAt < MIN_INTERVAL_MS) return emptyList()
        val sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (sp.getString(KEY_SIG, "") == sig && now - sp.getLong(KEY_LAST, 0L) < MIN_INTERVAL_MS) {
            return emptyList()
        }
        return scanMutex.withLock {
            val now2 = System.currentTimeMillis()
            if (sig == lastSignature && now2 - lastFinishedAt < 2_000L) return@withLock lastResults
            val results = runScan(app, BUDGET_MS)
            lastSignature = sig
            lastFinishedAt = System.currentTimeMillis()
            lastResults = results
            sp.edit().putLong(KEY_LAST, now2).putString(KEY_SIG, sig).commit()
            results
        }
    }

    /**
     * 立即做一轮发现（UDP 优先，无应答再 TCP 扫 /24）。供换网后的自动连接 / 主动发现调用，
     * 不受 60s 节流；命中结果已经写入 [ConnectionStore]。
     */
    suspend fun discover(ctx: Context, budgetMs: Long = BUDGET_MS): List<LanDiscovery.Found> {
        val app = ctx.applicationContext
        if (PhysicalNet.fingerprint(app) == "none") return emptyList()
        if (!PhysicalNet.fingerprint(app).startsWith("lan:")) return emptyList()
        return scanMutex.withLock { runScan(app, budgetMs) }
    }

    private suspend fun runScan(app: Context, budgetMs: Long): List<LanDiscovery.Found> {
        if (budgetMs <= 0) return emptyList()
        val started = System.currentTimeMillis()
        // 1) UDP 主动询问：电脑端插件听见就回，不扫网。
        val udp = runCatching { LanDiscovery.ask(app, minOf(UDP_TIMEOUT_MS, budgetMs)) }
            .getOrDefault(emptyList())
        val udpFound = udp.mapNotNull { reply ->
            val adopted = runCatching {
                ConnectionStore.adoptDiscovered(
                    app,
                    reply.deviceId,
                    reply.deviceName,
                    reply.lanUrls,
                    reply.tailUrls,
                    reply.sourceUrl,
                )
            }.getOrNull()
            EventLog.event(
                app,
                "discover",
                "udp adopt ${reply.sourceUrl} device=${reply.deviceId.ifEmpty { "-" }} conn=${adopted?.id ?: "-"} usable=${reply.usable}",
            )
            reply
        }
        if (udpFound.isNotEmpty()) return udpFound

        // 2) TCP 兜底：旧版插件没有 UDP 应答器。
        val remaining = budgetMs - (System.currentTimeMillis() - started)
        if (remaining <= 100) return emptyList()
        return tcpSweep(app, started + remaining)
    }

    private suspend fun tcpSweep(app: Context, deadline: Long): List<LanDiscovery.Found> = coroutineScope {
        val ifaces = PhysicalNet.lanNetworks(app)
        // base -> 物理网络（同一 IP 只扫一次）
        val targets = LinkedHashMap<String, Network>()
        for (iface in ifaces) {
            for ((addr, prefixLen) in iface.ipv4) {
                val b = addr.address
                val prefix = "${b[0].toInt() and 0xff}.${b[1].toInt() and 0xff}.${b[2].toInt() and 0xff}"
                val own = b[3].toInt() and 0xff
                for (last in 1..254) {
                    if (last == own) continue
                    val base = "http://$prefix.$last:$PORT"
                    if (base !in targets) targets[base] = iface.network
                }
            }
        }
        if (targets.isEmpty()) return@coroutineScope emptyList()
        val clients = HashMap<Network, OkHttpClient>()
        fun clientFor(network: Network): OkHttpClient = synchronized(clients) {
            clients.getOrPut(network) { PhysicalNet.boundClient(client, network) }
        }
        val sem = Semaphore(CONCURRENCY)
        val found = targets.entries.map { (base, network) ->
            async(Dispatchers.IO) {
                if (System.currentTimeMillis() >= deadline) return@async null
                sem.withPermit {
                    if (System.currentTimeMillis() >= deadline) return@withPermit null
                    probeOne(app, base, clientFor(network))
                }
            }
        }.awaitAll().filterNotNull()
        // 多网卡可能扫到同一台，按设备/来源去重
        found.distinctBy { it.key }
    }

    /** 探一台机器并立刻入账；真的是 dshgo 才返回。 */
    private fun probeOne(app: Context, base: String, http: OkHttpClient): LanDiscovery.Found? {
        val json = runCatching {
            val req = Request.Builder().url("$base/__dshgo__/info")
                .header("accept", "application/json").build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val body = res.body?.string() ?: return@use null
                val o = JSONObject(body)
                if (o.optString("name") != "dshgo") null else o
            }
        }.getOrNull() ?: return null
        val addrs = json.optJSONObject("addrs")
        fun list(key: String): List<String> {
            val arr = addrs?.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> LanDiscovery.normalizeUrl(arr.optString(i)) }
        }
        val id = if (json.isNull("deviceId")) "" else json.optString("deviceId")
        val name = if (json.isNull("deviceName")) "" else json.optString("deviceName")
        val reply = LanDiscovery.Found(
            deviceId = id,
            deviceName = name,
            lanUrls = list("lan"),
            tailUrls = list("tail"),
            sourceUrl = base,
            listening = json.optBoolean("listening", true),
            upstreamReachable = json.optBoolean("upstreamReachable", true),
            via = "tcp",
        )
        // TCP 命中也立刻入账：不等返回后再统一处理，自动连接拿到 Found 时连接簿已对齐。
        val adopted = runCatching {
            ConnectionStore.adoptDiscovered(app, id, name, reply.lanUrls, reply.tailUrls, base)
        }.getOrNull()
        EventLog.event(
            app,
            "discover",
            "tcp found $base device=${id.ifEmpty { "-" }} conn=${adopted?.id ?: "-"} usable=${reply.usable}",
        )
        return reply
    }
}
