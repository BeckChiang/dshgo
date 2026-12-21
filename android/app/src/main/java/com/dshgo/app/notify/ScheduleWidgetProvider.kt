package com.dshgo.app.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.dshgo.app.MainActivity
import com.dshgo.app.R
import com.dshgo.app.data.WidgetState
import com.dshgo.app.data.WidgetStateStore
import java.time.ZonedDateTime

/**
 * 定时任务小组件（3×2）。
 *
 * 与 [DshWidgetProvider] 共用同一份缓存（[WidgetStateStore]），只是取 `schedules` 那一段，
 * 所以刷新逻辑不需要复制：`WidgetRefresher` 拉完一次快照会把两个组件一起重绘。
 *
 * 空列表分两种文案：没缓存 = 还没连上；有缓存但没有任务 = 确实没任务。
 * 这两种情况混成一句「暂无」会让用户误以为数据坏了。
 */
class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        // 系统要求重绘（刚放到桌面/重启/改尺寸）时强制推一次。
        push(ctx, force = true)
        // 定时任务组件同样要能在 App 进程不在时被闹钟兜底刷新。
        WidgetRefreshScheduler.ensureScheduled(ctx)
        // 卡片被放到桌面或系统刷新时顺手拉一次，别让新卡片停在「还没连上」。
        WidgetRefresher.refresh(ctx)
    }

    override fun onDeleted(ctx: Context, appWidgetIds: IntArray) {
        synchronized(pushLock) {
            appWidgetIds.forEach {
                staticKeys.remove(it)
                listKeys.remove(it)
            }
        }
        WidgetRefreshScheduler.ensureScheduled(ctx)
    }

    override fun onDisabled(ctx: Context) {
        WidgetRefreshScheduler.ensureScheduled(ctx)
        super.onDisabled(ctx)
    }

    companion object {

        /** 把缓存里的定时任务推给桌面上所有实例；内容没变时不打扰桌面（尤其离线时）。 */
        fun update(ctx: Context) {
            push(ctx, force = false)
        }

        private val staticKeys = HashMap<Int, String>()
        private val listKeys = HashMap<Int, ListSig>()
        private val pushLock = Any()

        /**
         * 把缓存推给桌面所有实例，但只在真正有变化时碰它们：
         * - 头部计数与空态文案没变 → 不调 updateAppWidget；
         * - 列表结构（任务数、标题、状态、所属工作区/会话）没变 → 不调 notifyAppWidgetViewDataChanged。
         *   该调用会清掉桌面端的行缓存并重新向本进程要数据，期间列表显示系统默认的「正在加载」占位；
         *   离线时数据本来就不会变，再周期性通知只会让桌面一直闪回加载态。
         * - 行里的相对时间（「N 分钟后」）每分钟都在变：只有在线（最近一次拉取成功）时才推动重建；
         *   离线时保留桌面已渲染的缓存行，不为了一个时间文案去重建整张列表。
         */
        private fun push(ctx: Context, force: Boolean) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(ctx, ScheduleWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val state = WidgetStateStore.load(ctx)
                // 头部数量：只数没结束的，暂停的也算「还在」，因为它随时能恢复。
                val live = state?.schedules?.count { it.status != "ended" } ?: 0
                val staticKey = "${viewsCount(ctx, live)}\u001f${emptyText(state)}"
                val sig = scheduleSignature(ctx, ZonedDateTime.now())
                val healthy = WidgetRefresher.lastOutcome == WidgetRefresher.Outcome.Ok
                val changed = ArrayList<Int>()
                synchronized(pushLock) {
                    for (id in ids) {
                        if (force || staticKeys[id] != staticKey) {
                            staticKeys[id] = staticKey
                            manager.updateAppWidget(id, buildViews(ctx, state, id))
                        }
                        val prev = listKeys[id]
                        if (shouldNotifyList(prev, sig, healthy, force)) {
                            listKeys[id] = sig
                            changed.add(id)
                        }
                    }
                }
                if (changed.isNotEmpty()) {
                    manager.notifyAppWidgetViewDataChanged(changed.toIntArray(), R.id.widget_schedule_list)
                }
            }
        }

        /**
         * 列表内容的签名。结构部分只放不随时间自行变化的内容；右侧时间文案对未暂停/未结束的任务
         * 是随当前时间变化的（「N 分钟后」/「已过期」/「明天 …」），单独放进 labels。
         */
        private fun scheduleSignature(ctx: Context, now: ZonedDateTime): ListSig {
            val items = ScheduleFactory.loadItems(ctx)
            val struct = StringBuilder()
            val labels = StringBuilder()
            items.forEachIndexed { index, item ->
                struct.append(index).append('|')
                    .append(item.id).append('|')
                    .append(item.title.ifBlank { "未命名任务" }).append('|')
                    .append(item.status).append('|')
                    .append(ScheduleFactory.metaText(item)).append('\n')
                labels.append(ScheduleFactory.whenText(item, now)).append('\n')
            }
            return ListSig(struct.toString(), labels.toString())
        }

        private fun buildViews(ctx: Context, state: WidgetState?, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(ctx.packageName, R.layout.widget_schedule)

            val live = state?.schedules?.count { it.status != "ended" } ?: 0
            val count = viewsCount(ctx, live)
            if (count == null) {
                views.setViewVisibility(R.id.widget_schedule_count, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_schedule_count, View.VISIBLE)
                views.setTextViewText(R.id.widget_schedule_count, count)
            }

            views.setTextViewText(R.id.widget_schedule_empty, emptyText(state))
            views.setRemoteAdapter(
                appWidgetId,
                R.id.widget_schedule_list,
                Intent(ctx, ScheduleListService::class.java),
            )
            views.setEmptyView(R.id.widget_schedule_list, R.id.widget_schedule_empty)

            views.setOnClickPendingIntent(R.id.widget_schedule_root, appTap(ctx))
            views.setOnClickPendingIntent(R.id.widget_schedule_refresh, refreshTap(ctx))
            return views
        }

        private fun viewsCount(ctx: Context, live: Int): String? =
            if (live <= 0) null else ctx.getString(R.string.widget_schedule_count, live)

        private fun emptyText(state: WidgetState?): String =
            if (state == null) "未连接 —— 点一下重试" else "没有定时任务"

        private fun appTap(ctx: Context): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_RECENT_SESSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            return PendingIntent.getActivity(
                ctx,
                31,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** 刷新按钮：广播给自己，触发一次强制拉取（跳过节流）。 */
        private fun refreshTap(ctx: Context): PendingIntent {
            val i = Intent(ctx, ScheduleWidgetProvider::class.java)
                .setAction(ACTION_REFRESH)
            return PendingIntent.getBroadcast(
                ctx,
                32,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private const val ACTION_REFRESH = "com.dshgo.app.widget.SCHEDULE_REFRESH"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == "com.dshgo.app.widget.SCHEDULE_REFRESH") {
            // 点刷新必须有反馈：先按缓存重绘一次，再提示正在拉取，最后强制拉新数据。
            update(ctx)
            android.widget.Toast.makeText(ctx, "正在刷新定时任务…", android.widget.Toast.LENGTH_SHORT).show()
            WidgetRefresher.refresh(ctx, force = true)
            return
        }
        super.onReceive(ctx, intent)
    }
}
