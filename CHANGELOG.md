# 更新记录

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
