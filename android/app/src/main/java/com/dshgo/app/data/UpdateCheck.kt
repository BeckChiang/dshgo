package com.dshgo.app.data

import android.content.Context
import com.dshgo.app.Prefs
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 检查有没有新版本。
 *
 * **多源。** 版本清单优先读仓库里的 `version.json`（jsDelivr 分支镜像、raw GitHub、
 * Release 固定资产三个入口），再并行参考 jsDelivr 标签元数据、npm 镜像与 GitHub
 * Release API，最后取**真正最新**的那个版本。各源并行请求、总预算 12 秒，某个源挂了
 * 不会把整个检查拖住。APK 统一下载 GitHub 固定资产 `FnhGo-latest.apk`。
 *
 * 三条原则：
 *
 * 1. **失败一律静默。** 检查更新不是主功能，网络不通（国内直连 GitHub 时常不通）
 *    不该在界面上留下任何痕迹 —— 更不该弹错误。查不到就是「不知道」，
 *    不是「出错了」。
 * 2. **不能拖慢启动。** 走后台线程 + 短超时，App 不等它。
 * 3. **自动检查有节流。** 一天一次就够 —— 每启动一次都打一次 GitHub 接口，
 *    既没必要也容易触发限流（未认证的 GitHub API 每小时 60 次）。
 */
object UpdateCheck {

    /**
     * 下载地址：GitHub Releases 的最新资产。
     *
     * 资产名固定为 `FnhGo-latest.apk`，每次发版覆盖同一个名字 —— 于是这条链接
     * 永远指向「最新安装包」，不需要改代码，也不需要再维护 jsDelivr 的 dist 分支。
     */
    const val APK_URL = "https://github.com/BeckChiang/dshgo/releases/latest/download/FnhGo-latest.apk"

    /**
     * 人看的更新页：浏览器打开就是「最新 Release 页面」。
     *
     * 为什么留它：查版本要打 GitHub API，国内经常连不上；下载资产要打
     * release-assets，也可能被挡。两条都断的时候，至少还能让用户自己
     * 用浏览器去页面点一下 —— 这是唯一不依赖 App 内网络路径的兜底。
     */
    const val RELEASES_PAGE = "https://github.com/BeckChiang/dshgo/releases/latest"

    /**
     * jsDelivr 的**包元数据接口** —— 返回仓库的全部 tag。
     *
     * ★ 这是整个更新检查里最关键的一条。踩过的坑，按时间顺序：
     *
     * 1. `@dist/version.json`（分支）—— 分支缓存能卡死三个版本：
     *    GitHub 上已经是 4.0.0，jsDelivr 还咬着 3.7.0，**连 purge 报 finished 都不动**。
     * 2. `@latest/version.json` —— 以为 @latest 服务端解析就新鲜，实测**同样被缓存**
     *    （purge 后仍是 4.0.0）。
     * 3. **具体 tag 永远新鲜** ✓ —— 但知道 tag 名字需要一个新鲜的指针。
     *
     * 这个元数据接口就是那个指针：它是 API 不是静态文件，所以**不经过文件缓存**。
     * 拿到 tag 列表 → 取最新的 `dist-v<版本>` → 从那个**不可变 tag** 读清单和 APK。
     * 全程 jsDelivr，国内可达。
     */
    private const val JSDELIVR_META =
        "https://data.jsdelivr.com/v1/packages/gh/BeckChiang/dshgo"

    /** 镜像 tag 的命名：`dist-v<版本>`。见 tools/publish-dist.sh。 */
    private const val TAG_PREFIX = "dist-v"

    private fun cdnApk(version: String) =
        "https://cdn.jsdelivr.net/gh/BeckChiang/dshgo@$TAG_PREFIX$version/fnh-go.apk"

    private const val LATEST_API =
        "https://api.github.com/repos/BeckChiang/dshgo/releases/latest"

    /**
     * 真正的版本清单：仓库根目录的 `version.json`，每次发版跟着提交一起更新。
     *
     * jsDelivr 的 tag 元数据与 npm 镜像都出现过长时间滞后（页面还停在旧版本），
     * 于是手机明明装了旧版却显示「已是最新」。清单直接从发布分支/Release 读取，
     * 发版时再主动 purge jsDelivr 的这条 URL，最新版本就不再受第三方索引延迟影响。
     */
    private const val MANIFEST_CDN =
        "https://cdn.jsdelivr.net/gh/BeckChiang/dshgo@fnh-go/version.json"
    private const val MANIFEST_RAW =
        "https://raw.githubusercontent.com/BeckChiang/dshgo/fnh-go/version.json"
    private const val MANIFEST_RELEASE =
        "https://github.com/BeckChiang/dshgo/releases/latest/download/version.json"

    /**
     * npmmirror（阿里托管的 npm 国内镜像）上的包元数据。
     *
     * 为什么需要第三个源：jsDelivr 对**分支**的缓存能拖到 12 小时，连 purge 都
     * 时好时坏（实测：GitHub 上已经是 3.8.0，jsDelivr 还咬着 3.7.0，加查询参数
     * 也绕不过）。而 npm 是**按版本不可变**的，registry 返回的永远是最新元数据 ——
     * 国内可达性又好。所以它是最可靠的那个源。
     *
     * App 版本信息放在 package.json 的 `dshgo.appVersion`，registry 会原样返回。
     */
    // 包名带 scope：npm 的防抢注保护不允许 `dshgo`（与已有的 `dsh-go` 太像）。
    // scoped 包在 registry 的 HTTP 路径里 @ 和 / 都要转义。
    private const val NPMMIRROR_API =
        "https://registry.npmmirror.com/@xiazhi88%2Fdshgo/latest"

    /** 自动检查的间隔：一天。 */
    private const val AUTO_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** 一次检查的结果。 */
    data class Result(
        /** 远端版本号，如 `3.6.5`；拿不到时为 null。 */
        val latest: String?,
        /** 是否比当前安装的版本新。 */
        val newer: Boolean,
        /** 优先用的下载地址（镜像），拿不到清单时退回官方。 */
        val apkUrl: String = APK_URL,
    ) {
        val unknown: Boolean get() = latest == null
    }

    /**
     * 查一次。永不抛异常 —— 拿不到就返回 [Result] 里 latest = null。
     *
     * @param force 忽略节流，立刻查（用户手动点「检查更新」时用）。
     */
    fun check(ctx: Context, currentVersion: String, force: Boolean = false): Result {
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        if (!force) {
            val last = prefs.lastUpdateCheckAt()
            if (now - last < AUTO_INTERVAL_MS) {
                // 节流期内：直接回报上次已知的结果，不再打网络
                val cached = prefs.lastKnownLatest()
                return Result(cached, cached != null && isNewer(cached, currentVersion))
            }
        }

        // 所有源**并行**问一遍，取最大的那个版本号。慢源或失效源不会挡住其它源；
        // 任何一个源返回的版本号都必须经过版本解析与 isNewer 比较，不能直接信字符串。
        val tasks = listOf<Callable<Pair<String, String>?>>(
            Callable { runCatching { fetchManifest(MANIFEST_CDN) }.getOrNull() },
            Callable { runCatching { fetchManifest(MANIFEST_RAW, bust = true) }.getOrNull() },
            Callable { runCatching { fetchManifest(MANIFEST_RELEASE) }.getOrNull() },
            Callable {
                runCatching { fetchLatestTag() }.getOrNull()?.let(::tagToVersion)
                    ?.let { it to cdnApk(it) }
            },
            Callable { runCatching { fetchFromJsDelivrTags() }.getOrNull() },
            Callable { runCatching { fetchFromNpmMirror() }.getOrNull() },
        )
        val candidates = mutableListOf<Pair<String, String>>()
        val pool = Executors.newFixedThreadPool(tasks.size) { runnable ->
            Thread(runnable, "update-check").apply { isDaemon = true }
        }
        try {
            pool.invokeAll(tasks, 12, TimeUnit.SECONDS).forEach { future ->
                val hit = runCatching { if (future.isCancelled) null else future.get() }.getOrNull()
                if (hit != null) candidates += hit
            }
        } finally {
            pool.shutdownNow()
        }
        val latest = pickLatest(candidates)?.first
        // ★ 版本号可以来自任何源，但下载地址统一走 releases/latest 的固定资产。
        val apkUrl = APK_URL

        if (latest != null) {
            prefs.setLastUpdateCheckAt(now)
            prefs.setLastKnownLatest(latest)
        }
        // 所有源都没查到时返回「不知道」(latest = null)，不拿旧缓存冒充最新：
        // 手动检查会显示「检查失败」，自动检查保持静默并在下次启动时重试。
        return Result(
            latest = latest,
            newer = latest != null && isNewer(latest, currentVersion),
            apkUrl = apkUrl,
        )
    }

    /**
     * 从发布清单 `version.json` 读取版本号。清单版本号是版本的事实来源；
     * 下载地址仍统一用 [APK_URL]，不信任清单里可能过期的旧镜像地址。
     */
    private fun fetchManifest(url: String, bust: Boolean = false): Pair<String, String>? {
        val full = if (bust) "$url?t=${System.currentTimeMillis()}" else url
        val req = Request.Builder()
            .url(full)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val v = manifestVersion(resp.body?.string().orEmpty()) ?: return null
            return v to APK_URL
        }
    }

    /** 从 `version.json` 文本里解析版本号（纯字符串解析，方便 JVM 单测）。 */
    internal fun manifestVersion(body: String): String? {
        val m = Regex(""""version"\s*:\s*"([^"]+)"""").find(body) ?: return null
        return tagToVersion(m.groupValues[1])
    }

    /** 各源候选里取真正最新的版本；平手保留先出现的清单源。 */
    internal fun pickLatest(candidates: List<Pair<String, String>>): Pair<String, String>? =
        candidates.reduceOrNull { a, b -> if (isNewer(b.first, a.first)) b else a }


    /**
     * 从 jsDelivr 的 tag 列表拿最新版本。返回 (版本号, APK 地址)。
     *
     * 取列表里**版本号最大的** `dist-v*`，而不是"第一个" —— 接口返回的顺序
     * 不该被我们依赖，版本号大小才是唯一可靠的依据。
     */
    private fun fetchFromJsDelivrTags(): Pair<String, String>? {
        val req = Request.Builder().url(JSDELIVR_META).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("versions")
                ?: return null
            var best: String? = null
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("version").orEmpty()
                // 三种写法都要认：
                //  - `dist-v<版本>`：早期的镜像分支（保留兼容）
                //  - `v<版本>`：gh release 直接打的 tag
                //  - `<版本>`：jsDelivr 的 tags 列表会把前导 v 去掉，实测返回的就是 `4.5.0-beck.32`
                val v = tagToVersion(name.removePrefix(TAG_PREFIX)) ?: continue
                if (best == null || isNewer(v, best)) best = v
            }
            val v = best ?: return null
            return v to cdnApk(v)
        }
    }

    /**
     * 从 npmmirror 拿 App 版本。返回 (版本号, APK 地址)。
     *
     * 未发布到 npm 之前这个源会 404 —— 那属于"这个源还没有"，不是错误，
     * 直接返回 null 让其他源顶上。
     */
    private fun fetchFromNpmMirror(): Pair<String, String>? {
        val req = Request.Builder()
            .url(NPMMIRROR_API)
            .header("Accept", "application/json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val o = JSONObject(resp.body?.string().orEmpty())
            val meta = o.optJSONObject("dshgo") ?: return null
            val v = tagToVersion(meta.optString("appVersion")) ?: return null
            val apk = meta.optString("appApk").ifEmpty { APK_URL }
            return v to apk
        }
    }

    private fun fetchLatestTag(): String {
        val req = Request.Builder()
            .url(LATEST_API)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            return JSONObject(body).optString("tag_name")
        }
    }

    /**
     * `v4.5.0-beck.32` → `4.5.0-beck.32`；`app-v3.6.5` → `3.6.5`。
     *
     * ★ 必须保留 `-beck.N` 这一段。之前的正则是 `v?(\d+(?:\.\d+)+)`，
     * 它会在第一个 `-` 处停下，把 `v4.5.0-beck.32` 切成 `4.5.0`；
     * 于是拿 `4.5.0` 和本机的 `4.5.0-beck.31` 比，被判定成「不更新」——
     * 这就是「检查不到更新」的真正原因，跟网络无关。
     */
    internal fun tagToVersion(tag: String): String? {
        val t = tag.trim()
        // 1) 发版形状：新的 v4.5.1-beck（beck 前面的数字记版本），
        //    以及历史标签 v4.5.0-beck.32 —— 后缀是版本的一部分，必须留着。
        Regex("""(?:^|[-_])v?(\d+(?:\.\d+)+)-beck(?:\.(\d+))?$""").find(t)?.let {
            val seq = it.groupValues[2]
            return if (seq.isEmpty()) "${it.groupValues[1]}-beck"
            else "${it.groupValues[1]}-beck.$seq"
        }
        // 2) 老形状：版本号出现在任意位置（release-1.2.3-final）。
        Regex("""(\d+(?:\.\d+)+)""").find(t)?.let { return it.groupValues[1] }
        return null
    }

    /**
     * a 是否比 b 新。比较数字段，`-rc` 之类的后缀一律忽略。
     *
     * 有意做得简单：这个 App 的版本号就是 x.y.z，把它当字符串比会得出
     * 「3.10 < 3.9」这种荒谬结果，所以必须逐段转数字。
     */
    internal fun isNewer(a: String, b: String): Boolean {
        fun parts(v: String) = v.split('.', '-', '+')
            .mapNotNull { it.toIntOrNull() }
        val x = parts(a); val y = parts(b)
        // 任一边解析不出数字就判「不更新」。宁可漏报也不能误报 ——
        // 凭一段解析不了的字符串去提示用户升级，比不提示更糟。
        if (x.isEmpty() || y.isEmpty()) return false
        for (i in 0 until maxOf(x.size, y.size)) {
            val l = x.getOrElse(i) { 0 }
            val r = y.getOrElse(i) { 0 }
            if (l != r) return l > r
        }
        return false
    }
}
