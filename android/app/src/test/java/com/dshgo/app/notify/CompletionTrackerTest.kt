package com.dshgo.app.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 完成通知去重状态机的回归测试。
 *
 * 覆盖线上双响的形状：宿主 widget/state 有 20 秒缓存，WS 的 status=false
 * 先触发兜底通知，缓存过期后的 idle 快照又被快照差集报一次。
 */
class CompletionTrackerTest {

    private val stamp0 = "2026-12-18T01:00:00.000Z"
    private val stamp1 = "2026-12-18T01:00:20.000Z"
    private val stamp2 = "2026-12-18T01:00:40.000Z"
    private val stamp3 = "2026-12-18T01:01:00.000Z"

    @Test
    fun `同一时间戳的缓存快照重复返回时整份丢弃`() {
        val t = CompletionTracker()
        val first = t.onSnapshot(stamp0, mapOf("a" to true))
        assertTrue(first.accepted)
        assertTrue(first.finished.isEmpty())

        val replay = t.onSnapshot(stamp0, mapOf("a" to true))
        assertFalse(replay.accepted)
        assertTrue(replay.finished.isEmpty())

        val replayIdle = t.onSnapshot(stamp0, mapOf("a" to false))
        assertFalse(replayIdle.accepted)
        assertTrue(replayIdle.finished.isEmpty())
    }

    @Test
    fun `旧快照晚到不会把状态拨回去`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true))
        val idle = t.onSnapshot(stamp2, mapOf("a" to false))
        assertEquals(setOf("a"), idle.finished)
        assertTrue(t.claim("a"))

        // 上一次仍缓存着 running=true 的旧快照乱序晚到：忽略。
        val stale = t.onSnapshot(stamp1, mapOf("a" to true))
        assertFalse(stale.accepted)
        assertTrue(stale.finished.isEmpty())
        // 同一轮完成仍只认领一次。
        assertFalse(t.claim("a"))
    }

    @Test
    fun `WS兜底先弹一条后 idle 快照不会再弹`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true))
        // WS status=false 到达，但宿主的旧缓存快照仍是 running=true
        val cached = t.onSnapshot(stamp0, mapOf("a" to true))
        assertFalse(cached.accepted)
        assertTrue(t.claim("a")) // 兜底通知弹第 1 次

        // 缓存过期，拿到新的 idle 快照
        val idle = t.onSnapshot(stamp1, mapOf("a" to false))
        assertTrue(idle.accepted)
        assertTrue(idle.finished.isEmpty()) // 已认领，不再报
        assertFalse(t.claim("a"))
    }

    @Test
    fun `新一轮开跑后可以再次通知`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true))
        assertTrue(t.claim("a")) // 第一轮已弹
        assertFalse(t.claim("a"))

        t.markRunning("a") // WS status=true
        t.onSnapshot(stamp1, mapOf("a" to true))
        val second = t.onSnapshot(stamp2, mapOf("a" to false))
        assertEquals(setOf("a"), second.finished)
        assertTrue(t.claim("a")) // 第二轮可以弹
        assertFalse(t.claim("a"))
    }

    @Test
    fun `更新快照里的 running 为 true 也会清掉旧认领`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true))
        assertTrue(t.claim("a"))

        // 即使没收到 WS 事件，新快照显示又在跑，也要允许下一次完成通知
        t.onSnapshot(stamp1, mapOf("a" to true))
        val second = t.onSnapshot(stamp2, mapOf("a" to false))
        assertEquals(setOf("a"), second.finished)
        assertTrue(t.claim("a"))
    }

    @Test
    fun `首次快照只是基线不会补发历史完成`() {
        val t = CompletionTracker()
        val baseline = t.onSnapshot(stamp0, mapOf("a" to false, "b" to true))
        assertTrue(baseline.accepted)
        assertTrue(baseline.finished.isEmpty())
        val next = t.onSnapshot(stamp1, mapOf("a" to false, "b" to false))
        assertEquals(setOf("b"), next.finished)
    }

    @Test
    fun `多个会话同时完成都各自通知一次`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true, "b" to true, "c" to false))
        val idle = t.onSnapshot(stamp1, mapOf("a" to false, "b" to false, "c" to false))
        assertEquals(setOf("a", "b"), idle.finished)
        assertTrue(t.claim("a"))
        assertTrue(t.claim("b"))
        assertFalse(t.claim("a"))
    }

    @Test
    fun `多通路并发认领只有一条通知能成功`() {
        val t = CompletionTracker()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val wins = AtomicInteger(0)
        try {
            repeat(threads) {
                pool.execute {
                    ready.countDown()
                    go.await()
                    if (t.claim("a")) wins.incrementAndGet()
                }
            }
            ready.await()
            go.countDown()
        } finally {
            pool.shutdown()
            pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        assertEquals(1, wins.get())
    }

    @Test
    fun `reset 清空基线与认领`() {
        val t = CompletionTracker()
        t.onSnapshot(stamp0, mapOf("a" to true))
        assertTrue(t.claim("a"))
        t.reset()
        assertTrue(t.claim("a")) // 认领记录已清空
        val baseline = t.onSnapshot(stamp0, mapOf("a" to false))
        assertTrue(baseline.accepted)
        assertTrue(baseline.finished.isEmpty()) // prev 也清空，不误报
    }
}
