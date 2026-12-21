package com.dshgo.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每台设备两个槽位（局域网 / 隧道）的纯逻辑。 */
class ChannelRoleTest {

    @Test
    fun `旧数据按地址推断通道`() {
        assertEquals(KIND_LAN, inferChannelKind("http://192.168.1.5:3081"))
        assertEquals(KIND_LAN, inferChannelKind("http://10.0.0.8:3081"))
        assertEquals(KIND_TUNNEL, inferChannelKind("http://100.75.57.100:3081"))
        assertEquals("", inferChannelKind("http://example.local:3081"))
        assertEquals(KIND_LAN, Connection("a", "pc", "http://192.168.1.5:3081").channelRole())
    }

    @Test
    fun `显式角色优先于地址推断`() {
        val magicDns = Connection("a", "pc", "http://my-pc.tailnet.ts.net:3081", kind = KIND_TUNNEL)
        assertEquals(KIND_TUNNEL, magicDns.channelRole())
        val tunnelViaLanIp = Connection("b", "pc", "http://192.168.1.5:3081", kind = KIND_TUNNEL)
        assertEquals(KIND_TUNNEL, tunnelViaLanIp.channelRole())
        assertEquals(KIND_TUNNEL, magicDns.copy(name = "renamed").kind)
    }

    @Test
    fun `RFC1918 的 172 地址只有 16 到 31 算局域网`() {
        assertTrue(AutoRoute.isLanUrl("http://172.16.0.1:3081"))
        assertTrue(AutoRoute.isLanUrl("http://172.20.1.1:3081"))
        assertTrue(AutoRoute.isLanUrl("http://172.31.255.1:3081"))
        assertFalse(AutoRoute.isLanUrl("http://172.2.0.1:3081"))
        assertFalse(AutoRoute.isLanUrl("http://172.15.0.1:3081"))
        assertFalse(AutoRoute.isLanUrl("http://172.32.0.1:3081"))
        assertFalse(AutoRoute.isLanUrl("http://100.75.57.100:3081"))
    }
}
