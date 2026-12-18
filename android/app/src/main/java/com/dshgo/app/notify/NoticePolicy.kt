package com.dshgo.app.notify

import com.dshgo.app.data.isInternalSession

/**
 * 某个会话的完成/报错该不该弹通知。
 *
 * 只提示「左侧栏里看得到的活动会话」：
 * - 插件后台会话（mnemon-* 等）一律不弹；
 * - 拿到过侧栏快照后（[visible] 非 null），只放行白名单里的会话；
 * - 首份快照还没到时（[visible] == null），先按内部前缀兜底放行普通会话。
 */
internal fun isNotifiableSession(sessionId: String, visible: Set<String>?): Boolean {
    if (sessionId.isBlank()) return false
    if (isInternalSession(sessionId)) return false
    return visible == null || sessionId in visible
}
