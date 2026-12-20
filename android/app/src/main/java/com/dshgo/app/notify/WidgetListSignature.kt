package com.dshgo.app.notify

/**
 * 小组件集合列表的内容签名。
 *
 * - [struct]：行、顺序、标题、摘要、状态等不随时间自行变化的内容；变了必须让桌面重建列表。
 * - [labels]：随当前时间漂移的文案（「N 分钟前」「N 分钟后」）；只有在最近一次拉取成功（在线）时才推动重建。
 *
 * 为什么要分开：`notifyAppWidgetViewDataChanged` 会让桌面清空行缓存并向 RemoteViewsService
 * 重新要数据，期间行上显示系统默认的「正在加载…」占位。离线时缓存不会变，若还因为时间文案
 * 每分钟通知一次，桌面就会反复闪回加载态。
 */
internal data class ListSig(val struct: String, val labels: String)

/**
 * 判断是否需要通知桌面重建某个实例的列表。
 *
 * @param prev 上一次真正通知桌面时的签名；null 表示这个进程里还没推过（首次必须推）。
 * @param next 本次算出的签名。
 * @param healthy 最近一次拉取是否成功；离线时只有 [ListSig.struct] 变化才重建。
 * @param force 系统要求重绘（刚放到桌面、重启、强制刷新）时为 true。
 */
internal fun shouldNotifyList(prev: ListSig?, next: ListSig, healthy: Boolean, force: Boolean): Boolean {
    if (force || prev == null) return true
    if (prev.struct != next.struct) return true
    return healthy && prev.labels != next.labels
}
