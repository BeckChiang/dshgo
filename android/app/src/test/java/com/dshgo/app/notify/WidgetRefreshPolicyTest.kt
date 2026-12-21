package com.dshgo.app.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetRefreshPolicyTest {

    @Test
    fun `没有排队请求时本轮结束就收工`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Ok, pending = false, pendingForce = false, pendingManual = null,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.None, r)
    }

    @Test
    fun `成功时排队的普通请求会补跑且不丢手动说明`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Ok, pending = true, pendingForce = false, pendingManual = "局域网",
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Rerun("局域网", force = true), r)
    }

    @Test
    fun `失败时普通排队请求不追着自己重试`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Offline, pending = true, pendingForce = false, pendingManual = null,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.None, r)
    }

    @Test
    fun `失败时强制排队请求仍补跑一次`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Offline, pending = true, pendingForce = true, pendingManual = null,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Rerun(null, force = true), r)
    }

    @Test
    fun `失败时手动排队请求得到失败终态而不是永久加载`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Offline, pending = true, pendingForce = false, pendingManual = "隧道已连接",
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Failed("隧道已连接"), r)
    }

    @Test
    fun `看门狗只在超过上限且已开始后判定超时`() {
        assertEquals(9_000L, WidgetRefreshPolicy.FLIGHT_TIMEOUT_MS)
        assertFalse(WidgetRefreshPolicy.isStale(0L, 1_000_000L))
        assertFalse(WidgetRefreshPolicy.isStale(100_000L, 109_000L))
        assertTrue(WidgetRefreshPolicy.isStale(100_000L, 109_001L))
        // 调用方仍可显式传更长的上限（例如调度层的兜底看门狗）
        assertFalse(WidgetRefreshPolicy.isStale(100_000L, 120_000L, timeoutMs = 30_000L))
        assertTrue(WidgetRefreshPolicy.isStale(100_000L, 130_001L, timeoutMs = 30_000L))
    }
}
