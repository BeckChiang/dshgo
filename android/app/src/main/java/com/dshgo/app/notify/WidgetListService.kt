package com.dshgo.app.notify

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.dshgo.app.R
import com.dshgo.app.data.WidgetState
import com.dshgo.app.data.WidgetStateStore

/**
 * 会话列表的集合视图（[RemoteViewsService]）。
 *
 * 为什么要这个服务：RemoteViews 里**只有集合视图能滚动**（ListView/GridView），
 * 普通 LinearLayout 塞几行就是几行。用户要求「可以上下滑动查看多个对话」，
 * 所以行必须交给 ListView，而 ListView 的数据由 RemoteViewsFactory 提供。
 *
 * 数据来源仍是 [WidgetStateStore] 的缓存 —— Factory 不自己发网络请求：
 * 1. `onDataSetChanged()` 允许阻塞，但我们没有理由让它等网络；
 * 2. 拉取交给 [WidgetRefresher]，它拿到新数据后写缓存并调
 *    `notifyAppWidgetViewDataChanged`，界面自然跟着变；
 * 3. 这样滑动时永远不会因为一次超时把列表清空。
 */
class WidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        SessionFactory(applicationContext)
}

/** 会话行的 RemoteViewsFactory：把缓存里的会话列表画成一屏可滚动的行。 */
class SessionFactory(private val ctx: Context) : RemoteViewsService.RemoteViewsFactory {

    /** 一行要显示的全部字段；活动会话与工作区自带会话统一映射成它。 */
    data class Row(
        val id: String,
        val title: String,
        val summary: String?,
        val running: Boolean,
        val contextPercent: Int?,
        val alert: Boolean,
        val pinned: Boolean,
        val lastActiveAt: Long = 0L,
    )

    private var rows: List<Row> = emptyList()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        rows = load(ctx)
    }

    override fun onDestroy() {
        rows = emptyList()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val row = rows.getOrNull(position) ?: return RemoteViews(ctx.packageName, R.layout.widget_dsh_row)
        val layout = if (row.alert) R.layout.widget_dsh_row_alert else R.layout.widget_dsh_row
        val views = RemoteViews(ctx.packageName, layout)

        views.setTextViewText(
            R.id.widget_row_title,
            row.title.ifBlank { ctx.getString(R.string.widget_untitled_session) },
        )

        // 摘要：端点上没有就整行隐藏，不留一条空白。
        val text = row.summary?.trim().orEmpty()
        if (text.isEmpty()) {
            views.setViewVisibility(R.id.widget_row_summary, View.GONE)
        } else {
            views.setViewVisibility(R.id.widget_row_summary, View.VISIBLE)
            views.setTextViewText(R.id.widget_row_summary, text)
        }

        // 状态以「事件流知道的实时状态」为准：widget 快照有节流，
        // 而底栏计数是实时的 —— 两者不一致时用户会觉得「明明在跑，行还是灰的」。
        val liveRunning = row.running || SessionWatcher.liveRunningIds().contains(row.id)

        // 第三行：状态 + 是否在等审批。这一行是「加大文字、增多内容」后的信息主位。
        val status = when {
            row.alert -> ctx.getString(R.string.widget_row_status_approval)
            liveRunning -> ctx.getString(R.string.widget_row_status_running)
            else -> ctx.getString(R.string.widget_row_status_idle)
        }
        views.setTextViewText(R.id.widget_row_meta, status)

        // 状态点：橙=等审批，绿=在跑，灰=空闲。颜色写死在 drawable 里，RemoteViews 不能 tint。
        views.setImageViewResource(
            R.id.widget_row_dot,
            when {
                row.alert -> R.drawable.widget_dot_approval
                liveRunning -> R.drawable.widget_dot_running
                else -> R.drawable.widget_dot_idle
            },
        )

        // 没有上下文数据就显示「—」：0% 会被读成「几乎为空」，是错误信息。
        views.setTextViewText(
            R.id.widget_row_pct,
            row.contextPercent?.let { "$it%" } ?: "—",
        )

        // 行内点击：填进一个带 sessionId 的 Intent，由 provider 的模板 PendingIntent 承接。
        // 集合视图里每一行不能自己带 PendingIntent（会被忽略），必须走 fillInIntent。
        val fill = Intent().putExtra(NotificationCenter.EXTRA_SESSION_ID, row.id)
        views.setOnClickFillInIntent(R.id.widget_row_root, fill)
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 2

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    companion object {
        /**
         * 读出当前工作区的会话，并把「等审批」的挑出来。
         *
         * 端点对审批只有尽力而为的字段（`approval` / `pendingApproval` / `approvals`），
         * 拿不到时只按 running 排序，不猜 —— 猜错会比没有橙标更糟。
         */
        fun load(ctx: Context): List<Row> {
            val state = WidgetStateStore.load(ctx) ?: return emptyList()
            // 排序：审批 > 运行中 > 置顶 > 一般。运行中永远压在置顶前面 ——
            // 「置顶」表达的是关注度，「运行中」表达的是现在正在发生，后者更该先看到。
            // 排序也要用「实时运行集合」，不能只看快照 ——
            // 快照 8 秒才来一次，于是出现过「绿点立刻变亮、但行还在原位」的割裂：
            // getViewAt 读实时状态、load() 读快照，两处不一致就会这样。
            val live = SessionWatcher.liveRunningIds()
            val selected = WidgetStateStore.selectedWorkspaceId(ctx)
            val source = state.sources["activeSessions"]
            if (source == "ok" || source == "empty") {
                // 新宿主：默认展示跨工作区的活动汇总；选中某个工作区后只看该区的
                // 最近一小时活动/运行会话。老宿主没有这份数据才退回工作区会话列表。
                val allView = WidgetStateStore.isActivityView(ctx, state)
                val active = (if (allView) state.activeAll() else state.activeFor(selected.orEmpty())).orEmpty()
                val byId = state.workspaces.flatMap { it.sessions }.associateBy { it.id }
                val multiWorkspace = state.workspaces.size > 1
                return active
                    .map { a ->
                        val s = byId[a.id]
                        Row(
                            id = a.id,
                            // 跨工作区汇总时标题前带工作区名，一眼看出每条最近活动属于哪里。
                            title = if (allView && multiWorkspace) "${a.workspaceTitle} · ${a.title}" else a.title,
                            summary = a.summary ?: s?.summary,
                            running = a.running || live.contains(a.id),
                            contextPercent = s?.contextPercent,
                            alert = s?.pendingApproval == true,
                            pinned = s?.pinned == true,
                            lastActiveAt = a.lastActiveAt ?: 0L,
                        )
                    }
                    .sortedWith(
                        compareByDescending<Row> { it.alert }
                            .thenByDescending { it.running }
                            .thenByDescending { it.pinned }
                            .thenByDescending { it.lastActiveAt },
                    )
            }
            // 老宿主没有 activeSessions：保持原行为，退回展示工作区自带的会话。
            val workspace = state.workspace(selected) ?: return emptyList()
            return workspace.sessions
                .map {
                    Row(
                        id = it.id,
                        title = it.title,
                        summary = it.summary,
                        running = it.isRunning || live.contains(it.id),
                        contextPercent = it.contextPercent,
                        alert = it.pendingApproval,
                        pinned = it.pinned,
                    )
                }
                .sortedWith(
                    compareByDescending<Row> { it.alert }
                        .thenByDescending { it.running }
                        .thenByDescending { it.pinned },
                )
        }
    }
}
