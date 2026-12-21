package com.dshgo.app.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.widget.Toast
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.dshgo.app.MainActivity
import com.dshgo.app.Prefs
import com.dshgo.app.R
import com.dshgo.app.WatchService
import com.dshgo.app.data.AutoRoute
import com.dshgo.app.data.WidgetDevice
import com.dshgo.app.data.WidgetState
import com.dshgo.app.data.WidgetStateStore
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 一次推送要画到桌面上的全部内容；与 [DshWidgetProvider] 的签名比较配合，内容没变就不重复推送。 */
private data class WidgetViewSpec(
    val balanceVisible: Boolean,
    val balanceText: String,
    val workspaceText: String,
    val page: String,
    val padIndex: Int,
    val activityVisible: Boolean,
    val activityText: String,
    val fallbackText: String,
    val runningText: String?,
    val footerVisible: Boolean,
    val footerText: String,
) {
    fun staticKey(): String = listOf(
        balanceVisible, balanceText, workspaceText, page, padIndex,
        activityVisible, activityText, fallbackText, runningText ?: "\u0000",
        footerVisible, footerText,
    ).joinToString("\u001f")
}

/**
 * 主屏小组件（3×2 会话版）：一眼看到「哪个工作区、几条会话、各占多少上下文、余额」。
 *
 * ## 数据从哪来
 * 端点快照由 [WidgetRefresher] 拉取并缓存到 [WidgetStateStore]，这里只负责**画**。
 * 为什么不让 provider 自己发请求：`onUpdate` 在主线程、必须立刻返回；
 * 而且桌面上的每个实例都会触发一次，重复请求没有意义。
 *
 * 缓存里没有数据时才退回 [SessionWatcher.summary] 的计数（running/approvals），
 * 再没有就显示「未连接」。任何情况下都不显示 0 或占位的假百分比。
 *
 * ## 交互
 * - 不再给整张卡片绑打开 App：控件只有十几 dp 时手指一偏就落到整卡上，
 *   用户「经常直接打开软件」；现在只有点会话行/工作区行才进入 App；
 * - 头部只保留鲸鱼作为工作区入口：鲸鱼旁显示当前工作区名称（或「最近活动」），
 *   点鲸鱼进工作区列表选择；头部做窄一些，刷新/鲸鱼仍是 36dp 触控区；
 * - 审批的「允许/拒绝」已移回通知栏，卡片上不再放按钮。
 */
class DshWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        val summary = SessionWatcher.summary.value
        val state = WidgetStateStore.load(ctx)
        // 统一走 pushAll：系统要求重绘（刚放到桌面/重启/尺寸变化）时强制推一次，
        // 更新视图 → 必要时通知列表 → 再补一发延迟重绘广播。
        pushAll(ctx, summary, state, force = true)

        // 小组件刚被放到桌面（或系统刷新）时，确保状态是活的：
        // 用户可能刚重装、刚重启，SessionWatcher 还没起来。随后顺手拉一次快照
        // ——没网/没配地址时 refresh 内部会静默返回，留着缓存或降级文案。
        // 同时登记后台兜底闹钟：之后即使进程被杀，也能按分钟自动刷新。
        WidgetRefreshScheduler.ensureScheduled(ctx)
        // 开了通知才拉起前台服务（常驻通知是它的功能之一）；没开通知靠闹钟也能刷新。
        if (Prefs(ctx).notifyEnabled()) WatchService.start(ctx)
        WidgetRefresher.refresh(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        // 周期兜底 / 看门狗：系统到点唤醒本进程，此时 App 可能没有任何 Activity / 前台服务。
        if (intent.action == WidgetRefreshScheduler.ACTION_PERIODIC_REFRESH ||
            intent.action == WidgetRefreshScheduler.ACTION_WATCHDOG_REFRESH
        ) {
            val periodic = intent.action == WidgetRefreshScheduler.ACTION_PERIODIC_REFRESH
            if (periodic) WidgetRefreshScheduler.ensureScheduled(ctx)
            val app = ctx.applicationContext
            // 广播只负责「踢一脚」：真正抓取、失败退避、补跑都在 WidgetRefresher 自己的
            // 应用级协程里，广播绝不等完整刷新链（旧版周期等 8 秒、看门狗等 12 秒，
            // 一遇后台慢请求就超过系统约 10 秒的广播超时 → ANR）。
            // goAsync 只短暂持住进程，最多 BROADCAST_GRACE_MS，让通常亚秒级的局域网
            // 请求能在进程被回收前收尾；超过这个时间的部分继续在进程内跑，
            // 由常驻前台服务或下一拍兜底闹钟接着完成。
            val pending = goAsync()
            periodicScope.launch {
                try {
                    // 先清理超过看门狗预算仍未结束的在飞请求：看门狗到点就是来收它的，
                    // 周期闹钟到点时也顺手兜一层，避免任何原因下永久占锁。
                    runCatching { WidgetRefresher.tick(app) }
                    val job = WidgetRefresher.refresh(app, force = !periodic)
                        ?: WidgetRefresher.activeJob()
                    job?.let { withTimeoutOrNull(BROADCAST_GRACE_MS) { it.join() } }
                } catch (_: Throwable) {
                    // 广播回调绝不能让异常逃逸
                } finally {
                    runCatching { pending.finish() }
                }
            }
            return
        }
        // 列表重绘的延迟广播：部分启动器会吞掉紧跟在 updateAppWidget 后面的那次
        // notifyAppWidgetViewDataChanged，表现为「切了工作区/数据到了，要再点一下才变」。
        if (intent.action == ACTION_REDRAW_LISTS) {
            notifyLists(
                ctx,
                intent.getIntArrayExtra(EXTRA_REDRAW_SESSION_IDS),
                intent.getIntArrayExtra(EXTRA_REDRAW_WORKSPACE_IDS),
            )
            return
        }
        // 点右上角刷新：强制拉一次最新快照（默认只走局域网/普通地址，不拉起隧道），结果写在底部。
        if (intent.action == ACTION_REFRESH) {
            Toast.makeText(ctx, "正在刷新小组件…", Toast.LENGTH_SHORT).show()
            val pending = goAsync()
            periodicScope.launch {
                try {
                    // 旧版在这里等满 30 秒（直连 + 拉起隧道 + 重试），后台一点就 ANR。
                    // 现在只短暂持住进程；整条刷新链即使没在宽限内结束，也继续在
                    // WidgetRefresher 的应用级协程里跑完并写终稿。启动刷新（写偏好 +
                    // 重绘 RemoteViews）也放到 IO 线程，onReceive 只弹 Toast 后立刻返回。
                    val job = runCatching { WidgetRefresher.manualRefresh(ctx) }.getOrNull()
                    job?.let { withTimeoutOrNull(BROADCAST_GRACE_MS) { it.join() } }
                } catch (_: Throwable) {
                    // 广播回调绝不能让异常逃逸
                } finally {
                    runCatching { pending.finish() }
                }
            }
            return
        }
        // 翻页：会话页 ↔ 工作区页。点鲸鱼或「返回」都走这里。
        if (intent.action == ACTION_SWITCH_PAGE) {
            val id = intent.getIntExtra(EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            val page = intent.getStringExtra(EXTRA_PAGE) ?: WidgetStateStore.PAGE_SESSIONS
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetStateStore.setPage(ctx, id, page)
                WidgetStateStore.load(ctx)?.let { pushAll(ctx, SessionWatcher.summary.value, it) }
            }
            return
        }
        // 工作区页点了某一项（唯一的工作区切换入口是鲸鱼 → 工作区页）：
        // 记住选择、翻回会话页、立刻本地重绘全部会话，再拉一次快照。
        if (intent.action == ACTION_PICK_WORKSPACE) {
            // 集合视图的 fillInIntent 里组件实例号用的是 WorkspaceListService 的 extra 名，
            // 这里两个名字都认：之前只读自己的 extra，instance id 始终无效，
            // 于是选中工作区后没有把页面翻回会话页，只能再点右上角返回。
            val id = intent.getIntExtra(
                EXTRA_APPWIDGET_ID,
                intent.getIntExtra(
                    WorkspaceListService.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID,
                ),
            )
            val workspaceId = intent.getStringExtra(EXTRA_WORKSPACE_ID)
            if (!workspaceId.isNullOrBlank()) {
                WidgetStateStore.setSelectedWorkspaceId(ctx, workspaceId)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    WidgetStateStore.setPage(ctx, id, WidgetStateStore.PAGE_SESSIONS)
                }
                WidgetStateStore.load(ctx)?.let { pushAll(ctx, SessionWatcher.summary.value, it) }
                WidgetRefresher.refresh(ctx, force = true)
            }
            return
        }
        super.onReceive(ctx, intent)
    }

    override fun onDeleted(ctx: Context, appWidgetIds: IntArray) {
        // 实例被删掉后清掉它的翻页状态，避免 id 复用后一放上桌面就停在工作区页。
        appWidgetIds.forEach {
            WidgetStateStore.clearPage(ctx, it)
            synchronized(pushLock) {
                staticKeys.remove(it)
                listKeys.remove(it)
            }
        }
        WidgetRefreshScheduler.ensureScheduled(ctx)
        super.onDeleted(ctx, appWidgetIds)
    }

    override fun onDisabled(ctx: Context) {
        WidgetRefreshScheduler.ensureScheduled(ctx)
        super.onDisabled(ctx)
    }

    companion object {

        /** 广播触发刷新后的收尾作用域（进程级，避免持着 goAsync 在主线程等待/重绘）。 */
        private val periodicScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** 工作区 id 的 extra 名。 */
        const val EXTRA_WORKSPACE_ID = "workspace_id"

        /** 翻页：`sessions` ↔ `workspaces`。 */
        const val ACTION_SWITCH_PAGE = "com.dshgo.app.WIDGET_SWITCH_PAGE"

        /** 在工作区页选了某个工作区（集合视图的模板广播）。 */
        const val ACTION_PICK_WORKSPACE = "com.dshgo.app.WIDGET_PICK_WORKSPACE"

        /** 翻页传的参数：目标页名。 */
        const val EXTRA_PAGE = "page"

        /** 集合视图点击时回传的组件实例号，多实例下各自翻页互不影响。 */
        const val EXTRA_APPWIDGET_ID = "appwidget_id"

        /** 点右上角刷新：强制拉一次快照，跳过节流。 */
        private const val ACTION_REFRESH = "com.dshgo.app.widget.REFRESH"

        /**
         * 广播接收器用 goAsync 持住进程的宽限上限。
         *
         * Android 对广播接收器的超时约 10 秒，旧版周期广播等 8 秒、看门狗等 12 秒、
         * 手动刷新等 30 秒，后台网络稍慢必被判定 ANR。这里只等 4 秒：正常的局域网
         * 刷新通常 1 秒内完成；更慢的部分不在广播里等，避免拖垮主线程/系统调度。
         */
        private const val BROADCAST_GRACE_MS = 4_000L

        /** 延迟重绘列表的显式广播（只重发 data-changed，不重新拉网络）。 */
        private const val ACTION_REDRAW_LISTS = "com.dshgo.app.widget.REDRAW_LISTS"

        private const val EXTRA_REDRAW_SESSION_IDS = "redraw_session_ids"
        private const val EXTRA_REDRAW_WORKSPACE_IDS = "redraw_workspace_ids"

        /** 每个实例上一次真正推给桌面的静态内容签名。相同就不重复 updateAppWidget。 */
        private val staticKeys = HashMap<Int, String>()

        /** 每个实例上一次真正通知过集合刷新的列表签名。 */
        private val listKeys = HashMap<Int, ListSig>()

        /** 串行化「比较签名 → 推送」，避免主线程与 IO 线程同时推送同一实例。 */
        private val pushLock = Any()

        /**
         * 把状态推给桌面上所有实例。
         *
         * 用户没放过小组件时直接返回 —— 不做任何事，代价可忽略。
         *
         * ★ 变化驱动：只有显示内容真的变了才调 `updateAppWidget`，
         *   只有列表数据真的变了才调 `notifyAppWidgetViewDataChanged`。
         *   以前每 8 秒（事件流脉搏）无脑推一次并通知集合重建，桌面每次都会
         *   清空行缓存重新向 RemoteViewsService 要数据，行上先亮出系统默认的
         *   「正在加载…」占位；两个通道都断着时没有任何新数据，这个循环却一直转，
         *   于是离线时桌面反复甚至一直停在「正在加载」。缓存一直都在，不该被
         *   自己一遍遍清掉。
         */
        fun update(ctx: Context, summary: SessionWatcher.Summary, force: Boolean = false) {
            runCatching {
                // 桌面没有实例时直接返回：别在每次心跳里白读一遍 WidgetStateStore。
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, DshWidgetProvider::class.java),
                )
                if (ids.isEmpty()) return
                pushAll(ctx, summary, WidgetStateStore.load(ctx), force)
            }
        }

        private fun pushAll(
            ctx: Context,
            summary: SessionWatcher.Summary,
            state: WidgetState?,
            force: Boolean = false,
        ) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, DshWidgetProvider::class.java),
                )
                if (ids.isEmpty()) return
                val now = System.currentTimeMillis()
                val live = SessionWatcher.liveRunningIds()
                // 相对时间每分钟都在走：只有刚成功连上（在线）时才让它推动列表重建；
                // 离线时缓存视图保持原样，不因时间文案变化去打扰桌面。
                val healthy = WidgetRefresher.lastOutcome == WidgetRefresher.Outcome.Ok
                val sessionsSig = sessionSignature(ctx, live, now)
                val workspacesSig = workspaceSignature(ctx, now)
                val changedSessions = ArrayList<Int>()
                val changedWorkspaces = ArrayList<Int>()
                synchronized(pushLock) {
                    ids.forEach { id ->
                        val spec = computeSpec(ctx, summary, state, id)
                        val key = spec.staticKey()
                        if (force || staticKeys[id] != key) {
                            manager.updateAppWidget(id, buildViews(ctx, spec, id))
                            staticKeys[id] = key
                        }
                        val onWorkspaces = spec.page == WidgetStateStore.PAGE_WORKSPACES
                        val sig = if (onWorkspaces) workspacesSig else sessionsSig
                        val prev = listKeys[id]
                        if (shouldNotifyList(prev, sig, healthy, force)) {
                            listKeys[id] = sig
                            if (onWorkspaces) changedWorkspaces.add(id) else changedSessions.add(id)
                        }
                    }
                }
                notifyLists(ctx, changedSessions.toIntArray(), changedWorkspaces.toIntArray())
                if (changedSessions.isNotEmpty() || changedWorkspaces.isNotEmpty()) {
                    // 部分启动器会吞掉紧跟在 updateAppWidget 后面的那次通知，再补一发延迟广播。
                    scheduleRedraw(ctx, changedSessions.toIntArray(), changedWorkspaces.toIntArray())
                }
            }
        }

        private fun notifyLists(ctx: Context, sessionIds: IntArray?, workspaceIds: IntArray?) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                if (sessionIds != null && sessionIds.isNotEmpty()) {
                    manager.notifyAppWidgetViewDataChanged(sessionIds, R.id.widget_list)
                }
                if (workspaceIds != null && workspaceIds.isNotEmpty()) {
                    manager.notifyAppWidgetViewDataChanged(workspaceIds, R.id.widget_ws_list)
                }
            }
        }

        private fun scheduleRedraw(ctx: Context, sessionIds: IntArray, workspaceIds: IntArray) {
            runCatching {
                val i = Intent(ctx, DshWidgetProvider::class.java)
                    .setAction(ACTION_REDRAW_LISTS)
                    .setData(Uri.parse("dshgo://redraw/${System.nanoTime()}"))
                    .putExtra(EXTRA_REDRAW_SESSION_IDS, sessionIds)
                    .putExtra(EXTRA_REDRAW_WORKSPACE_IDS, workspaceIds)
                ctx.sendBroadcast(i)
            }
        }

        /** 会话列表的结构签名与相对时间标签；结构变了才必须重建，标签只在线时跟随。 */
        private fun sessionSignature(ctx: Context, live: Set<String>, now: Long): ListSig {
            val rows = SessionFactory.load(ctx, now)
            val struct = StringBuilder("S")
            val labels = StringBuilder("L")
            rows.forEachIndexed { index, row ->
                val running = row.running || live.contains(row.id)
                struct.append('\n').append(index)
                    .append('|').append(row.id)
                    .append('|').append(row.title)
                    .append('|').append(row.summary.orEmpty().trim())
                    .append('|').append(row.alert)
                    .append('|').append(running)
                    .append('|').append(row.showRelativeTime)
                if (row.showRelativeTime) {
                    labels.append('\n').append(index).append('|')
                        .append(relativeTimeLabel(now, row.lastActiveAt))
                } else {
                    struct.append('|').append(row.contextPercent?.let { "$it%" } ?: "—")
                }
            }
            return ListSig(struct.toString(), labels.toString())
        }

        /** 工作区页的列表签名（行内容由 [WorkspaceFactory.loadItems] 统一生成）。 */
        private fun workspaceSignature(ctx: Context, now: Long): ListSig {
            val items = WorkspaceFactory.loadItems(ctx, now)
            val struct = StringBuilder("W")
            items.forEach { item ->
                struct.append('\n').append(item.id)
                    .append('|').append(item.title)
                    .append('|').append(item.meta)
                    .append('|').append(item.selected)
            }
            return ListSig(struct.toString(), "")
        }

        /** 一次推送要画到桌面上的全部内容。先算出来再比签名，避免「以为没变其实变了」。 */
        private fun computeSpec(
            ctx: Context,
            summary: SessionWatcher.Summary,
            state: WidgetState?,
            appWidgetId: Int,
        ): WidgetViewSpec {
            // 余额：sources 说拿不到就整块隐藏。一个错的钱数比没有钱数更糟。
            val balance = state?.balance
            val balanceSource = state?.sources?.get("balance") ?: "ok"
            val showBalance = balance != null && balanceSource == "ok"
            val balanceText = if (showBalance && balance != null) money(balance) else ""

            val hasActiveSource = state?.hasActiveSource == true
            val recentActivity = state != null && WidgetStateStore.isRecentActivity(ctx, state)
            val currentWorkspace = state?.let { st ->
                val id = WidgetStateStore.currentWorkspaceId(ctx, st)
                st.workspaces.firstOrNull { it.id == id }
            }
            // 工作区名称只展示、不绑定点击：切工作区必须经过鲸鱼 → 工作区列表。
            val workspaceText = if (recentActivity) {
                ctx.getString(R.string.widget_recent_activity)
            } else {
                currentWorkspace?.title?.ifBlank { null } ?: "DSH"
            }

            val page = WidgetStateStore.page(ctx, appWidgetId)
            val activityVisible = state != null && hasActiveSource
            val activityText = if (state != null && hasActiveSource) activityText(ctx, state) else ""

            // 左下角：待审批优先，其次正在跑的会话总数。
            val approvals = summary.approvals
            val running = summary.running
            val runningText = when {
                approvals > 0 -> "$approvals 个待审批"
                running > 0 -> "$running 个在跑"
                else -> null
            }

            // 底部这一行是「一眼判断能不能用」的地方：只有「未连接」时用户分不清
            // 是没网、地址过期还是没解锁，所以地址与通道也写出来。
            val pricing = state?.pricingLabel?.trim().orEmpty()
            val status = WidgetRefresher.statusText(ctx).trim()
            // 按真正拉成功的那条地址算通道：首选地址可能连不上，猜它就会标错。
            val base = WidgetRefresher.lastOkBase.ifBlank {
                runCatching { WidgetDevice.url(ctx) }.getOrDefault("")
            }
            val host = base.removePrefix("https://").removePrefix("http://").trimEnd('/')
            val channel = when {
                AutoRoute.isTailscaleUrl(base) -> "Tailscale"
                AutoRoute.isLanUrl(base) -> "局域网"
                else -> ""
            }
            // 用户要求精简：不写具体地址，只写「走的是哪条通道」+ 状态。
            // 手动刷新时优先显示「检查隧道/拉取会话/刷新结果」，过期后回到常规通道状态。
            val footer = WidgetRefresher.manualFooter(ctx)
                ?: listOf(channel.ifEmpty { host.substringBefore(':') }, status, pricing)
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")

            return WidgetViewSpec(
                balanceVisible = showBalance,
                balanceText = balanceText,
                workspaceText = workspaceText,
                page = page,
                padIndex = rowPadIndex(ctx, appWidgetId),
                activityVisible = activityVisible,
                activityText = activityText,
                fallbackText = fallbackText(ctx, state, summary),
                runningText = runningText,
                footerVisible = footer.isNotEmpty(),
                footerText = footer,
            )
        }

        private fun buildViews(
            ctx: Context,
            spec: WidgetViewSpec,
            appWidgetId: Int,
        ): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_dsh).apply {

            // 注意要隐藏真正显示数字的那个 TextView；以前设的是已废弃的 balance_box，余额过期后还会留着旧数字。
            if (spec.balanceVisible) {
                setViewVisibility(R.id.widget_balance_value, View.VISIBLE)
                setTextViewText(R.id.widget_balance_value, spec.balanceText)
            } else {
                setViewVisibility(R.id.widget_balance_value, View.GONE)
            }

            // 工作区切换只保留鲸鱼这一个入口：鲸鱼旁边显示当前工作区名称，
            // 点鲸鱼进工作区列表选择，列表页返回会话页。头部不再放一排小胶囊，
            // 避免多个小热区互相抢点击，也避免「点胶囊直接切走工作区」的误触。
            // 名称本身只展示、不绑定点击：切工作区必须经过鲸鱼 → 工作区列表。
            setViewVisibility(R.id.widget_workspace, View.VISIBLE)
            setTextViewText(R.id.widget_workspace, spec.workspaceText)
            // ★ 不再给 widget_root 绑定任何点击：以前整卡点哪都打开 App，
            //   误触远多于有意进入；现在只有点会话行/工作区行才进入 App。
            setOnClickPendingIntent(R.id.widget_refresh, refreshTap(ctx, 60))

            // 会话列表交给 WidgetListService：只有集合视图（ListView）能滚动，
            // 显示几条由 Factory 按可用高度决定，这里只负责接线、空列表文案与点击模板。
            // 必须用带 appWidgetId 的重载：两参版本是 API 31 才加的，minSdk 26 上会崩。
            ROW_PAD_IDS.forEachIndexed { index, id ->
                setViewVisibility(id, if (index == spec.padIndex) View.VISIBLE else View.GONE)
            }
            val onWorkspaces = spec.page == WidgetStateStore.PAGE_WORKSPACES
            setViewVisibility(
                R.id.widget_page_sessions,
                if (onWorkspaces) View.GONE else View.VISIBLE,
            )
            setViewVisibility(
                R.id.widget_page_workspaces,
                if (onWorkspaces) View.VISIBLE else View.GONE,
            )
            // 活动汇总行：只在会话页且宿主提供 activeSessions 时显示。
            if (spec.activityVisible) {
                setViewVisibility(R.id.widget_activity, View.VISIBLE)
                setTextViewText(R.id.widget_activity, spec.activityText)
            } else {
                setViewVisibility(R.id.widget_activity, View.GONE)
            }
            // 鲸鱼是唯一的工作区入口：点它打开工作区列表。
            setOnClickPendingIntent(
                R.id.widget_whale,
                pageTap(ctx, appWidgetId, WidgetStateStore.PAGE_WORKSPACES),
            )
            setOnClickPendingIntent(
                R.id.widget_ws_back,
                pageTap(ctx, appWidgetId, WidgetStateStore.PAGE_SESSIONS),
            )
            setTextViewText(R.id.widget_fallback, spec.fallbackText)
            if (onWorkspaces) {
                val wsIntent = Intent(ctx, WorkspaceListService::class.java)
                    .putExtra(WorkspaceListService.EXTRA_APPWIDGET_ID, appWidgetId)
                setRemoteAdapter(appWidgetId, R.id.widget_ws_list, wsIntent)
                setPendingIntentTemplate(R.id.widget_ws_list, pickWorkspaceTemplate(ctx, appWidgetId))
                setEmptyView(R.id.widget_ws_list, R.id.widget_fallback)
            } else {
                setRemoteAdapter(
                    appWidgetId,
                    R.id.widget_list,
                    Intent(ctx, WidgetListService::class.java),
                )
                setPendingIntentTemplate(R.id.widget_list, sessionTemplate(ctx))
                setEmptyView(R.id.widget_list, R.id.widget_fallback)
            }

            // 左下角：待审批优先，其次正在跑的会话总数；右下角：DeepSeek 高峰/低峰。
            // 审批是要人动手的事，比"在跑几个"更该被看见，所以它抢占这一格。
            if (spec.runningText != null) {
                setViewVisibility(R.id.widget_running, View.VISIBLE)
                setTextViewText(R.id.widget_running, spec.runningText)
            } else {
                setViewVisibility(R.id.widget_running, View.GONE)
            }
            if (spec.footerVisible) {
                setViewVisibility(R.id.widget_footer, View.VISIBLE)
                setTextViewText(R.id.widget_footer, spec.footerText)
            } else {
                setViewVisibility(R.id.widget_footer, View.GONE)
            }
        }

        /** 没有会话可画时的文案。顺序：缓存缺失 → 全局计数 → 空工作区。 */
        private fun fallbackText(
            ctx: Context,
            state: WidgetState?,
            summary: SessionWatcher.Summary,
        ): String {
            if (state == null) {
                return when {
                    summary.approvals > 0 ->
                        ctx.getString(R.string.widget_fallback_approval, summary.approvals)
                    summary.running > 0 ->
                        ctx.getString(R.string.widget_fallback_running, summary.running)
                    WidgetRefresher.lastOutcome == WidgetRefresher.Outcome.Locked ->
                        ctx.getString(R.string.widget_fallback_locked)
                    else -> ctx.getString(R.string.widget_fallback_offline)
                }
            }
            if (summary.approvals > 0) {
                return ctx.getString(R.string.widget_fallback_approval, summary.approvals)
            }
            return ctx.getString(R.string.widget_fallback_empty)
        }

        /**
         * 活动汇总文案：始终汇总全部工作区近一小时的活跃/运行计数与最近一条会话，
         * 即使列表当前筛选到某个工作区，顶部也保留全局视野。
         * 运行数用实时事件流集合兜底，避免快照节流导致绿点与文案不一致。
         */
        private fun activityText(ctx: Context, state: WidgetState): String {
            val now = System.currentTimeMillis()
            val live = SessionWatcher.liveRunningIds()
            val list = state.activeAll(now).orEmpty()
            if (list.isEmpty()) {
                return ctx.getString(R.string.widget_activity_empty)
            }
            val running = list.count { it.running || live.contains(it.id) }
            val latest = list.firstOrNull { it.running || live.contains(it.id) } ?: list.first()
            val head = if (running > 0) {
                ctx.getString(R.string.widget_activity_meta_running, list.size, running)
            } else {
                ctx.getString(R.string.widget_activity_meta, list.size)
            }
            val title = if (state.workspaces.size > 1) {
                "${latest.workspaceTitle}·${latest.title}"
            } else {
                latest.title
            }
            return head + " " + ctx.getString(R.string.widget_activity_latest, title.take(12))
        }

        /** 「¥ 146.59」：整数部分不补零，小数固定两位。 */
        private fun money(balance: WidgetState.Balance): String {
            // 只保留数字：货币符号与「余额」标签都在布局里拿掉了，多一个字符就少一分可读性。
            return String.format(Locale.US, "%.2f", balance.amount)
        }

        /** 余额为 15sp 粗体；预留 2dp 余量防止字体度量把最后一个字符裁掉。 */
        private fun balanceWidthDp(ctx: Context, text: String): Float {
            val dm = ctx.resources.displayMetrics
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = 15f * dm.scaledDensity
            paint.typeface = Typeface.DEFAULT_BOLD
            return paint.measureText(text) / dm.density + 2f
        }

        /**
         * 让列表停在整数行上：先按可用高度算出能放几整行，剩下的余量交给预置垫片。
         *
         * RemoteViews 在 minSdk 26 上不能动态改高度（`setViewLayoutHeight` 是 API 31 才有的），
         * 所以布局里预置了 0/8/16/24/32/40dp 六档垫片，这里只挑一档显示，其余隐藏。
         * 效果：卡片底边永远落在整行边界上，不会露出半截行。
         */
        private val ROW_PAD_IDS = intArrayOf(
            R.id.widget_row_pad0, R.id.widget_row_pad1, R.id.widget_row_pad2,
            R.id.widget_row_pad3, R.id.widget_row_pad4, R.id.widget_row_pad5,
        )

        /** 返回应显示的垫片档位（0..5）。 */
        private fun rowPadIndex(ctx: Context, appWidgetId: Int): Int {
            val density = ctx.resources.displayMetrics.density.toDouble()
            val options = runCatching {
                AppWidgetManager.getInstance(ctx).getAppWidgetOptions(appWidgetId)
            }.getOrNull()
            val heightPx = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0)
            val heightDp = heightPx / density
            // 头部一行（36dp 触控区）+ 活动汇总行 + 上下内边距 + 底栏，约占 81dp；拿不到尺寸时按 3×2 的典型高度退算。
            val availableDp = (if (heightDp > 0.0) heightDp else 140.0) - HEADER_AND_FOOTER_DP
            val rows = (availableDp / ROW_HEIGHT_DP).toInt().coerceAtLeast(1)
            val remainderDp = (availableDp - rows * ROW_HEIGHT_DP).coerceIn(0.0, 40.0)
            return (remainderDp / 8.0).toInt().coerceIn(0, ROW_PAD_IDS.size - 1)
        }

        /** 与 `widget_dsh_row.xml` 的根高度保持一致。 */
        private const val ROW_HEIGHT_DP = 46.0

        /** 收窄后的头部 + 活动汇总行 + 内外边距 + 底栏的估算高度。 */
        private const val HEADER_AND_FOOTER_DP = 81.0

        /**
         * 翻页广播：带上实例号与目标页，多实例互不干扰。
         *
         * PendingIntent 的身份只看 `(requestCode, action, data, type, component)` —— **extras 不参与**。
         * 所以固定 requestCode 会让「鲸鱼（去工作区页）」和「返回（回会话页）」复用同一个
         * PendingIntent，后创建的那次把 extras 覆盖掉，点上去就像没反应。这里用 data 区分
         * 实例与目标页，requestCode 再按实例号错开，两个方向各拿身份。
         */
        private fun pageTap(ctx: Context, appWidgetId: Int, page: String): PendingIntent {
            val i = Intent(ctx, DshWidgetProvider::class.java)
                .setAction(ACTION_SWITCH_PAGE)
                .setData(Uri.parse("dshgo://page/$appWidgetId/$page"))
                .putExtra(EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_PAGE, page)
            return PendingIntent.getBroadcast(
                ctx,
                22 + (appWidgetId and 0xFF),
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /**
         * 工作区页的点击模板。
         *
         * 集合视图只能用模板 + fillInIntent：模板负责动作，fillIn 负责带参数。
         * 必须可变（FLAG_MUTABLE），否则系统不让我们往里填 extras。
         */
        private fun pickWorkspaceTemplate(ctx: Context, appWidgetId: Int): PendingIntent {
            val i = Intent(ctx, DshWidgetProvider::class.java)
                .setAction(ACTION_PICK_WORKSPACE)
                // data 里带实例号：模板的身份要按实例区分，否则两个组件共用一份、extras 互相覆盖。
                .setData(Uri.parse("dshgo://pick/$appWidgetId"))
            return PendingIntent.getBroadcast(
                ctx,
                23 + (appWidgetId and 0xFF),
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
        }

        /** 点某一行 → 打开这条会话。id 走和通知同一条通道（MainActivity 的 consumeOpenSession）。 */
        /** 刷新按钮 → 广播回 provider 自己，再走 WidgetRefresher（网络只在那一条路上）。 */
        private fun refreshTap(ctx: Context, code: Int): PendingIntent {
            val intent = Intent(ctx, DshWidgetProvider::class.java).setAction(ACTION_REFRESH)
            return PendingIntent.getBroadcast(
                ctx,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /**
         * 集合视图的点击模板。
         *
         * ListView 里每一行不能各带一个 PendingIntent（RemoteViews 只允许模板），
         * 所以模板用可变 PendingIntent，行里用 setOnClickFillInIntent 塞会话 id。
         */
        private fun sessionTemplate(ctx: Context): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(
                ctx,
                70,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
        }

        private fun appTap(ctx: Context, action: String, code: Int): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java)
                .setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(
                ctx,
                code,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
