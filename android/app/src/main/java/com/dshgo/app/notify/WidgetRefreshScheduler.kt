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
 * 卡片只能停在旧数据上。这里用 AlarmManager 注册一个不精确的周期唤醒：
 * 闹钟由系统托管，进程被杀也会在到点时把 App 拉起来执行一次
 * [DshWidgetProvider] 的周期刷新广播。
 *
 * 注意：
 * - 只承诺「兜底刷新」。前台服务还活着时它自己的 15s/60s 节拍仍是主力，
 *   这个闹钟每分钟那一发会被 [WidgetRefresher.refresh] 的节流自然合并；
 * - 用 setInexactRepeating，不需要 SCHEDULE_EXACT_ALARM 特殊权限，系统可做省电批处理，
 *   息屏/深度 Doze 下可能延后，亮屏或退出 Doze 后补上；
 * - 用户手动「强行停止」App 后系统会清掉该应用的闹钟，这是 Android 规则，需等下次打开 App 重新登记。
 */
object WidgetRefreshScheduler {

    /** DshWidgetProvider 收到的周期刷新广播（显式组件 Intent，不暴露给外部）。 */
    const val ACTION_PERIODIC_REFRESH = "com.dshgo.app.widget.PERIODIC_REFRESH"

    /** 后台兜底周期。系统可能按 Doze / 省电策略批处理延后。 */
    const val INTERVAL_MS = 60_000L

    private const val REQUEST_CODE = 0x57D5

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
            // 非精确重复：首拍在 60s 后，之后系统按间隔唤醒并允许批处理。
            alarm.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS,
                INTERVAL_MS,
                pending,
            )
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
