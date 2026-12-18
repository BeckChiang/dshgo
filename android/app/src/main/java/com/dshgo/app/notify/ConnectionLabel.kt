package com.dshgo.app.notify

/**
 * 常驻通知里「通道标签」的纯文本逻辑。
 *
 * 抽出来是为了能直接做 JVM 单测：这里最容易出错的是「明明 LAN 通着却显示隧道」和
 * 「两边都不通却只怪隧道没启动」—— 这两种误报用户都踩过。
 */
object ConnectionLabel {

    private val PRIVATE_IP = Regex("""^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)""")

    private fun hostOf(base: String): String =
        base.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .substringBefore(':')

    /** 根据地址判断通道：100.64.0.0/10 归隧道，私有网段归局域网。 */
    fun kindFor(base: String): String {
        val host = hostOf(base)
        return when {
            host.startsWith("100.") -> "隧道"
            host.endsWith(".ts.net") -> "隧道"
            PRIVATE_IP.containsMatchIn(host) -> "局域网"
            else -> ""
        }
    }

    fun connected(base: String): String {
        val host = hostOf(base)
        if (host.isEmpty()) return "已连接 DSH"
        val kind = kindFor(base)
        return if (kind.isEmpty()) "已连接 $host" else "已连接 $host（$kind）"
    }

    /**
     * 没连上时的提示。
     *
     * 不再看隧道进程是否启动：LAN / 隧道都不可达时，只怪「隧道没启动」既不对也没用。
     */
    fun disconnected(base: String, locked: Boolean): String {
        if (locked) return "需要解锁"
        if (base.isBlank()) return "未连接 · 还没有配置地址"
        return "未连接 · 局域网和隧道都连不上"
    }
}
