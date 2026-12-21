<img src="docs/app-icon.png" width="88" align="right" alt="Fnh Go 图标">

# Fnh Go

> 把只监听 `127.0.0.1` 的 [DSH（DeepSeek Harness）](https://github.com/deepseek-ai) `dsh web` 安全地延伸到手机：一台电脑一张卡，局域网与 Tailscale 双通道自动选路，移动端界面适配、桌面小组件、常驻通知与审批、统一的日志与诊断。

**当前版本：App `5.0.4`（versionCode `138`） · DSH 插件 `2.1.14`**（两个版本号相互独立，插件版本在 App 设备列表里显示为 `v2.1.x`）。

Fnh Go 是 [xiazhi88/dshgo](https://github.com/xiazhi88/dshgo)（MIT）的社区分支。上游提供了「局域网反代 + Android WebView App」的完整底座；本分支在此基础上重做了设备与通道管理、内嵌 Tailscale 隧道、冰川珠贝（Glacier）视觉体系、统一日志诊断，并持续优化后台耗电与流量。

---

## 截图与设计资产

仓库的 [`docs/`](./docs) 保存了界面与品牌资产：

| 资产 | 说明 |
| --- | --- |
| `docs/app-icon.png` | 冰川珠贝启动图标 |
| `docs/settings-tab.png` | 设置面板 |
| `docs/settings-tailscale-guide.png` | 内嵌 Tailscale 引导页 |
| `docs/unlock-mode.png` | 解锁方式 |
| `docs/phone.jpg` / `docs/tablet.jpg` | 手机与平板/折叠屏形态 |
| `docs/widget.png` | 桌面小组件 |

---

## 5.0.x 亮点

- **小组件刷新 ANR、后台失联与默认局域网（5.0.4，需重启 `dsh web` 加载插件 2.1.14）**：
  - **广播不再等完整刷新**：周期 / 看门狗 / 手动刷新广播的 `goAsync()` 宽限统一收紧到 4 秒（旧版 8 / 12 / 30 秒，超过系统约 10 秒的广播超时就会被判 ANR）；刷新继续由应用级协程单飞完成并写终稿，写偏好与重绘移到 IO 线程，`onReceive` 立即返回。
  - **默认只走局域网，隧道「已建立才参与」**：新增 `WidgetChannelPolicy.usable()`，`WidgetStateClient.fetch` 用 `TsTunnel.tunUp()` 只读判断，内嵌隧道未启动时彻底过滤 100.x 隧道地址；自动与手动刷新都不再主动拉起隧道或为未启动的隧道等待重试，失败文案只报真实原因，不再出现「其它 VPN 占用，隧道待命」等隧道背锅提示。
  - **每工作区最多 10 条有标题会话**：服务端 `sessions=all` 保持宿主侧栏顺序（运行中 / 固定优先规则不变）只返回前 10 条，标题快照候选最多读 60 条；展示与活跃补扫继续共享 24 条完整日志读取预算，全量展示只对前 12 条读重指标；状态构建期间暂停后台预热队列，构建结束再恢复，减少冷缓存超时与偶发 502。
  - **真机回归待办**：发版时无 adb 设备，未安装验证；覆盖安装后请按下方回归清单确认「刷新不卡死、后台可更新、Clash 占用时不抢隧道」。
- **小组件「刷新失败，其它 VPN 占用，隧道待命」修复（5.0.3，仅 App 侧）**：
  - **不再先看隧道再看网络**：点击刷新直接拉取会话，按当前网络给通道排序——Wi‑Fi / 以太网把局域网排第一，蜂窝网络把 Tailscale 排第一，`lastOk` 只在同一优先级内提前，不再让上次成功的隧道地址抢在局域网前面。
  - **首选通道拿主要预算**：整轮抓取固定 8.5 秒，两条候选按 6s + 2.5s 分配（三条 5.5s + 1.5s + 1.5s），冷缓存构建会话摘要时不会把首选局域网错杀；首选失败才尝试拉起内嵌隧道重试，其它 VPN（如 Clash）正在占用时不会为了刷新去抢占。
  - **提示照实说**：成功显示「已刷新 · 局域网 / Tailscale」；失败才显示真实原因，隧道状态只作括号补充（「其它 VPN 占用隧道」「隧道未连接」「隧道未启用」），不再把隧道状态误报成整个刷新失败；手动结果保留 30 秒。（5.0.4 起默认不拉起隧道，也不再附带括号提示，见上一条。）
- **小组件「后台不刷新 / 偶尔 502」修复（5.0.2）**：
  - **App 直连不绕系统代理**：所有访问电脑端端点（小组件状态、事件流、登录解锁、连接探测、自动选路、页面抓取）的 OkHttp 客户端统一 `Proxy.NO_PROXY`，Clash 等 VPN 的 HTTP 代理不再阻断局域网/Tailscale 直连。
  - **瞬时网关错误不闪断**：小组件状态拉取遇到 HTTP 502/503/504 时在同一地址等待 350ms 重试一次，仍失败才换通道；手动刷新结果保留 30 秒，自动刷新只在「正在连接」时短暂提示，不再长期停在「刷新中 / 检查中…」。
  - **后台刷新有节奏也有兜底**：App 可见且亮屏约 10 秒一拍、退到后台但亮屏约 15 秒一拍、息屏约 60 秒一拍，统一走 `WidgetRefresher` 的节流/去重/退避（失败 10s 起翻倍封顶 120s）；单次拉取看门狗 9 秒；`AlarmManager.setAndAllowWhileIdle` 每约 1 分钟自续下一次兜底，不再依赖 App 进程或常驻通知存活。
  - **电脑端插件不再被历史会话拖慢**：插件 2.1.13 把全量列表冷构建的完整日志读取限制在最近 12 条会话、单次请求共享 24 条预算；过期指标先返回缓存并后台单路补读；`/__dshgo__/widget/state` 响应缓存由 20 秒缩短为 4 秒，桌面刷新更及时。
- **小组件刷新卡死修复与后台兜底（5.0.1）**：刷新完成先清除进行中标志再画终稿，不再停在「刷新中」；补跑/强制/手动失败状态机可单测；`AlarmManager` 约每分钟唤醒刷新，App 不在后台、进程被回收、常驻通知关闭时仍能更新，开机/覆盖安装/重新打开自动恢复计划。
- **后台更省电、更少无效请求**：小组件刷新按需执行、事件流与通知去重、网络切换抖动合并、固定地址不再重复做 TCP 探活；注入脚本去掉永久 DOM 轮询。
- **修复停用隧道后自己启动、以及抢占 Clash 等其它 VPN**：所有自动拉起路径只认用户意图；Go 引擎 `establish()` 与系统 `VpnService` 入口双重校验，系统回收重启不再复活服务，遇到其它 VPN 主动退让。
- **侧边栏取消固定即时隐藏**：打开会话页首屏即隐藏未固定入口，不再需要先点一次。
- **设置与页面收口**：三项分段控件同行显示；隧道管理页只留主状态与一行原因；旧诊断区与启动崩溃弹窗合并进统一的「日志与诊断」页。
- **日志有上限**：事件日志约 200 条 / ≤64 KB，进程退出记录最多 10 条，Java 崩溃记录仅保留 1 份，不会无限增长。
- **代码整理**：移除未使用的 `SecretStore`、`DshIcons` 等死代码与历史临时脚本，`.gitignore` 忽略本机工具状态。

完整历史见 [`CHANGELOG.md`](./CHANGELOG.md)。

---

## 与上游 4.4.3 的主要差别

| 方向 | 上游 dshgo 4.4.3 | 本分支（5.0.x） |
| --- | --- | --- |
| 设备管理 | 每条地址一张卡 | 一台电脑一张卡：插件上报 `deviceId`，局域网与 Tailscale 自动归并，显示「N 条通道」 |
| 连接状态 | 在线 / 不在线 | 四分级：可以连接·需要密码登录 / 连不上 / 转发层未就绪 / 在线（含毫秒与插件版本）；全部不可用显示「断联」 |
| 通道切换 | 无 | 自动选路（同一 Wi-Fi 走局域网，其它网络走 Tailscale）+ 手动锁定；顶部「局域网 / Tailscale」标识随换路刷新 |
| Tailscale | 无 | 内嵌 `VpnService` + `libtailscale`：只代理本 App；`wants` 用户意图驱动；其它 VPN 占用时让行；看门狗仅在 tun 真丢失时重建 |
| 解锁 | 锁页 + Cookie | 锁页 + 解锁 Cookie 跨通道传递（`dshgo-unlock`），换路不重复输密码；401 也带设备身份，未解锁即可归并设备 |
| 深色模式 | 仅系统跟随 | App 全量 `DshTheme` + `values-night` 窗口底色 + 跟随系统/浅色/深色三选一；WebView 首帧背景随主题切换 |
| 图标与视觉 | Material 默认 | 冰川珠贝设计：极光珠母玻璃卡片、自绘品牌与矢量图标、自适应/主题/传统密度启动图标 |
| 返回键 | 直接退出 | DSH → 设备页 → 退出三级；添加/设置/Tunnel 页各自返回上一级 |
| 桌面小组件 | 标题 + 详情 + 允许/拒绝 | 3×2 会话组件（工作区胶囊、活跃/最近会话、上下文占比、峰谷、余额）与 3×2 定时任务组件 |
| 数据来源 | 客户端 `session/list` 轮询 | 宿主聚合端点 `GET /__dshgo__/widget/state`（支持 `sessions=all`） |
| 包名 | `com.dshgo.app` | `com.beck.dshgo`，可与官方版并存 |
| 签名 | 官方 release 签名 | 自签 `keystore/dshgo-release.jks`（不入库，见 `.gitignore`） |

---

## 功能详解

### 1. 连接、设备与选路

- **一台电脑一张卡**：插件上报 `deviceId`（`sha256(主机名|用户名|平台)` 前 12 位，不落盘）与 `addrs:{lan,tail}`；App 以 `deviceId` 归并通道。连接页左列设备、右列当前可用通道（窄屏单栏，展开态双栏）。
- **四态探测**：带解锁 Cookie 探测，区分「在线 / 需要密码 / 转发层未就绪 / 不可达」，显示耗时与插件版本。
- **自动选路**：仅当设备同时有可用局域网与外网地址时开放。Wi-Fi 下优先局域网，外网走 Tailscale，换路后地址与通道标签一起刷新；可手动锁定当前通道。
- **自动恢复**：手机换网（含后台归来自检）后自动重探全部已知地址，绑定物理网卡绕开 VPN；旧地址失效时用插件 UDP 广播 + 同网段 TCP 扫描发现新地址，实测后自动切换（不会在设备列表/锁页自动跳进会话）。
- **不打扰用户**：停留在设备列表、添加页或锁屏时只探测与刷新状态，不发生活跃的自动切页；DSH 会话内的重连/补路才由 `autoConnectNow` 接管。

### 2. 内嵌 Tailscale 隧道

- **只代理本 App**：`VpnService` 的 tun 只承载 Fnh Go 自身进程，不接管手机其它 App 的流量；不支持与系统 Tailscale 同时开启。
- **用户意图是唯一依据**：`TsTunnel` 用 `wants` 记录「用户是否启用」。看门狗、网络变化、回前台、小组件刷新、系统重启服务等所有自动路径都只认 `wants=true`，停用后绝不会自启。
- **主动让行其它 VPN**：Android 同一时间只允许一条 `VpnService`。启动前检查其它 VPN；`TsBuilder.establish()` 在真正建立前再次校验；被系统撤销（`onRevoke`）时写入 `wants=false` 并记录事件，彻底退让给 Clash 等应用，对方关闭后也不会未经同意自动接管。
- **停用可靠**：`ACTION_STOP` 立即 `close()` 断开 tun 并 `stopSelf()`，随后复位引擎 `WantRunning`；服务不在时不会为了停用而复述服务。服务声明为 `START_NOT_STICKY`。
- **重复启动防护**：点击启用后写入时间戳，隧道页状态轮询不会在 1.2 秒内补发第二个 START。
- **状态如实**：只有本应用 tun 真正建立且后端 `Running` 才显示「已连接」；其它 VPN 占用显示「冲突」，用户停用且无其它 VPN 显示「未启用 / 已停用」。设备上的登录状态存于应用私有目录，升级保留、卸载清除。

### 3. 安全与解锁

- 访问密码表单 + 30 天解锁 Cookie；锁页与 WebView 支持深浅色（`x-fnh-theme` / `fnh_theme`，锁页 `data-theme` 不依赖 `prefers-color-scheme`）。
- 本机生物识别/设备密码解锁模式（自动 / 指纹或人脸 / 设备密码 / 每次输密码）。
- `/__dshgo__/info` 与 `/__dshgo__/auth/status` 加入白名单，锁着时也能发现设备与归并通道；其它请求未解锁时导航返回锁页，非导航返回 `401` JSON（含 `deviceId`/`deviceName`）。

### 4. DSH 移动端界面增强

- **会话布局**：设置「自动 / 手机 / 宽屏」，窄屏用抽屉横排，宽屏（≥1024 px）用电脑布局；可调界面缩放并实时生效。
- **侧边栏固定**：每台电脑在本机记住哪些面板固定/取消固定（`SidebarPrefsBridge`），不写回电脑。注入脚本立刻生成 `<style id="dshgo-sidebar-hide">` 隐藏未固定入口，折叠的 rail 首屏也生效；通过 `MutationObserver` + 60 ms 去抖按需恢复，**没有永久 `setInterval` 轮询**。
- **顶栏收起**：展开状态的 DSH 状态胶囊可点 × 收起，保留下沿拉手再次展开。
- **页面唤醒**：回前台、切网恢复、首帧/载入完成、复用旧页面时向 DSH 前端补发 `online`/`focus`，侧栏仍显示连接异常时替用户点一次重连。
- **内联移动端布局**：`client/vendor/dsh-web-mobile`（MIT）由客户端半在运行时挂载一次，不写入 `cordis.patch.yml`，避免双重挂载导致 `dsh web` 起不来。

### 5. 通知、审批与桌面小组件

- **常驻通知**：连接设备 · 实际通道 · 运行/审批计数；运行中会话数、隧道状态合并显示；进度变化才更新（`NotificationCenter.updateForeground` 按键去重）。开机恢复、权限申请、常驻通知被清理自动补回。
- **完成/审批通知**：通过 DSH 事件流实时感知会话状态；完成通知按会话原子认领，每轮只弹一次，带答复摘要；后台内部会话（如 `mnemon-review-*`）不打扰；审批可直接在通知里允许/拒绝。
- **会话小组件（3×2）**：当前工作区/活动汇总切换、最近活跃或运行中会话、标题与摘要、上下文占比、峰谷、账户余额；工作区胶囊可翻页；支持 `sessions=all` 展示全部有标题会话。
- **定时任务小组件（3×2）**：列出宿主定时任务的状态与下次时间（`ScheduleListService`）。
- **小组件刷新与后台保活**：`WidgetRefresher` 串行化拉取、签名比较（`WidgetListSignature`），静态内容没变就不触发列表重建；`WatchService` 按「App 可见+亮屏 10s / 退后台但亮屏 15s / 息屏 60s」驱动，失败后指数退避（10s 起翻倍封顶 120s），事件流在应用前台实时驱动、退后台由服务低频拉取；**即使 App 被划掉、进程被系统回收或未开启常驻通知，`WidgetRefreshScheduler` 也会用 `AlarmManager.setAndAllowWhileIdle` 约每分钟兜底一次并自续下一发**（Doze 下由系统限频合并；没有小组件实例时自动取消闹钟）。单次拉取 9 秒看门狗，终稿先清 `inFlight` 再绘制，自动状态不再显示「刷新中」；状态查询 OkHttp 强制 `NO_PROXY` 直连，瞬时 502/503/504 原地重试一次再切通道，避免被 VPN 系统代理劫持或闪成「未连接」。**5.0.3 起手动刷新与自动刷新共用 `WidgetChannelPolicy`：按 Wi‑Fi/蜂窝与 `lastOk` 排序候选通道，首选通道优先拿预算，抓取失败后才检查并按需拉起隧道重试；隧道被其它 VPN 占用只作为失败原因的补充说明，不再覆盖局域网成功结果**。电脑端插件 2.1.13 为会话日志读取设置 12 条/24 条预算并启用过期缓存先返回、后台单路补读，多手机、多工作区、历史很长时 `/__dshgo__/widget/state` 也能在数秒内返回。

### 6. 日志与诊断

设置 →「排查」→「日志与诊断」是唯一诊断入口：

- **运行状态**：隧道摘要、小组件更新时间、会话事件流状态。
- **统一事件日志**：`EventLog` 写入应用内 JSONL；超过 64 KB 自动裁剪为最近约 200 条，单条截断到 600 字符；页面展示最近约 80 条。
- **崩溃与退出记录**：`CrashCenter` 保存进程退出原因（最多 10 条，每条 tombstone ≤48 KB）与 Java 崩溃记录（1 份，≤64 KB），支持展开查看原文、重新采集、分享。
- **排查说明**：隧道让行边界、登录状态留存、会话事件流降级、日志保留上限。
- **分享日志 / 清空日志**：分享生成「Fnh Go 诊断包」并调起系统分享面板；清空需再点一次确认，不会误清。

### 7. 更新

- **检查更新**：并行读取多源版本清单（`version.json` @main 的 jsDelivr / raw GitHub、latest Release 资产、GitHub API tags 与 jsDelivr tags 列表），按版本号逐段比较，失败不误报。
- **下载安装**：App 内更新走系统 `DownloadManager` 或配置镜像，避开第三方 VPN 对 App 内直连下载的干扰；断点续传、安装结果回调。

---

## 仓库结构

```text
dshgo/
├── lib/                      # DSH 宿主插件（ESM，无构建步骤）
│   ├── index.js              # Cordis 入口：挂载代理、鉴权、小组件数据源注入
│   ├── proxy.mjs             # HTTP 反代、/__dshgo__/info、页面 polyfill 注入
│   ├── gate.mjs              # 访问闸门：白名单、锁页/401、解锁 Cookie
│   ├── auth.mjs / auth-store.mjs  # 访问密码、锁页 HTML、Cookie 存储
│   ├── device.mjs            # deviceId / 设备名派生
│   ├── discovery.mjs         # UDP 局域网广播应答（只回公开信息）
│   ├── widget-state.mjs      # /__dshgo__/widget/state 聚合（工作区/会话/摘要/待办/定时/余额）
│   ├── version.mjs           # 版本比较与更新检查源
│   ├── app-release.mjs       # APK 发布/下载信息
│   ├── qr.mjs / theme.mjs    # 二维码 SVG、锁页主题
│   └── vendor/               # 内联第三方（MIT，保留署名）
├── client/                   # DSH 客户端半：移动端布局、侧边栏恢复、通知面板
│   ├── index.js              # 构建后的运行时注入（由 tools/build-client.mjs 生成）
│   ├── client.js
│   └── vendor/dsh-web-mobile.js  # 移动端布局（运行时挂载一次）
├── test/                     # node:test 单元测试（auth/discovery/proxy/version/widget-state）
├── android/                  # Android App（Kotlin + Jetpack Compose + 传统 View 混合）
│   └── app/src/main/java/com/dshgo/app/
│       ├── MainActivity.kt   # WebView 壳、连接页、设置、生命周期
│       ├── WatchService.kt   # 常驻前台服务：会话监听、隧道自愈、小组件调度
│       ├── data/             # 连接存储/探测/自动选路/发现/更新/崩溃中心/事件日志/小组件客户端
│       ├── notify/           # 常驻通知、完成/审批通知、小组件 Provider 与刷新管线（WidgetRefreshPolicy / WidgetRefreshScheduler）
│       ├── tunnel/           # TsTunnel（内嵌 Tailscale 控制、看门狗、用户意图）
│       ├── web/              # PageInject（WebView 注入）、SidebarPrefsBridge
│       └── ui/               # 冰川珠贝主题、连接/设置/隧道/日志与诊断页面
├── docs/                     # 截图与资产
├── tools/                    # 客户端打包、图标生成、上游发布脚本
├── CHANGELOG.md              # 详细更新记录（App + 插件）
├── NOTICE / LICENSE          # 第三方声明与 MIT 许可
├── package.json              # 插件 npm 元数据与 dshgo.appVersion
└── version.json              # App 更新清单（版本、下载地址、更新说明）
```

---

## 工作原理

```text
手机 Fnh Go App                        电脑（同一台跑 dsh web 的机器）
┌──────────────────────────┐          ┌───────────────────────────────────────┐
│ MainActivity / WebView   │          │ DSH 插件 @xiazhi88/dshgo              │
│   │ 局域网 http://内网IP:3081        │  0.0.0.0:3081  ──► 127.0.0.1:<随机端口>│
│   │ 或 Tailscale http://100.x:3081   │  ├─ 访问闸门（锁页/Cookie/401）        │
│   │                        │          │  ├─ 页面 polyfill + 移动端注入         │
│   │ 解锁后直通 DSH Web      │          │  ├─ /__dshgo__/info 等公开端点         │
│   │                        │          │  └─ /__dshgo__/widget/state 聚合数据   │
│   ├─ WatchService（常驻）  │          └───────────────────────────────────────┘
│   ├─ TsTunnel/VpnService  │◄── UDP 广播（discovery 回地址）或直连
│   ├─ 小组件 / 通知 / 审批  │
│   └─ EventLog / CrashCenter│
└──────────────────────────┘
```

---

## DSH 插件

### 安装

本地开发/profile 内 link：

```bash
dsh plugin --profile desktop add /path/to/dshgo -w
```

或者从 npm 安装 `@xiazhi88/dshgo`。改 `lib/` 或 `client/` 后重启 `dsh web`（profile 以 `link:` 指向本地仓库时同样需要重启，Node 对已加载的 ESM 模块不会热替换）。

### 插件端点

| 端点 | 鉴权 | 说明 |
| --- | --- | --- |
| `GET /__dshgo__/info` | 公开 | 自描述：`name, version, listening, port, upstreamPort, updateAvailable, addresses, deviceId, deviceName, addrs:{lan,tail}, upstreamReachable` 等 |
| `GET /__dshgo__/auth/status` | 公开 | `{ hasPassword, deviceId, deviceName }` |
| `POST /__dshgo__/unlock` | 密码 | 表单解锁，成功下发 30 天 `dshgo-unlock` Cookie |
| `GET /__dshgo__/widget/state` | 需解锁/本机 | 小组件聚合快照：工作区、会话、摘要、待办、上下文占比、定时任务、余额；`sessions=all` 返回全部有标题会话，内部后台会话会被过滤 |

未解锁时：导航请求返回锁页 HTML，非导航请求返回 `401 {"error":{"code":"locked"},"needAuth":true,"deviceId":…,"deviceName":…}`。

### 插件配置要点

- 默认监听 `0.0.0.0:3081`；上游端口自动跟随宿主实际端口。
- 页面注入使用 `data-dshgo-polyfill` 标记防重复；`client/vendor/dsh-web-mobile` 运行时挂载一次。
- 组件版本以 `package.json` 为准（当前 `2.1.14`）；`dshgo.appVersion` 与 `version.json` 告诉 App 最新版本（当前 `5.0.4`）。

---

## Android App

### 环境要求

- JDK 17（`JAVA_HOME` 指向 JDK 17）
- Android SDK 35（`ANDROID_HOME` 或 `local.properties`）
- Gradle 8.11+（仓库自带 wrapper，可直接 `gradlew`）
- Node.js 22+（仅插件测试与客户端打包需要）

### 构建

```bash
cd android
./gradlew :app:assembleRelease          # Windows: gradlew.bat :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

国内/低配机器可关闭 Gradle daemon 与构建缓存：

```bash
./gradlew --no-daemon --no-build-cache :app:assembleRelease
```

**签名**：release 构建读取仓库根 `keystore.properties`（已在 `.gitignore`，绝不入库）：

```properties
storeFile=keystore/dshgo-release.jks
storePassword=...
keyAlias=dshgo
keyPassword=...
```

**Tailscale 原生库**：`gomobile bind` 产出的 `libtailscale.aar`（约 17 MB）随仓库根目录提交；`android/app/build.gradle.kts` 会优先加载它，若缺失则跳过内嵌隧道（仅组件构建仍可进行，但手机端隧道功能不可用）。

### 安装

从 [Releases](https://github.com/BeckChiang/dshgo/releases) 下载 `FnhGo-latest.apk` 侧载。国产 ROM 可能提示「建议扫描应用」，选择「仍然安装」即可；签名一旦固定，多次覆盖安装后提示会减少。

首次连接：打开 App 首页 → 右上角「+」→ 填写电脑的局域网地址（如 `192.168.31.222:3081`）与可选的 Tailscale 地址 → 保存后会立刻试连。外网通道需在电脑端启用内嵌 Tailscale 并登录（设置 →「内嵌 Tailscale」→「管理」）。

---

## 测试与验证

### 插件单元测试

```bash
node --test test/*.test.mjs
```

覆盖鉴权/锁页、设备发现、反代、版本比较、小组件状态聚合。

### Android 单元测试

```bash
cd android
./gradlew :app:testDebugUnitTest
```

包含页面注入脚本（每次注入必须包含侧边栏隐藏逻辑）、通知去重策略、小组件签名/节流、小组件刷新补跑/超时/看门狗策略（`WidgetRefreshPolicyTest`）、事件日志裁剪、网络地址处理等测试。插件侧 `test/widget-state.test.mjs` 还覆盖全量会话列表冷构建的日志重读预算（≤24 条）与 `activeSessions` 新鲜度。

### 真机回归清单（发版前）

1. **隧道**：Clash 等其它 VPN 运行时，Fnh Go 隧道页显示「冲突」，点启用只提示不拉起；停用 Clash 后在隧道页手动启用，日志只有一次 `start requested`；点「停用」后系统 `Vpn` 日志立即 `DISCONNECTED`，等待 ≥60 秒、切网、灭屏亮屏均不自动重建；Fnh Go 隧道运行时启动 Clash，Fnh Go 应让行且之后不抢回。
2. **侧边栏**：取消固定某面板后刷新/重进会话页首屏即隐藏；再次固定即时恢复；展开/收起 rail 均正确。
3. **设置与诊断**：三项分段同行、四选项两行；隧道页右上角信息图标进入统一日志页；运行状态、事件日志、崩溃/退出记录、排查说明正常；分享日志调起系统面板；清空需二次确认。
4. **后台与小组件**：保持 Clash 等 VPN 开启，桌面小组件可切换工作区、刷新不闪「未连接」、状态时间戳按 10–15 秒前进且不出现「刷新中」残留；把 App 退后台、息屏或划掉/关闭常驻通知后，时间戳仍按约 15–60 秒（系统闹钟兜底时约 1 分钟或 Doze 合并）前进，日志中不再出现 `widget retry ... http 502` 连续失败；重新打开 App、覆盖安装、重启手机后刷新计划自动恢复；全部移除小组件后闹钟取消；通知不重复、清理后能补回。
5. **升级**：旧版本覆盖安装后签名一致、数据与登录状态保留。

---

## 发版流程

1. **改版本号**（三处保持一致，插件版本独立）：
   - `android/app/build.gradle.kts`：`versionCode` 递增、`versionName`
   - `package.json`：`dshgo.appVersion`
   - `version.json`：`version` 与 `notes`
2. **更新文档**：`CHANGELOG.md` 顶部新增版本条目；`README.md` 更新当前版本与亮点。
3. **测试与打包**：`node --test test/*.test.mjs`、`:app:testDebugUnitTest`、`:app:assembleRelease`。
4. **提交并推送**：提交全部改动并打 tag（如 `git tag v5.0.2`），`git push <remote> main` 与 `git push <remote> v5.0.2`。App 更新检查读取 `main` 分支根目录的 `version.json`，所以发版必须同步更新并推送 `main`。
5. **创建 GitHub Release**：

   ```bash
   cp android/app/build/outputs/apk/release/app-release.apk FnhGo-latest.apk
   gh release create v5.0.2 \
     FnhGo-latest.apk \
     version.json \
     --repo BeckChiang/dshgo --title "Fnh Go 5.0.2" --notes-file CHANGELOG-entry.md --latest
   ```

   资产文件名必须正好是 `FnhGo-latest.apk` 与 `version.json`（`gh` 的 `path#label` 只改显示标签、不会重命名资产）；`https://github.com/BeckChiang/dshgo/releases/latest/download/FnhGo-latest.apk` 会自动指向最新正式版。

---

## 安全须知

把 DSH 暴露到局域网等于把「在电脑上执行命令」的能力交出去：

- 只在可信网络开启，**不要**把 3081 端口转发到公网；
- 外网访问请使用带身份认证的隧道（本分支已内嵌只代理本 App 的 Tailscale）；
- 强烈建议设置访问密码（DSH 的 dshgo 设置面板 → 访问密码）；
- APK 签名 keystore 与 `keystore.properties` 永不入库；
- 诊断日志只保存在手机应用私有目录，分享由你主动发起，不会自动上传。

---

## 许可与致谢

- 本项目沿用上游 MIT 许可，见 [LICENSE](./LICENSE)。
- 上游：[xiazhi88/dshgo](https://github.com/xiazhi88/dshgo)（原作者 xiazhi88）。
- 移动端布局来源于 [mexiaosqwq/dsh-web-mobile](https://github.com/mexiaosqwq/dsh-web-mobile)（MIT），以内联方式打包。
- 第三方许可与改动声明见 [NOTICE](./NOTICE)。
