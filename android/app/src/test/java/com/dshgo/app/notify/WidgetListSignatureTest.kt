package com.dshgo.app.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetListSignatureTest {

    private val a = ListSig("rows:A", "5分钟前")
    private val b = ListSig("rows:A", "6分钟前")
    private val changedRows = ListSig("rows:A,B", "5分钟前")

    @Test
    fun firstPushAlwaysNotifies() {
        assertTrue(shouldNotifyList(null, a, healthy = false, force = false))
    }

    @Test
    fun identicalContentDoesNotNotify() {
        assertFalse(shouldNotifyList(a, a, healthy = true, force = false))
        assertFalse(shouldNotifyList(a, a, healthy = false, force = false))
    }

    @Test
    fun offlineRelativeTimeChangeDoesNotNotify() {
        // 两个通道都断了：缓存行原样保留，不因为「5分钟前 → 6分钟前」去清桌面行缓存。
        assertFalse(shouldNotifyList(a, b, healthy = false, force = false))
    }

    @Test
    fun onlineRelativeTimeChangeNotifies() {
        assertTrue(shouldNotifyList(a, b, healthy = true, force = false))
    }

    @Test
    fun offlineContentChangeStillNotifies() {
        assertTrue(shouldNotifyList(a, changedRows, healthy = false, force = false))
    }

    @Test
    fun forceAlwaysNotifies() {
        assertTrue(shouldNotifyList(a, a, healthy = false, force = true))
    }
}
