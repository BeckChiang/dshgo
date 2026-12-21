package com.dshgo.app.data

/**
 * 小组件通道选择的纯决策逻辑。
 *
 * 这里的规则只回答两件事：
 * 1. 先试哪条通道：Wi‑Fi 下永远先试局域网，绝不因为「上一次走的是隧道」就把
 *    100.x 提到局域网前面。别的 VPN（Clash 等）占着 VPN 槽位时，100.x 根本走不通，
 *    排在前面只会白等一个连接超时，把真正可用的局域网挤到总预算之外。
 * 2. 每条通道分多少毫秒：整轮预算固定，排在前面的首选通道拿大头（冷缓存构建会话
 *    摘要可能要几秒），但仍给后面的候选留最低限度的回退时间。真实 HTTP 请求本身
 *    就是可达性验证，不再另做 TCP 探活。
 */
object WidgetChannelPolicy {

    const val ROLE_LAN = "lan"
    const val ROLE_TUNNEL = "tunnel"
    const val ROLE_OTHER = "other"

    data class Candidate(val url: String, val role: String)

    /** 整轮抓取的内部预算，比外层 9 秒看门狗略短，留出解析与收尾时间。 */
    const val TOTAL_BUDGET_MS = 8_500L
    const val MAX_PER_CANDIDATE_MS = 6_000L
    const val MIN_PER_CANDIDATE_MS = 1_500L

    fun roleOf(url: String): String = when {
        AutoRoute.isTailscaleUrl(url) -> ROLE_TUNNEL
        AutoRoute.isLanUrl(url) -> ROLE_LAN
        else -> ROLE_OTHER
    }

    /**
     * 只保留当前网络下真正有意义的候选通道。
     *
     * 默认只走局域网/普通地址：本应用的内嵌隧道没建立时（没开过、用户停用、
     * 或被 Clash 等其它 VPN 占着槽位），100.x 地址一定连不上，留在候选里只会
     * 白等一条超时并把一次本可成功的局域网刷新拖慢。只有隧道确实已建立
     * （[tunnelUp] 为 true）时才把隧道地址加入候选；小组件刷新本身从不拉起隧道。
     */
    fun usable(candidates: List<Candidate>, tunnelUp: Boolean): List<Candidate> =
        if (tunnelUp) candidates else candidates.filter { it.role != ROLE_TUNNEL }

    /**
     * 按当前物理网络与角色排序；同一优先级内把上次成功的地址放最前。
     *
     * - Wi‑Fi/以太网可用：局域网 → 隧道 → 其它；
     * - 没有局域网（蜂窝）：隧道 → 其它 → 局域网。
     */
    fun order(
        candidates: List<Candidate>,
        wifi: Boolean,
        lastOkBase: String = "",
    ): List<Candidate> {
        val priority = if (wifi) {
            mapOf(ROLE_LAN to 0, ROLE_TUNNEL to 1, ROLE_OTHER to 2)
        } else {
            mapOf(ROLE_TUNNEL to 0, ROLE_OTHER to 1, ROLE_LAN to 2)
        }
        val last = lastOkBase.trim().trimEnd('/')
        val cleaned = candidates
            .map { it.copy(url = it.url.trim().trimEnd('/')) }
            .filter { it.url.isNotEmpty() }
            .distinctBy { it.url }
        return cleaned.sortedWith(
            compareBy<Candidate>(
                { priority[it.role] ?: 9 },
                { if (last.isNotEmpty() && it.url == last) 0 else 1 },
            ),
        )
    }

    /**
     * 给每条候选分配超时预算，总和为 [totalMs]。
     *
     * 例（默认参数）：两条 6000/2500ms；三条 5500/1500/1500ms；
     * 四条 4000/1500/1500/1500ms；只有一条时拿满整轮预算。
     * 返回列表长度始终等于 [count]，每项至少 1ms。
     */
    fun attemptBudgets(
        count: Int,
        totalMs: Long = TOTAL_BUDGET_MS,
        maxMs: Long = MAX_PER_CANDIDATE_MS,
        minMs: Long = MIN_PER_CANDIDATE_MS,
    ): List<Long> {
        if (count <= 0) return emptyList()
        val out = ArrayList<Long>(count)
        val cap = maxMs.coerceAtLeast(1L)
        val floor = minMs.coerceAtLeast(1L)
        // 每个候选至少 1ms，且总和严格等于 max(totalMs, count)。
        var remaining = totalMs.coerceAtLeast(count.toLong())
        for (i in 0 until count) {
            val left = count - i
            if (left == 1) {
                out.add(remaining)
                break
            }
            // 给后面的每个候选预留 1ms，保证不会出现「前面吃光、后面拿 0」。
            val usable = remaining - (left - 1)
            // 第一条是当前网络下最可能成功的通道，尽量多给；其余只给回退的最低份额。
            val desired = if (i == 0) {
                maxOf(floor, totalMs - (count - 1) * floor)
            } else {
                floor
            }
            val share = minOf(cap, desired)
            val take = share.coerceIn(1L, usable)
            out.add(take)
            remaining -= take
        }
        return out
    }
}
