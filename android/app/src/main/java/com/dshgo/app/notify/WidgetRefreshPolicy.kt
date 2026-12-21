package com.dshgo.app.notify

/**
 * 小组件刷新编排里的纯决策逻辑。
 *
 * 单独抽出来是为了能在 JVM 单元测试里覆盖「补跑 / 看门狗超时」，
 * 避免再次出现「在飞协程里给自己排队、永远补不上」这种只在真机上才看得出的锁死。
 */
object WidgetRefreshPolicy {

    /** 单次拉取的看门狗上限：超过这个时间还没结束就取消并写「超时」终态。 */
    const val FLIGHT_TIMEOUT_MS = 9_000L

    /** 是否存在需要在本轮结束后处理的排队请求，以及该怎么处理。 */
    sealed class FollowUp {
        /** 没有排队请求：本轮结束就收工。 */
        object None : FollowUp()

        /** 成功或有强制请求排队：立刻补跑一轮。 */
        data class Rerun(val force: Boolean) : FollowUp()
    }

    /** 看门狗是否已超时。 */
    fun isStale(startedAt: Long, now: Long, timeoutMs: Long = FLIGHT_TIMEOUT_MS): Boolean =
        startedAt > 0L && now - startedAt > timeoutMs

    /**
     * 决定本轮结束后要做什么。
     *
     * @param outcome 本轮拉取结果
     * @param pending 本轮进行期间是否收到过新请求
     * @param pendingForce 排队请求里是否有强制刷新
     */
    fun followUp(
        outcome: WidgetRefresher.Outcome,
        pending: Boolean,
        pendingForce: Boolean,
    ): FollowUp {
        if (!pending) return FollowUp.None
        if (outcome == WidgetRefresher.Outcome.Ok || pendingForce) {
            return FollowUp.Rerun(force = true)
        }
        return FollowUp.None
    }

    /**
     * 手动刷新的最终底栏文案。
     *
     * 成功时只报实际走通的通道；失败时只报真实原因（超时 / 连不上 / 需要解锁）。
     * 刷新默认只走局域网，未建立的隧道既不参与候选也不该替局域网失败背锅，
     * 所以不再追加「其它 VPN 占用隧道 / 隧道未启用」这类括号提示。
     */
    fun manualResultText(
        outcome: WidgetRefresher.Outcome,
        channelKind: String,
        lastError: String,
    ): String = when (outcome) {
        WidgetRefresher.Outcome.Ok -> {
            val kind = channelKind.trim()
            if (kind.isEmpty()) "已刷新" else "已刷新 · $kind"
        }
        WidgetRefresher.Outcome.Locked -> "需要解锁"
        else -> {
            val reason = lastError.trim().ifBlank {
                if (outcome == WidgetRefresher.Outcome.Unknown) "未完成" else "未知原因"
            }
            "刷新失败 · $reason"
        }
    }
}
