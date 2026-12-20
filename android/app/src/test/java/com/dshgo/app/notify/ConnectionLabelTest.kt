package com.dshgo.app.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLabelTest {

    @Test
    fun `局域网和隧道按地址区分`() {
        assertEquals("已连接 192.168.1.20（局域网）", ConnectionLabel.connected("http://192.168.1.20:3081"))
        assertEquals("已连接 10.0.0.9（局域网）", ConnectionLabel.connected("https://10.0.0.9/"))
        assertEquals("已连接 172.16.3.4（局域网）", ConnectionLabel.connected("http://172.16.3.4:3081"))
        assertEquals("已连接 100.88.1.2（隧道）", ConnectionLabel.connected("http://100.88.1.2:3081"))
        assertEquals("已连接 box.tail1234.ts.net（隧道）", ConnectionLabel.connected("https://box.tail1234.ts.net"))
        assertEquals("已连接 dsh.example.com", ConnectionLabel.connected("http://dsh.example.com:3081"))
    }

    @Test
    fun `连不上时说两边都不通，不再只怪隧道`() {
        val msg = ConnectionLabel.disconnected("http://100.88.1.2:3081", locked = false)
        assertEquals("未连接 · 局域网和隧道都连不上", msg)
        assertFalse(msg.contains("隧道没启动"))
        assertFalse(msg.contains("隧道已开"))
    }

    @Test
    fun `锁定和无地址有专门文案`() {
        assertEquals("需要解锁", ConnectionLabel.disconnected("http://192.168.1.20:3081", locked = true))
        assertEquals("未连接 · 还没有配置地址", ConnectionLabel.disconnected("", locked = false))
    }

    @Test
    fun `通道判断不把普通域名当隧道`() {
        assertEquals("", ConnectionLabel.kindFor("https://dsh.example.com"))
        assertTrue(ConnectionLabel.kindFor("http://192.168.0.5:3081") == "局域网")
    }

    @Test
    fun `网络环境一行合并专用隧道状态`() {
        val host = "已连接 192.168.1.20（局域网）"
        assertEquals(
            "$host · 专用隧道已连接",
            ConnectionLabel.environment(host, tunnelUp = true, backendState = "Running"),
        )
        assertEquals(
            "$host · 专用隧道未连接",
            ConnectionLabel.environment(host, tunnelUp = false, backendState = "Running"),
        )
        assertEquals(
            "$host · 专用隧道连接中",
            ConnectionLabel.environment(host, tunnelUp = true, backendState = "Starting"),
        )
        assertEquals(
            "$host · 登录服务运行中",
            ConnectionLabel.environment(host, tunnelUp = false, backendState = "NeedsLogin", foregroundOnly = true),
        )
    }

    @Test
    fun `没有 DSH 连接时网络环境仍说明隧道状态`() {
        assertEquals(
            "未连接 · 局域网和隧道都连不上 · 专用隧道未连接",
            ConnectionLabel.environment(
                ConnectionLabel.disconnected("http://192.168.1.20:3081", locked = false),
                tunnelUp = false,
                backendState = "",
            ),
        )
    }
}
