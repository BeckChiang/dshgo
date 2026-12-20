package com.dshgo.app.notify

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.dshgo.app.R
import com.dshgo.app.data.WidgetState
import com.dshgo.app.data.WidgetStateStore

/**
 * 工作区选择页的集合视图数据源。
 *
 * 为什么单独一个服务：小组件里一个 [RemoteViewsService] 对应一个集合视图，
 * 会话列表与工作区列表是两套数据，混在一起既难排序也难点击（点击要落到不同动作）。
 *
 * 数据同样只读缓存 —— 拉取统一由 [WidgetRefresher] 负责，列表本身不发请求。
 */
class WorkspaceListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        )
        return WorkspaceFactory(applicationContext, appWidgetId)
    }

    companion object {
        /** 由 provider 塞进来：多实例下要各自记住是哪个组件在选工作区。 */
        const val EXTRA_APPWIDGET_ID = "ws_appwidget_id"
    }
}

/** 工作区行：名字 + 「N 条会话 / 当前选择」；第一项固定是「最近活动」，其后是真实工作区。 */
class WorkspaceFactory(
    private val ctx: Context,
    private val appWidgetId: Int,
) : RemoteViewsService.RemoteViewsFactory {

    data class Item(
        val id: String,
        val title: String,
        val meta: String,
        val selected: Boolean,
    )

    private var items: List<Item> = emptyList()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        items = loadItems(ctx)
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews {
        val views = RemoteViews(ctx.packageName, R.layout.widget_workspace_row)
        val item = items.getOrNull(position) ?: return views
        views.setTextViewText(R.id.widget_ws_row_name, item.title)
        views.setTextViewText(R.id.widget_ws_row_meta, item.meta)
        // 点一行 → 由 provider 的模板 PendingIntent 接住，把 id 与实例号带回去。
        val fill = Intent()
            .putExtra(DshWidgetProvider.EXTRA_WORKSPACE_ID, item.id)
            .putExtra(WorkspaceListService.EXTRA_APPWIDGET_ID, appWidgetId)
        views.setOnClickFillInIntent(R.id.widget_ws_row_root, fill)
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    companion object {
        /**
         * 读出工作区页要显示的全部行：第一项固定「最近活动」，其后是真实工作区。
         * 桌面通知刷新与 provider 判断「列表变没变」共用这一份，避免两处算出不同的行。
         */
        fun loadItems(ctx: Context, now: Long = System.currentTimeMillis()): List<Item> {
            val state = WidgetStateStore.load(ctx) ?: return emptyList()
            val recentSelected = WidgetStateStore.isRecentActivity(ctx, state)
            val selected = if (recentSelected) {
                WidgetStateStore.RECENT_ACTIVITY_ID
            } else {
                WidgetStateStore.currentWorkspaceId(ctx, state)
            }
            // 「最近活动」：跨工作区最近一小时活跃/正在运行的会话，排在第一个方便随时切回。
            val active = state.activeAll(now).orEmpty()
            val live = SessionWatcher.liveRunningIds()
            val running = active.count { it.running || live.contains(it.id) }
            val recentMeta = when {
                recentSelected && running > 0 ->
                    ctx.getString(R.string.widget_ws_meta_selected_recent_running, active.size, running)
                recentSelected -> ctx.getString(R.string.widget_ws_meta_selected_recent, active.size)
                running > 0 -> ctx.getString(R.string.widget_ws_meta_recent_running, active.size, running)
                else -> ctx.getString(R.string.widget_ws_meta_recent, active.size)
            }
            val recentItem = Item(
                id = WidgetStateStore.RECENT_ACTIVITY_ID,
                title = ctx.getString(R.string.widget_recent_activity),
                meta = recentMeta,
                selected = recentSelected,
            )
            return listOf(recentItem) + state.workspaces.map { ws ->
                val count = ws.sessionCount.coerceAtLeast(ws.sessions.size)
                val meta = if (ws.id == selected) {
                    ctx.getString(R.string.widget_ws_meta_selected, count)
                } else {
                    ctx.getString(R.string.widget_ws_meta, count)
                }
                Item(ws.id, ws.title.ifBlank { ws.id }, meta, ws.id == selected)
            }
        }
    }
}
