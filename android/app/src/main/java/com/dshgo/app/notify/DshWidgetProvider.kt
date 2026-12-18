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
import com.dshgo.app.data.AutoRoute
import com.dshgo.app.data.WidgetDevice
import com.dshgo.app.data.WidgetState
import com.dshgo.app.data.WidgetStateStore
import java.util.Locale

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
 * - 头部一排工作区胶囊、刷新、鲸鱼图标都是 36dp 触控区 → 点哪个切哪个（不要长按，也不要盲切）；
 * - 审批的「允许/拒绝」已移回通知栏，卡片上不再放按钮。
 */
class DshWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        val summary = SessionWatcher.summary.value
        val state = WidgetStateStore.load(ctx)
        // 统一走 pushAll：更新视图 → 通知列表 → 再补一发延迟重绘广播。
        pushAll(ctx, summary, state)

        // 小组件刚被放到桌面（或系统刷新）时，确保状态是活的：
        // 用户可能刚重装、刚重启，SessionWatcher 还没起来。随后顺手拉一次快照
        // ——没网/没配地址时 refresh 内部会静默返回，留着缓存或降级文案。
        if (Prefs(ctx).notifyEnabled()) SessionWatcher.ensureRunning(ctx)
        WidgetRefresher.refresh(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        // 列表重绘的延迟广播：部分启动器会吞掉紧跟在 updateAppWidget 后面的那次
        // notifyAppWidgetViewDataChanged，表现为「切了工作区/数据到了，要再点一下才变」。
        if (intent.action == ACTION_REDRAW_LISTS) {
            redrawLists(ctx, scheduleAgain = false)
            return
        }
        // 点工作区胶囊：本地切换 + 立刻重绘。不先等网络 —— 拉取慢一点也不能让点击没反应。
        if (intent.action == ACTION_NEXT_WORKSPACE) {
            val state = WidgetStateStore.load(ctx)
            if (state != null) {
                WidgetStateStore.cycleWorkspace(ctx, state)
                pushAll(ctx, SessionWatcher.summary.value, state)
            }
            WidgetRefresher.refresh(ctx, force = true)
            return
        }
        // 点右上角刷新：先把缓存画一遍（立刻有反应），再强制拉新数据。
        if (intent.action == ACTION_REFRESH) {
            Toast.makeText(ctx, "正在刷新小组件…", Toast.LENGTH_SHORT).show()
            val cached = WidgetStateStore.load(ctx)
            if (cached != null) pushAll(ctx, SessionWatcher.summary.value, cached)
            WidgetRefresher.refresh(ctx, force = true)
            return
        }
        // 点某个工作区胶囊：直接切到它，先本地重绘再拉一次快照。
        if (intent.action == ACTION_SELECT_WORKSPACE) {
            val id = intent.getStringExtra(EXTRA_WORKSPACE_ID)
            if (!id.isNullOrBlank()) {
                val state = WidgetStateStore.load(ctx)
                if (state != null) {
                    WidgetStateStore.setSelectedWorkspaceId(ctx, id)
                    pushAll(ctx, SessionWatcher.summary.value, state)
                }
                WidgetRefresher.refresh(ctx, force = true)
            }
            return
        }
        // 胶囊放不下时头部只显示其中一段，点「‹ / ›」把窗口前后移一格；
        // 只翻胶囊窗口，不改当前选中的工作区（不盲切）。
        if (intent.action == ACTION_SHIFT_CHIPS) {
            val id = intent.getIntExtra(EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            val dir = intent.getIntExtra(EXTRA_DIRECTION, 0)
            val state = WidgetStateStore.load(ctx)
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID && state != null && state.workspaces.isNotEmpty() && dir != 0) {
                val n = state.workspaces.size
                val selectedIdx = state.workspaces.indexOfFirst { it.id == WidgetStateStore.selectedWorkspaceId(ctx) }
                val stored = WidgetStateStore.chipStart(ctx, id)
                val start = (if (stored in 0 until n) stored else selectedIdx.coerceAtLeast(0))
                WidgetStateStore.setChipStart(ctx, id, (start + dir).coerceIn(0, n - 1))
                pushAll(ctx, SessionWatcher.summary.value, state)
            }
            return
        }
        // 翻页：会话页 ↔ 工作区页。点「+N」或「返回」都走这里。
        if (intent.action == ACTION_SWITCH_PAGE) {
            val id = intent.getIntExtra(EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            val page = intent.getStringExtra(EXTRA_PAGE) ?: WidgetStateStore.PAGE_SESSIONS
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetStateStore.setPage(ctx, id, page)
                WidgetStateStore.load(ctx)?.let { pushAll(ctx, SessionWatcher.summary.value, it) }
            }
            return
        }
        // 工作区页点了某一项：记住选择、翻回会话页、再拉一次快照。
        if (intent.action == ACTION_PICK_WORKSPACE) {
            val id = intent.getIntExtra(EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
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
            WidgetStateStore.clearChipStart(ctx, it)
        }
        super.onDeleted(ctx, appWidgetIds)
    }

    companion object {

        /** 自定义广播：切工作区（顺序轮换，仅用于「+N」收口时）。显式 Intent 指向自己，不受 Android 8 隐式广播限制。 */
        const val ACTION_NEXT_WORKSPACE = "com.dshgo.app.WIDGET_NEXT_WORKSPACE"

        /** 自定义广播：切到指定工作区（点胶囊）。 */
        const val ACTION_SELECT_WORKSPACE = "com.dshgo.app.WIDGET_SELECT_WORKSPACE"

        /** 自定义广播：胶囊放不下时前后翻一页（不改变选中的工作区）。 */
        const val ACTION_SHIFT_CHIPS = "com.dshgo.app.WIDGET_SHIFT_CHIPS"

        /** 工作区 id 的 extra 名。 */
        const val EXTRA_WORKSPACE_ID = "workspace_id"

        /** 胶囊翻页方向：+1 向后、-1 向前。 */
        const val EXTRA_DIRECTION = "direction"

        /** 翻页：`sessions` ↔ `workspaces`。 */
        const val ACTION_SWITCH_PAGE = "com.dshgo.app.WIDGET_SWITCH_PAGE"

        /** 在工作区页选了某个工作区（集合视图的模板广播）。 */
        const val ACTION_PICK_WORKSPACE = "com.dshgo.app.WIDGET_PICK_WORKSPACE"

        /** 翻页传的参数：目标页名。 */
        const val EXTRA_PAGE = "page"

        /** 集合视图点击时回传的组件实例号，多实例下各自翻页互不影响。 */
        const val EXTRA_APPWIDGET_ID = "appwidget_id"

        /** 胶囊翻页箭头「‹ / ›」单枚宽度（dp，含文字与左右内边距），与 widget_chip.xml 对齐估算。 */
        private const val ARROW_CHIP_DP = 36f

        /** 全部平铺时最多几枚胶囊（避免一堆极短标题挤成马赛克，超过就翻页）。 */
        private const val MAX_FLAT_CHIPS = 8

        /** 头部固定占位（dp）：左右内边距 24 + 鲸鱼 36+2 + 刷新 36+4 + 工作区区域右间距 4。 */
        private const val HEADER_FIXED_DP = 106f

        /** 拿不到小组件宽度时按典型 3×2 宽度估算。 */
        private const val FALLBACK_WIDGET_WIDTH_DP = 220f

        /** 与 widget_chip.xml 对齐：文字最多 108dp，左右内边距 22dp，右边距 4dp，最小宽高 36dp。 */
        private const val CHIP_TEXT_MAX_DP = 108f
        private const val CHIP_PADDING_DP = 22f
        private const val CHIP_MARGIN_DP = 4f

        /** 点右上角刷新：强制拉一次快照，跳过节流。 */
        private const val ACTION_REFRESH = "com.dshgo.app.widget.REFRESH"

        /** 延迟重绘列表的显式广播（只重发 data-changed，不重新拉网络）。 */
        private const val ACTION_REDRAW_LISTS = "com.dshgo.app.widget.REDRAW_LISTS"

        /**
         * 把状态推给桌面上所有实例。
         *
         * 用户没放过小组件时直接返回 —— 不做任何事，代价可忽略。
         */
        fun update(ctx: Context, summary: SessionWatcher.Summary) {
            runCatching {
                pushAll(ctx, summary, WidgetStateStore.load(ctx))
            }
        }

        private fun pushAll(ctx: Context, summary: SessionWatcher.Summary, state: WidgetState?) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, DshWidgetProvider::class.java),
                )
                if (ids.isEmpty()) return
                ids.forEach { manager.updateAppWidget(it, buildViews(ctx, summary, state, it)) }
                redrawLists(ctx)
            }
        }

        /**
         * 通知集合视图重建。立即通知一次（快启动器马上生效），再补发一条延迟广播
         * （绕开 updateAppWidget 与 notifyAppWidgetViewDataChanged 的竞态）。
         */
        private fun redrawLists(ctx: Context, scheduleAgain: Boolean = true) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(ctx, DshWidgetProvider::class.java))
                if (ids.isEmpty()) return
                manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
                manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_ws_list)
                if (scheduleAgain) {
                    val i = Intent(ctx, DshWidgetProvider::class.java)
                        .setAction(ACTION_REDRAW_LISTS)
                        .setData(Uri.parse("dshgo://redraw/${System.nanoTime()}"))
                    ctx.sendBroadcast(i)
                }
            }
        }

        private fun buildViews(
            ctx: Context,
            summary: SessionWatcher.Summary,
            state: WidgetState?,
            appWidgetId: Int,
        ): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_dsh).apply {

            // 余额：sources 说拿不到就整块隐藏。一个错的钱数比没有钱数更糟。
            val balance = state?.balance
            val balanceSource = state?.sources?.get("balance") ?: "ok"
            val showBalance = balance != null && balanceSource == "ok"
            val balanceText = if (showBalance && balance != null) money(balance) else ""
            // 注意要隐藏真正显示数字的那个 TextView；以前设的是已废弃的 balance_box，余额过期后还会留着旧数字。
            if (showBalance) {
                setViewVisibility(R.id.widget_balance_value, View.VISIBLE)
                setTextViewText(R.id.widget_balance_value, balanceText)
            } else {
                setViewVisibility(R.id.widget_balance_value, View.GONE)
            }

            val workspaces = state?.workspaces.orEmpty()
            val selectedId = WidgetStateStore.selectedWorkspaceId(ctx)
            val hasActiveSource = state?.sources?.get("activeSessions").let { it == "ok" || it == "empty" }
            // 新宿主默认先看「活动汇总」：此时没有具体工作区被选中，胶囊不高亮。
            // 老宿主没有 activeSessions，仍退回第一个工作区，保持兼容。
            val activityView = state != null && hasActiveSource && WidgetStateStore.isActivityView(ctx, state)
            val currentWorkspace = when {
                activityView -> null
                hasActiveSource -> workspaces.firstOrNull { it.id == selectedId }
                else -> workspaces.firstOrNull { it.id == selectedId } ?: workspaces.firstOrNull()
            }

            // 工作区切换：RemoteViews 不支持 HorizontalScrollView，所以全宽胶囊条能放下就全部平铺、
            // 点谁切谁；放不下时只显示一段，条内追加「‹ / ›」翻页胶囊（仍是 LinearLayout + TextView），
            // 翻页不改变当前选中的工作区；鲸鱼图标保留为完整选择页入口。
            removeAllViews(R.id.widget_chips)
            if (workspaces.isEmpty()) {
                setViewVisibility(R.id.widget_chips, View.GONE)
                setViewVisibility(R.id.widget_workspace, View.VISIBLE)
                setTextViewText(R.id.widget_workspace, currentWorkspace?.title ?: "DSH")
                setOnClickPendingIntent(
                    R.id.widget_workspace,
                    appTap(ctx, MainActivity.ACTION_RECENT_SESSION, 1),
                )
            } else {
                setViewVisibility(R.id.widget_chips, View.VISIBLE)
                setViewVisibility(R.id.widget_workspace, View.GONE)
                val areaDp = workspaceAreaWidthDp(ctx, appWidgetId) -
                    (if (showBalance) balanceWidthDp(ctx, balanceText) else 0f)
                val n = workspaces.size
                val allWidthDp = workspaces.sumOf { workspaceChipWidthDp(ctx, it.title).toDouble() }.toFloat()
                if (allWidthDp <= areaDp && n <= MAX_FLAT_CHIPS) {
                    // 放得下：全部平铺，一枚胶囊一个工作区，直接点直接切。
                    workspaces.forEachIndexed { index, ws ->
                        addView(R.id.widget_chips, chip(ctx, ws, ws.id == currentWorkspace?.id, selectWorkspace(ctx, ws.id, 30 + index)))
                    }
                } else {
                    // 放不下：只展示从 start 开始、宽度放得下的连续一段，两侧缺的用箭头翻页。
                    val selectedIdx = workspaces.indexOfFirst { it.id == currentWorkspace?.id }.coerceAtLeast(0)
                    val stored = WidgetStateStore.chipStart(ctx, appWidgetId)
                    val start = (if (stored in 0 until n) stored else selectedIdx).coerceIn(0, n - 1)
                    val hasLeft = start > 0
                    val arrowReserve = (if (hasLeft) ARROW_CHIP_DP else 0f) + ARROW_CHIP_DP
                    val chipSpace = (areaDp - arrowReserve).coerceAtLeast(ARROW_CHIP_DP)
                    val visible = ArrayList<Int>()
                    var used = 0f
                    for (i in start until n) {
                        val w = workspaceChipWidthDp(ctx, workspaces[i].title)
                        if (visible.isNotEmpty() && used + w > chipSpace) break
                        visible.add(i)
                        used += w
                    }
                    val hasRight = visible.last() < n - 1
                    if (hasLeft) {
                        addView(
                            R.id.widget_chips,
                            arrowChip(ctx, "‹", shiftChips(ctx, appWidgetId, -1)),
                        )
                    }
                    visible.forEach { i ->
                        val ws = workspaces[i]
                        addView(R.id.widget_chips, chip(ctx, ws, ws.id == currentWorkspace?.id, selectWorkspace(ctx, ws.id, 30 + i)))
                    }
                    if (hasRight) {
                        addView(
                            R.id.widget_chips,
                            arrowChip(ctx, "›", shiftChips(ctx, appWidgetId, +1)),
                        )
                    }
                }
            }
            // ★ 不再给 widget_root 绑定任何点击：以前整卡点哪都打开 App，
            //   误触远多于有意进入；现在只有点会话行/工作区行才进入 App。
            setOnClickPendingIntent(R.id.widget_refresh, refreshTap(ctx, 60))

            // 会话列表交给 WidgetListService：只有集合视图（ListView）能滚动，
            // 显示几条由 Factory 按可用高度决定，这里只负责接线、空列表文案与点击模板。
            // 必须用带 appWidgetId 的重载：两参版本是 API 31 才加的，minSdk 26 上会崩。
            applyRowPadding(ctx, this, appWidgetId)
            val page = WidgetStateStore.page(ctx, appWidgetId)
            val onWorkspaces = page == WidgetStateStore.PAGE_WORKSPACES
            setViewVisibility(
                R.id.widget_page_sessions,
                if (onWorkspaces) View.GONE else View.VISIBLE,
            )
            setViewVisibility(
                R.id.widget_page_workspaces,
                if (onWorkspaces) View.VISIBLE else View.GONE,
            )
            // 活动汇总行：只在会话页且宿主提供 activeSessions 时显示。
            if (state != null && hasActiveSource) {
                setViewVisibility(R.id.widget_activity, View.VISIBLE)
                setTextViewText(
                    R.id.widget_activity,
                    activityText(ctx, state),
                )
            } else {
                setViewVisibility(R.id.widget_activity, View.GONE)
            }
            // 工作区页不显示胶囊条：这一页本身就是选择器，再叠一排胶囊只会让人点错。
            if (onWorkspaces) setViewVisibility(R.id.widget_chips, View.GONE)
            // 鲸鱼图标兼作「工作区菜单」入口：胶囊放得下时直接点胶囊，放不下时点这里。
            setOnClickPendingIntent(
                R.id.widget_whale,
                pageTap(ctx, appWidgetId, WidgetStateStore.PAGE_WORKSPACES),
            )
            setOnClickPendingIntent(
                R.id.widget_ws_back,
                pageTap(ctx, appWidgetId, WidgetStateStore.PAGE_SESSIONS),
            )
            setTextViewText(R.id.widget_fallback, fallbackText(ctx, state, summary))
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
            val approvals = summary.approvals
            val running = summary.running
            if (approvals > 0) {
                setViewVisibility(R.id.widget_running, View.VISIBLE)
                setTextViewText(R.id.widget_running, "$approvals 个待审批")
            } else if (running > 0) {
                setViewVisibility(R.id.widget_running, View.VISIBLE)
                setTextViewText(R.id.widget_running, "$running 个在跑")
            } else {
                setViewVisibility(R.id.widget_running, View.GONE)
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
            val footer = listOf(channel.ifEmpty { host.substringBefore(':') }, status, pricing)
                .filter { it.isNotEmpty() }
                .joinToString(" · ")
            if (footer.isEmpty()) {
                setViewVisibility(R.id.widget_footer, View.GONE)
            } else {
                setViewVisibility(R.id.widget_footer, View.VISIBLE)
                setTextViewText(R.id.widget_footer, footer)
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
            val source = state.sources["activeSessions"]
            if (source == "ok" || source == "empty") {
                val selected = WidgetStateStore.selectedWorkspaceId(ctx)
                val active = if (WidgetStateStore.isActivityView(ctx, state)) {
                    state.activeAll()
                } else {
                    state.activeFor(selected.orEmpty())
                }
                // 空列表时活动汇总行已经写了「暂无活动会话」，这里留空避免重复两行同样的话。
                if (active != null && active.isEmpty()) return ""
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

        /** 工作区区域扣除余额后真正可用的宽度（dp）。 */
        private fun workspaceAreaWidthDp(ctx: Context, appWidgetId: Int): Float {
            val dm = ctx.resources.displayMetrics
            val options = runCatching {
                AppWidgetManager.getInstance(ctx).getAppWidgetOptions(appWidgetId)
            }.getOrNull()
            val widthPx = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
            val widthDp = if (widthPx > 0) widthPx / dm.density else FALLBACK_WIDGET_WIDTH_DP
            return (widthDp - HEADER_FIXED_DP).coerceAtLeast(0f)
        }

        /** 按 12sp 文字实测并夹到胶囊上限后的宽度（dp）。 */
        private fun workspaceChipWidthDp(ctx: Context, label: String): Float {
            val dm = ctx.resources.displayMetrics
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = 12.5f * dm.scaledDensity
            val textDp = (paint.measureText(label) / dm.density).coerceAtMost(CHIP_TEXT_MAX_DP)
            return (textDp + CHIP_PADDING_DP + CHIP_MARGIN_DP + 2f).coerceAtLeast(ARROW_CHIP_DP)
        }

        /** 一枚工作区胶囊（RemoteViews 只支持有限的布局，这里用 TextView + widget_chip 布局）。 */
        private fun chip(
            ctx: Context,
            ws: WidgetState.Workspace,
            selected: Boolean,
            tap: PendingIntent,
        ): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_chip).apply {
            setTextViewText(R.id.widget_chip_text, ws.title.ifBlank { ws.id })
            setInt(
                R.id.widget_chip_text,
                "setBackgroundResource",
                if (selected) R.drawable.widget_pill else R.drawable.widget_chip_plain,
            )
            setTextColor(
                R.id.widget_chip_text,
                ctx.getColor(if (selected) R.color.wg_pill_text else R.color.wg_chip_text),
            )
            setOnClickPendingIntent(R.id.widget_chip_text, tap)
        }

        private fun arrowChip(ctx: Context, symbol: String, tap: PendingIntent): RemoteViews =
            RemoteViews(ctx.packageName, R.layout.widget_chip).apply {
                setTextViewText(R.id.widget_chip_text, symbol)
                setInt(R.id.widget_chip_text, "setBackgroundResource", R.drawable.widget_chip_plain)
                setTextColor(R.id.widget_chip_text, ctx.getColor(R.color.wg_chip_text))
                setOnClickPendingIntent(R.id.widget_chip_text, tap)
            }

        private fun shiftChips(ctx: Context, appWidgetId: Int, direction: Int): PendingIntent {
            val i = Intent(ctx, DshWidgetProvider::class.java)
                .setAction(ACTION_SHIFT_CHIPS)
                .setData(Uri.parse("dshgo://shift/$appWidgetId/$direction"))
                .putExtra(EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_DIRECTION, direction)
            return PendingIntent.getBroadcast(
                ctx,
                91,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** 余额为 15sp 粗体；预留 2dp 余量防止字体度量把最后一个字符裁掉。 */
        private fun balanceWidthDp(ctx: Context, text: String): Float {
            val dm = ctx.resources.displayMetrics
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = 15f * dm.scaledDensity
            paint.typeface = Typeface.DEFAULT_BOLD
            return paint.measureText(text) / dm.density + 2f
        }

        private fun nextWorkspace(ctx: Context): PendingIntent {
            // 显式 Intent：Android 8+ 对清单注册的隐式广播有限制，指向自己最稳。
            val i = Intent(ctx, DshWidgetProvider::class.java).setAction(ACTION_NEXT_WORKSPACE)
            return PendingIntent.getBroadcast(
                ctx,
                21,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /**
         * 让列表停在整数行上：先按可用高度算出能放几整行，剩下的余量交给预置垫片。
         *
         * RemoteViews 在 minSdk 26 上不能动态改高度（`setViewLayoutHeight` 是 API 31 才有的），
         * 所以布局里预置了 0/8/16/24/32/40dp 六档垫片，这里只挑一档显示，其余隐藏。
         * 效果：卡片底边永远落在整行边界上，不会露出半截行。
         */
        private fun applyRowPadding(ctx: Context, views: RemoteViews, appWidgetId: Int) {
            val padIds = intArrayOf(
                R.id.widget_row_pad0, R.id.widget_row_pad1, R.id.widget_row_pad2,
                R.id.widget_row_pad3, R.id.widget_row_pad4, R.id.widget_row_pad5,
            )
            val density = ctx.resources.displayMetrics.density.toDouble()
            val options = runCatching {
                AppWidgetManager.getInstance(ctx).getAppWidgetOptions(appWidgetId)
            }.getOrNull()
            val heightPx = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0)
            val heightDp = heightPx / density
            // 头部一行（36dp 触控区）+ 活动汇总行 + 上下内边距 + 底栏，约占 88dp；拿不到尺寸时按 3×2 的典型高度退算。
            val availableDp = (if (heightDp > 0.0) heightDp else 140.0) - HEADER_AND_FOOTER_DP
            val rows = (availableDp / ROW_HEIGHT_DP).toInt().coerceAtLeast(1)
            val remainderDp = (availableDp - rows * ROW_HEIGHT_DP).coerceIn(0.0, 40.0)
            val padIndex = (remainderDp / 8.0).toInt().coerceIn(0, padIds.size - 1)
            padIds.forEachIndexed { index, id ->
                views.setViewVisibility(id, if (index == padIndex) View.VISIBLE else View.GONE)
            }
        }

        /** 与 `widget_dsh_row.xml` 的根高度保持一致。 */
        private const val ROW_HEIGHT_DP = 46.0

        /** 头部 + 活动汇总行 + 内外边距 + 底栏的估算高度（实测约 81dp，留少量余量）。 */
        private const val HEADER_AND_FOOTER_DP = 88.0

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

        private fun selectWorkspace(ctx: Context, workspaceId: String, code: Int): PendingIntent {
            val i = Intent(ctx, DshWidgetProvider::class.java)
                .setAction(ACTION_SELECT_WORKSPACE)
                // PendingIntent 身份不看 extras：data 里带上工作区与位置，多个实例/多枚胶囊才不会互相覆盖。
                .setData(Uri.parse("dshgo://select/$workspaceId/$code"))
                .putExtra(EXTRA_WORKSPACE_ID, workspaceId)
            return PendingIntent.getBroadcast(
                ctx,
                code,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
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
