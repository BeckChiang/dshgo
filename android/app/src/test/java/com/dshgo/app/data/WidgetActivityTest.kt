package com.dshgo.app.data

import com.dshgo.app.notify.SessionFactory
import com.dshgo.app.notify.relativeTimeLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小组件「活动汇总」的纯数据逻辑：跨工作区、最近一小时、运行中优先。 */
class WidgetActivityTest {

    private fun session(
        id: String,
        workspaceId: String,
        running: Boolean = false,
        lastActiveAt: Long? = null,
    ) = WidgetState.ActiveSession(
        id = id,
        title = "会话 $id",
        workspaceId = workspaceId,
        workspaceTitle = "空间 $workspaceId",
        status = if (running) "running" else "idle",
        running = running,
        lastActiveAt = lastActiveAt,
    )

    private fun state(
        sources: Map<String, String>,
        sessions: List<WidgetState.ActiveSession>,
    ) = WidgetState(
        workspaces = listOf(
            WidgetState.Workspace(id = "a", title = "工作区 A", sessionCount = 2, sessions = emptyList()),
            WidgetState.Workspace(id = "b", title = "工作区 B", sessionCount = 1, sessions = emptyList()),
        ),
        schedules = emptyList(),
        balance = null,
        sources = sources,
        updatedAt = "2026-12-18T09:00:00.000Z",
        activeSessions = sessions,
    )

    @Test
    fun `老宿主没有 activeSessions 或数据源失败时返回 null`() {
        val now = 10_000_000_000L
        assertNull(state(emptyMap(), emptyList()).activeAll(now))
        assertNull(state(mapOf("activeSessions" to "error"), emptyList()).activeAll(now))
        assertNull(state(mapOf("activeSessions" to "error"), emptyList()).activeFor("a", now))
    }

    @Test
    fun `跨工作区汇总并按运行中再按最近活跃排序`() {
        val now = 10_000_000_000L
        val s = state(
            mapOf("activeSessions" to "ok"),
            listOf(
                session("old-a", "a", lastActiveAt = now - 3_600_001L),
                session("recent-b", "b", lastActiveAt = now - 60_000L),
                session("running-old", "a", running = true, lastActiveAt = now - 86_400_000L),
                session("recent-a", "a", lastActiveAt = now - 10_000L),
            ),
        )
        assertEquals(
            listOf("running-old", "recent-a", "recent-b"),
            s.activeAll(now)!!.map { it.id },
        )
        assertEquals(listOf("running-old", "recent-a"), s.activeFor("a", now)!!.map { it.id })
        assertEquals(listOf("recent-b"), s.activeFor("b", now)!!.map { it.id })
        assertTrue(s.activeFor("b", now)!!.all { it.workspaceId == "b" })
    }

    @Test
    fun `空列表表示确实没有活动会话而不是老宿主`() {
        val s = state(mapOf("activeSessions" to "empty"), emptyList())
        assertEquals(emptyList<WidgetState.ActiveSession>(), s.activeAll())
        assertEquals(emptyList<WidgetState.ActiveSession>(), s.activeFor("a"))
    }

    @Test
    fun `最近活动列表带工作区前缀并按运行中与最近活跃排序`() {
        val now = 10_000_000_000L
        val s = state(
            mapOf("activeSessions" to "ok"),
            listOf(
                session("recent-b", "b", lastActiveAt = now - 60_000L),
                session("running-a", "a", running = true, lastActiveAt = now - 86_400_000L),
                session("recent-a", "a", lastActiveAt = now - 10_000L),
            ),
        )
        val rows = SessionFactory.recentRows(s, now = now)
        assertEquals(listOf("running-a", "recent-a", "recent-b"), rows.map { it.id })
        assertEquals("空间 a · 会话 running-a", rows.first().title)
        assertTrue(rows.all { it.showRelativeTime })
        assertEquals("1分钟前", relativeTimeLabel(now, now - 60_000L))
        assertEquals("刚刚", relativeTimeLabel(now, now - 5_000L))
        assertEquals("—", relativeTimeLabel(now, 0L))
    }
}
