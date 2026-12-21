package com.dshgo.app.notify

import android.content.Context
import com.dshgo.app.Prefs
import com.dshgo.app.data.EventLog
import com.dshgo.app.data.WidgetDevice
import com.dshgo.app.data.WidgetStateClient
import com.dshgo.app.data.WidgetStateStore
import com.dshgo.app.tunnel.TsTunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 小组件的「数据 → 界面」泵。
 *
 * 为什么要单独一层，而不是在 provider 里直接发请求：
 * 1. provider 的 `onUpdate` 跑在主线程且必须快速返回，不能在里面做网络；
 * 2. 触发点有多个（状态流变化 / App 回前台 / provider onUpdate / 点胶囊切工作区），
 *    统一收口后才能做「单飞 + 节流」，避免一次状态抖动打出多次请求；
 * 3. 小组件不开长连接 —— 只复用 [SessionWatcher] 已经维护的那条，
 *    这里只在它推送变化时顺手拉一次快照。
 */
object WidgetRefresher {

    /** 与电脑 /__dshgo__/info 对齐地址时复用同一个客户端（原来每次成功都新建一个）。 */
    private val infoClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))
            .connectTimeout(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(2_000, java.util.concurrent.TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * 亮屏时小组件的目标刷新间隔：10 秒。
     * 旧版后台每 60 秒才拉一次，再叠加宿主 20 秒缓存，桌面经常一分钟以上还是旧数据。
     */
    private const val MIN_INTERVAL_MS = 10_000L

    /** 单次网络抓取预算；OkHttp 自身的 callTimeout 是 7 秒，这里留 2 秒给收尾解析。 */
    private const val FETCH_TIMEOUT_MS = 9_000L
    private const val MANUAL_FOOTER_TTL_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var inFlight: Job? = null
    private var watchdogJob: Job? = null

    /** 请求被节流/合并时记一笔，本轮结束后补跑一次，避免「最后一次状态变化丢了」。 */
    private var pending = false
    /** 排队中的请求是否来自强制刷新（例如 TUN 刚建立）；失败时也要补跑它。 */
    private var pendingForce = false
    @Volatile
    private var lastStartAt = 0L
    private var pendingManualTunnel: String? = null
    /** 隧道正在恢复时的迟到重试：等 TUN 起来后再拉，避免一次早到的失败把卡片钉在「未连接」。 */
    private var tunnelRetryJob: Job? = null
    private var tunnelRetryCount = 0
    private const val TUNNEL_RETRY_DELAY_MS = 5_000L
    private const val TUNNEL_RETRY_MAX = 4

    /**
     * 连续失败次数，用来做退避。
     *
     * 之前失败是「立刻补跑」的：一轮要等两个 5 秒超时，刚结束又开一轮，日志里
     * 每 5 秒一条 `try` —— 手机一直发热、耗电，桌面卡片却始终是「未连接」。
     */
    private var failStreak = 0

    /** 最近一次拉取结果，供 provider 选择降级文案（「未连接」 vs「已锁定」）。 */
    @Volatile
    var lastOutcome: Outcome = Outcome.Unknown
        private set

    enum class Outcome { Unknown, Ok, Locked, Offline }

    /**
     * 最近一次成功拉到的快照。
     *
     * 通知正文要用会话里的「待完成」条目，而常驻通知的刷新只走 SessionWatcher 的状态流；
     * 把它留在这儿，才能在不额外发请求的情况下把「待完成」写进通知。
     */
    @Volatile
    var lastState: com.dshgo.app.data.WidgetState? = null
        private set

    /** 可观察的快照流：App 内工作区切换条 / 活动列表跟着它重组。 */
    private val _state = MutableStateFlow<com.dshgo.app.data.WidgetState?>(null)
    val state: StateFlow<com.dshgo.app.data.WidgetState?> = _state.asStateFlow()

    /**
     * 某个会话自己的待完成条目。
     *
     * 以前通知正文用全局聚合的 [todoLines]，于是「A 会话跑完」的通知里
     * 写着 B 会话的待完成项 —— 用户一眼能看出对不上。
     */
    fun todoFor(sessionId: String, limit: Int = 2): List<String> =
        (lastState?.activeSessions.orEmpty().filter { it.id == sessionId }.flatMap { it.todo } +
            lastState?.workspaces.orEmpty().flatMap { it.sessions }.filter { it.id == sessionId }.flatMap { it.todo })
            .distinct()
            .take(limit)

    /** 所有会话里待完成的前 [limit] 条，给常驻通知正文用。 */
    fun todoLines(limit: Int = 2): List<String> =
        lastState?.workspaces.orEmpty()
            .flatMap { it.sessions }
            .flatMap { it.todo }
            .distinct()
            .take(limit)

    /** 最近一次成功用的地址（底栏通道标签按它算，见 [WidgetStateClient.Result.Ok]）。 */
    @Volatile
    var lastOkBase: String = ""
        private set

    /** 最近一次成功拉取的时间；0 = 还没成功过。 */
    @Volatile
    var lastOkAt: Long = 0L
        private set

    /**
     * 最近一次失败的原因（截断到 40 字）。
     *
     * 为什么留这个：光写「未连接」无法区分「电脑没开」「地址过期」「插件没起」，
     * 用户只能靠猜；具体原因写进底栏，一眼就知道该去修哪一端。
     */
    @Volatile
    var lastError: String = ""
        private set

    /**
     * 给小组件底部用的一行状态。
     *
     * 为什么需要它：拉取失败时小组件会保留上一次的缓存 —— 看起来「通知里 3 个在跑，
     * 小组件还是 1 个」，其实是一次 401/断网被静默吞掉了。把失败原因写出来，
     * 用户点一下就能判断是「没连上」还是「需要解锁」。
     */
    fun statusText(ctx: android.content.Context? = null): String {
        // 只有「从未拿到过数据」时才在在飞期间说「正在连接…」。
        // 后台自动轮询是静默的：旧版把每次自动拉取的前 3 秒都写成「刷新中」、
        // 失败重试期间写成「检查中…」，后台每次 9 秒超时叠 15 秒节奏，
        // 桌面上看起来就像一直卡在刷新。手动点刷新由 manualFooter 单独反馈阶段与结果。
        if (ctx != null && (lastOkAt == 0L || lastOutcome == Outcome.Unknown)) {
            val sp = ctx.getSharedPreferences("dshgo_widget", android.content.Context.MODE_PRIVATE)
            if (lastOkAt == 0L) {
                val at = sp.getLong("last_ok_at", 0L)
                if (at > 0L) {
                    lastOkAt = at
                    lastOkBase = sp.getString("last_ok_base", "") ?: ""
                }
            }
            // 进程被系统回收后内存里的结果会归零；把上次落盘的终态读回来，
            // 否则桌面会从「更新于 17:xx」闪回「尚未刷新」，看起来像刷新状态丢了。
            if (lastOutcome == Outcome.Unknown) {
                when (sp.getString("last_outcome", "")) {
                    Outcome.Ok.name -> if (lastOkAt > 0L) lastOutcome = Outcome.Ok
                    Outcome.Locked.name -> lastOutcome = Outcome.Locked
                    Outcome.Offline.name -> {
                        lastOutcome = Outcome.Offline
                        lastError = sp.getString("last_error", "").orEmpty()
                    }
                }
            }
        }
        val flying = inFlight?.isActive == true
        val connecting = flying && !WidgetRefreshPolicy.isStale(lastStartAt, System.currentTimeMillis())
        val t = if (lastOkAt > 0) {
            java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(lastOkAt))
        } else ""
        // 只有最近一次结果确实成功时才显示「更新于」；最近失败不能拿旧时间戳掩盖。
        if (lastOutcome == Outcome.Ok) {
            return if (lastOkAt > 0) "更新于 $t" else "已连接"
        }
        // 有结果就报结果，常驻状态只描述「上一次结果」，不描述后台正在悄悄做什么。
        val base = when (lastOutcome) {
            Outcome.Ok -> ""
            Outcome.Locked -> "需要解锁"
            // 失败时把原因带上：光一个「未连接」看不出是哪一端的问题。
            Outcome.Offline -> if (lastError.isNotBlank()) "未连接 · $lastError" else "未连接"
            Outcome.Unknown -> "尚未刷新"
        }
        // 失败/锁定时不追加在飞字样：结果就是结果，后台重试成功后时间会自己更新。
        val suffix = if (lastOutcome == Outcome.Unknown && connecting) " · 正在连接…" else ""
        return (if (lastOkAt > 0) "$base · 上次 $t" else base) + suffix
    }

    private fun widgetPrefs(ctx: Context) =
        ctx.getSharedPreferences("dshgo_widget", Context.MODE_PRIVATE)

    private fun writeManual(ctx: Context, msg: String) {
        widgetPrefs(ctx).edit()
            .putLong("manual_at", System.currentTimeMillis())
            .putString("manual_msg", msg)
            .apply()
    }

    private fun persistOutcome(ctx: Context) {
        widgetPrefs(ctx).edit()
            .putString("last_outcome", lastOutcome.name)
            .putString("last_error", lastError)
            .apply()
    }

    /** 小组件底部手动刷新结果（30 秒内显示，过期回到常规通道状态）。 */
    fun manualFooter(ctx: Context): String? {
        val sp = widgetPrefs(ctx)
        val at = sp.getLong("manual_at", 0L)
        val msg = sp.getString("manual_msg", "").orEmpty().trim()
        if (msg.isEmpty() || at <= 0L) return null
        if (System.currentTimeMillis() - at > MANUAL_FOOTER_TTL_MS) return null
        return msg
    }

    /** 手动刷新前先检查/拉起隧道；返回底部要显示的一句话。 */
    private fun manualTunnelCheck(ctx: Context): String {
        fun connectedText(): String {
            val st = runCatching { TsTunnel.state(ctx) }.getOrDefault("")
            return if (st == "Running") "隧道已连接" else "隧道已建立"
        }
        if (runCatching { TsTunnel.tunUp() }.getOrDefault(false)) return connectedText()
        if (runCatching { TsTunnel.otherVpnActive(ctx) }.getOrDefault(false)) return "其它 VPN 占用，隧道待命"
        if (!TsTunnel.wantsTunnel(ctx)) return "隧道未启用"
        if (runCatching { TsTunnel.needsConsent(ctx) }.getOrNull() != null) return "隧道需重新授权"
        val started = runCatching { TsTunnel.recoverOnNetworkChange(ctx, "widget-refresh") }.getOrDefault(false)
        val deadline = System.currentTimeMillis() + 3_800L
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { TsTunnel.tunUp() }.getOrDefault(false)) return connectedText()
            try {
                Thread.sleep(250L)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (runCatching { TsTunnel.otherVpnActive(ctx) }.getOrDefault(false)) return "其它 VPN 占用，隧道待命"
        return if (started) "隧道重连中" else "隧道待恢复"
    }

    /**
     * 小组件「刷新」按钮：先检查隧道，再强制拉快照，底部持续反馈阶段与结果。
     *
     * 返回的 Job 在整条链（排队补跑也算）真正写出终态后才结束，供 provider 的 goAsync 持住进程——
     * 旧实现在 onReceive 里 fire-and-forget，进程刚被广播唤起、函数一返回就被系统回收，
     * 桌面只能一直停在「刷新中 · 正在检查隧道…」。
     */
    fun manualRefresh(ctx: Context): Job {
        val app = ctx.applicationContext
        writeManual(app, "刷新中 · 正在检查隧道…")
        DshWidgetProvider.update(app, SessionWatcher.summary.value)
        return scope.launch {
            val tunnel = try {
                withContext(Dispatchers.IO) { manualTunnelCheck(app) }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                "隧道检查失败"
            }
            writeManual(app, "正在拉取会话 · $tunnel")
            DshWidgetProvider.update(app, SessionWatcher.summary.value)
            var job: Job? = refresh(app, force = true, manualTunnel = tunnel)
                ?: synchronized(this@WidgetRefresher) { inFlight }
            // 本轮结束后若还有排队补跑，refresh 的收尾会先挂上新 Job；一路 join 到没有在飞为止。
            var guard = 0
            while (job != null && guard++ < 8) {
                job.join()
                val next = synchronized(this@WidgetRefresher) { inFlight }
                job = if (next != null && next !== job) next else null
            }
        }
    }

    /** 当前是否有在飞请求；供 provider 的 goAsync 等待（refresh 返回 null 表示已排队到它上面）。 */
    fun activeJob(): Job? = synchronized(this) { inFlight?.takeIf { it.isActive } }

    /**
     * 把底层异常压成一句人话。
     *
     * OkHttp 的原话是 `failed to connect to /100.75.57.100 (port 3081) after 350ms`，
     * 底栏只有两行，长句会把「通道 · 状态 · 峰谷」挤没（用户 22:37 的截图就是这个）。
     */
    private fun shortReason(message: String): String {
        val m = message.lowercase()
        return when {
            m.contains("timeout") || m.contains("timed out") -> "超时"
            m.contains("failed to connect") || m.contains("refused") -> "连不上"
            m.contains("401") || m.contains("locked") -> "需要解锁"
            m.contains("unable to resolve") || m.contains("unknown host") -> "解析不了"
            message.isBlank() -> "未连接"
            else -> message.take(10)
        }
    }

    /**
     * 看门狗：防止小组件永久停在「检查中…」。
     *
     * 两个坑叠在一起才会永久停住：
     * 1) 隧道抖动时一次拉取可能挂很久，`inFlight` 一直活着；
     * 2) 只有「拉取结束」才会重绘，而它不结束就永远不重绘，于是底栏一直显示开始那一刻的
     *    「检查中…」——即便 [statusText] 早就能给出「超时」也不会自己刷。
     * 所以这里做两件事：超过 20 s 在飞就放弃，并且每一拍都重绘一次。
     */

    /**
     * 用电脑上报的 `addrs` 把本地存的地址对齐。
     *
     * 为什么不复用界面的探测：小组件刷新本来就刚和电脑通过话，再走一遍 2500 ms 的
     * 全量探测不值得；这里只要 `/__dshgo__/info` 那一个小 JSON。
     */
    private suspend fun syncAddressesFromPc(ctx: android.content.Context, base: String) =
        withContext(Dispatchers.IO) {
            val cookie = runCatching {
                android.webkit.CookieManager.getInstance().getCookie(base).orEmpty()
            }.getOrDefault("")
            val req = okhttp3.Request.Builder()
                .url(base.trimEnd('/') + "/__dshgo__/info")
                .header("accept", "application/json")
                .apply { if (cookie.isNotBlank()) header("cookie", cookie) }
                .build()
            val body = infoClient.newCall(req).execute()
                .use { res -> if (res.isSuccessful) res.body?.string() else null }
                ?: return@withContext
            val json = runCatching { org.json.JSONObject(body) }.getOrNull() ?: return@withContext
            val id = json.optString("deviceId")
            if (id.isBlank()) return@withContext
            val addrs = json.optJSONObject("addrs")
            fun list(key: String): List<String> {
                val arr = addrs?.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { it.isNotBlank() }
                }
            }
            val changed = com.dshgo.app.data.ConnectionStore.applyReported(
                ctx, id, list("lan"), list("tail"),
            )
            if (changed > 0) {
                com.dshgo.app.data.EventLog.event(ctx, "widget", "address synced x$changed")
            }
        }

    /**
     * 现在就拉一次快照并解析（不改小组件状态）。
     *
     * 给「收到跑完事件但手上没有正文」的路径用：拿到这条会话的标题、
     * 待完成和工作区名，通知才不是一句空的「点一下跳到这个会话」。
     */
    suspend fun fetchNow(ctx: Context): com.dshgo.app.data.WidgetState? =
        withContext(Dispatchers.IO) {
            when (val r = WidgetStateClient.fetch(ctx.applicationContext, fresh = true)) {
                is WidgetStateClient.Result.Ok -> runCatching {
                    com.dshgo.app.data.WidgetState.parse(org.json.JSONObject(r.raw))
                }.getOrNull()
                else -> null
            }
        }

    /**
     * 通知里「已连接 / 未连接」那一整句 —— 必须是**实际连上的那条通道**。
     *
     * 用户报过：清掉通知后重贴的那条写着「隧道」，其实当时走的是局域网，
     * 因为老代码在服务创建时就把 host 闭包了。这里每次现算：
     * - 事件流活着时以它正在用的地址为准（`SessionWatcher.activeBaseUrl`），
     *   这样实际走 LAN 就一定显示「局域网」，不会因为隧道进程开着被带偏；
     * - 没有实时流时回退到小组件最近成功拉取的地址，再退到入口地址；
     * - 断连只说「局域网和隧道都连不上」，不再把锅甩给「隧道没启动」——
     *   以前那句在 LAN 只是超时时是错的，用户也看不懂。
     */
    fun channelLabel(ctx: Context): String {
        val liveBase = SessionWatcher.activeBaseUrl()
        val base = if (SessionWatcher.live.value && !liveBase.isNullOrBlank()) {
            ConnectionLabel.connected(liveBase)
        } else {
            val fallback = lastOkBase.ifBlank {
                ctx.getSharedPreferences("dshgo_widget", android.content.Context.MODE_PRIVATE)
                    .getString("last_ok_base", "").orEmpty()
            }.ifBlank { Prefs(ctx).entryUrl() }
            val fresh = lastOutcome == Outcome.Ok && System.currentTimeMillis() - lastOkAt < 90_000L
            if (fresh && fallback.isNotBlank()) {
                ConnectionLabel.connected(fallback)
            } else {
                ConnectionLabel.disconnected(fallback, lastOutcome == Outcome.Locked)
            }
        }
        // 专用隧道状态并入主通知的「网络环境」一行，不再单独发一条隧道通知。
        val tunUp = runCatching { TsTunnel.tunUp() }.getOrDefault(false)
        val backendState = runCatching { TsTunnel.state(ctx) }.getOrDefault("")
        val foregroundOnly = runCatching { TsTunnel.foregroundOnly() }.getOrDefault(false)
        return ConnectionLabel.environment(base, tunUp, backendState, foregroundOnly)
    }

    fun tick(ctx: Context) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        var timedOutJob: Job? = null
        var timedOutManual: String? = null
        synchronized(this) {
            if (inFlight != null && WidgetRefreshPolicy.isStale(lastStartAt, now)) {
                timedOutJob = inFlight
                // 看门狗超时：连同排队状态一起清干净，别让下一轮再被幽灵 pending 牵着走。
                inFlight = null
                watchdogJob = null
                pending = false
                pendingForce = false
                timedOutManual = pendingManualTunnel
                pendingManualTunnel = null
            }
        }
        if (timedOutJob != null) {
            runCatching { timedOutJob?.cancel() }
            lastOutcome = Outcome.Offline
            lastError = "超时"
            failStreak = minOf(failStreak + 1, 4)
            persistOutcome(app)
            if (timedOutManual != null) {
                writeManual(app, "刷新超时 · $timedOutManual")
            }
        }
        DshWidgetProvider.update(app, SessionWatcher.summary.value)
        ScheduleWidgetProvider.update(app)
    }

    /**
     * 小组件拉取时隧道可能还在握手/重建（切网、App 刚回前台、TUN 刚被拉起）。
     * 若用户要过隧道而它尚未就绪，几秒后补拉一次；最多补几次，等到 TUN 建立
     * 回调或下一次手动刷新会立刻恢复，不会无休止地打网络。
     */
    private fun scheduleTunnelRetry(app: Context) {
        val want = runCatching { TsTunnel.wantsTunnel(app) }.getOrDefault(false)
        val up = runCatching { TsTunnel.tunUp() }.getOrDefault(false)
        val other = runCatching { TsTunnel.otherVpnActive(app) }.getOrDefault(false)
        if (!want || up || other) return
        synchronized(this) {
            if (tunnelRetryJob?.isActive == true || tunnelRetryCount >= TUNNEL_RETRY_MAX) return
            tunnelRetryCount++
            tunnelRetryJob = scope.launch {
                delay(TUNNEL_RETRY_DELAY_MS)
                synchronized(this@WidgetRefresher) { tunnelRetryJob = null }
                refresh(app, force = true)
            }
        }
    }

    /**
     * 拉一次快照并重绘所有小组件实例。
     *
     * @param force true 时跳过节流（用户点了工作区胶囊，必须立刻看到结果）。
     */
    fun refresh(ctx: Context, force: Boolean = false, manualTunnel: String? = null): Job? {
        val app = ctx.applicationContext
        // 没配入口地址就没有可拉的东西：别发请求，直接留着降级文案。
        if (WidgetDevice.url(app).isBlank()) {
            lastOutcome = Outcome.Offline
            lastError = "未配置地址"
            persistOutcome(app)
            EventLog.event(app, "widget", "no-url")
            if (manualTunnel != null) {
                writeManual(app, "刷新失败 · 未配置地址 · $manualTunnel")
            }
            DshWidgetProvider.update(app, SessionWatcher.summary.value)
            ScheduleWidgetProvider.update(app)
            return null
        }
        synchronized(this) {
            val now = System.currentTimeMillis()
            // 失败后指数退避：10s → 20s → 40s → 80s → 120s 封顶。
            // 以前失败也是「立刻补跑」，一轮要等两个 5 秒超时，日志里几乎每 5 秒一条 try，
            // 手机一直发热耗电，卡片却始终「未连接」。
            val gap = if (failStreak == 0) MIN_INTERVAL_MS else minOf(MIN_INTERVAL_MS shl minOf(failStreak, 4), 120_000L)
            val flying = inFlight?.isActive == true
            if (flying || (now - lastStartAt < gap && !force)) {
                // 丢掉请求就等于丢掉一次状态变化（用户看到「在跑 1 个」但行还是旧的）。
                // 记下来，等这一轮结束后补一次；force 只在健康时不排队（本来就是为了立刻看）。
                if (flying) {
                    pending = true
                    if (force) pendingForce = true
                    if (manualTunnel != null) pendingManualTunnel = manualTunnel
                } else if (manualTunnel != null) {
                    // 极端情况下上次刚启动不足 15s 但 force 已跳过节流，这里不会走到。
                    writeManual(app, "刷新过于频繁 · $manualTunnel")
                    DshWidgetProvider.update(app, SessionWatcher.summary.value)
                    ScheduleWidgetProvider.update(app)
                }
                return null
            }
            pendingForce = false
            lastStartAt = now
            // LAZY：先把 job 引用写进 inFlight 再启动，避免协程抢跑完成后
            // finally/收尾看到的还是旧引用或 null。
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val me = coroutineContext[Job]
                var fetchCompleted = false
                try {
                    // 整个抓取（连接 + TLS + 读 body + 解析）加一层协程硬超时；
                    // OkHttp 的 callTimeout 之外再兜底，任何一层卡住都不会占着 inFlight 不放。
                    val result = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                        // 不带 fresh=1：强制绕过宿主的会话摘要缓存会让服务端重放全部会话日志，
                        // 冷缓存时反而把请求拖到超时。宿主响应缓存已缩到 4 秒，常规拉取就够新。
                        WidgetStateClient.fetch(app)
                    }
                    fetchCompleted = true
                    when (result) {
                        null -> {
                            lastOutcome = Outcome.Offline
                            lastError = "超时"
                            failStreak = minOf(failStreak + 1, 4)
                            persistOutcome(app)
                            EventLog.event(app, "widget", "timeout after ${FETCH_TIMEOUT_MS}ms")
                        }
                        is WidgetStateClient.Result.Ok -> {
                            WidgetStateStore.save(app, result.raw)
                            lastState = runCatching { com.dshgo.app.data.WidgetState.parse(org.json.JSONObject(result.raw)) }.getOrNull()
                            lastState?.let { _state.value = it }
                            lastOutcome = Outcome.Ok
                            failStreak = 0
                            tunnelRetryCount = 0
                            runCatching { tunnelRetryJob?.cancel() }
                            tunnelRetryJob = null
                            lastError = ""
                            lastOkBase = result.base
                            lastOkAt = System.currentTimeMillis()
                            // ★ 完成通知的唯一权威来源：这份快照覆盖全部工作区，
                            //   还带每条会话自己的「待完成」。session/list 只看得到当前
                            //   工作区，另一个工作区的会话跑完就永远不报（bug 2/3）。
                            lastState?.let { st -> runCatching { SessionWatcher.onSnapshot(st) } }
                            // ★ 小组件自己顺手把地址对齐一次。
                            runCatching { syncAddressesFromPc(app, result.base) }
                            app.getSharedPreferences("dshgo_widget", android.content.Context.MODE_PRIVATE)
                                .edit()
                                .putLong("last_ok_at", lastOkAt)
                                .putString("last_ok_base", lastOkBase)
                                .apply()
                            persistOutcome(app)
                        }
                        WidgetStateClient.Result.Locked -> {
                            lastOutcome = Outcome.Locked
                            lastError = "需要解锁"
                            failStreak = minOf(failStreak + 1, 4)
                            persistOutcome(app)
                        }
                        is WidgetStateClient.Result.Failed -> {
                            // 失败不删缓存：上一次的数据比「未连接」有用得多。
                            lastError = shortReason(result.message)
                            failStreak = minOf(failStreak + 1, 4)
                            // 刚成功过就遇到一次失败（典型是上游/代理短暂 502）：
                            // 先保持「已连接」最多 45 秒，由后续刷新确认；持续失败才切成未连接。
                            val justSucceeded = lastOutcome == Outcome.Ok &&
                                System.currentTimeMillis() - lastOkAt < 45_000L
                            if (!justSucceeded) {
                                lastOutcome = Outcome.Offline
                                // 所有候选都连不上：电脑可能换了网段（DHCP 续租、路由器重启）。
                                runCatching { com.dshgo.app.data.NetScan.scanIfDue(app) }
                                scheduleTunnelRetry(app)
                            }
                            persistOutcome(app)
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (!fetchCompleted) {
                        lastOutcome = Outcome.Offline
                        lastError = shortReason(t.message ?: t.javaClass.simpleName)
                        failStreak = minOf(failStreak + 1, 4)
                        persistOutcome(app)
                    }
                    EventLog.event(app, "widget", "exc ${lastError.take(60)}")
                } finally {
                    // ★ 先结束在飞状态（并停掉看门狗、消费 pending），再重绘/写终稿。
                    //   tick 依据 inFlight 判断看门狗归属；终稿必须在 inFlight 已清空后写。
                    //   若超时看门狗已接管（inFlight !== me），只退出，不覆盖 tick 写下的终态。
                    val owned = synchronized(this@WidgetRefresher) {
                        if (inFlight === me) {
                            inFlight = null
                            watchdogJob?.cancel()
                            watchdogJob = null
                            true
                        } else {
                            false
                        }
                    }
                    if (owned) {
                        runCatching { WidgetRefreshScheduler.cancelWatchdog(app) }
                        if (!isActive) {
                            // 协程被外部取消（正常超时由 tick 接管，不会走到这里）
                            lastOutcome = Outcome.Offline
                            lastError = "已取消"
                            persistOutcome(app)
                        }
                        val follow = synchronized(this@WidgetRefresher) {
                            val hadPending = pending
                            val hadForce = pendingForce
                            val hadManual = pendingManualTunnel
                            pending = false
                            pendingForce = false
                            pendingManualTunnel = null
                            WidgetRefreshPolicy.followUp(lastOutcome, hadPending, hadForce, hadManual)
                        }
                        EventLog.event(
                            app,
                            "widget",
                            "done $lastOutcome streak=$failStreak err=${lastError.take(30)} base=${lastOkBase.take(40)}",
                        )
                        DshWidgetProvider.update(app, SessionWatcher.summary.value)
                        ScheduleWidgetProvider.update(app)
                        // 若已有更新的手动刷新排在下一轮，别用本轮结果盖掉它的「正在拉取」。
                        val deferManualToFollowUp = follow is WidgetRefreshPolicy.FollowUp.Rerun &&
                            follow.manualTunnel != null
                        if (manualTunnel != null && !deferManualToFollowUp) {
                            val finalText = when (lastOutcome) {
                                Outcome.Ok -> "已刷新 · $manualTunnel"
                                Outcome.Locked -> "需要解锁 · $manualTunnel"
                                else -> "刷新失败 · $manualTunnel"
                            }
                            writeManual(app, finalText)
                            DshWidgetProvider.update(app, SessionWatcher.summary.value)
                            ScheduleWidgetProvider.update(app)
                        }
                        when (follow) {
                            is WidgetRefreshPolicy.FollowUp.None -> Unit
                            is WidgetRefreshPolicy.FollowUp.Failed -> {
                                writeManual(app, "刷新失败 · ${follow.manualTunnel}")
                                DshWidgetProvider.update(app, SessionWatcher.summary.value)
                                ScheduleWidgetProvider.update(app)
                            }
                            is WidgetRefreshPolicy.FollowUp.Rerun -> {
                                refresh(app, force = follow.force, manualTunnel = follow.manualTunnel)
                            }
                        }
                    }
                }
            }
            inFlight = job
            watchdogJob?.cancel()
            // 进程内的看门狗：哪怕 AlarmManager 被厂商拦了，也能在预算耗尽后收掉卡死的在飞请求。
            watchdogJob = scope.launch {
                delay(WidgetRefreshPolicy.FLIGHT_TIMEOUT_MS + 250L)
                tick(app)
            }
            runCatching { WidgetRefreshScheduler.armWatchdog(app) }
            job.start()
            return job
        }
    }
}
