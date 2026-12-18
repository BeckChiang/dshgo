package com.dshgo.app.data

/**
 * 自动连接的目标选择（纯逻辑，无 IO、无 Android 依赖，可单测）。
 *
 * 输入是「已经探测过的候选」，输出是唯一该连的那条：
 * 1. 只考虑真的能连的层级：Online，或旧版插件的 Locked（需要解锁但电脑在线）。
 *    NoUpstream / NoProxy / Offline 都不连。
 * 2. 优先当前/最近那台电脑（activeDeviceId），多台电脑混在一起时不乱跳；
 *    当前这台一个能连的都没有时，才考虑发现到的其它电脑。
 * 3. 已经停在一条能连的地址上就保持它（避免页面无意义重载）。
 * 4. 否则：Online 优先于 Locked → 与当前网络匹配的通道（局域网内 LAN、蜂窝下 Tailscale）
 *    优先 → 延迟低的优先。
 */
object AutoConnect {

    data class Candidate(
        val id: String,
        val deviceId: String,
        val url: String,
        val level: ConnectionProbe.Level,
        val ms: Long,
    )

    fun usable(level: ConnectionProbe.Level): Boolean =
        level == ConnectionProbe.Level.Online || level == ConnectionProbe.Level.Locked

    fun channelMatches(url: String, onLan: Boolean): Boolean =
        if (onLan) AutoRoute.isLanUrl(url) else AutoRoute.isTailscaleUrl(url)

    fun choose(
        candidates: List<Candidate>,
        activeDeviceId: String,
        currentUrl: String,
        onLan: Boolean,
    ): Candidate? {
        val ok = candidates.filter { usable(it.level) }
        if (ok.isEmpty()) return null
        val sameDevice = if (activeDeviceId.isNotBlank()) ok.filter { it.deviceId == activeDeviceId } else emptyList()
        val pool = sameDevice.ifEmpty { ok }
        // 已经停在这条地址上、能连、并且通道与当前网络匹配（Wi-Fi 上的 LAN / 蜂窝上的 Tailscale）才保持；
        // 例如从 Tailscale 回到 Wi-Fi 时，即使 Tailscale 仍通也优先切回直连的局域网。
        val current = pool.firstOrNull {
            norm(it.url) == norm(currentUrl) && it.level == ConnectionProbe.Level.Online && channelMatches(it.url, onLan)
        }
        if (current != null) return current
        return pool.sortedWith(
            compareBy<Candidate>(
                { if (it.level == ConnectionProbe.Level.Online) 0 else 1 },
                { if (channelMatches(it.url, onLan)) 0 else 1 },
                { it.ms },
            ),
        ).firstOrNull()
    }

    private fun norm(url: String): String = url.trim().trimEnd('/')
}
