package com.dshgo.app.notify

/**
 * 小组件刷新编排里的纯决策逻辑。
 *
 * 单独抽出来是为了能在 JVM 单元测试里覆盖「补跑 / 失败收尾 / 看门狗超时」，
 * 避免再次出现「在飞协程里给自己排队、永远补不上」这种只在真机上才看得出的锁死。
 */
object WidgetRefreshPolicy {

    /** 单次拉取的看门狗上限：超过这个时间还没结束就取消并写「超时」终态。 */
    const val FLIGHT_TIMEOUT_MS = 20_000L

    /** 是否存在需要在本轮结束后处理的排队请求，以及该怎么处理。 */
    sealed class FollowUp {
        /** 没有排队请求：本轮结束就收工。 */
        object None : FollowUp()

        /** 成功或有强制请求排队：立刻补跑一轮。 */
        data class Rerun(val manualTunnel: String?, val force: Boolean) : FollowUp()

        /** 普通排队请求但本轮失败：不追着自己重试，只给手动刷新一个失败终态。 */
        data class Failed(val manualTunnel: String) : FollowUp()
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
     * @param pendingManual 排队请求里手动刷新带的隧道说明
     */
    fun followUp(
        outcome: WidgetRefresher.Outcome,
        pending: Boolean,
        pendingForce: Boolean,
        pendingManual: String?,
    ): FollowUp {
        if (!pending) return FollowUp.None
        if (outcome == WidgetRefresher.Outcome.Ok || pendingForce) {
            return FollowUp.Rerun(pendingManual, force = true)
        }
        return if (pendingManual != null) FollowUp.Failed(pendingManual) else FollowUp.None
    }
}
