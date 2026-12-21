package com.dshgo.app.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * 小组件的进程外定时刷新。
 *
 * 以前桌面刷新完全依赖两样东西：App 进程还活着，或常驻通知的前台服务活着。
 * 一旦用户没开通知、服务被系统回收、或最近任务里划掉 App，就再也没人拉快照，
 * 卡片只能停在旧数据上。这里用 AlarmManager 注册一个可穿透 Doze 的单发唤醒，
 * 每次广播到达时由 [DshWidgetProvider] 重新登记下一发：
 * 闹钟由系统托管，进程被杀也会在到点时把 App 拉起来执行一次周期刷新。
 *
 * 注意：
 * - 只承诺「兜底刷新」。前台服务还活着时它自己的 10s/15s/60s 节拍仍是主力，
 *   这个闹钟每分钟那一发会被 [WidgetRefresher.refresh] 的节流自然合并；
 * - 用 setAndAllowWhileIdle（非精确），不需要 SCHEDULE_EXACT_ALARM 特殊权限：
 *   亮屏时约每分钟一发，深度 Doze 下系统限制到约 9 分钟一发，但不会被拖到
 *   无限期的维护窗口；旧版 setInexactRepeating 在部分厂商省电/深度休眠下等于停摆；
 * - 用户手动「强行停止」App 后系统会清掉该应用的闹钟，这是 Android 规则，需等下次打开 App 重新登记。
 */
object WidgetRefreshScheduler {

    /** DshWidgetProvider 收到的周期刷新广播（显式组件 Intent，不暴露给外部）。 */
    const val ACTION_PERIODIC_REFRESH = "com.dshgo.app.widget.PERIODIC_REFRESH"

    /** 单次刷新超时兜底：进程还在但刷新协程卡死、或进程被回收后残留「正在刷新」文案时，把终态画出来。 */
    const val ACTION_WATCHDOG_REFRESH = "com.dshgo.app.widget.WATCHDOG_REFRESH"

    /** 后台兜底周期。系统可能按 Doze / 省电策略批处理延后。 */
    const val INTERVAL_MS = 60_000L

    private const val REQUEST_CODE = 0x57D5
    private const val WATCHDOG_REQUEST_CODE = 0x57D6

    /** 桌面上是否还有任意一个 Fnh Go 小组件（会话版或定时任务版）。 */
    fun hasAnyWidget(ctx: Context): Boolean = runCatching {
        val manager = AppWidgetManager.getInstance(ctx) ?: return@runCatching false
        val main = manager.getAppWidgetIds(ComponentName(ctx, DshWidgetProvider::class.java))
        if (main.isNotEmpty()) return@runCatching true
        val schedule = manager.getAppWidgetIds(ComponentName(ctx, ScheduleWidgetProvider::class.java))
        schedule.isNotEmpty()
    }.getOrDefault(false)

    /** 有小组件就（重新）登记周期闹钟；一个都没有就取消，不留空转唤醒。 */
    fun ensureScheduled(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            if (!hasAnyWidget(app)) {
                cancel(app, alarm)
                return
            }
            val intent = Intent(app, DshWidgetProvider::class.java).setAction(ACTION_PERIODIC_REFRESH)
            val pending = PendingIntent.getBroadcast(
                app,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // 单发而不是 setInexactRepeating：每拍在 onReceive 里重新挂下一发，
            // 并允许在 Doze 中唤醒（系统仍会按省电策略做速率限制）。
            alarm.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS,
                pending,
            )
        }
    }

    /**
     * 每次开始拉取时挂一发一次性看门狗闹钟（同时只能存在一发，新的覆盖旧的）。
     * 即使常驻服务被杀、刷新协程没机会走到 finally，系统也会在超时后唤醒进程执行
     * [WidgetRefresher.tick]：清掉僵死的在飞状态并重绘「超时」终态，不会永远卡在「检查中」。
     */
    fun armWatchdog(ctx: Context, delayMs: Long = WidgetRefreshPolicy.FLIGHT_TIMEOUT_MS + 1_000L) {
        val app = ctx.applicationContext
        runCatching {
            val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(app, DshWidgetProvider::class.java).setAction(ACTION_WATCHDOG_REFRESH)
            val pending = PendingIntent.getBroadcast(
                app,
                WATCHDOG_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // 不需要精确闹钟权限；前台亮屏时基本准点，深睡时由系统合并延后但不会丢。
            alarm.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pending,
            )
        }
    }

    fun cancelWatchdog(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(app, DshWidgetProvider::class.java).setAction(ACTION_WATCHDOG_REFRESH)
            val existing = PendingIntent.getBroadcast(
                app,
                WATCHDOG_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            ) ?: return
            alarm.cancel(existing)
            existing.cancel()
        }
    }

    private fun cancel(app: Context, alarm: AlarmManager) {
        val intent = Intent(app, DshWidgetProvider::class.java).setAction(ACTION_PERIODIC_REFRESH)
        val existing = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        alarm.cancel(existing)
        existing.cancel()
    }
}
