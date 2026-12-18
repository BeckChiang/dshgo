package com.dshgo.app.notify

/**
 * 「完成通知」的去重状态机。
 *
 * 为什么需要它：宿主 `/__dshgo__/widget/state` 有 20 秒缓存。会话在缓存窗口内
 * 结束时，WS 的 `status=false` 会先拿到一份**仍显示 running=true** 的旧快照，
 * 于是走兜底直接弹一条完成通知；等缓存过期后，定时刷新拿到新的 idle 快照，
 * 快照差集又会把同一轮完成再报一次。原来用 15 秒时间窗去重，挡不住 20 秒的
 * 缓存窗口，而且 `lastDoneAt` 的检查与写入不是原子的。
 *
 * 这里按「每会话只认领一次完成」记账：
 * - 一条完成通知必须先 [claim] 成功才能发，多个通路并发也只有一个能成功；
 * - 只有明确观察到该会话 `running=true`（新的一轮开始）时才清掉已认领标记；
 * - 快照按服务端的 `updatedAt` 单调过滤，重复/迟到的旧快照不会把状态拨回去。
 */
internal data class SnapshotResult(
    /** false 表示这份快照不比上一份新，整份丢弃。 */
    val accepted: Boolean,
    /** 相比上一份快照刚刚跑完、且尚未认领过通知的会话。 */
    val finished: Set<String>,
)

internal class CompletionTracker {
    /** 最近一次接受的快照的 updatedAt（服务端 ISO-8601 UTC 字符串，可直接按字典序比较）。 */
    private var lastStamp: String? = null
    /** 上一份快照里每个会话是否在跑；null = 还没有基线，不判完成。 */
    private var prev: Map<String, Boolean>? = null
    /** 已认领过完成通知、且还没重新观察到 running=true 的会话。 */
    private val done = HashSet<String>()

    @Synchronized
    fun reset() {
        lastStamp = null
        prev = null
        done.clear()
    }

    /** 观察到会话开跑（新的一轮开始），允许下一轮完成时再次通知。 */
    @Synchronized
    fun markRunning(sessionId: String) {
        done.remove(sessionId)
    }

    /**
     * 原子认领一条完成通知。返回 true 表示这次应该发；false 表示同一轮已经发过。
     */
    @Synchronized
    fun claim(sessionId: String): Boolean = done.add(sessionId)

    /**
     * 处理一份小组件快照。
     *
     * 同一 `updatedAt` 或更旧的快照（缓存重复返回、请求乱序晚到）直接忽略；
     * 只有严格更新的快照才会更新基线和清理 running=true 的认领标记。
     */
    @Synchronized
    fun onSnapshot(updatedAt: String?, cur: Map<String, Boolean>): SnapshotResult {
        if (updatedAt != null) {
            val last = lastStamp
            if (last != null && updatedAt <= last) {
                return SnapshotResult(accepted = false, finished = emptySet())
            }
            lastStamp = updatedAt
        }
        for ((id, running) in cur) {
            if (running) done.remove(id)
        }
        val before = prev
        val finished = LinkedHashSet<String>()
        if (before != null) {
            for ((id, running) in cur) {
                if (!running && before[id] == true && id !in done) finished.add(id)
            }
        }
        prev = HashMap(cur)
        return SnapshotResult(accepted = true, finished = finished)
    }
}
