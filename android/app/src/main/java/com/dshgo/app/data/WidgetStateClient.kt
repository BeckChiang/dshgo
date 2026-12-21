package com.dshgo.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.webkit.CookieManager
import com.dshgo.app.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 小组件数据端点客户端。
 *
 * 为什么不复用 [DshApi]：DshApi 走的是 `/api/<ns>/<method>` 的 RPC 信封，
 * 而小组件端点是一个普通 GET，两者超时预算也不同（小组件要等得起桌面端
 * 那 5 秒的采样，又不能让 provider 挂太久）。这里单独一个精简客户端，
 * 只复用 cookie 与解锁链路。
 */
object WidgetStateClient {

    private const val PATH = "/__dshgo__/widget/state"

    /**
     * 小组件要显示当前工作区的**全部**会话，不再每区截 5 条。
     * 服务端支持 `sessions=all`（列表可滚动，按工作区取全部有标题会话）；
     * 旧宿主不认这个值时会退回默认上限，不会报错。
     */
    private const val SESSIONS_QUERY = "sessions=all"

    /**
     * 后台刷新的硬预算：整次调用 7 秒必须给结果，绝不能拖住小组件广播或让「检查中」常驻。
     *
     * 两个关键点：
     * 1. 禁止复用 keep-alive 连接（maxIdleConnections = 0）。Node 宿主默认约 5 秒就关掉空闲连接，
     *    而桌面小组件 10~60 秒才拉一次，复用池里的旧连接正好撞上「unexpected end of stream」；
     *    前台 WebView 因为一直在收发所以看着正常，后台定时刷新却每次新建/复用死连接失败。
     * 2. 打开 retryOnConnectionFailure：网络刚切换、连接被对端重置时 OkHttp 自己换一条新连接重试。
     *    宿主端已并行化并有短缓存，正常响应是亚秒级；偶发首次构建超时会在下一拍命中缓存。
     */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(WebViewCookies)
            // 小组件直连电脑的局域网/Tailscale 地址，绝不走系统 HTTP 代理：
            // Clash 等 VPN 打开「系统代理/HTTP 代理」时，代理会接管 192.168.x/100.x 请求并回 502。
            .proxy(java.net.Proxy.NO_PROXY)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 结果只区分「能用 / 锁着 / 暂时拿不到」，渲染层据此选降级文案。 */
    sealed interface Result {
        /**
         * 拿到并校验过的原始 JSON，交给 [WidgetStateStore] 落盘。
         *
         * `base` 是**真正成功的那条地址**：小组件底栏的通道标签必须按它算，
         * 不能按「首选地址」猜 —— 在外网挑中隧道、在局域网挑中局域网，猜错就显示错通道。
         */
        data class Ok(val raw: String, val base: String = "") : Result

        /** 桌面端开了访问密码，且本机没有可用的解锁密码。 */
        data object Locked : Result

        /** 网络不通、超时、地址没配、返回体不认识 —— 一律静默降级。 */
        data class Failed(val message: String) : Result
    }

    /**
     * @param fresh true 时带 `fresh=1`：服务端跳过 20 秒响应缓存与会话摘要缓存。
     *   回答刚完成时通知要拿到最新摘要，不能等缓存过期。
     */
    suspend fun fetch(ctx: Context, fresh: Boolean = false): Result = withContext(Dispatchers.IO) {
        // 地址不是「入口地址」那么简单：小组件可能在后台、App 没打开过、
        // 用户又刚切过网络 —— 交给 WidgetDevice 按「选定设备 + 当前网络」算。
        // 通道独立检查：小组件不等 App 的当前入口，自己按 TCP 可达性排一遍。
        // 用户在 App 里「明明连着」，小组件却因为挑了另一条（比如在外网挑局域网）
        // 报「未连接」—— 这是最常被吐槽的那个不一致。
        val bases = orderByLastOk(ctx, WidgetDevice.candidates(ctx))
        if (bases.isEmpty()) {
            EventLog.event(ctx, "widget", "no-candidates")
            return@withContext Result.Failed("未配置入口地址")
        }
        // 小组件失败以前完全静默：用户只看到「未连接」，日志里一个字都没有，
        // 根本分不清是地址没配、网络不通还是端点报错。每次尝试都落一条。
        EventLog.event(ctx, "widget", "try " + bases.joinToString(",") { short(it) })
        // 解锁 cookie 是按 host 存的：在隧道那条地址上解过锁，切到局域网这条就没有，
        // 小组件于是回「需要解锁」，而 App 里点进去是直通的（用户最早报的 R11 同源）。
        // 同一台电脑的两条通道本来就该共用一份凭据，这里先把它搬过去。
        runCatching { carryUnlockCookie(bases) }

        var realFailure: Result.Failed? = null
        var lastFailure: Result = Result.Failed("未配置入口地址")
        for (base in bases) {
            // 不在同一条坏路上重试：502/503/504 是当前路由/网关给的，说明这条候选此刻不可用，
            // 立刻换下一条（局域网优先，失败再走隧道）。同一地址原地重试只会让刷新多卡 1 秒多。
            val r = fetchOne(ctx, base, fresh)
            when (r) {
                is Result.Ok -> {
                    EventLog.event(ctx, "widget", "ok ${short(base)} ${r.raw.length}b")
                    return@withContext r
                }
                // 锁着说明地址是通的，换一条也一样会被锁，直接返回
                is Result.Locked -> {
                    EventLog.event(ctx, "widget", "locked ${short(base)}")
                    return@withContext r
                }
                is Result.Failed -> {
                    lastFailure = r
                    if (realFailure == null && !isTransient(r.message)) realFailure = r
                    EventLog.event(ctx, "widget", "fail ${short(base)} ${r.message.take(60)}")
                }
            }
        }
        // 若一条给了「超时/断流」而另一条只是网关 502，优先把真实的那条原因报给用户。
        return@withContext (realFailure ?: lastFailure)
    }

    private fun isTransient(message: String): Boolean =
        message == "HTTP 502" || message == "HTTP 503" || message == "HTTP 504"

    /** 网关瞬时错误：上游/代理偶发抖动，同一地址稍等重试一次通常即可恢复。 */
    private val TRANSIENT_HTTP_CODES = setOf(502, 503, 504)
    private const val MAX_TRANSIENT_RETRIES = 1
    private const val TRANSIENT_RETRY_DELAY_MS = 350L

    /**
     * 把 `dshgo-unlock` 在候选地址之间搬一份。
     *
     * WebView 的 cookie 按 host 隔离，而同一台电脑的局域网/隧道是两条 host ——
     * 不搬的话「在这条上解过锁、换到那条又要输密码」。
     */
    private fun carryUnlockCookie(bases: List<String>) {
        if (bases.size < 2) return
        val cm = CookieManager.getInstance()
        val source = bases.firstOrNull { (cm.getCookie(it) ?: "").contains(UNLOCK_COOKIE) } ?: return
        val hit = (cm.getCookie(source) ?: "")
            .split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$UNLOCK_COOKIE=") } ?: return
        var changed = false
        for (dst in bases) {
            if (dst == source) continue
            if ((cm.getCookie(dst) ?: "").contains(UNLOCK_COOKIE)) continue
            cm.setCookie(dst, "$hit; path=/; max-age=${30 * 24 * 60 * 60}")
            changed = true
        }
        if (changed) cm.flush()
    }

    private const val UNLOCK_COOKIE = "dshgo-unlock"

    /** 按寻找到的物理网络缓存派生客户端，避免每次请求都 newBuilder 一遍。 */
    @Volatile
    private var physicalCache: Pair<Network, OkHttpClient>? = null

    /** 日志里只写 host:port，别把整条 URL 塞进事件流水。 */
    private fun short(base: String): String =
        base.removePrefix("http://").removePrefix("https://").trimEnd('/')

    /**
     * 上次成功的那条通道排最前：Wi-Fi 下局域网排第一，但隧道其实才是通的（或反过来）时，
     * 不必每拍都先等首选地址 2 秒连接超时再回退。不再额外做 TCP 探活，真实 HTTP 请求本身就是验证。
     */
    private fun orderByLastOk(ctx: Context, bases: List<String>): List<String> {
        val lastOk = runCatching {
            ctx.getSharedPreferences("dshgo_widget", Context.MODE_PRIVATE)
                .getString("last_ok_base", "").orEmpty()
        }.getOrDefault("")
        if (lastOk.isBlank() || lastOk !in bases) return bases
        return listOf(lastOk) + bases.filter { it != lastOk }
    }

    /** 单条地址的抓取 + 解锁重试。 */
    private suspend fun fetchOne(ctx: Context, base: String, fresh: Boolean = false): Result = withContext(Dispatchers.IO) {
        try {
            val url = "$base$PATH?$SESSIONS_QUERY" + if (fresh) "&fresh=1" else ""
            var code: Int
            var body: String
            var transientRetry = 0
            while (true) {
                var (c, b) = get(ctx, url)
                // 未解锁：401 + {"error":{"code":"locked"},"needAuth":true}。
                // 复用 App 里已保存的访问密码解锁一次再重试；拿不到密码就算 locked。
                if (c == 401 || (c == 403 && b.contains("needAuth"))) {
                    if (!tryUnlock(ctx, base)) return@withContext Result.Locked
                    val again = get(ctx, url)
                    c = again.first
                    b = again.second
                }
                code = c
                body = b
                // 后台/宿主冷启动时插件代理偶尔回 502（上游连接刚被重置），
                // 先前直接切下一条候选，两条都抖一下就整轮失败。这里在同一地址
                // 等 350ms 重试一次（仍在 7 秒预算内），仍失败再换路。
                if (code in TRANSIENT_HTTP_CODES && transientRetry < MAX_TRANSIENT_RETRIES) {
                    transientRetry++
                    EventLog.event(ctx, "widget", "retry $transientRetry http $code")
                    delay(TRANSIENT_RETRY_DELAY_MS)
                    continue
                }
                break
            }
            if (code != 200) {
                EventLog.event(ctx, "widget", "http $code ${body.take(60)}")
                return@withContext Result.Failed("HTTP $code")
            }
            if (!body.trimStart().startsWith("{")) {
                EventLog.event(ctx, "widget", "not-json ${body.take(60)}")
                return@withContext Result.Failed("响应不是 JSON")
            }
            // 只做结构门禁，真正的解析在 WidgetStateStore.load 里；坏数据不落盘。
            if (!body.contains("\"workspaces\"")) {
                EventLog.event(ctx, "widget", "no-workspaces ${body.take(60)}")
                return@withContext Result.Failed("响应缺少 workspaces")
            }
            // 宿主端点自己失败时会回 `{"error":{"code":"widget-state-failed",...}, "workspaces":[]}`
            // —— 这种「空壳」不能覆盖缓存，否则一次服务端 bug 就把卡片清成「这个工作区还没有会话」。
            if (body.contains("\"widget-state-failed\"")) {
                EventLog.event(ctx, "widget", "endpoint-error ${body.take(120)}")
                return@withContext Result.Failed("端点报错")
            }
            Result.Ok(body, base)
        } catch (c: CancellationException) {
            // 协程超时/看门狗取消必须原样抛出，让调用方知道这是一次被中止的请求。
            throw c
        } catch (t: Throwable) {
            EventLog.event(ctx, "widget", "exc ${(t.message ?: t.javaClass.simpleName).take(80)}")
            Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /**
     * 真正的可取消 HTTP 调用：enqueue + suspendCancellableCoroutine，超时取消时会立刻 cancel OkHttp Call，
     * 不会像阻塞 execute 那样把协程取消后的线程占满 7 秒。
     */
    private suspend fun get(ctx: Context, url: String): Pair<Int, String> {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            // 桌面端代理会看 UA 区分「dshgo 客户端」，沿用 UnlockClient 的写法
            .header("User-Agent", UnlockClient.UA)
            .build()
        val http = if (AutoRoute.isLanUrl(url)) physicalClient(ctx) ?: client else client
        val call = http.newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { resp ->
                            val code = resp.code
                            val body = resp.body?.string() ?: ""
                            if (cont.isActive) cont.resume(code to body)
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            })
        }
    }

    /**
     * 局域网目标要绑物理网卡再发。
     *
     * 内嵌 Tailscale 一开就是「全量接管」，局域网目的地址也会被塞进 tun；
     * 而 tailnet 不认识 192.168.31.0/24，SYN 直接沉底 —— 表现就是「连 3081 超时」。
     * 前台 WebView 因为有既存连接看着正常，后台小组件每次新建连接就全挂。
     * 绑定到 Wi-Fi/以太网（退而求其次蜂窝）的 socketFactory 可以绕开 VPN 直连。
     */
    private fun physicalClient(ctx: Context): OkHttpClient? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        fun caps(n: Network): NetworkCapabilities? = cm.getNetworkCapabilities(n)
        val networks = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
        val net = networks.firstOrNull { n ->
            val c = caps(n) ?: return@firstOrNull false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        } ?: networks.firstOrNull { n ->
            val c = caps(n) ?: return@firstOrNull false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } ?: return null
        physicalCache?.let { (cachedNet, cached) -> if (cachedNet == net) return cached }
        val built = client.newBuilder()
            .socketFactory(net.socketFactory)
            .build()
        physicalCache = net to built
        return built
    }

    /**
     * 用 App 里存着的访问密码换解锁 cookie。
     *
     * 为什么要写回 CookieManager：WebViewCookies 这座桥读的就是系统的 CookieManager，
     * 写进去以后 WebView 里的页面和后续 OkHttp 请求都会自动带上，不用另存一份。
     */
    private suspend fun tryUnlock(ctx: Context, base: String): Boolean {
        val password = AppLock.loadPassword(ctx) ?: return false
        return when (val r = UnlockClient.unlock(base, password)) {
            is UnlockClient.Unlock.Ok -> {
                CookieManager.getInstance().setCookie(base, r.cookie)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    CookieManager.getInstance().flush()
                }
                true
            }
            // 桌面端没开密码：直接重试即可
            UnlockClient.Unlock.NotRequired -> true
            else -> false
        }
    }
}
