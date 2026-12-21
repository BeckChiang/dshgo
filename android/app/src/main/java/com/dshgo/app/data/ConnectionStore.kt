package com.dshgo.app.data

import android.content.Context
import com.dshgo.app.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一条 DSH 连接。
 *
 * ## 为什么需要 id 而不是直接拿 url 当主键
 *
 * 两个原因：
 * 1. **同一个 DSH 可能有好几个地址**（家里局域网一个、出门 Tailscale 一个）。
 *    按 URL 当主键的话，那就是两条连接，用户得自己记住哪个是哪个。
 * 2. 重命名、换地址时，按 URL 找条目会在改地址那一刻找不到自己。
 *
 * id 一旦生成就不再变 —— 改名字、改地址都只是改字段。
 */
data class Connection(
    /** 稳定标识，创建后不变。 */
    val id: String,
    /** 用户起的名字；空则界面按地址自动生成一个。 */
    val name: String,
    /** 入口地址，如 `http://192.168.0.91:3081`。 */
    val url: String,
    /** 上次连上的时间（毫秒），0 = 没连过。用于排序与「最近用过」提示。 */
    val lastUsedAt: Long = 0L,
    /**
     * 这台电脑的稳定标识（插件上报）。
     *
     * ★ 必须存下来，不能只在探测成功时用：出门在外时局域网那条根本探不到，
     * 只有 Tailscale 那条能拿到 id —— 不存的话，「同一条电脑的两条地址」
     * 在出门时永远合并不了，用户看到的是两台机器。
     */
    val deviceId: String = "",
    /**
     * 用户设置的通道角色：`lan`（局域网）或 `tunnel`（隧道/Tailscale）。
     *
     * 空串是老数据：按地址推断。显式记下角色后，MagicDNS 之类的非 100.x
     * 隧道地址不会被误当成局域网地址，切网时也不会被电脑上报的 LAN 地址覆盖。
     */
    val kind: String = "",
)

const val KIND_LAN = "lan"
const val KIND_TUNNEL = "tunnel"

/** 仅按地址推断通道角色；识别不了返回空串，绝不硬猜。 */
fun inferChannelKind(url: String): String = when {
    AutoRoute.isTailscaleUrl(url) -> KIND_TUNNEL
    AutoRoute.isLanUrl(url) -> KIND_LAN
    else -> ""
}

/** 优先用用户保存的角色；老数据没有 kind 时才按地址推断。 */
fun Connection.channelRole(): String = when (kind) {
    KIND_LAN, KIND_TUNNEL -> kind
    else -> inferChannelKind(url)
}

/**
 * 连接列表的存取。
 *
 * 存成一段 JSON 放在 SharedPreferences 里 —— 条目数量是个位数，
 * 为它引一个数据库不值得。
 *
 * ## 升级路径
 *
 * 老版本只存一个 `entry_url`，外加一份 `known_urls`（多地址自动选路用的）。
 * 这里**首次读取时把它们迁成连接列表**，用户升级后地址一个都不会丢：
 * 当前地址是「主连接」，其余已知地址各成一条，名字留空由界面生成。
 */
object ConnectionStore {

    private const val KEY_LIST = "connections_v1"
    private const val KEY_ACTIVE = "active_connection_id"

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /**
     * 全部连接，最近用过的在前。
     *
     * ★ 每次读取都会跟 `entry_url` **对一次账** —— 不在列表里就补进去。
     *
     * 原来的做法是"只迁移一次"（一个 migrated 标志），那是错的：
     * 迁移跑的那天列表恰好是空的，这个状态就被永久固化了 ——
     * 后来手敲地址连上的机器**再也不会进列表**，回到首页看到的是「还没有连接」。
     * 实测才发现：代码看着对，跑一遍才暴露。
     *
     * 对账是幂等的、几乎不花钱，换来的是这种状态不会再卡死。
     */
    fun all(ctx: Context): List<Connection> {
        reconcileEntryUrl(ctx)
        val raw = sp(ctx).getString(KEY_LIST, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = ArrayList<Connection>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (url.isEmpty()) continue
            out.add(
                Connection(
                    id = o.optString("id").ifEmpty { deriveId(url) },
                    name = o.optString("name"),
                    url = url,
                    lastUsedAt = o.optLong("lastUsedAt", 0L),
                    deviceId = o.optString("deviceId"),
                    kind = o.optString("kind"),
                ),
            )
        }
        return out.sortedByDescending { it.lastUsedAt }
    }

    /** 当前选中的连接；列表为空时返回 null。 */
    fun active(ctx: Context): Connection? {
        val list = all(ctx)
        if (list.isEmpty()) return null
        val id = sp(ctx).getString(KEY_ACTIVE, null)
        return list.firstOrNull { it.id == id } ?: list.first()
    }

    fun activeId(ctx: Context): String? = active(ctx)?.id

    // ------------------------------------------------------------------
    // 写
    // ------------------------------------------------------------------

    fun setActive(ctx: Context, id: String) {
        sp(ctx).edit().putString(KEY_ACTIVE, id).commit()
    }

    /**
     * 新增或更新一条。按 [Connection.id] 匹配。
     *
     * 返回落库后的条目 —— 新建时 id 由这里生成，调用方要拿它去切过去。
     */
    fun upsert(ctx: Context, conn: Connection): Connection {
        val list = all(ctx).toMutableList()
        val stored = if (conn.id.isNotEmpty()) conn else conn.copy(id = newId())
        val idx = list.indexOfFirst { it.id == stored.id }
        if (idx >= 0) list[idx] = stored else list.add(stored)
        persist(ctx, list)
        return stored
    }

    /**
     * 电脑换了网络（局域网 IP 变了）时，**原地更新地址**，不新增一台设备。
     *
     * 判据是插件自报的 `addrs`：同一个 deviceId 现在报的局域网地址变了，
     * 就把那条连接指向新地址。找不到对应通道（比如换了 Wi-Fi 但另一条是 Tailscale）
     * 就不动 —— 宁可让用户手动改，也不要把一条能用的连接改坏。
     *
     * 返回更新了几条，调用方据此提示一句。
     */
    fun reconcileDevices(ctx: Context, statuses: Map<String, ConnectionProbe.Status>): Int {
        val list = all(ctx).toMutableList()
        val taken = list.map { it.url }.toHashSet()
        var changed = 0
        for (i in list.indices) {
            val conn = list[i]
            val st = statuses[conn.url] ?: continue
            if (st.deviceId.isBlank()) continue
            // 只同步由系统维护的局域网地址。隧道是用户设置的入口（可能是域名），
            // 绝不因切网/电脑上报而改写；旧数据里缺 kind 的地址按地址推断。
            if (conn.channelRole() != KIND_LAN) continue
            val reported = st.lanUrls.firstOrNull { it.startsWith("http") } ?: continue
            val normalized = reported.trimEnd('/')
            if (normalized == conn.url) continue
            // 新地址已经属于另一条连接：那是「换过来」而不是「原地漂移」，别合并错了
            if (normalized in taken) continue
            taken.remove(conn.url)
            taken.add(normalized)
            list[i] = conn.copy(url = normalized, kind = KIND_LAN)
            changed++
        }
        if (changed > 0) persist(ctx, list)
        return changed
    }

    /**
     * 按**设备**对齐地址：只要同一台电脑的任意一条通道探通了，就用它上报的
     * `addrs` 去修正其它通道。
     *
     * 为什么不能只按 URL 对：[reconcileDevices] 要求「这条 URL 自己探通了」，
     * 而电脑换网段之后那条局域网地址**必然探不通** —— 于是它永远停着旧地址，
     * 用户在 dsh 里切回局域网、回到列表，看到的还是上一次的地址。
     * Tailscale 那条只要通，就能把电脑现在的局域网地址带回来。
     *
     * 返回改动了几条连接。
     */
    /**
     * 用**电脑自己上报的** `addrs` 对齐同一台设备的两条地址。
     *
     * 不需要探测状态：谁拿到了 `/info` 的响应谁来调（主界面探测、小组件自己的刷新都行）。
     * 这是「小组件在局域网地址过期、隧道也没起时」还能自己把地址救回来的关键 ——
     * 以前只有 App 打开过一次（`reconcileDevices` 跑过）地址才会更新。
     *
     * @return 改动了几条连接
     */
    /**
     * 采纳一次「主动发现」（UDP 应答或 TCP 扫描）到的电脑。
     *
     * 与 [applyReported] 的区别：后者只更新**已经存在**的同 deviceId 记录；
     * 这里还要：
     * - 认领历史遗留的无 deviceId 行（地址与上报的 LAN/Tail/来源地址完全相同）；
     * - 补齐同一台电脑缺失的另一条通道（扫一次就把 LAN + Tailscale 一起加齐）；
     * - 从没见过的电脑直接新建一条（发现即可用，不用用户手敲）；
     * - 返回按当前网络优先挑出的那条连接（Wi‑Fi 优先 LAN，蜂窝优先 Tailscale），
     *   供自动连接直接探测。
     */
    fun adoptDiscovered(
        ctx: Context,
        deviceId: String,
        deviceName: String,
        lanUrls: List<String>,
        tailUrls: List<String>,
        sourceUrl: String = "",
    ): Connection? {
        val lan = LanUrls.pick(lanUrls)?.trimEnd('/')
        val tail = LanUrls.pick(tailUrls)?.trimEnd('/')
        val source = LanDiscovery.normalizeUrl(sourceUrl)
        if (lan == null && tail == null && source == null) return null
        val list = all(ctx).toMutableList()
        val taken = list.map { Prefs.normalize(it.url) }.toHashSet()
        var changed = false
        if (deviceId.isNotBlank()) {
            // 1) 认领无主历史行：地址精确等于这次上报的任意一条
            val reportedSet = setOfNotNull(lan, tail, source).toHashSet()
            for (i in list.indices) {
                val c = list[i]
                if (c.deviceId.isNotBlank()) continue
                if (Prefs.normalize(c.url) !in reportedSet) continue
                val role = c.channelRole().ifBlank {
                    when (Prefs.normalize(c.url)) {
                        lan -> KIND_LAN
                        tail -> KIND_TUNNEL
                        else -> ""
                    }
                }
                list[i] = c.copy(
                    deviceId = deviceId,
                    name = c.name.ifBlank { deviceName },
                    kind = role,
                )
                changed = true
            }
            // 2) 只原地对齐局域网行；隧道行保持用户设置不变，只在没名字时补名称。
            for (i in list.indices) {
                val c = list[i]
                if (c.deviceId != deviceId) continue
                var updated = c
                if (updated.name.isBlank() && deviceName.isNotBlank()) updated = updated.copy(name = deviceName)
                if (updated.channelRole() == KIND_LAN && lan != null) {
                    val old = Prefs.normalize(updated.url)
                    if (lan != old && lan !in taken) {
                        taken.remove(old)
                        taken.add(lan)
                        updated = updated.copy(url = lan, kind = KIND_LAN)
                    }
                }
                if (updated != c) {
                    list[i] = updated
                    changed = true
                }
            }
            // 3) 补齐缺失的通道：每台电脑最多两个入口（一个局域网 + 一个隧道）
            var ownedCount = list.count { it.deviceId == deviceId }
            fun hasChannel(role: String): Boolean =
                list.any { it.deviceId == deviceId && it.channelRole() == role }
            for ((role, url) in listOf(KIND_LAN to lan, KIND_TUNNEL to tail)) {
                if (url == null || ownedCount >= 2) continue
                if (url in taken || hasChannel(role)) continue
                list.add(
                    Connection(id = newId(), name = deviceName, url = url, deviceId = deviceId, kind = role),
                )
                ownedCount++
                taken.add(url)
                changed = true
            }
        } else if (source != null && source !in taken) {
            // 老版本插件没有 deviceId：至少把它记成一条能连的地址
            list.add(Connection(id = newId(), name = "", url = source, kind = inferChannelKind(source)))
            changed = true
        }
        if (changed) persist(ctx, list)

        val fresh = all(ctx)
        val owned = if (deviceId.isNotBlank()) fresh.filter { it.deviceId == deviceId } else emptyList()
        val pool = owned.ifEmpty { fresh.filter { source != null && Prefs.normalize(it.url) == source } }
        if (pool.isEmpty()) return null
        val onLan = AutoRoute.onWifi(ctx)
        return pool.firstOrNull { Prefs.normalize(it.url) == (if (onLan) lan else tail) }
            ?: pool.firstOrNull { onLan && it.channelRole() == KIND_LAN }
            ?: pool.firstOrNull { source != null && Prefs.normalize(it.url) == source }
            ?: pool.firstOrNull { it.url == lan || it.url == tail }
            ?: pool.first()
    }

    fun applyReported(
        ctx: Context,
        deviceId: String,
        lanUrls: List<String>,
        tailUrls: List<String>,
    ): Int {
        if (deviceId.isBlank()) return 0
        if (lanUrls.isEmpty() && tailUrls.isEmpty()) return 0
        val list = all(ctx).toMutableList()
        val taken = list.map { it.url }.toHashSet()
        var changed = 0
        for (i in list.indices) {
            val conn = list[i]
            val id = conn.deviceId.ifBlank { deviceId }
            if (id != deviceId) continue
            // 只修正系统维护的局域网地址。隧道（包括老数据的 100.x 和用户
            // 手填的域名隧道）一律保持原样：切网只该改变选用哪条，不该改设置。
            if (conn.channelRole() != KIND_LAN) continue
            // 挑一条真能连的：老版本 PC 插件会把 Clash TUN 的 198.18.0.1 混进
            // lan 列表，照第一条写就把这条连接改废了（只在 PC 内部有效）。
            // 一条都挑不出来时保持原地址不动 —— 宁可留着旧地址，也不要清空。
            val reported = LanUrls.pick(lanUrls) ?: continue
            val normalized = reported.trimEnd('/')
            if (normalized == conn.url) continue
            if (normalized in taken) continue
            taken.remove(conn.url)
            taken.add(normalized)
            list[i] = conn.copy(url = normalized, deviceId = deviceId, kind = KIND_LAN)
            changed++
        }
        if (changed > 0) persist(ctx, list)
        return changed
    }

    /**
     * 清掉「永远连不上」的地址。
     *
     * 老版本把虚拟网卡（Clash TUN 的 `198.18.0.1`、没拿到 DHCP 时的 `169.254.x`）
     * 当成局域网地址写进了列表，于是首页永远挂着一条点了没反应的死通道。
     * 这类地址在本机之外**根本不存在**，留着只会让人以为电脑有两条路。
     *
     * 只删「不可用」的那几条，且**列表只剩它一条时不动**——宁可留一条坏的，
     * 也不能把连接清空；当前连接被删时顺延到剩下里最前面（all() 已按最近用过排序）。
     */
    fun pruneUnusable(ctx: Context): Int {
        val list = all(ctx)
        if (list.size < 2) return 0
        val doomed = list.filter { !LanUrls.isUsable(hostOf(it.url)) }
        if (doomed.isEmpty() || doomed.size == list.size) return 0
        val doomedIds = doomed.map { it.id }.toHashSet()
        val keep = list.filter { it.id !in doomedIds }
        persist(ctx, keep)
        val prefs = Prefs(ctx)
        // 必须同时从 known_urls / entry_url 摘掉，否则 all() 对账会把它们复活。
        doomed.forEach { prefs.forgetUrl(it.url) }
        if (prefs.entryUrl() in doomed.map { it.url }) {
            prefs.setEntryUrl(keep.first().url)
        }
        if (sp(ctx).getString(KEY_ACTIVE, null) in doomedIds) {
            sp(ctx).edit().putString(KEY_ACTIVE, keep.first().id).commit()
        }
        return doomed.size
    }

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")

    fun reconcileByDevice(ctx: Context, statuses: Map<String, ConnectionProbe.Status>): Int {
        pruneUnusable(ctx)
        // deviceId → (lan 列表, tail 列表)：只收「本次确实探通了并且带了身份」的
        val seen = HashMap<String, Pair<List<String>, List<String>>>()
        statuses.values.forEach { st ->
            if (st.deviceId.isBlank()) return@forEach
            if (st.level == ConnectionProbe.Level.Offline) return@forEach
            if (st.lanUrls.isEmpty() && st.tailUrls.isEmpty()) return@forEach
            seen[st.deviceId] = st.lanUrls to st.tailUrls
        }
        var changed = 0
        seen.forEach { (id, pair) ->
            changed += applyReported(ctx, id, pair.first, pair.second)
        }
        return changed
    }

    /**
     * 把探测到的 `deviceId` 记进连接里。
     *
     * 出门时局域网那条探不到，只有 Tailscale 那条能拿到 id；不落盘的话，
     * 「同一台电脑的两条地址」在出门时永远并不到一起 —— 用户看到两台机器。
     * 这里**只在探到了才写**，探不到就保持原值，不会被一次失败抹掉身份。
     *
     * 返回写入了几条。
     */
    fun rememberDeviceIds(ctx: Context, statuses: Map<String, ConnectionProbe.Status>): Int {
        val list = all(ctx).toMutableList()
        var changed = 0
        for (i in list.indices) {
            val conn = list[i]
            val id = statuses[conn.url]?.deviceId.orEmpty()
            if (id.isBlank() || id == conn.deviceId) continue
            list[i] = conn.copy(deviceId = id)
            changed++
        }
        if (changed > 0) persist(ctx, list)
        return changed
    }

    /**
     * 记下「用过这条」。同时把它设成当前连接。
     *
     * lastUsedAt 是用来排序的 —— 最近连过的排前面，列表顺序才符合直觉。
     */
    fun markUsed(ctx: Context, id: String, at: Long = System.currentTimeMillis()) {
        val list = all(ctx).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        list[idx] = list[idx].copy(lastUsedAt = at)
        persist(ctx, list)
        setActive(ctx, id)
    }

    /**
     * 确保某个地址在列表里，并把它设为当前连接。返回那一条。
     *
     * ★ 为什么必须有这个：从设置页手敲地址连上时，只写了 entry_url ——
     * 而迁移只在首次读取跑一次（那时列表还是空的），于是**后连的地址永远不进列表**，
     * 回到首页看到的是「还没有连接」。这是实测才发现的：
     * 代码看着完全对，跑一遍才发现列表里没有刚连的那台。
     */
    /**
     * 地址被原地替换后，把指向旧地址的那条连接删掉。
     *
     * 不删就会出现「改完地址、列表里多出一台叫旧地址的设备」——旧记录带着自己的 id
     * 和（可能为空的）deviceId，归并键不同，永远并不回同一张卡。
     */
    fun forgetUrls(ctx: Context, staleUrls: Set<String>, keepIds: Set<String>): Int {
        if (staleUrls.isEmpty()) return 0
        val list = all(ctx)
        val doomed = list.filter { it.url in staleUrls && it.id !in keepIds }
        if (doomed.isEmpty()) return 0
        doomed.forEach { remove(ctx, it.id) }
        return doomed.size
    }

    fun ensure(ctx: Context, url: String): Connection? {
        if (url.isEmpty()) return null
        val list = all(ctx)
        val existing = list.firstOrNull { it.url == url }
        if (existing != null) {
            markUsed(ctx, existing.id)
            return existing
        }
        val created = upsert(ctx, Connection(id = "", name = "", url = url, kind = inferChannelKind(url)))
        setActive(ctx, created.id)
        return created
    }

    fun remove(ctx: Context, id: String) {
        val list = all(ctx).toMutableList()
        val removed = list.firstOrNull { it.id == id } ?: return
        list.removeAll { it.id == id }
        persist(ctx, list)
        val prefs = Prefs(ctx)
        val wasActive = sp(ctx).getString(KEY_ACTIVE, null) == id
        val next = list.firstOrNull()
        if (wasActive) {
            sp(ctx).edit().putString(KEY_ACTIVE, next?.id ?: "").commit()
        }
        // ★ 必须同时从 known_urls / entry_url 里摘掉，否则下次 all() 对账时
        //   reconcileEntryUrl() 会把刚删掉的地址当成「历史地址」重新种回列表。
        prefs.forgetUrl(removed.url)
        if (prefs.entryUrl() == removed.url) {
            prefs.setEntryUrl(next?.url ?: "")
        }
    }

    // ------------------------------------------------------------------

    private fun persist(ctx: Context, list: List<Connection>) {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", c.name)
                    .put("url", c.url)
                    .put("lastUsedAt", c.lastUsedAt)
                    .put("deviceId", c.deviceId)
                    .put("kind", c.kind),
            )
        }
        sp(ctx).edit().putString(KEY_LIST, arr.toString()).commit()
    }

    /**
     * 让列表与「当前入口地址」（以及老版本的已知地址列表）保持一致。
     *
     * 幂等：每次读取都跑，代价是两次 SharedPreferences 读，可以忽略。
     * 好处是不会再出现「迁移那天列表是空的，于是永远空着」。
     */
    private fun reconcileEntryUrl(ctx: Context) {
        val p = sp(ctx)
        val prefs = Prefs(ctx)
        val current = prefs.entryUrl()

        val raw = p.getString(KEY_LIST, null)
        val arr = runCatching { JSONArray(raw ?: "[]") }.getOrDefault(JSONArray())
        val known = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val u = arr.optJSONObject(i)?.optString("url").orEmpty()
            if (u.isNotEmpty()) known.add(u)
        }
        known.addAll(prefs.knownUrls())

        val missing = known.filterNot { it.isEmpty() }
            .filter { url -> (0 until arr.length()).none { arr.optJSONObject(it)?.optString("url") == url } }
            .filter { url -> LanUrls.isUsable(hostOf(url)) }
        val needCurrent = current.isNotEmpty() &&
            (0 until arr.length()).none { arr.optJSONObject(it)?.optString("url") == current }

        if (missing.isEmpty() && !needCurrent) return

        // ★ 直接从 arr 里读，**不能调 all(ctx)** —— all() 会再调回这里，无限递归。
        //   编译能过，跑起来栈溢出，所以宁可在这里多写几行。
        val list = ArrayList<Connection>(arr.length() + missing.size)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url")
            if (u.isEmpty()) continue
            list.add(
                Connection(
                    id = o.optString("id").ifEmpty { deriveId(u) },
                    name = o.optString("name"),
                    url = u,
                    lastUsedAt = o.optLong("lastUsedAt", 0L),
                    deviceId = o.optString("deviceId"),
                    kind = o.optString("kind"),
                ),
            )
        }
        for (url in missing) {
            if (list.none { it.url == url }) {
                list.add(Connection(id = deriveId(url), name = "", url = url, kind = inferChannelKind(url)))
            }
        }
        persist(ctx, list)

        // 当前连接还没定过（或指向已删除的）就补一个
        val activeId = p.getString(KEY_ACTIVE, null).orEmpty()
        if (activeId.isEmpty() || list.none { it.id == activeId }) {
            val pick = list.firstOrNull { it.url == current }?.id ?: list.firstOrNull()?.id.orEmpty()
            p.edit().putString(KEY_ACTIVE, pick).commit()
        }
    }

    /** 从地址推一个稳定的 id。用户看不到它，只要同一地址每次都得到同一个即可。 */
    private fun deriveId(url: String): String = "c" + url.hashCode().toUInt().toString(16)

    private fun newId(): String = "c" + java.util.UUID.randomUUID().toString().take(12)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("dshgo_connections", Context.MODE_PRIVATE)
}

/**
 * 界面上怎么称呼一条连接。
 *
 * 没有名字时从地址里取一段 —— 局域网显示主机段（`192.168.0.91`），
 * Tailscale 显示「Tailscale」，其余用原地址。**不编造**（比如别自己叫它「我的电脑」），
 * 因为用户会以为那是他设过的名字。
 */
fun Connection.displayName(): String = when {
    name.isNotBlank() -> name
    url.contains("100.") && url.substringAfter("//").substringBefore(":").startsWith("100.") ->
        "Tailscale · " + url.substringAfter("//").substringBefore(":")
    else -> url.removePrefix("http://").removePrefix("https://").trimEnd('/')
}
