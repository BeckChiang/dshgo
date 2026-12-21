package com.dshgo.app.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetRefreshPolicyTest {

    @Test
    fun `没有排队请求时本轮结束就收工`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Ok, pending = false, pendingForce = false,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.None, r)
    }

    @Test
    fun `成功时排队的普通请求会强制补跑`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Ok, pending = true, pendingForce = false,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Rerun(force = true), r)
    }

    @Test
    fun `失败时普通排队请求不追着自己重试`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Offline, pending = true, pendingForce = false,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.None, r)
    }

    @Test
    fun `失败时强制排队请求仍补跑一次`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Offline, pending = true, pendingForce = true,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Rerun(force = true), r)
    }

    @Test
    fun `锁定或未知结果下强制请求也会补跑`() {
        val r = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Locked, pending = true, pendingForce = true,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.Rerun(force = true), r)
        val unknown = WidgetRefreshPolicy.followUp(
            WidgetRefresher.Outcome.Unknown, pending = true, pendingForce = false,
        )
        assertEquals(WidgetRefreshPolicy.FollowUp.None, unknown)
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

    @Test
    fun `手动刷新成功只报实际走通的通道`() {
        assertEquals(
            "已刷新 · 局域网",
            WidgetRefreshPolicy.manualResultText(
                WidgetRefresher.Outcome.Ok, "局域网", lastError = "超时",
            ),
        )
        assertEquals(
            "已刷新 · 隧道",
            WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Ok, "隧道", ""),
        )
        assertEquals("已刷新", WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Ok, "", ""))
    }

    @Test
    fun `手动刷新失败只报真实原因不再让未启动的隧道背锅`() {
        assertEquals(
            "刷新失败 · 连不上",
            WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Offline, "", lastError = "连不上"),
        )
        assertEquals(
            "刷新失败 · 超时",
            WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Offline, "", lastError = "超时"),
        )
        assertEquals(
            "需要解锁",
            WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Locked, "", lastError = "需要解锁"),
        )
        assertEquals(
            "刷新失败 · 未完成",
            WidgetRefreshPolicy.manualResultText(WidgetRefresher.Outcome.Unknown, "", ""),
        )
    }
}
