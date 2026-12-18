package com.dshgo.app.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticePolicyTest {

    @Test
    fun `内部后台会话一律不弹通知`() {
        assertFalse(isNotifiableSession("mnemon-review-owner-v1-abc", null))
        assertFalse(isNotifiableSession("mnemon-review-v1-abc", setOf("mnemon-review-v1-abc")))
        assertFalse(isNotifiableSession("mnemon-run-v1-abc", null))
    }

    @Test
    fun `拿到侧栏白名单后只提示看得见的会话`() {
        val visible = setOf("s-visible", "session-2")
        assertTrue(isNotifiableSession("s-visible", visible))
        assertFalse(isNotifiableSession("s-hidden-subagent", visible))
    }

    @Test
    fun `首份快照还没到时普通会话仍按旧逻辑放行`() {
        assertTrue(isNotifiableSession("s-real-1", null))
        assertFalse(isNotifiableSession("", null))
    }
}
