package com.dshgo.app.web

import android.webkit.JavascriptInterface
import com.dshgo.app.Prefs

/**
 * 让 DSH 页面把「左侧栏插件管理」的固定/取消固定选择按电脑记下来。
 *
 * DSH 自己的 pin 状态只存在页面内存里，刷新就丢；这里只提供极窄的两个方法，
 * 存取的都是面板显示名（最多 100 个、每个 80 字），不暴露任何凭据。
 */
class SidebarPrefsBridge(private val prefs: Prefs) {

    @JavascriptInterface
    fun get(deviceId: String): String = prefs.sidebarUnpinned(deviceId)

    @JavascriptInterface
    fun save(deviceId: String, labels: String) {
        prefs.saveSidebarUnpinned(deviceId, labels)
    }
}
