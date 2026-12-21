# 更新记录

## App 5.0.4 / 插件 2.1.14 — 2026-12-21（小组件刷新 ANR、默认局域网与每区 10 条会话）

修复反馈：「小组件会一直卡刷新，软件不在后台似乎就无法正常刷新」「即使软件在后台也会刷新失败，偶尔显示 502，要软件刚好在前台才正常」「默认优先从局域网拉取，隧道只是偶尔会启动」。versionCode `138`、versionName `5.0.4`；电脑端插件同步升级到 `2.1.14`，更新 App 后需重启 `dsh web` 才会加载新的状态端点上限。

### 根因
- **广播生命周期被刷新链拖住**：`DshWidgetProvider` 的周期/看门狗/手动刷新广播用 `goAsync()` 等完整刷新任务结束（旧上限分别 8s / 12s / 30s），一轮失败刷新光网络预算就要 8.5s，再叠加冷启动与调度超过系统约 10 秒的广播超时 → 进程被 ANR；后台请求稍慢就会反复卡在「刷新中」。
- **隧道地址未启动也被探测**：`WidgetStateClient.fetch` 把 `WidgetDevice.channels()` 的所有地址都交给排序，而 `WidgetChannelPolicy.order` 在 Wi‑Fi 下仍会把 100.x 隧道地址排在局域网之后作为候选，即使内嵌隧道根本没建立；局域网一次超时后还要再白等隧道超时。手动刷新还有 `bringUpTunnelForManual()` 主动拉起隧道并再等一轮，自动刷新也有隧道迟到重试。
- **会话列表与日志读取偏重**：`sessions=all` 会把每个工作区的全部有标题会话都放进响应（实测 body 约 190KB），冷构建时标题快照与完整日志读取拖慢 PC 端点，后台手机更容易等到超时或命中瞬时 502；后台预热队列还会在响应构建期间抢日志读取。

### 修复
- **`DshWidgetProvider.kt`**：周期/看门狗/手动刷新广播的 `goAsync()` 宽限统一收紧为 `BROADCAST_GRACE_MS = 4_000L`，广播只负责触发，超过宽限的部分继续在 `WidgetRefresher` 应用级协程里完成并写终稿；手动刷新改为在 IO 协程里启动（写偏好、重绘 RemoteViews 不再占主线程），`onReceive` 弹完 Toast 立即返回。
- **`WidgetStateClient.kt` / `WidgetChannelPolicy.kt`**：新增 `usable(candidates, tunnelUp)`；`fetch` 用 `TsTunnel.tunUp()` 只读判断，未建立隧道时过滤所有 `tunnel` 角色候选，仅当隧道确实已连接才允许隧道地址参与排序。只剩隧道地址而隧道未启动时直接失败为「隧道未启动」，不再拿 100.x 去白等超时。
- **`WidgetRefresher.kt` / `WidgetRefreshPolicy.kt`**：删除 `bringUpTunnelForManual()`、`scheduleTunnelRetry()` 及隧道重试计数/任务，自动与手动刷新都不再拉起隧道、不等待隧道握手；`manualResultText()` 去掉隧道提示参数与 `failureHint()`，成功只报实际通道，失败只报真实原因。
- **电脑端 `lib/widget-state.mjs`**：
  - `sessions=all` 每工作区最多返回 `ALL_SESSIONS_LIMIT = 10` 条有标题会话，保持宿主顺序（运行中/固定优先的 `byRecency` 规则不变）；为凑满 10 条最多读取 `ALL_SESSION_CANDIDATES = 60` 条标题快照，工作区历史再长也不会整份搬运。
  - 小组件展示与活跃补扫继续共享 `HEAVY_BUDGET = 24` 条完整日志预算，全量展示只对前 `HEAVY_CANDIDATES = 12` 条读重指标，其余走缓存/轻量路径。
  - 新增 `buildsActive` 构建计数：状态构建期间暂停后台预热队列 `pumpWarmQueue()`，构建结束后再恢复，避免预热和本地/远程响应抢同一批会话日志。
- **测试**：新增 `WidgetChannelPolicyTest` 候选过滤用例，更新 `WidgetRefreshPolicyTest` 终稿文案断言与 `test/widget-state.test.mjs` 的 10 条上限、顺序、预算用例。

### 验证
- Android 单元测试 `:app:testDebugUnitTest`：**17 个测试类、101 项全部通过**，0 失败 0 错误。
- 插件测试 `node --test test/*.test.mjs`：**41 项全部通过**（auth 17 / discovery 2 / proxy 10 / version 5 / widget-state 7）。
- Release 构建 `:app:assembleRelease` 成功：`com.beck.dshgo`、versionCode `138` / versionName `5.0.4`、targetSdk 35；APK 11,993,941 字节（约 11.44 MB），签名证书 SHA-256 `123c5b5acb05fbcb65f7205dc886e896e7f0d41edb8532d2db0e7482ec118f48`（与 5.0.3 同一证书，可覆盖安装），APK SHA-256 `ef0660000001f3d466a97b7b86aaeb179e095991e248c7b7a30bb45fe4f5df57`。
- **未进行真机回归**：构建时 `adb devices` 无已连接设备，本轮未安装到手机；请覆盖安装 5.0.4 并重启 `dsh web` 加载插件 2.1.14 后，在开启 Clash（隧道未启动）时点小组件刷新，确认底栏直接报局域网/真实原因且不再 ANR；再验证后台亮屏、息屏、划掉 App 后的刷新与「日志与诊断」里的 `widget | try lan:...` 记录。

## App 5.0.3 — 2026-12-21（小组件手动刷新误报 VPN/隧道占用修复）

修复反馈：「点击小组件刷新按键，显示正在刷新，然后还是显示『刷新失败，其他 VPN 占用，隧道待命』，是否通道选择不准确」。versionCode `137`、versionName `5.0.3`；**仅 App 侧改动**，DSH 插件版本仍为 `2.1.13`，无需重装或重启插件。

### 根因
- **先看隧道、后拉数据**：旧的手动刷新先做隧道检查并把隧道状态拼进结果；只要 Clash 等其它 VPN 占着系统唯一的 VPN 通道，即使局域网完全可用，底栏也会出现「其它 VPN 占用，隧道待命」，看起来像刷新失败。
- **上次成功的通道抢在局域网前面**：`orderByLastOk` 把 `last_ok_base` 排到第一位。上次走 Tailscale（`100.x`）成功后，即使当前连着 Wi‑Fi 也会先试隧道地址；在 Clash 占 VPN 的环境里隧道地址要等超时才切回局域网，整轮预算被吃掉大半，局域网冷缓存稍慢就跟着超时。
- **候选预算平均切分偏紧**：旧逻辑把整轮预算平均分给候选（两条各 4.25 秒），首选通道冷缓存构建会话摘要需要数秒时容易被误杀。

### 修复
- **新增 `data/WidgetChannelPolicy.kt`（自动刷新与手动刷新共用）**：
  - `order()`：Wi‑Fi / 以太网下局域网优先级 0、Tailscale 1、其它 2；蜂窝等非 Wi‑Fi 网络下 Tailscale 0、其它 1、局域网 2；同优先级内才把 `lastOk` 提前，最后按 URL 去重。
  - `attemptBudgets()`：整轮 8.5 秒预算，首选通道拿大头（两条 6s + 2.5s，三条 5.5s + 1.5s + 1.5s，四条 4s + 1.5s × 3），始终给后续候选保留回退时间，不再平均切分。
- **`WidgetDevice` / `WidgetStateClient`**：候选通道带角色（`lan` / `tunnel` / `other`）；状态拉取按上述策略并发排序，日志写明每条通道的 `try role / ok / fail / timeout`；仍在同一地址对 502/503/504 重试一次，仍失败才换通道。
- **`WidgetRefresher.manualRefresh()` 重写**：先按当前网络直连拉取（走 8.5 秒整轮预算），只有结果仍是 Offline 且没有其它 VPN 占用、隧道本来已启用或可由网络触发自愈时，才尝试拉起隧道并用隧道重试；随后写入终稿并更新两个小组件。手动结果保留 30 秒，自动刷新不会覆盖。
- **`WidgetRefreshPolicy` 文案收口**：删掉「隧道待命」状态机分支；新增 `failureHint()`（隧道已建立不给提示、其它 VPN 占用、隧道未连接、隧道未启用）与 `manualResultText()`（成功「已刷新 · 局域网/Tailscale」，失败才写真实原因并把隧道状态放在括号里）。自动刷新失败只显示真实错误，不再把隧道状态当失败原因。
- **`DshWidgetProvider`**：刷新 Toast 由「正在检查隧道并刷新…」改为「正在刷新小组件…」；`TailscaleVpnService` 的 Java 调用同步适配 Kotlin 默认参数。

### 验证
- Android 单元测试 `:app:testDebugUnitTest`：**17 个测试类、100 项全部通过**，0 失败 0 错误。新增 `WidgetChannelPolicyTest`（Wi‑Fi/蜂窝排序、`lastOk` 不能跨优先级提权、去重、预算切分/极小预算兜底、常量与耗时）并扩充 `WidgetRefreshPolicyTest`（提示与终稿文案四分支、成功通道标签、手动失败带原因）。
- 插件测试 `node --test test/*.test.mjs`：**41 项全部通过**（本轮未改插件）。
- Release 构建 `:app:assembleRelease` 成功：`com.beck.dshgo`、versionCode `137` / versionName `5.0.3`、targetSdk 35；APK 11,995,221 字节（约 11.44 MB），签名证书 SHA-256 `123c5b5acb05fbcb65f7205dc886e896e7f0d41edb8532d2db0e7482ec118f48`（与 5.0.2 同一证书，可覆盖安装），APK SHA-256 `c640d589381b842b874369cf4a73af74b2fd2247994483287c870439149ee638`。
- **未进行真机回归**：按用户要求 adb 已断开、本轮未尝试安装；请覆盖安装 5.0.3 后在开启 Clash 的情况下点小组件刷新，确认底栏出现「已刷新 · 局域网」并能切换工作区/翻页。若仍失败，请把底栏完整文案或 App「设置 → 日志与诊断」里 `widget | try ... role=lan ...` 的日志发回。

## App 5.0.2 — 2026-12-21（小组件后台刷新与偶发 502 修复）

修复 5.0.1 之后仍出现的反馈：「小组件一直卡在刷新」「App 不在后台就无法正常刷新」「偶尔显示 502，似乎要 App 刚好在前台才正常」。versionCode `136`，插件同步升级到 `2.1.13`（需重启 `dsh web` 生效）。

### 根因
- **电脑端聚合构建太重，App 进后台后更容易超时**：`allSessions` 冷构建会对前 64 条会话逐一完整重放日志，`activeSessions` 补扫又单独重读同一批会话且不受预算约束；缓存过期时仍阻塞式重读，且响应缓存 20 秒比手机拉取周期还长。工作区/历史一多，单次 `/__dshgo__/widget/state` 构建可被拖到超过手机看门狗；App 在前台时靠高频重试或有旧缓存偶尔成功，退后台后请求堆积、更容易表现为超时或 502。
- **系统 HTTP 代理劫持了本机直连**：App 访问电脑端端点的 OkHttp 客户端未显式禁用代理，Clash 等 VPN 开启时会走系统 HTTP 代理，对 `192.168.x.x` / `100.x` / `127.0.0.1` 的请求被代理拒绝或转发失败，返回 HTTP 502。
- **后台节拍与状态机不合理**：`WatchService` 旧逻辑前台每 4 拍（60 秒）才刷新一次、后台亮屏每 2 拍（120 秒）才刷新一次；自动状态文字在拉取/检查期间追加「刷新中 / 检查中…」，失败后也不会在终稿里清除；看门狗 20 秒偏长。

### 修复
- **App 侧统一绕过系统代理**：`WidgetStateClient`、`WidgetRefresher` 的 info 客户端、`DshApi`、`UnlockClient`、`ConnectionProbe`、`AddressPicker`、`MainActivity` 的 WebView 抓取客户端全部设置 `Proxy.NO_PROXY`，局域网/Tailscale 直连不再被 VPN 的 HTTP 代理干扰；状态拉取命中 502/503/504 时同一地址等待 350ms 重试一次，仍失败再切下一通道。
- **刷新生命周期收口**：`WidgetRefreshPolicy.FLIGHT_TIMEOUT_MS` 20s → 9s；`WidgetRefresher` 失败后按 10s、20s、40s、80s、120s 指数退避并取消无效补跑；自动状态文案只在首次未知状态且看门狗未超时时短暂显示「正在连接…」，失败/锁定终稿回写真实状态与「上次 HH:mm」；手动刷新终态保留 30 秒；保持/隧道迟到重试策略不变。
- **后台刷新更及时**：`WatchService` 改为「App 可见且亮屏 10s / 退后台但亮屏 15s / 息屏 60s」节拍，统一由 `WidgetRefresher` 做并发合并、节流与退避；`WidgetRefreshScheduler` 改为 `AlarmManager.setAndAllowWhileIdle` 每约 1 分钟触发一次并由周期广播自续下一发，App 被划掉、进程被回收或常驻通知关闭时仍由系统兜底（Doze 下受系统限速）。
- **电脑端插件省电降负载（`2.1.13`）**：
  - 工作区展示只对前 12 条会话做完整日志读取，`allSessions` 全量列表仍返回所有会话但其余走轻量/缓存路径；
  - 每次构建所有重读共享 24 条硬预算（含 `activeSessions` 冷启动补扫与 `fresh=1` 强刷），超出预算的会话进入单并发后台预热队列，不阻塞本次响应；
  - 活跃会话指标过期时先返回旧缓存、由后台串行补读（`stale-while-revalidate`），读取失败静默并在后续轮询重试；
  - `/__dshgo__/widget/state` 响应缓存由 20 秒缩短到 4 秒，并发请求仍共享同一次构建。

### 验证
- 插件测试 `node --test test/*.test.mjs`：**41 项全部通过**（新增「allSessions 冷构建完整读日志 ≤24 条」预算用例）。
- Android 单元测试 `:app:testDebugUnitTest`：**16 个测试类、91 项全部通过**，0 失败 0 错误（看门狗断言更新为 9 秒并验证可显式传入更长上限）。
- Release 构建 `:app:assembleRelease` 成功：`com.beck.dshgo`、versionCode `136` / versionName `5.0.2`、minSdk 26 / targetSdk 35；APK 11,993,917 字节（约 11.44 MB），签名证书 SHA-256 `123c5b5acb05fbcb65f7205dc886e896e7f0d41edb8532d2db0e7482ec118f48`，APK SHA-256 `9d3c73d0e9cbc0828690ad8f0e7cf70a6367c8165f79b3710ae004bc41f13a0f`（与 5.0.1 同一签名证书，可覆盖安装）。
- **未完成真机回归**：发版时 `adb devices` 无已连接设备，本轮未在手机上安装 5.0.2 验证小组件后台刷新与 502 修复；设备恢复后请按 README 回归清单第 4 条确认，并重启正在运行的 `dsh web` 以加载插件 `2.1.13`。

## 2.1.13 — 2026-12-21（小组件状态端后台性能优化）

- `lib/widget-state.mjs`：会话日志完整重读从「前 64 条」收紧为前 12 条，并新增单次构建 24 条共享预算（`HEAVY_CANDIDATES` / `HEAVY_BUDGET`）；预算外及过期的活跃指标先返回缓存，由单并发后台队列 `warmSessionMetrics` 串行补读；`/__dshgo__/widget/state` 缓存 TTL 20s → 4s，仍按 `limit/all/fresh` 合并并发。
- 修复 `sessionMetrics` 可在后台队列里复用的服务参数解构；`activeSessions` 冷启动补扫计入同一预算，`fresh=1` 仍严格重读但受预算保护。
- 配套 App **5.0.2**；插件为本地 `link:` 安装时改完 `lib/` 必须重启 `dsh web` 才会生效。

## App 5.0.1 — 2026-12-21（小组件刷新卡死与后台失联修复）

修复 5.0.0 用户反馈：「桌面小组件一直卡在刷新，且 App 不在后台时似乎完全不再刷新」。versionCode `135`，插件版本保持 `2.1.12`。

### 根因
- **终稿画完仍挂着「刷新中」**：`WidgetRefresher.refresh` 在 `inFlight` 协程内部先画小组件（此刻 `inFlight.isActive` 仍为真，状态文字被追加「 · 刷新中」），随后才清 `inFlight`。如果此时没有下一次重绘（后台服务被系统回收、通知开关未开、或 App 被划掉），终稿就永远停在「刷新中 / 正在拉取会话」。
- **补跑丢失**：收尾的 `pending` 续跑在协程内部直接再次调用 `refresh()`，此时仍被判为「已在飞」而重新入队；既没有真正开新任务，又把 `pending` 置回，造成手动刷新最多卡 20 秒仍无结果。超时分支也只清了 `inFlight`，没有清 `pendingForce` / `pendingManualTunnel`。
- **后台没有兜底驱动**：小组件 `updatePeriodMillis = 0`，后台刷新完全依赖 `WatchService`（需打开「会话完成通知」）或进程存活。通知关闭、服务被回收或 App 被划掉后，就没有任何定时刷新来源。

### 修复
- **刷新生命周期重写**：`WidgetRefresher` 先以 `CoroutineStart.LAZY` 建任务、挂到 `inFlight` 后再启动；完成时在锁内先校验身份并清空 `inFlight` 与所有 pending 标志，用纯函数 `WidgetRefreshPolicy.followUp` 决策「不补跑 / 强制补跑 / 手动失败」，再画终稿。终稿重绘时 `inFlight` 已为空，不再追加「刷新中」；`待处理刷新` 真正开新任务，手动隧道刷新在排队失败或超时时会得到「刷新失败 / 超时 · 原原因」的明确终态并重绘。
- **超时收尾更干净**：`tick()` 超时同时清掉 `pendingForce` / `pendingManualTunnel` 并取消旧任务，状态回到 `Offline · 超时`，不会残留脏标志。
- **系统闹钟兜底（约每分钟）**：新增 `WidgetRefreshScheduler`，用 `AlarmManager.setInexactRepeating(ELAPSED_REALTIME_WAKEUP)` 注册 `DshWidgetProvider` 的周期广播（不申请精确闹钟权限，Doze 下由系统批量调度）。有会话/定时任务小组件才注册，全部移除即取消；App 启动、小组件 `onUpdate` / `onDeleted` / `onDisabled`、开机、覆盖安装后都会重新校准。
- **周期广播不阻塞主线程**：`DshWidgetProvider.onReceive` 处理周期广播时调用 `goAsync()`，在 IO 协程里最多等待本次刷新 8 秒并保证 `finish()`，系统可安全回收进程；通知开关打开时 `onUpdate` 直接 `WatchService.start`，不再依赖 `SessionWatcher.ensureRunning` 的 Activity 上下文。
- **可单测的调度策略**：新增 `WidgetRefreshPolicy.kt` 与 `WidgetRefreshPolicyTest.kt`（6 项），覆盖补跑、强制、手动失败终态与超时边界。

### 验证
- 插件测试 `node --test test/*.test.mjs`：5 个文件 40 项全部通过。
- Android 单元测试 `:app:testDebugUnitTest`：16 个测试类、91 项全部通过，0 失败 0 错误。
- Release 构建 `:app:assembleRelease` 成功：`com.beck.dshgo`、versionCode `135` / versionName `5.0.1`、targetSdk 35；APK 11,991,929 字节（约 11.44 MB），签名证书 SHA-256 `123c5b5acb05fbcb65f7205dc886e896e7f0d41edb8532d2db0e7482ec118f48`，APK SHA-256 `1450c5d3768328f970fe177dc01dde90f24c4e8e2769b388086d284dc401857a`。
- 真机回归：本轮构建发版时 `adb devices` 无已连接设备，**尚未在真机上安装验证 5.0.1 的小组件后台刷新**；已通过代码审查、补跑/超时策略单测与编译验证，真机现象待设备恢复后按 README 回归清单第 4 条确认。

## App 5.0.0 — 2026-12-21（首个 5.0 正式版：后台性能优化、代码整理与完整文档）

本版把 4.6.8 的隧道安全修复、4.6.9 的界面收口与统一日志诊断，连同本轮后台性能优化一起正式发布为 **5.0.0**（versionCode `134`，插件仍为 `2.1.12`，二者版本独立）。

### 后台性能与资源占用
- **小组件刷新降频并只在前台由事件流驱动**：`SessionWatcher` 的小组件心跳由 8 秒改为 15 秒，且仅在 App 前台调用 `WidgetRefresher.refresh`；后台统一交给 `WatchService` 的低频节奏（前台亮屏 15 秒、后台亮屏 60 秒、息屏 60 秒一拍，且息屏每 2 拍、后台亮屏每拍才真正拉取一次），不再前后台两套循环重复拉取。
- **列表重建广播不再每拍重复发**：`WidgetRefresher` 在节流窗口内（已有请求在飞或距上次开始不足间隔）只做必要的轻量更新，不再每次都调用 `DshWidgetProvider.update()` 触发列表重建；只有真正完成拉取或系统要求刷新时才推送。
- **没有桌面小组件时零开销**：`DshWidgetProvider.update()` 先检查 `AppWidgetManager` 是否真的存在实例，没有实例直接返回，不再每拍读取磁盘缓存与签名。
- **通知写入去重**：`NotificationCenter.updateForeground` 以「通道标签 + 摘要内容」为键，内容未变化时不再每 15 秒重建并提交常驻通知；系统清掉通知后仍由 `reassertForeground` 的缺失分支重建。
- **网络切换抖动合并**：`WatchService` 的 `onAvailable` 回调改为 1.2 秒去抖后再强制刷新，Wi-Fi 与蜂窝同时就绪时只刷一次；`onDestroy` 取消未执行任务。
- **网络客户端复用**：`WidgetRefresher.syncAddressesFromPc` 不再每次成功探测都新建 `OkHttpClient`，改为复用一个懒加载实例；`WidgetStateClient.physicalClient` 按 `Network` 缓存绑定物理网的派生客户端，网络不变时不重复派生。
- **固定地址不再重复 TCP 探活**：`WidgetStateClient.reorderByReachability` 在上次成功地址仍可用时直接把它排到最前，不再对全部候选并发建立 600 ms 的 socket 探测；真实 HTTP 拉取失败时再回退到可达性探测。
- **注入脚本去掉永久轮询**：`PageInject` 侧边栏脚本移除常驻 `setInterval(restore, 700)`，改为 60 ms 去抖 + 按需重试（仅在仍有未生效项时 350 ms 后补一次），`MutationObserver` 只对面板行属性变化与相关节点新增调度，显著减少 WebView 空闲期 JS 开销。

### 功能与界面（4.6.8 / 4.6.9 合并交付）
- **隧道不抢其它 VPN、停用后不自启**：看门狗/网络变化/回前台/小组件等自动路径只认 `wants`；`TsBuilder.establish()`、`onStartCommand`（含系统 null intent 复活）、`onCreate` 三重校验用户意图与其它 VPN；`onRevoke` 撤销 `wants` 并彻底让行；`START_STICKY` 改 `START_NOT_STICKY`；`ACTION_STOP` 立即断开 tun，服务不在时不再为停用而复活服务；点击启用后的重复 START 抖动一并修复。详见下方 4.6.8 条目。
- **侧边栏取消固定即时隐藏**：固定列表加载与每次更新时直接维护 `<style id="dshgo-sidebar-hide">`，进入会话页首屏（rail 收起态）即生效，不再需要先展开并点一次面板。
- **三项分段设置同行显示**：`SegmentedControl` 在选项 ≤3 时单行等宽；解锁方式四项仍为 2×2。
- **隧道管理页只留主状态**：移除页面内长说明与独立分享按钮，右上角信息图标直达「日志与诊断」；长说明集中到诊断页「排查说明」。
- **统一日志与诊断**：旧设置诊断区（小组件状态卡、崩溃卡、旧按钮组、通知区事件流诊断）与启动崩溃弹窗全部移除，改为「排查 → 日志与诊断」唯一入口，包含运行状态、统一事件日志、崩溃与退出记录（可展开查看）、排查说明、分享日志（系统分享面板生成诊断包）与需二次确认的清空日志。删除旧的 `Diagnostics` 数值 jsonl；物理网绑定、隧道网络变化/建 VPN 写入 `EventLog`。
- **日志自动限长**：事件日志约 200 条 / ≤64KB（单条 ≤600 字符）；进程退出记录最多最近 10 条（每条 tombstone ≤48KB）；Java 崩溃记录仅保留 1 份（≤64KB），超出自动清理最旧记录。

### 代码整理与文档
- 删除无任何引用的死代码 `data/SecretStore.kt`、`ui/DshIcons.kt`，移除仓库根历史临时脚本 `tmp_new_clip.js`（均走系统回收站）。
- `.gitignore` 新增 `.local/`，避免把本机工具状态当成源码提交。
- 重写根 [`README.md`](./README.md)：功能详解、仓库结构、工作原理图、插件端点与配置、Android 构建（JDK/SDK/签名/AAR 路径）、测试与真机回归清单、发版流程、安全须知与许可致谢。
- 版本统一：`android/app/build.gradle.kts` versionCode `134` / versionName `5.0.0`；`package.json` 的 `dshgo.appVersion` 与 `version.json` 同步为 `5.0.0`。

### 验证
- **插件测试**：`node --test test/*.test.mjs`，5 个测试文件 40 项全部通过（auth/discovery/proxy/version/widget-state）。
- **Android 单元测试**：`:app:testDebugUnitTest` 通过，15 个测试类 85 项，0 失败 0 错误 0 跳过（含更新后的 `PageInjectTest` 断言：注入脚本包含按需恢复逻辑且不再包含 `setInterval(restore`）。
- **Release 构建**：`:app:assembleRelease` 成功；APK 11.43 MB，`com.beck.dshgo` versionCode `134` / versionName `5.0.0`，targetSdk 35；签名验证 DN `CN=BeckChiang, OU=dshgo, O=dshgo, L=Shanghai, ST=Shanghai, C=CN`，证书 SHA-256 `123c5b5acb05fbcb65f7205dc886e896e7f0d41edb8532d2db0e7482ec118f48`；APK SHA-256 `df4aa53e461b77221a871eacab3e6bede2e57415898e304ddd27be909f54bce5`。
- **真机安装与回归（Android 15，2256×2504，USB adb）**：`adb install -r` 覆盖安装成功并启动；连接页正常显示设备与局域网通道 `192.168.31.222:3081`、插件 `v2.1.12`、29 ms；点进会话页后首屏 rail 只显示已固定入口，展开侧栏为「插件 / 自动化任务 / Aris_Dsh / Aris_Wiki / 更多」，确认去掉常驻轮询后的新注入脚本仍能即时隐藏未固定面板。隧道停用不自启、让行 Clash、冲突拦截、隔离、精简设置/隧道页与统一日志诊断页已在 4.6.8 / 4.6.9 真机验证（见下方条目）；本轮优化中的耗电与长期后台收益未做电池仪长测，仅完成代码审查、单测与最终版安装冒烟。

## App 4.6.9-beck — 2026-12-21（冰川珠贝实验版 · 侧边栏即时隐藏、三项设置同行、隧道页精简与统一日志诊断）
- **侧边栏取消固定的入口打开即隐藏**：之前取消固定的面板只在展开侧栏、手动点过面板按钮之后才隐藏，所以每次重进会话/刷新都要先点一次。现在注入脚本在启动读取已保存的固定列表、以及每次 `push` 更新固定列表时，直接生成并维护 `<style id="dshgo-sidebar-hide">` 隐藏样式（按面板行 `aria-label` 匹配），收起护栏（rail）状态下首屏即隐藏；重新固定时同步移除对应规则，不需要再点一次。
- **三项设置同行显示**：`SegmentedControl` 改为选项数 ≤3 时单行等宽排布，4 项（解锁方式）仍保持两行两列；深浅色、会话内界面布局的三项不再出现末项单独换行。
- **隧道管理页只留主状态**：去掉标题下长说明、底部登录状态说明与独立的「分享诊断日志」按钮，仅保留主状态卡与一行主要原因提示；右上角改为信息图标，点按直接进入统一的「日志与诊断」页，原来分散的长篇解释（隧道让行边界、登录状态持久化、会话事件流、日志保留上限）合并到该页的「排查说明」。
- **统一日志与诊断入口**：设置里的旧诊断区（小组件状态卡、崩溃记录卡、查看/分享/重新采集按钮、通知区事件流诊断与复制信息）和启动时的崩溃弹窗全部移除，替换为「排查 → 日志与诊断」单一入口；新页面含运行状态（隧道/小组件/会话事件流）、统一事件日志、崩溃与退出记录（可展开查看原文）、排查说明，以及「分享日志」（系统分享面板，诊断包）与「清空日志」（需再点一次确认）。删除旧的 `com.dsh.remote.Diagnostics` 数值 jsonl；`SecureStore` 的物理网络绑定与 `TailscaleVpnService` 的网络变化、建 VPN 等事件统一写入 `EventLog`。
- **日志不会无限增大**：事件日志单文件上限 64KB，超过后自动裁剪为最近约 200 条，单条消息截断到 600 字符；进程退出记录最多保留最近 10 条（每条 tombstone 最多 48KB），Java 崩溃仅保留 1 份（最多 64KB），超出自动清理最旧的记录。
- **验证（本机真机 adb + 调试构建 CDP 实测，最终版为关闭远程调试的 release）**：
  - 侧边栏：冷启动进入会话页，rail 收起状态首屏即只显示已固定的 4 个入口，7 个未固定入口（插件市场/IM机器人/画廊/代码评审/OPS 资源观察台/免费搜索/记忆系统）计算样式均为 `display:none`；展开侧栏后同样只剩 4 项；实测取消固定「自动化任务」后保存列表更新且入口立即消失，再从「更多」重新固定后入口恢复、隐藏规则同步移除，设备上的固定列表已还原。
  - 设置：深浅色（跟随系统/浅色/深色）与界面布局（自动/手机/宽屏）均为单行三项；解锁方式保持 2×2；「排查」分组只剩「日志与诊断」一张入口卡。
  - 隧道页：只保留状态卡、一行冲突提示与四个操作按钮，右上角信息按钮实测可打开「日志与诊断」页。
  - 日志页：运行状态、统一事件日志（显示约 200 条 / ≤64KB）、崩溃与退出记录（最近 10 条，可查看）、排查说明四块均正常展示；「分享日志」调起系统分享面板并生成「Fnh Go 诊断包」；点一次「清空日志」仅变为「再点一次确认清空」，不会误清。
  - 构建与测试：`testDebugUnitTest assembleRelease` 通过，15 个测试类 85 项全部通过、0 失败；release 包已验签并覆盖安装（`versionCode 133` / `versionName 4.6.9-beck`），远程调试开关已恢复为 `BuildConfig.DEBUG`。

## App 4.6.8-beck — 2026-12-21（冰川珠贝实验版 · 修复停用后自启与抢占 Clash）
- **停用后自己启动（根因）**：`TsTunnel.autostart` / `recoverOnNetworkChange` / `WidgetRefresher.manualTunnelCheck` 原先用「`!wantsTunnel && !everConnected`」当门槛，只要设备曾经连通过（`everConnected=true`），用户点停用写入 `wants=false` 后，隧道一断开导致的默认网络变化（onAvailable）、看门狗、回前台、小组件刷新仍会立刻把服务重新拉起（实测停用后 27ms 即自动重建）。现在所有自动拉起路径一律只认 `wantsTunnel`；`setWants` 改用 `commit()` 同步落盘。
- **抢占 Clash（根因）**：只用 `TsTunnel.start()` 前置检查 `otherVpnActive` 不够。Go 引擎自身在 `WantRunning=true` 时会再次调用 `TsBuilder.establish()`，而 `onStartCommand`（含系统用 null intent 复活服务）、`onCreate` 都不查用户意图和其它 VPN；另外 `onRevoke` 只复位 WantRunning、不清 `wants`，下一次网络回调又把槽位抢回（系统 Vpn 日志实测 `Switched from clash.meta to com.beck.dshgo` 仅隔 25–116ms）。现在：
  - `TailscaleVpnService.TsBuilder.establish()` 在 `b.establish()` 之前强制校验：`!wantsTunnel` 或 `otherVpnActive` 直接返回 null，绝不调用系统建立。
  - `onStartCommand` 对 START / null intent 校验 `wants` 与 `otherVpnActive`，不满足则忽略并停服务；异步启动命令在置 `WantRunning=true` 前后都复检；`START_STICKY` 改为 `START_NOT_STICKY`，系统不再自动复活服务。
  - `onCreate` 在引擎打开后若用户已停用则复位 `WantRunning=false`；`onRevoke` 回调 `TsTunnel.onRevoked()` 撤销 `wants` 并记录事件，彻底退让给其它 VPN。
  - `TsTunnel.start()` 改为放行后才写入 `wants=true`，被其它 VPN 挡下时不留「待命」意图，对方关闭后也不会未经用户同意自动接管。提示文案改为「停用其它 VPN 后回到隧道页点启用」。
- **停用有时不生效**：`ACTION_STOP` 先用 `close()` 立即断开 TUN 并 `stopSelf()`，队列里的 `setWantRunning(false)` 保证最终落定；服务不在时 `TsTunnel.stop()` 不再为了停用而 `startService` 复活服务，改为后台线程直接复位引擎 WantRunning 并兜底 `stopService`。
- **点启用时的重复启动抖动**：`TsTunnel.start()` 放行后写入 `PREF_REBUILD` / `PREF_AUTOSTART` 时间戳，隧道页 1.2 秒轮询里的 `ensureTunnel()` 不再在点击后立刻补发第二个 START（此前会出现 tun0 刚建立就被停掉重建为 tun1）。
- **停用后的状态文案**：用户已停用且没有其它 VPN 占用时，状态显示「未启用」、标签显示「已停用」，说明改为「隧道已停用，不会自动重连。需要时点『管理』进入隧道页，再点『启用隧道』」，不再误显示「未连接 · Running」。
- **验证（本机真机，Android 15 / 2256×2504，adb 实测）**：
  - 停用：点击「停用」后日志依次为 `tunnel.stop|user` → `vpn.service|stop command` → 系统 `Vpn: setting state=DISCONNECTED, reason=agentDisconnect`；随后等待 70 秒、按 HOME 再回前台、灭屏再亮屏并回前台，均未再出现 start requested / Established by com.beck.dshgo，进程号不变。
  - 抢占/让行：FnhGo 隧道建立后启动 Clash Meta，系统 `Vpn` 日志 `Switched from com.beck.dshgo to com.github.metacubex.clash.meta` 并在 Clash 侧 `Established ... on tun0`；FnhGo 同时记录 `vpn.service|revoked by system` 与 `tunnel|revoked: yielded to other VPN, wants=false`，之后 60 秒以上无重建、无 Established by com.beck.dshgo，Clash 界面显示运行中并已转发流量。
  - 冲突拦截：Clash 运行期间在 FnhGo 隧道页点「启用隧道」，界面提示「检测到其它 VPN（如 Clash）正在运行，请先停用它再启用隧道」，日志无 start requested，系统 Vpn 日志仍为 Clash 的 Established。
  - 启用：无其它 VPN 时空闲状态点「启用隧道」，只出现一次 `tunnel.start|user` / `start requested` / 一条 `start command`，系统 `Established by com.beck.dshgo`（不再有隧道页轮询补发的第二条 START）；`TsTunnel.start()` 记录时间戳后，轮询只做状态刷新。
  - 停用回归（最终版）：隧道已建立后点「停用」，系统立即 `DISCONNECTED reason=agentDisconnect`，随后 28 秒内无任何启动/重建事件；界面回到「未连接 / 未启用」。
  - 构建与测试：`testDebugUnitTest assembleRelease` 通过，15 个测试类 85 项全部通过、0 失败；最终 APK 已 `adb install -r` 覆盖安装（versionCode 132 / versionName 4.6.8-beck）并完成上述启用→停用→Clash 接管/重启回归。手机最终状态：Clash Meta 运行中（已转发流量），FnhGo 隧道保持停用且无自动启动。

## App 4.6.7-beck — 2026-12-21（冰川珠贝实验版 · 第七轮验收修复：隧道让行、页面唤醒与界面收口）
- **不再关闭/抢占其它 VPN**：`TsTunnel.otherVpnActive` 同时检查 `activeNetwork` 与全部网络并用 ownerUid 排除自己；`TsTunnel.start` 在拉起服务前统一拒绝并保留「想连隧道」意图，不再出现拉起服务或系统授权把正在使用的 Clash 等 VPN 顶掉的情况；`TunnelLoginActivity` 根据启动结果给出明确提示，对方关闭或网络恢复后仍由看门狗/网络回调自动补起隧道。
- **设备列表不再自动跳进 DSH**：`autoConnectNow` 只服务于已经在 DSH 会话内的重连/补路；停留在设备列表、添加设备页或锁屏时只做探测与状态刷新，不自动连接或切页；主动返回设备列表时取消进行中的自动选路任务。
- **宽屏刷新按钮分置**：左列设备列表表头新增「刷新全部设备」图标按钮；展开后的右侧设备详情底部改为整宽「刷新当前设备」按钮；窄屏保持每张设备卡内单设备刷新 + 底部整条刷新全部。
- **设置重构**：移除「连接」分组（入口地址、连接管理与更改入口），设备与地址统一在设备列表管理；内嵌隧道管理置顶显示；「外观」新增「深浅色」三选一（跟随系统 / 浅色 / 深色），立即生效并持久化，主界面与内嵌隧道页同步应用。
- **顶栏可主动收起**：展开状态的 DSH 状态胶囊在最右侧新增 ×「收起状态栏」，点击同时收起通知面板并隐藏顶栏，下沿拉手保留以便再次展开；上次自动折叠行为不变。
- **进入会话主动唤醒 DSH 连接**：回前台、切网恢复、页面首帧/载入完成、复用旧页面后主动向前端补发 `online`/`focus` 事件，并在侧栏仍显示「连接异常，点击立即重连」时替用户点击一次；页面水合后再补一次确认，解决进入主界面仍显示未连接、必须手点重新连接的问题。
- **小组件连接成功却显示未连接**：内嵌 Tailscale 的 TUN 建立成功后立即回调强制刷新小组件；失败冷却期内每 5 秒补试一次（最多 4 次），覆盖切网/冷启动时拉取早于隧道就绪的情况；手动刷新与强制刷新仍绕过退避节流。
- **与 Clash 共存边界**：Android 同一时刻只允许一个系统 VPN；Clash 使用 VPN/TUN 模式时 FnhGo 内嵌隧道保持待命、不抢占也不关闭 Clash，Clash 停用后自动恢复。若需真正同时使用，请让 Clash 以 HTTP/SOCKS 代理模式运行（不启用 VPN/TUN），由 FnhGo 独占 VPN 通道；或把 Tailscale 部署到路由器。
- **验证**：`testDebugUnitTest assembleRelease` 构建成功，15 个测试类 85 项全部通过；本环境未连接 Android 真机/模拟器，真机界面与切换行为待验收。
- 兼容版号 `versionCode 131`、`versionName 4.6.7-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.6-beck — 2026-12-21（冰川珠贝实验版 · 修复「检查不到更新」）
- **根因**：App 原先只从 jsDelivr 标签元数据、npm 镜像和 GitHub Releases API 拼版本号。实际核对发现 jsDelivr 元数据停在 `4.6.2-beck`（且 tags 路径直接 404），npm 镜像 `@xiazhi88/dshgo` 是上游包，停在 `2.0.5 / appVersion 4.4.3`；网络访问不到或限流 GitHub API 时，最高只拿到 `4.6.2-beck`，比当前版本旧，于是页面显示「已是最新」。同时 fork 的默认分支 `main` 落后于发布分支 `fnh-go`，本版发布时已将 `main` 快进到 `fnh-go` 当前提交。
- **版本清单成为事实来源**：`UpdateCheck` 新增读取仓库根目录 `version.json` 的三个入口——jsDelivr 默认分支镜像（`@main/version.json`）、raw GitHub 默认分支（带时间戳绕过缓存）、Release 固定资产 `releases/latest/download/version.json`；发版时同步更新 `version.json` 并主动 purge jsDelivr 默认分支清单，再把它作为 Release 资产上传。（实测 `@fnh-go` 分支在 purge 后仍返回旧缓存，而 `@main` 立即刷新，所以清单统一读默认分支。）
- **并行查询与取最高版本**：六个来源并行请求、总预算 12 秒，按逐段数字比较取最高版本，任一慢源/失效源不再拖住整体；APK 下载地址仍统一用固定资产 `FnhGo-latest.apk`。
- **不再拿旧缓存冒充最新**：所有来源都查不到时返回「不知道」，手动检查明确显示「检查失败」，自动检查保持静默并在下次启动重试；查询失败不写入 24 小时节流时间戳。
- **元数据同步**：`package.json` 的 `dshgo.appVersion` 同步为 `4.6.6-beck`；新增 `manifestVersion` 与滞后源对抗的单测。
- 兼容版号 `versionCode 130`、`versionName 4.6.6-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.5-beck — 2026-12-21（冰川珠贝实验版 · 第五轮验收修复：双地址槽位与隧道保护）
- **新设备自动选路默认关闭**：首次引导与“添加设备”的空白新设备页不再继承旧的自动选路开关，默认关闭，由用户主动打开；连接时把该选择写回全局设置，自动选路的后台判断同样以默认关闭为准（`AutoRoute.isAutoRouteEnabled`）。
- **局域网与隧道双地址槽位**：连接记录新增地址角色（`lan` / `tunnel`，旧记录按地址自动推断），每台设备最多保存一个局域网地址和一个隧道地址。新建设备弹窗按缺少的角色显示「添加局域网地址」或「添加隧道地址」，两者都已配置时隐藏添加入口并提示已达 2 个地址上限；保存时保留角色，标签、地址框与状态颜色按角色区分。
- **切换网络不再丢失隧道**：设备窄卡与内屏右侧通道卡始终列出该设备已配置的全部地址（局域网与隧道各自显示状态），不再因当前网络环境只用单行展示而把隧道藏掉；插件回报、探测纠偏与发现同步只自动更新局域网地址，绝不改写已配置的隧道地址（含 MagicDNS/自定义域名）；剪除不可用地址时同步清理历史记录，避免旧地址复活；局域网判断精确到 `172.16–31`，不再误判 `172.2.x` / `172.20+`。
- **与 Clash 等其它 VPN 的共存边界**：Android 同一时刻只允许一个 `VpnService`，Clash 的 VPN/TUN 模式与 FnhGo 内嵌 Tailscale 无法同时建立。本版沿用“待命不抢占”策略：检测到其它 VPN 占用时显示「未连接 · 其它 VPN 正在运行（如 Clash）」，不强行抢建；对方关闭或切换网络后自动恢复隧道。若需同时使用，请让 Clash 改用 HTTP/SOCKS 代理模式（不启用 VPN/TUN），或把 Tailscale 放到路由器上。
- **验证**：新增 `ChannelRoleTest` 覆盖旧数据角色推断、显式角色保留与 RFC1918 精确判断；JVM 单元测试 15 个测试类、83 项全部通过；本环境未连接 Android 真机/模拟器，真机外观与交互待验收。
- 兼容版号 `versionCode 129`、`versionName 4.6.5-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.4-beck — 2026-12-21（冰川珠贝实验版 · 第四轮验收修复：网络自愈、小组件刷新与设置统一）
- **网络环境即时刷新与自动恢复**：切网、回前台或系统回调新网络时统一走 `onNetworkEnvironmentChanged`——无可用网络立即把全部通道标成「当前没有可用网络 / 无法连接」；恢复联网后主动探测全部连接、回填状态并自动选路，同时立即尝试拉起/重建内嵌隧道；隧道建立期间自动补探两轮（4.2 秒后），无需手动关开 VPN 或重进 App。`WatchService` 的网络回调同步改用 `recoverOnNetworkChange`。
- **隧道占用判定修正**：`TsTunnel.otherVpnActive` 改为遍历全部网络而不是只看 activeNetwork，并用 `NetworkCapabilities.ownerUid` 排除自己的 VPN（API 29 以下以 VpnService 存活标志近似），不再把自己未建 TUN 的服务误判成“别的 VPN”，也不会在网络切换瞬间漏掉占用槽位的其它 VPN；`ensureTunnel` 与 `autostart` 共享节流时间戳。
- **小组件刷新键重做**：右上角原来的无字小图标换成带图标和「刷新」文字的圆角胶囊按钮（浅色蓝底蓝字、深色海军蓝底亮蓝字，深浅主题自动适配），一眼可见、点击目标更大。点击后先显示「正在检查隧道…」，检查/尝试重连隧道后再强制拉取会话（手动刷新绕过失败退避节流），并在小组件底栏实时显示「正在拉取会话 · 隧道状态」与最终结果（已刷新 / 需要解锁 / 刷新失败 + 隧道已连接、重连中、未启用、其它 VPN 占用待命等），20 秒后恢复常规通道状态。
- **设置所有板块统一为珠母玻璃风格**：对齐内嵌 Tailscale 隧道的视觉语言，连接（入口地址、连接管理）、会话内界面（布局分段、缩放滑杆与重置、屏幕常亮）、通知（开关与通知/事件流/诊断详情）、安全（解锁方式）、会话小组件显示哪台电脑（单选设备）、版本与更新（版本状态标签、检查更新、下载进度、安装/取消）、重置（清除登录与缓存确认）全部改用 `glacierGlass` 圆角玻璃卡、圆形玻璃图标、冰晶描边、`GlacierPrimaryButton` / `GlacierSecondaryButton` / `GlacierTag` / `GlacierSwitch` / `GlacierSlider`，移除这些区域遗留的 Material 默认面与硬编码 DshColor；所有分组、开关、选项、回调与既有功能保持不变。诊断分组此前已统一，本次延续同一规范。
- 兼容版号 `versionCode 128`、`versionName 4.6.4-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.3-beck — 2026-12-21（冰川珠贝实验版 · 第三轮验收修复：交互与耗电）
- **顶部状态条自动隐藏**：进入会话页后，冰川状态胶囊 3.5 秒无操作自动收起，WebView 内容随 `animateDpAsState` 平滑顶到状态栏下（不再永久留出 56dp 空带）；点击或下拉顶部居中的珠母小把手即可唤回，打开通知面板、设置、切换首页、刷新、语音等操作期间保持展开。面板/设置/加载/错误态不被隐藏。
- **让顶部可下拉**：`GlacierStripHandle` 除短按外支持向下拖动 ≥18dp 唤回状态条（带确认震动），不干扰页面滚动与点击。
- **左侧栏隐藏面板恢复修复**：原恢复脚本用一次性 `applied` 标记，在移动端侧栏首次打开/按钮尚未渲染或点击未生效时就把面板记为已恢复，之后彻底不再尝试。现在改为「有界重试」：DOM 变化 60ms 防抖 + 700ms 兜底重扫，同一面板点击后 1.2s 内不重复点，面板真正从列表消失即停；手动固定/取消固定仍实时写回原生 SharedPreferences。首次打开抽屉即恢复上次隐藏状态。
- **确认震动反馈**：新增 `performGlacierHaptic`（Android 11+ `CONFIRM`，旧版 `VIRTUAL_KEY`），接入主/次/图标按钮、通道行、设备行/摘要卡、刷新/编辑控件与顶部下拉把手；禁用态不震动。
- **后台耗电优化**：`WatchService` 看门狗从固定 15s 一拍改为按状态自适应——App 前台且亮屏 15s 一拍（小组件刷新仍 60s、快照由前台 8s 心跳兜住），后台亮屏 60s 一拍并刷新小组件，息屏 60s 一拍、小组件刷新降为 120s；`SessionWatcher` 小组件心跳后台从 8s 降到 120s，WS 降级轮询在后台从 3s 降到 15s（实时 WS、通知与事件流不受影响，回前台自动恢复原节奏）。
- **设备列表刷新状态区分来源**：每张设备卡/内屏右侧通道卡的刷新按钮只探测当前设备，底部按钮「刷新当前设备」只标记当前设备通道为「检查中…」；「刷新全部设备」才显示全局「正在检查全部设备…」/所有通道检查中。窄屏副标题显示「正在检查 X、Y…」而非笼统的正在检查各台电脑；正在刷新中的断联通道也显示「检查中…」而不是继续「断联」。编辑保存/网络切换仍触发全部设备重探。
- 兼容版号 `versionCode 127`、`versionName 4.6.3-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.2-beck — 2026-12-21（冰川珠贝实验版 · 第二轮验收修复）
- **设备编辑弹窗换肤**：`DeviceDialog` 从 Material AlertDialog 改为全屏感珠母玻璃 Dialog：固定头部（渐变编辑徽标、设备名、通道数与玻璃关闭按钮）、可滚动的通道玻璃卡（当前通道渐变描边 + `当前使用` 标签、玻璃地址输入框、状态色点与延迟、插件/密码/dsh web 附加信息）、玻璃「再加一条地址」入口、玻璃按钮组的「获取电脑端局域网地址」（异步发现、Cookie 搬运逻辑原样保留）、填入/新增局域网地址按钮、设备名输入、两段式删除确认；底部固定「删除设备/确认删除」与「保存」。改名、改地址、删除全部、添加通道逻辑保持不变。
- **内嵌 Tailscale 状态卡与隧道管理页换肤**：设置页 `TsTunnelSection` 改为状态玻璃卡（盾牌徽标、状态 + 已连接/未连接标签、账号登录态、仅已连接时显示本机地址条、错误/hint 提示、`管理` 次按钮）；独立 `TunnelLoginActivity` 的 `TunnelScreen` 从旧 Scaffold/Button 改为极光背景 + 珠母玻璃主状态卡（TUNNEL STATUS、隧道已建立/未建立/其它 VPN 正在接管、引擎状态、登录状态、隧道状态、本机地址、状态与错误提示、待登录链接玻璃框）+ `GlacierPrimaryButton`/`GlacierSecondaryButton`/`GlacierIconButton` 操作组，VPN 授权、启动/停用、登录/退出、诊断日志逻辑原样保留。
- **通知面板换肤**：`NoticePanel` 由 Material Surface 改为 24dp 珠母玻璃浮层：NOTIFICATIONS 眉题 + 标题 + 条数标签 + 「清空」按钮；未授权通知时显示玻璃提示卡与「开启通知」渐变按钮；空态玻璃铃铛；通知列表改为玻璃行卡，状态光晕点按结果区分在线/错误，回答完成/出错、相对时间与详情文字保留。
- **设置内诊断分组换肤**：`DiagnosticsSection` 改为「小组件」状态玻璃卡（`WidgetRefresher.statusText` + 最近成功主机）和崩溃记录玻璃卡（状态圆形徽标、展开区记录与最近事件、查看/收起、分享日志、重新采集退出原因）。
- **修复 DSH 顶部状态胶囊遮挡页面**：`StripHeight` 从 44dp 修正为 56dp，与 `GlacierStatusStrip` 实际内容高度（4dp + 46dp + 6dp，不含状态栏）一致；WebView 顶部预留高度随之增加 12dp，不再被胶囊压住。
- 兼容版号 `versionCode 126`、`versionName 4.6.2-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.1-beck — 2026-12-21（冰川珠贝实验版 · 第一轮验收修复）
- **系统桌面图标修正（F 占比过大）**：根因是 4.6.0 把同一枚带背景+F 的 512 圆角瓦片同时放进了自适应图标的 background 与 foreground 层，系统只显示 108dp 图层的中央 72dp，整枚图标被等比放大 1.5 倍。现在按 Android 自适应规范重新生成：背景层为 108dp 全出血极光底（无 F、含星环光丝），前景层为透明底、只保留居中 F，F 在可见区 72dp 内宽约 46.7%，与确认稿 candidate-3 一致；单色主题矢量按同一比例变换，mdpi–xxxhdpi 传统方形/圆形 PNG 也按新比例重新导出（`work/2026-12-21-fnhgo-icon-fix/gen_icons.py` 可复现）。桌面图标改动后需等桌面缓存刷新或重新添加图标才看到最新外观。
- **设备列表「+ 添加」改为空白新设备**：此前它复用了 SetupScreen 的初始地址回填，一点添加就出现已有地址。现在新增 `setupForAdd` 状态：从设备列表添加时两个地址输入框留空、不读回填，保存/连接逻辑与原有自动选路开关不变；从设置改地址仍回填当前入口。添加页的左上角取消、系统返回键与连接失败后的返回都回到设备列表，不再直接跳回 DSH 会话。
- **加强冰川珠贝视觉对比度（回应“没看到明显变化”）**：连接首页的设备卡片/当前通道卡片提高玻璃底色与高光、加强冰晶描边与当前通道左侧流光、状态点加光晕、地址与主标题加粗/提亮，在线/需解锁/断联三态更醒目；设置抽屉的分组卡片提高底色与 1px 冰晶描边、控件描边更清晰，浅色下玻璃层次更明显、深色下卡片与极夜间底色区分更明显。未改动 JS/WebView 会话正文主题（仍在后续版本）。
- 兼容版号 `versionCode 125`、`versionName 4.6.1-beck`；仍为实验验收包，5.0 待维护者确认。

## App 4.6.0-beck — 2026-12-21（冰川珠贝实验版，待验收）
- **冰川珠贝视觉设计落地（实验版）**：根据已确认的 11 张预览稿，把 App 的 Compose 原生壳层从旧 Material 蓝白升级为「浅色·冰原晨光 / 深色·极地夜空」两套独立主题。新增 `Theme.kt` 的 `GlacierColors` 令牌与 `theme/Glacier.kt` 组件：极光渐变背景（柔光、同心光环、深色细星）、珠母玻璃卡片（半透明渐变底 + 冰晶描边 + 柔影）、蓝→青渐变主按钮、玻璃次按钮/图标按钮、珠光开关与滑杆、渐变进度胶囊、状态标签与浮空状态胶囊顶栏。
- **启动图标换为确认稿「冰川珠贝」**：沿用三块 F 轮廓，深蓝→青绿极光底 + 同心光环 + 细星，珠白渐变玻璃块面与青蓝强调块；同步 mdpi–xxxhdpi 方形/圆形传统图标、自适应背景/前景层（108dp）与 `docs/app-icon.png`；App 内品牌徽标改为同一枚 `ic_brand_glacier`（欢迎页、连接页、连接中、锁屏同步使用）。
- **连接首页全新实现**：窄屏/外屏单栏——品牌头（新版徽标、Fnh Go、副标题、设置与添加按钮）、按设备归并的珠母玻璃卡片（当前通道渐亮描边 + 流光、在线青绿 / 需解锁暖金 / 断联玫红、当前胶囊、编辑入口）；展开态（可用宽度 ≥600dp 且非竖折半开）自动切换双栏——左侧「我的电脑」可选列表，右侧当前电脑的明细、全部可用通道、刷新按钮与状态探测说明。保持原有自动选路、通道折叠规则、编辑/删除/扫码等逻辑与文案。
- **引导页、连接中与锁屏统一珠贝风格**：SetupScreen 改为极光背景 + 玻璃表单卡 + `GlacierTextField` + 珠光自动选路开关 + 渐变主按钮/玻璃扫码按钮；LockScreen 改为 118dp 珠母光环 + 渐变锁徽章、玻璃输入框与统一按钮；DshLoadingOverlay / ConnectingScreen 换极光与珠母底。
- **会话顶部状态胶囊**：`DshStatusStrip` 接入 `GlacierStatusStrip`（圆角珠母胶囊：首页、在线光点、等宽主机地址、通道标签、未读角标、语音/刷新/设置）。
- **设置抽屉初步换肤**：顶角 30dp 圆角渐变珠贝抽屉、自绘拖拽条、品牌副标题；分组标题加蓝青渐变竖条；卡片底色适配浅/深、分段控件选中态改蓝青渐变、开关与缩放滑杆改用 `GlacierSwitch` / `GlacierSlider`。
- **适配基础**：新增 `GlacierAdaptive.kt`（Jetpack WindowManager `WindowInfoTracker`）在最外层提供窗口形态：可用宽度 ≥600dp 判定展开态，识别横竖屏与半折叠；连接首页已按展开态切双栏，为后续设置双列、半折叠上下分区预留统一入口。
- **已知边界（本实验版待真机验收/继续补齐）**：本机当前无 Android 真机连接，仅完成编译与构建验证，未做真机安装验收；会话正文仍在 WebView 内由 DSH 原生页面渲染（本轮未注入冰川主题 CSS，预览中的气泡/输入栏配色为下一步）；设置抽屉在展开态仍为单列、尚未实现预览 07 的双列悬浮面板；半折叠悬停的 WebView 上下分区与铰链安全内边距（预览 09）、外屏紧凑字号与横屏专项优化（预览 08/10）尚未落地；5.0 正式版号需你验收确认后再升级。

## App 4.5.12-beck — 2026-12-20
- **全新启动图标（基于原图标优化）**：保留原来三块式 F 字标的轮廓与「蓝块点缀」识别特征，把扁平灰蓝升级为立体磁贴质感——深空蓝渐变底 + 三处柔和光晕，横条与竖条改为银白纵向渐变并带投影，右下强调块改为青→蓝渐变并带青色外发光与玻璃高光；小尺寸下依然清晰。
- **自适应图标全链路更新**：`mipmap-anydpi-v26` 的方形/圆形图标改用新的渐变背景层 + 透明前景层（不再依赖白底），并同时声明 Android 13 主题单色图标；`mdpi`–`xxxhdpi` 五个密度同步生成新的方形与圆形传统图标（48dp 原生渲染，圆角/圆形裁切）。
- **App 内品牌标记同步焕新**：`ic_brand_f` 矢量升级为完整「深空蓝渐变圆角底 + 银白/青蓝 F」徽标（含渐变与径向柔光），欢迎页与顶部栏的标记直接呈现新版徽标，不再套灰色方框。
- 新增可复现的矢量渲染脚本 `tools/make-launcher-icons.py`（Pillow + numpy，超采样渲染，`--theme A|B` 可选深空蓝 / 冰白石墨两套），并生成 `docs/app-icon.png` 512px 预览图。
- 当前无 Android 真机连接，未做真机桌面安装验证。

## App 4.5.11-beck — 2026-12-20
- **修复离线时小组件一直显示「正在加载」**：以前事件流脉搏（每 8 秒）、定时 tick（每 15 秒）与节流分支都会无条件调用 `updateAppWidget` + `notifyAppWidgetViewDataChanged`；后者每次都会清空桌面端的列表行缓存并重新向 `RemoteViewsService` 要数据，重载期间行上是系统默认的「正在加载…」占位。局域网与 Tailscale 两个通道都连不上时缓存不再变化，这个循环却一直在转，于是桌面反复甚至一直停在加载态，明明本地还存着上次的会话快照。
- **改为变化驱动推送**：小组件按实例记住上次真正推送的静态内容与列表签名——静态内容没变不调 `updateAppWidget`，列表结构（行、顺序、标题、摘要、状态）没变不调 `notifyAppWidgetViewDataChanged`；只通知真正变化的实例、真正显示的那一页列表，延迟重绘广播也只带这些实例。缓存仍在后台更新，真正变化时（例如切页、切工作区、新快照到达）照常立即刷新。
- **离线保留缓存行**：行里的相对时间（「N 分钟前」「N 分钟后」）随时间漂移，只有在最近一次拉取成功（在线）时才推动列表重建；离线时不再为了时间文案去清掉桌面已渲染的缓存行，保留「上次 HH:mm」的缓存视图。系统要求重绘（刚放到桌面、重启、改尺寸）与手动刷新仍强制推送。
- **定时任务小组件同样处理**：头部计数与空态文案没变不更新视图，任务列表结构没变不通知重建，相对时间只在在线时驱动刷新。
- 新增 `WidgetListSignatureTest`（6 个用例）覆盖首次推送、内容相同不推、离线仅相对时间变化不推、在线相对时间变化推、离线内容变化仍推、强制刷新总推。
- 安装包签名校验通过；本机当前无 Android 真机连接，未做真机安装验证。

## App 4.5.10-beck — 2026-12-20
- **隧道不再单独发通知**：移除 `TailscaleVpnService` 的前台服务和独立「DSH 隧道」通知，改用普通 `startService` 启停，状态并入主常驻通知（后台监听）的「网络环境」一行，例如「已连接 192.168.31.221（局域网） · 专用隧道已连接」。
- **隧道状态仍按真实连接显示**：只有本应用 TUN 真正建立且 Tailscale 后端 `Running` 才显示「专用隧道已连接」；连接中、未连接、需要登录、仅登录服务分别显示，TUN 建立/释放或后端状态变化时立即刷新主通知；升级后自动清掉旧版 42 号隧道通知。
- 新增 `ConnectionLabelTest` 覆盖网络环境合并文案。

## App 4.5.9-beck — 2026-12-20
- **修复隧道未连通却提示「DSHgo 专用隧道运行中」**：常驻通知改为按真实连接状态显示——只有本应用的 TUN 真正建立且 Tailscale 后端为 `Running` 时，才显示「DSHgo 专用隧道已连接」；正在建立/正在连后端显示「连接中」；未建立、后端未连接、需要登录等显示「未连接」及原因；仅登录保活时显示「DSHgo 登录服务运行中」，不再声称隧道已启动。
- **通知实时跟随状态**：前台服务每 2 秒核对一次 TUN 与后端状态并在变化时更新通知，隧道建立/释放、VPN 断开或引擎状态回调时也会立即刷新，不再只在启动时写死一次文案。
- 新增 `TunnelNoticeTest` 覆盖已连接/连接中/未连接/登录保活等文案边界。

## App 4.5.8-beck — 2026-12-18
- **顶部更紧凑**：小组件头部高度从 40dp 收紧到 36dp，上下内边距与标题胶囊一起收窄，列表相应多出空间；鲸鱼和刷新按钮仍保留 36dp 触控区，不再点偏就打开 App。
- **工作区页新增「最近活动」**：工作区可选列表第一项固定为「最近活动」，选中后鲸鱼旁显示「最近活动」，会话列表跨工作区展示最近一小时活跃或正在运行的会话，运行中优先、再按最近活动时间倒序；标题前带工作区名，右侧显示「刚刚 / N 分钟前 / N 小时前」。实时事件流里刚开跑、快照尚未赶上的会话也会提前显示。需要插件 `2.1.12` 提供的 `activeSessions`。
- **修复左上角亮线**：小组件卡片背景去掉 1dp 描边（浅色/深色两套 drawable 都去掉），避免部分桌面把描边在左上角裁成一条亮线。
- **选中工作区后自动返回会话页**：修复工作区页点击某项时组件实例号读错了 extra 名，导致页面没有翻回会话页、还要再点右上角「返回」的问题；现在选中（包括「最近活动」）后立即回到主列表。

## App 4.5.7-beck — 2026-12-18
- **工作区列表显示全部会话**：小组件改为向电脑端请求 `sessions=all`，当前工作区下所有有标题的会话都按「审批 > 运行中 > 置顶 > 原顺序」列出，不再每区只显示 5 条；列表可上下滚动。会话很多时只对前 64 条完整读取摘要/占比，其余用轻量状态，避免首次加载超时。
- **切换工作区只留鲸鱼入口**：移除头部的工作区胶囊排，鲸鱼图标旁直接显示当前工作区名称（纯展示不可点）；点鲸鱼进入工作区列表选择，选完自动回到会话页并立即刷新列表。鲸鱼与刷新按钮触控区放大到 40dp。
- 顶部全局「活动汇总」行继续保留，显示全部工作区近 1 小时活跃/正在运行的会话数与最近一条。需要插件 `2.1.12` 支持 `sessions=all`。

## 2.1.12 — 2026-12-18

- `/__dshgo__/widget/state` 新增 `sessions=all`：每个工作区返回全部有标题的会话（不受默认 5 条/最多 20 条限制），缓存键与并发合并按参数区分；排在 64 条之后的旧会话只做轻量状态读取，不重放整份日志。
- 配套 App **4.5.7-beck**：小组件显示当前工作区全部会话；工作区切换只保留鲸鱼入口，鲸鱼旁显示工作区名称。

## App 4.5.6-beck — 2026-12-18
- **小组件触控更好点、不再误开 App**：工作区胶囊、鲸鱼（工作区入口）、刷新按钮的触控区统一放大到 36dp；移除整张卡片的「打开 App」点击，只有点会话行或工作区行才进入 App；标题胶囊与「返回」也加大触控高度到 36dp。
- **切换工作区即时刷新**：修复小组件缓存写回时漏掉 `sources` 导致 `activeSessions` 数据源丢失、总是退回旧工作区会话的问题；切换后立即重绘缓存数据，并在下一拍补发一次列表重建广播，不再需要再点一次标题。
- **小组件显示活动汇总**：升级后默认进入「活动汇总」视图（列表合并展示全部工作区近 1 小时活跃/运行中的会话，标题前带工作区名），顶部固定显示「近1h · N 活跃 · M 在跑 · 最近：工作区·会话」；切到具体工作区后顶部仍保留全局汇总，点鲸鱼 → 工作区页第一行可随时切回「活动汇总」。需要插件 `2.1.11`（已在 4.5.4 发布）提供 `activeSessions`，更新插件后重启 DSH 生效。

## App 4.5.5-beck — 2026-12-18

- **修复桌面小组件无法加载**：4.5.4 在 `widget_dsh.xml` 里用了 `HorizontalScrollView`，它不在 Android `RemoteViews` 支持的视图白名单中，桌面启动器 inflate 直接失败导致整张卡片加载不出来。已改回纯 `LinearLayout + TextView` 组合。
- 工作区切换只保留在**桌面小组件**（App 内 4.5.4 误加的原生切换条已移除）：小组件头部放得下就全部工作区胶囊平铺，点哪个切哪个；放不下时在头部胶囊条内显示一段并追加「‹ / ›」翻页胶囊，翻页不改变当前选中工作区，点名字胶囊直接切换；鲸鱼图标仍可打开完整工作区页。
- 保留 4.5.4 的小组件 502 重试与 45 秒宽限、常驻通知只显示连接状态、未连接标题「DSH 未连接」、完成通知显示答复摘要、活跃会话与工作区名显示。

## 2.1.11 — 2026-12-18

- 小组件状态新增跨工作区的 `activeSessions`：最近一小时内有过活动或正在运行的会话，不受每工作区 5 条限制；每条带工作区名、更长的摘要（最多 240 字）、待完成与最近活动时间，供手机端小组件、通知和 App 内工作区切换条共用。
- `/__dshgo__/widget/state` 支持 `fresh=1` 跳过 20 秒缓存与两分钟指标缓存，让通知完成时的摘要读取到最新内容；`sources.activeSessions` 标注该数据源是否可用。
- 配套 App **4.5.4-beck**：小组件偶发 HTTP 502 时对网关类 5xx 原地重试两次，刚成功过的 45 秒内失败不立刻切「未连接」；App 内新增原生工作区切换条（顶部横向滑动点选即可跳到该工作区最近活动会话）；常驻通知不再显示刚完成的会话，只显示连接状态与运行/审批；两个通道都连不上时通知标题为「DSH 未连接」；完成通知正文使用答复摘要；小组件会话列表与通知面板只展示最近一小时活动或正在运行的会话，并显示工作区名；桌面小组件的工作区胶囊改为可横向滚动，不再限制最多 3 个。

## 2.1.10 — 2026-12-18

- 电脑端新增局域网 UDP 发现应答：监听 UDP 3081，收到手机 App 的 `discover` 询问后，仅向请求来源单播回复设备身份、当前局域网/Tailscale 地址与代理状态（内容与公开的 `/__dshgo__/info` 相同，不含任何凭据，鉴权仍由代理闸门把守）；`getState` 实时取代理端口，dsh web 未就绪时 `upstreamReachable=false`。
- 为「同一个局域网内主动要地址」补上不依赖已有连接（也不依赖 Tailscale 是否连上）的路径：以前只能通过一条已知通着的地址向电脑询问，旧地址全失效时问不到；现在手机端在 UDP 广播无应答时还会对同网段做 TCP 3081 扫描兜底。
- 配套 App **4.5.3-beck**：换网或从后台回到前台发现网络指纹已变时，自动并发探测全部已知地址（局域网探测绑物理网卡绕开 VPN），有能连的设备按「局域网优先 / 当前通道保持 / 在线优先于仅需解锁」自动连接；全部不可达时主动发现电脑，拿到新地址后探测并自动连接。
- 修复设备详情里「获取电脑端局域网地址」在电脑换 Wi-Fi 或旧地址全失效时只能报「问不到」：先问已知通道，问不到就发 UDP 发现请求，再对拿到的局域网地址实测连通性，并把已有的解锁凭据搬到新地址。


插件（`@xiazhi88/dshgo`）与 App（`Fnh Go`）**各自独立编号**：

- 插件版本 = 本文件与 `package.json` 的 `version`，只跟宿主侧代码走；
- App 版本 = `4.5.x-beck`（2026-12-18 起不再在 beck 后追加 `.N`，历史版本 `4.5.0-beck.N` 仍可比较），只跟 Android 侧代码走。

两者互不约束：插件改了不一定要出 App，App 改了也不一定要动插件。
App 在设备列表/设备详情里显示的 `vX.Y.Z` 就是这里读到的插件版本（`/__dshgo__/info` 的 `version`）。

## 2.1.9 — 2026-12-18

- 配套 App **4.5.2-beck**：左侧栏「插件管理」等面板的固定/取消固定选择按电脑记在手机本地（`/__dshgo__/info` 的稳定 `deviceId` 作 key，取不到时退回 host），刷新页面后仍保持；原生桥只读写面板显示名，最多 100 项、每项 80 字。
- 常驻通知的通道标签以事件流实际连接地址为准，局域网连接显示「局域网」；LAN 与隧道都不通时统一提示「未连接 · 局域网和隧道都连不上」。
- 回答进行中的通知标题统一为「DSH 正在运行（N 个会话）」，正文再列出在跑的工作区。

## 2.1.8 — 2026-12-18

- 内部会话前缀补上 `mnemon-review-owner-v1-`：本机实测该族后台会话有 100+ 条，此前只挡了 `mnemon-review-v1-` 和 `mnemon-run-v1-`。
- `/__dshgo__/widget/state` 新增 `visibleSessionIds`：过滤子代理、预置、已归档和插件后台会话后，返回全部侧栏可见会话 id（不受每工作区 5 条展示上限与「有标题」截断影响）。
- 配套 App **4.5.1-beck**：完成/出错通知只对 `visibleSessionIds` 里的活动会话弹出；老 App 忽略该字段不受影响。

## 2.1.7 — 2026-11-23

小组件数据端点以前一路串行：每个工作区最多 20 条会话，逐条 `observeSession`
读完整投影，实测一次请求要 **7~18 秒**。手机端读超时 5 秒，于是永远拿不到数据，
桌面小组件长期显示「未连接 · 点开 App」，而同一台手机上 App 自己的探测（只打
`/__dshgo__/info`）却是 99 ms —— 问题一直出在服务端这一侧。

- 会话指标改为限并发（6 条）读取，顺序保持原样（小组件按数组顺序渲染）。
- `/__dshgo__/widget/state` 加 20 秒 TTL 缓存 + 同一 limit 的在飞合并：
  小组件按 15 秒节流反复拉、多台手机同时拉，都只构建一次。
- 配套 App **4.5.0-beck.63**：读超时 5→20 秒、整次调用 9→30 秒。服务端改了要
  重启 DSH 才生效，先装 App 也能让「首次构建」等到结果。

## 2.1.6 — 2026-11-23

- `/__dshgo__/info` 新增 `pair` 字段：两条以上地址时给出一段 JSON 载荷（`{"dshgo":2,"deviceId":…,"name":…,"urls":[…]}`），并把它一并塞进 `qrcodes`。
- 设置页「连接地址」卡片多一张「一次添加全部地址」二维码：换手机时扫一次就把局域网 + Tailscale 两条通道都加进设备列表，不用逐张扫。
- 只有一条地址时不生成该码（多一步选择没有意义），老 App 扫到这段 JSON 会当成不可用地址并提示，不会误连。
- 配套 App 4.5.0-beck.60：扫码识别该载荷；设备设置里可「＋ 再加一条地址」手动补第二条通道。

## 2.1.5 — 2026-11-20

- 补齐内部会话前缀：`dsh-mnemon` 除了 `mnemon-review-v1-<uuid>`（空闲审查），还会建 `mnemon-run-v1-<uuid>`（自建 run 会话）。2.1.4 只挡了前者，本机实测库里两族并存（review 63 个、run 35 个），所以过滤后小组件里仍剩一堆「Mnemon · idle review」。
- `INTERNAL_SESSION_PREFIXES` 现为 `['mnemon-review-v1-', 'mnemon-run-v1-']`；`isInternalSession()` 逻辑不变，仍是纯前缀匹配（标题文本两族区分不开，不能按标题过滤）。

## 2.1.4 — 2026-11-20

- 小组件不再列出插件自己开的后台会话：`dsh-mnemon` 的「空闲审查」每跑一次就新建一个 `mnemon-review-v1-<uuid>` 会话，它们在会话存储里是合法会话、也有标题，于是手机小组件里堆满「Mnemon · idle review」。
- 过滤放在服务端 `lib/widget-state.mjs`（`INTERNAL_SESSION_PREFIXES` + `isInternalSession()`），与已有的「子代理会话 / 预置会话 / 已归档」过滤同一位置，App 无需改代码、也无需重装：DSH 重启后小组件刷新即为干净列表。
- 计数（`sessionCount`）与列表一致，过滤后不会出现「显示 2 条、计数 5 条」的错位。

## 2.1.3 — 2026-11-19

- 「局域网地址」只报真实网卡：TUN/TAP（Clash / mihomo 的 Meta Tunnel、OpenVPN、WireGuard）、Hyper-V / WSL、VMware / VirtualBox、Docker、蓝牙 PAN、Wi-Fi Direct 一律过滤；`198.18.0.0/15`（RFC 2544，Clash 的 fake-ip 网关常见 198.18.0.1）与 `169.254/16` 链路本地地址也不再上报。
- 现象修复：本机开 Clash TUN 时面板并列两个「局域网地址」，手机 App 记下 `198.18.0.1:3081`——一个只在电脑内部有效的网关地址，之后从局域网再也连不上（Tailscale 那条路还能用）。
- 地址排序改为 192.168 / 10 / 172.16 → Tailscale → 其它，App 取第一条 `addrs.lan` 时拿到的是真正能连通的那个。
- Tailscale 判定仍按地址段（100.64/10）而不是网卡名，隧道地址照常留在「Tailscale」分组，不会被这一步过滤掉。

## 2.1.2

- 「手机 App」卡片不再显示本机局域网入口，改为显示 GitHub 上的安装包地址（`info.app.apk`）——手机要装的是 APK，给局域网地址既会误导，出门也用不了。
- 该地址随 `/__dshgo__/info` 的 `app.apk` 实时更新（GitHub Releases 的最新资产）。

## 2.1.1

- 设置面板的「手机 App」卡片不再写死版本号与下载地址：版本 / 下载链接 / 发版页改为服务端实时查 GitHub Releases（`lib/app-release.mjs`，6 小时缓存，失败回退 `package.json` 的 `dshgo.appVersion/appApk`）。
- 面板同时显示「插件版本」和「手机 App 最新版本」，下载按钮指向 `FnhGo-latest.apk`（旧链接指向已改名的 `fnh-go.apk`，一直是 404）。
- 面板「运行状态」卡片把单行「版本」拆成「插件版本」与「手机 App 最新」两行。

## 2.1.0 — 2026-11-11

与 App `4.5.0-beck.26` 起的一轮配合改动，宿主侧全部内容：

- **设备身份**：`/__dshgo__/info` 与 `/__dshgo__/auth/status` 增加 `deviceId`、`deviceName`；
  未解锁时的 401 响应（body 与 `x-dshgo-device-id` 头）也带上，App 才能把同一台电脑的
  局域网/外网两条地址并成一张卡。`deviceId = sha256(主机名|用户名|平台)` 前 12 位。
- **地址分组**：`addrs: { lan: [], tail: [] }`，客户端不用自己再猜哪个是 `100.x`。
- **转发层存活**：`upstreamReachable`，区分「电脑能连上但 dsh web 没起来」与「整个连不上」。
- **`/__dshgo__/info` 进白名单**：锁着时也能读到设备身份与地址，否则「局域网地址自动跟随」
  永远触发不了。
- **锁页主题**：`resolveTheme(req)` 读 `x-fnh-theme` 头或 `fnh_theme` cookie，锁页输出
  `data-theme="dark|light"`；Android WebView 不把系统深色透成 `prefers-color-scheme`，
  所以必须走显式通道。`lib/theme.mjs` 同时被 `gate.mjs` 与 `proxy.mjs` 复用。
- **小组件会话顺序**：以宿主 `listSessions()` 的返回顺序为基准（`baseIndex` 做 tiebreak，
  不再用 `createdAt`），在其上稳定分组「运行中且置顶 → 运行中 → 其余」，先分组再截断；
  候选窗口从 `limit*4` 放宽到 `limit*6`，避免刚在电脑端冒出来的会话被截掉。
- **会话摘要/待完成**：从事件文本里切「摘要」「待完成」两段（`splitSections`），清洗 markdown
  与消息引用后随会话下发 `summary`/`todo`。

## 2.0.5 — 2026-11-07

- 上游基线版本：把只监听 `127.0.0.1` 的 dsh web 转发到局域网，附移动端适配。
