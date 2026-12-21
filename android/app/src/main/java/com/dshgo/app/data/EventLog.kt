package com.dshgo.app.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 环形事件流水。
 *
 * 为什么需要它：手机端的 native 崩溃（libtailscale 里 Go 的 SIGSEGV）不会走
 * [com.dshgo.app.CrashLog]，栈也未必拿得到；但「崩之前走到了哪一步」几乎总能
 * 从事件流水里看出来。比如连续三条
 *
 *     tunnel.start → vpn.prepare.ok → vpn.service.create → engine.start.fail
 *
 * 就能确认崩在引擎启动，而不是前台服务或授权。
 *
 * 设计约束：
 * - 只追加、只保留最近 [KEEP_LINES] 行；
 * - 写入不再在调用线程（主线程）上做文件 IO：统一投递到单线程后台执行器串行落盘，
 *   调用方只留 Log.i，避免一次网络/刷新路径上几十条事件把 UI 卡住；
 * - tail 通过同一个执行器排队，保证读到此前已投递的写入；clear 同样串行；
 * - 任何异常都吞掉并转 Log —— 诊断代码本身绝不能成为新的崩溃源。
 */
object EventLog {

    private const val TAG = "DshEvent"
    private const val FILE_NAME = "events.log"
    private const val KEEP_LINES = 200
    private const val MAX_BYTES = 64 * 1024
    /** 每追加这么多行整理一次：文件严格小于 64KB，行数也不会越滚越多。 */
    private const val REWRITE_AT = 64
    /** 单条消息上限，避免把一整段异常栈或响应体写成一条巨行。 */
    private const val MAX_MSG = 600

    @Volatile
    private var lock = Any()
    @Volatile
    private var pending = 0

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dsh-event-log").apply { isDaemon = true }
    }

    private fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)

    private fun enqueue(block: () -> Unit) {
        runCatching { writer.execute { runCatching(block) } }
    }

    /** 记一条事件。tag 用点分层级，例如 `tunnel`、`vpn`、`engine`、`net`。 */
    @JvmStatic
    fun event(ctx: Context, tag: String, msg: String) {
        val line = "${ts()} | $tag | ${msg.take(MAX_MSG)}"
        runCatching { Log.i(TAG, line) }
        val app = ctx.applicationContext ?: ctx
        enqueue {
            synchronized(lock) {
                val f = file(app)
                f.appendText(line + "\n")
                pending++
                if (pending >= REWRITE_AT || f.length() > MAX_BYTES) {
                    trim(f)
                    pending = 0
                }
            }
        }
    }

    /** 只刷日志、不需要 Context 的便捷入口（Context 由调用方自带时用上面的）。 */
    fun raw(ctx: Context, line: String) = event(ctx, "raw", line)

    private fun trim(f: File) {
        val lines = f.readLines().takeLast(KEEP_LINES)
        f.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    /** 最近若干行，给「分享日志」用。等此前排队的写入落完再读（最多等 1 秒）。 */
    fun tail(ctx: Context, n: Int = KEEP_LINES): String = runCatching {
        val app = ctx.applicationContext ?: ctx
        writer.submit(Callable {
            synchronized(lock) {
                val f = file(app)
                if (!f.exists()) "" else f.readLines().takeLast(n).joinToString("\n")
            }
        }).get(1, TimeUnit.SECONDS)
    }.getOrElse {
        // 执行器异常/超时才退回直接读：诊断功能不能因为日志管道自身故障而变空。
        runCatching {
            val f = file(ctx)
            if (!f.exists()) "" else f.readLines().takeLast(n).joinToString("\n")
        }.getOrDefault("")
    }

    fun clear(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        enqueue {
            synchronized(lock) {
                file(app).delete()
                pending = 0
            }
        }
    }

    private fun ts(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
}
