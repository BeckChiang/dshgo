package com.dshgo.app.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.dshgo.app.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 应用内下载新版 APK。
 *
 * ## 为什么不交给浏览器
 *
 * 跳浏览器下载之后，用户要在浏览器的下载列表里找到那个 apk、点开、确认安装 ——
 * 中间隔着一个我们看不见的界面，出问题也没法提示。放在应用内则：
 * 有进度、能取消、失败能说清原因、下完直接进安装器。
 *
 * ## 为什么落到 cacheDir 而不是 filesDir
 *
 * APK 有几个 MB，属于「用完就不需要」的东西。放 cache 目录，系统空间紧张时
 * 可以自己回收，我们也少一件要清理的事。
 *
 * ## 为什么下完要校验大小
 *
 * 下载中断时 OkHttp 会抛异常 ✓，但**代理返回一个截断的 200** 不会 ——
 * 那种情况下装的是个坏包，而报错要到安装器里才出现，用户根本不知道是哪一步坏的。
 * 有 Content-Length 就比一下，几行代码换掉一类很难查的问题。
 */
object ApkDownloader {

    private const val DIR = "update"
    private const val NAME = "dshgo-update.apk"

    /** 下载超时给得比别处长：几个 MB 在慢网上确实要时间。 */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 连接超时给得**短**：两个源是「都试一遍」，先试的那个连不上时
            // 不该让用户干等 15 秒才看到回退。连接本身要么几秒内成，要么就是不通。
            // 读取超时给得长 —— 慢网下载几个 MB 确实要时间，那是另一回事。
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** 下载进度。`total <= 0` 表示服务端没给 Content-Length，只能显示已下载量。 */
    data class Progress(val bytes: Long, val total: Long) {
        val percent: Int? get() = if (total > 0) ((bytes * 100) / total).toInt() else null
    }

    fun targetFile(ctx: Context): File =
        File(File(ctx.cacheDir, DIR).apply { mkdirs() }, NAME)

    /** 已经下好且非空的包（上次下完没装就退出了，可以复用）。 */
    fun existing(ctx: Context): File? =
        targetFile(ctx).takeIf { it.exists() && it.length() > 0 }

    fun clear(ctx: Context) {
        runCatching { targetFile(ctx).delete() }
        runCatching { sysTarget(ctx).delete() }
        runCatching { File(targetFile(ctx).parentFile, "${targetFile(ctx).name}.part").delete() }
    }

    /**
     * 安装前校验：包名必须是本应用，且 versionCode 必须比当前版本高。
     *
     * 旧缓存 APK 的 versionCode 一样或不大于当前版本时，安装器会直接失败，
     * 或者装回一个旧版本；这里先把它挡掉并给出可读原因。
     * 返回 null 表示校验通过。
     */
    fun validationError(ctx: Context, apk: File, currentVersionCode: Int = BuildConfig.VERSION_CODE): String? {
        if (!apk.exists() || apk.length() <= 0L) return "安装包不存在或为空"
        val info = runCatching {
            ctx.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        }.getOrNull() ?: return "下载的安装包无法解析"
        if (info.packageName != ctx.packageName) return "安装包不是本应用"
        val code = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        }.getOrDefault(0L)
        if (code <= currentVersionCode.toLong()) {
            return "安装包版本不比当前版本新（${code} ≤ $currentVersionCode）"
        }
        return null
    }

    /**
     * 下载。**在调用方的协程里跑**，通过 [onProgress] 回报进度。
     *
     * 完成后返回文件；失败抛异常（调用方负责翻译成人话）。
     */
    suspend fun download(
        ctx: Context,
        url: String,
        onProgress: (Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val out = targetFile(ctx)
        val part = File(out.parentFile, "${out.name}.part")
        // 先删旧的：上次下到一半的文件还在的话，看起来"已经有了"，实际是坏的
        runCatching { out.delete() }
        runCatching { part.delete() }

        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        resp.use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val body = r.body ?: error("响应没有内容")
            val total = body.contentLength()

            body.byteStream().use { input ->
                part.outputStream().use { sink ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    onProgress(Progress(0, total))
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        // ★ 收够 Content-Length 就停，**不要**等对端关连接。
                        //
                        // 实测踩过：GitHub 的 release 资源走 CDN，响应头带 Content-Length
                        // 但连接不会立刻关 —— 原来的写法只认 EOF（read 返回 -1），
                        // 于是字节早就收完了、进度停在 100%，却一直阻塞到 60 秒读超时才结束。
                        // 用户看到的就是"卡在下载中不动"。
                        if (total > 0 && done >= total) break

                        val n = input.read(buf)
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        done += n
                        onProgress(Progress(done, total))
                    }
                    sink.flush()
                }
            }

            // 服务端给了长度就核对 —— 代理截断的 200 只有这里能发现
            if (total > 0 && part.length() != total) {
                runCatching { part.delete() }
                error("下载不完整（$total 字节只拿到 ${part.length()}）")
            }
            if (!part.renameTo(out)) {
                part.copyTo(out, overwrite = true)
                runCatching { part.delete() }
            }
        }
        out
    }

    // ── 系统下载器（DownloadManager）────────────────────────────────────────────
    //
    // 为什么要交给系统：App 自己的 OkHttp 请求走的是**本进程**的网络栈。
    // 这个 App 是内嵌 Tailscale 的「允许应用」，DNS 会被指到隧道内的 100.100.100.100 ——
    // 隧道抖动时解析 GitHub 就会长时间没响应，界面表现为「一直在下载、0 字节」。
    // 系统下载器不在这个名单里，走手机默认网络（用户开的代理 / VPN 也照常生效），
    // 还自带断点续传与通知栏进度，比我们守着一条连接稳。

    private const val SYS_DIR = "update"

    /** 外部文件目录里的落点 —— DownloadManager 只接受自己能写的路径。 */
    private fun sysTarget(ctx: Context): File =
        File(File(ctx.getExternalFilesDir(null), SYS_DIR).apply { mkdirs() }, NAME)

    /**
     * 交给系统下载，返回任务 id；拿不到 DownloadManager 时返回 null（调用方回退到自带实现）。
     */
    fun enqueueSystem(ctx: Context, url: String): Long? {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return null
        val dest = sysTarget(ctx)
        runCatching { dest.delete() }
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle("Fnh Go 更新包")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationUri(Uri.fromFile(dest))
        return runCatching { dm.enqueue(req) }.getOrNull()
    }

    /** 取消系统下载任务，并清掉它可能已经写了一半的文件。 */
    fun cancelSystem(ctx: Context, id: Long) {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (dm != null) runCatching { dm.remove(id) }
        runCatching { sysTarget(ctx).delete() }
    }

    /**
     * 等系统下载结束，成功后把文件挪到 [targetFile] 供安装器使用。
     */
    suspend fun awaitSystem(
        ctx: Context,
        id: Long,
        onProgress: (Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: error("系统没有下载服务")
        val query = DownloadManager.Query().setFilterById(id)
        val deadline = System.currentTimeMillis() + 20 * 60 * 1000
        while (true) {
            dm.query(query)?.use { c ->
                if (!c.moveToFirst()) error("系统下载任务不见了")
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                onProgress(Progress(done.coerceAtLeast(0), total.coerceAtLeast(0)))
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val src = sysTarget(ctx)
                        if (!src.exists() || src.length() <= 0) error("系统下载完成但没有文件")
                        // 直接返回外部文件：FileProvider 已声明 external-files-path，
                        // 安装器可以直接读，不用再整包复制一遍。
                        if (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                            DownloadManager.STATUS_SUCCESSFUL
                        ) {
                            val expected = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            if (expected > 0 && src.length() != expected) {
                                error("系统下载不完整（$expected 字节只拿到 ${src.length()}）")
                            }
                        }
                        return@withContext src
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        error("系统下载失败（reason $reason）")
                    }
                }
            } ?: error("查不到下载进度")
            if (System.currentTimeMillis() > deadline) error("系统下载超时")
            delay(400)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }
}
