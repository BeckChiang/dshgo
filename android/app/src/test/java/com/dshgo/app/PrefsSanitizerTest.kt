package com.dshgo.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PrefsSanitizerTest {

    @Test
    fun `设备 id 只接受安全字符且限长`() {
        assertEquals("abc-123_X", Prefs.sanitizeSidebarDeviceId(" abc-123_X "))
        assertEquals("", Prefs.sanitizeSidebarDeviceId(""))
        assertEquals("", Prefs.sanitizeSidebarDeviceId("a/b"))
        assertEquals("", Prefs.sanitizeSidebarDeviceId("a b"))
        assertEquals(64, Prefs.sanitizeSidebarDeviceId("a".repeat(80)).length)
    }

    @Test
    fun `面板显示名去空去重并限制数量与长度`() {
        val raw = "插件管理\n 插件管理  \n\n终端\r\n笔记\n" + "x".repeat(120)
        val out = Prefs.sanitizeSidebarLabels(raw)
        val lines = out.split("\n")
        assertEquals("插件管理", lines[0])
        assertEquals("终端", lines[1])
        assertEquals("笔记", lines[2])
        assertEquals(80, lines[3].length)

        val many = (1..150).joinToString("\n") { "面板$it" }
        assertEquals(100, Prefs.sanitizeSidebarLabels(many).split("\n").size)
    }

    @Test
    fun `空串清理为空`() {
        assertEquals("", Prefs.sanitizeSidebarLabels(null))
        assertEquals("", Prefs.sanitizeSidebarLabels(" \n\r\n "))
    }
}
