package com.dsh.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 隧道常驻通知只能在后端确实 Running 且 TUN 已建立时显示「已连接」。 */
class TunnelNoticeTest {

    @Test
    fun connectedOnlyWhenTunnelUpAndBackendRunning() {
        val n = TunnelNotice.forState(true, "Running", false)
        assertEquals(TunnelNotice.TITLE_CONNECTED, n.title)
        assertTrue(n.text.contains("连接正常"))
    }

    @Test
    fun startingNeverClaimsConnected() {
        for (tunUp in listOf(true, false)) {
            val n = TunnelNotice.forState(tunUp, "Starting", false)
            assertEquals(TunnelNotice.TITLE_CONNECTING, n.title)
            assertFalse(n.title.contains("已连接"))
            assertFalse(n.title.contains("运行中"))
        }
    }

    @Test
    fun staleRunningBackendWithoutTunShowsDisconnected() {
        val n = TunnelNotice.forState(false, "Running", false)
        assertEquals(TunnelNotice.TITLE_DISCONNECTED, n.title)
    }

    @Test
    fun tunUpWithoutRunningBackendShowsDisconnected() {
        for (state in listOf("", "Stopped", "NeedsLogin", "NoState")) {
            val n = TunnelNotice.forState(true, state, false)
            assertEquals(TunnelNotice.TITLE_DISCONNECTED, n.title)
        }
    }

    @Test
    fun foregroundLoginNeverClaimsTunnelRunning() {
        val n = TunnelNotice.forState(false, "Running", true)
        assertEquals(TunnelNotice.TITLE_LOGIN_SERVICE, n.title)
        assertTrue(n.text.contains("隧道尚未连接"))
        assertFalse(n.title.contains("专用隧道"))
    }

    @Test
    fun needsLoginExplainsWhy() {
        val n = TunnelNotice.forState(false, "NeedsLogin", false)
        assertEquals(TunnelNotice.TITLE_DISCONNECTED, n.title)
        assertTrue(n.text.contains("登录"))
    }

    @Test
    fun noStateTextEverClaimsRunning() {
        val states = listOf("", "NoState", "Stopped", "Starting", "Running", "NeedsLogin", "NeedsMachineAuth")
        for (tun in listOf(true, false)) {
            for (fg in listOf(true, false)) {
                for (s in states) {
                    val n = TunnelNotice.forState(tun, s, fg)
                    assertFalse("unexpected wording: " + n.title, n.title.contains("运行中") && !fg)
                    assertFalse(n.text.contains("已连接"))
                    if (n.title == TunnelNotice.TITLE_CONNECTED) {
                        assertTrue(tun && s == "Running" && !fg)
                    }
                }
            }
        }
    }
}
