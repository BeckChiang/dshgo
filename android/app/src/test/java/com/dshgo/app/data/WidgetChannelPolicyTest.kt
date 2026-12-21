package com.dshgo.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetChannelPolicyTest {

    private val lan = WidgetChannelPolicy.Candidate("http://192.168.31.222:3081", WidgetChannelPolicy.ROLE_LAN)
    private val tunnel = WidgetChannelPolicy.Candidate("http://100.75.57.100:3081", WidgetChannelPolicy.ROLE_TUNNEL)
    private val other = WidgetChannelPolicy.Candidate("http://pc.example.com:3081", WidgetChannelPolicy.ROLE_OTHER)

    @Test
    fun `按地址识别通道角色`() {
        assertEquals(WidgetChannelPolicy.ROLE_LAN, WidgetChannelPolicy.roleOf("http://192.168.1.5:3081"))
        assertEquals(WidgetChannelPolicy.ROLE_LAN, WidgetChannelPolicy.roleOf("http://10.0.0.8:3081"))
        assertEquals(WidgetChannelPolicy.ROLE_TUNNEL, WidgetChannelPolicy.roleOf("http://100.75.57.100:3081"))
        assertEquals(WidgetChannelPolicy.ROLE_OTHER, WidgetChannelPolicy.roleOf("https://pc.example.com:3081"))
    }

    @Test
    fun `WiFi 下局域网优先隧道垫底且不看上次成功`() {
        val before = System.nanoTime()
        val ordered = WidgetChannelPolicy.order(
            listOf(tunnel, other, lan),
            wifi = true,
            lastOkBase = tunnel.url,
        )
        val elapsedMs = (System.nanoTime() - before) / 1_000_000
        assertEquals(listOf(lan.url, tunnel.url, other.url), ordered.map { it.url })
        assertEquals(8500L, WidgetChannelPolicy.TOTAL_BUDGET_MS)
        assertEquals(6000L, WidgetChannelPolicy.MAX_PER_CANDIDATE_MS)
        assertEquals(1500L, WidgetChannelPolicy.MIN_PER_CANDIDATE_MS)
        // 纯排序必须线性、极快：旧实现每次先发一次真实连接探测，Wi‑Fi 下要多等 1.5 秒。
        assertTrue("order took ${elapsedMs}ms", elapsedMs < 200)
    }

    @Test
    fun `移动网络下隧道优先`() {
        val ordered = WidgetChannelPolicy.order(listOf(lan, other, tunnel), wifi = false, lastOkBase = lan.url)
        assertEquals(listOf(tunnel.url, other.url, lan.url), ordered.map { it.url })
    }

    @Test
    fun `同优先级里上次成功的排前并去重`() {
        val lan2 = WidgetChannelPolicy.Candidate("http://192.168.31.222:3081/", WidgetChannelPolicy.ROLE_LAN)
        val ordered = WidgetChannelPolicy.order(listOf(lan, tunnel, lan2), wifi = true, lastOkBase = tunnel.url)
        assertEquals(listOf(lan.url, tunnel.url), ordered.map { it.url })
        val ordered2 = WidgetChannelPolicy.order(listOf(tunnel, lan, other), wifi = true, lastOkBase = other.url)
        // 上次成功的 other 也只在 OTHER 自己那一档里提前，不能越过局域网或隧道。
        assertEquals(listOf(lan.url, tunnel.url, other.url), ordered2.map { it.url })
        val lanB = WidgetChannelPolicy.Candidate("http://192.168.31.223:3081", WidgetChannelPolicy.ROLE_LAN)
        val ordered3 = WidgetChannelPolicy.order(listOf(tunnel, lan, lanB), wifi = true, lastOkBase = lanB.url)
        assertEquals(listOf(lanB.url, lan.url, tunnel.url), ordered3.map { it.url })
    }

    @Test
    fun `默认只保留局域网和普通地址隧道未启动时不参与候选`() {
        val channels = listOf(lan, tunnel, other)
        assertEquals(listOf(lan, other), WidgetChannelPolicy.usable(channels, tunnelUp = false))
        assertEquals(channels, WidgetChannelPolicy.usable(channels, tunnelUp = true))
        // 仅有隧道地址且隧道没起来时没有可用候选，不能拿 100.x 去白等超时。
        assertEquals(emptyList<WidgetChannelPolicy.Candidate>(), WidgetChannelPolicy.usable(listOf(tunnel), tunnelUp = false))
    }

    @Test
    fun `WiFi 下隧道未启动时候选只剩局域网不会被隧道挤占预算`() {
        val usable = WidgetChannelPolicy.usable(listOf(tunnel, other, lan), tunnelUp = false)
        val ordered = WidgetChannelPolicy.order(usable, wifi = true, lastOkBase = tunnel.url)
        assertEquals(listOf(lan.url, other.url), ordered.map { it.url })
    }

    @Test
    fun `首选通道拿大头后续候选保留回退时间`() {
        assertEquals(listOf(8500L), WidgetChannelPolicy.attemptBudgets(1))
        assertEquals(listOf(6000L, 2500L), WidgetChannelPolicy.attemptBudgets(2))
        assertEquals(listOf(5500L, 1500L, 1500L), WidgetChannelPolicy.attemptBudgets(3))
        assertEquals(listOf(4000L, 1500L, 1500L, 1500L), WidgetChannelPolicy.attemptBudgets(4))
        val many = WidgetChannelPolicy.attemptBudgets(12)
        assertEquals(12, many.size)
        assertEquals(true, many.all { it >= 1L })
        assertEquals(0, WidgetChannelPolicy.attemptBudgets(0).size)
        assertEquals(8500L, many.sum())
    }

    @Test
    fun `预算切分严格遵守上下限与不抛异常`() {
        val two = WidgetChannelPolicy.attemptBudgets(2, totalMs = 9000L, maxMs = 5000L, minMs = 2000L)
        assertEquals(listOf(5000L, 4000L), two)
        val tight = WidgetChannelPolicy.attemptBudgets(3, totalMs = 3000L, maxMs = 5000L, minMs = 2000L)
        assertEquals(3, tight.size)
        assertEquals(true, tight.all { it >= 1L })
        assertEquals(3000L, tight.sum())
        val huge = WidgetChannelPolicy.attemptBudgets(count = 12, totalMs = 8500L, maxMs = 3000L, minMs = 2000L)
        assertEquals(12, huge.size)
        assertEquals(true, huge.all { it >= 1L })
        assertEquals(8500L, huge.sum())
        val manyWeird = WidgetChannelPolicy.attemptBudgets(count = 12, totalMs = 5L, maxMs = 3000L, minMs = 2000L)
        assertEquals(12, manyWeird.size)
        assertEquals(12L, manyWeird.sum())
    }
}
