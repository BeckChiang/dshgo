// dshgo 的反向代理。
//
// 为什么需要它：`dsh web` 只监听 127.0.0.1，而且 `/api` 有一道 Host/Origin 栅栏
// （只认 loopback 或 --trusted-host 白名单）。手机连不上 3080，所以需要一个东西
// 绑在 0.0.0.0 上、把入站请求的 Host/Origin 改写成 loopback 再转发 —— 栅栏永远
// 看到 loopback，于是局域网就能访问了。
//
// 三件必须做对的事：
//
// 1. **Host 必须一致地改写**。DSH 的会话 cookie 是**绑定 authority 的**
//    （cookie 名 = `dsh-auth-<authority 的 hash>`，校验时比对 payload.authority）。
//    每次请求都改写成同一个 `127.0.0.1:<dshPort>`，浏览器持有和服务器校验的
//    才是同一个 authority。
//
// 2. **首屏要带一次 `?token=`**。`dsh web` 的 launch token 每次进程启动都变，
//    拿到才会下发会话 cookie；不带就是 401。token 换 cookie 后上游回 303，
//    `location` 是**相对路径** `/`，所以不用改写跳转目标。
//
// 3. **两个 polyfill 得补**。`crypto.randomUUID` 在 `http://<IP>`（非安全上下文）
//    里原生不可用，而 DSH 连接层拿它生成 RPC id；`AbortSignal.any` 在旧 WebView
//    上缺失会让发送消息直接失败。必须在页面自己的脚本之前注入。

import { createServer, request as httpRequest } from 'node:http';
import { pipeline } from 'node:stream/promises';
import { networkInterfaces } from 'node:os';
import { Socket } from 'node:net';
import { gunzipSync, inflateSync, brotliDecompressSync } from 'node:zlib';

import { qrMap } from './qr.mjs';
import { deviceIdOf, deviceName } from './device.mjs';

export { deviceIdOf };
import { currentVersion, isNewer, latestVersion } from './version.mjs';
import { latestApp } from './app-release.mjs';

/** DSH 会话 cookie 的前缀（`dsh-client-connection` 的 browser-auth）。 */
const COOKIE_PREFIX = 'dsh-auth-';

/** 注入标记：既用于防重复注入，也用于测试断言。 */
export const INJECT_MARK = 'data-dshgo-polyfill';

/** 免鉴权的自描述端点，方便客户端做自动发现。 */
export const INFO_PATH = '/__dshgo__/info';

/** 读自己的 package.json：只给兜底用（GitHub 查不到时用发版时写死的版本）。 */
function readPkgSync() {
  try {
    const here = dirname(fileURLToPath(import.meta.url));
    return JSON.parse(readFileSync(join(here, '..', 'package.json'), 'utf8'));
  } catch {
    return {};
  }
}

/** 小组件数据端点（工作区 / 会话 / 上下文占比 / 定时任务 / 余额）。 */
export const WIDGET_STATE_PATH = '/__dshgo__/widget/state';

/**
 * 页面级 polyfill。必须在 DSH 自己的脚本之前跑。
 * 只在缺失时定义，不覆盖浏览器原生实现。
 */
export const POLYFILL = `<script ${INJECT_MARK}="1">(function(){
try{
  if(self.crypto&&!self.crypto.randomUUID){
    self.crypto.randomUUID=function(){
      var b=new Uint8Array(16);self.crypto.getRandomValues(b);
      b[6]=b[6]&15|64;b[8]=b[8]&63|128;
      var h='';for(var i=0;i<16;i++){var x=b[i].toString(16);h+=x.length<2?'0'+x:x;
        if(i===3||i===5||i===7||i===9)h+='-';}
      return h;
    };
  }
}catch(e){}
try{
  if(self.AbortSignal&&!self.AbortSignal.any){
    self.AbortSignal.any=function(signals){
      var ctrl=new AbortController(),list=Array.prototype.slice.call(signals||[]),done=false;
      function stop(s){if(done)return;done=true;try{ctrl.abort(s&&s.reason)}catch(e){ctrl.abort()}}
      for(var i=0;i<list.length;i++){
        if(list[i].aborted){stop(list[i]);break}
        list[i].addEventListener('abort',(function(s){return function(){stop(s)}})(list[i]),{once:true});
      }
      return ctrl.signal;
    };
  }
}catch(e){}
})();</script>`;

/**
 * 自描述端点的响应体。
 *
 * 抽成独立函数是为了能单测：它决定了设置页显示什么，而其中「代理到底有没有在监听」
 * 是前端区分「没在跑」和「读不到端点」的唯一依据 —— 早期版本没有这个字段，
 * 于是本机直连 3080 时（端点只存在于 3081）页签只能说一句含糊的「未在监听」。
 *
 * @param {{port: number|null, upstreamPort: number}} state 代理的当前状态。
 * @param {Array<{name: string, address: string}>} [addresses] 网卡列表（测试注入用）。
 */
/**
 * 这台电脑的稳定标识。
 *
 * 用途是让手机端把「同一个 DSH 的两条地址」（家里局域网 / 出门 Tailscale）
 * 认成一台设备，而不是两张卡片。用「主机名 + 用户名 + 平台」派生，
 * 不落盘也不用管理员权限；换用户名或改主机名会换 id —— 那时本来就该算新设备。
 */

/** 上游 `dsh web` 这次到底在不在监听（400ms 内连一下 127.0.0.1:port）。 */
function upstreamAlive(port) {
  return new Promise((resolve) => {
    if (!port) return resolve(false);
    const sock = new Socket();
    let done = false;
    const finish = (ok) => {
      if (done) return;
      done = true;
      try { sock.destroy(); } catch {}
      resolve(ok);
    };
    sock.setTimeout(400);
    sock.once('connect', () => finish(true));
    sock.once('timeout', () => finish(false));
    sock.once('error', () => finish(false));
    sock.connect(port, '127.0.0.1');
  });
}

export async function buildInfoPayload({ port, upstreamPort }, addresses = lanAddresses()) {
  const listening = typeof port === 'number' && Number.isFinite(port);
  const all = listening ? addresses : [];
  const urlOf = (it) => `http://${it.address}:${port}`;
  const urls = all.map(urlOf);
  // 设备身份：手机端据此把两条地址并成一台设备（一张卡、两条通道）
  const device = { id: deviceIdOf(), name: deviceName() };
  // 一次添加全部地址：手机扫一次就把「局域网 + Tailscale」两条通道一起加进设备列表。
  // 只有一条地址时不给 —— 那样多一步选择，没意义。
  const pair = urls.length > 1
    ? JSON.stringify({ dshgo: 2, deviceId: device.id, name: device.name, urls })
    : '';
  // 版本信息：设置页据此提示插件更新。
  // **只提示，不自动装** —— 在宿主进程里改自己的依赖，改错了 dsh web 起不来，
  // 而恢复要靠手改 profile 文件。这件事该由人来按下回车。
  //
  // 查不到时 latest 为空，页面就不显示这一块 —— 宁可不说，也不误报。
  const current = currentVersion();
  const latest = await latestVersion().catch(() => '');

  return {
    name: 'dshgo',
    listening,
    port: listening ? port : null,
    upstreamPort,
    version: current,
    latestVersion: latest,
    // 手机 App 的最新版本 / 下载地址：客户端页面的「手机 App」卡片按它渲染，
    // 不再把版本号写死在 client.js 里（写死的那个停在了 beck.10）。
    app: await latestApp(readPkgSync()).catch(() => null),
    updateAvailable: Boolean(latest) && Boolean(current) && isNewer(latest, current),
    addresses: urls,
    // 一次添加全部地址的扫码载荷（JSON 字符串），单地址时为空串
    pair,
    deviceId: device.id,
    deviceName: device.name,
    // 按通道分组：客户端不用自己再猜哪个是 100.x
    addrs: {
      lan: all.filter((it) => !isTailscaleAddress(it.address)).map(urlOf),
      tail: all.filter((it) => isTailscaleAddress(it.address)).map(urlOf),
    },
    // 上游 `dsh web` 这次在不在监听。
    // 「收到了 /info 但上游没起来」和「整个电脑连不上」是两件事，
    // 客户端以前只能看到 listening=false 然后说一句含糊的「转发层没在监听」。
    upstreamReachable: await upstreamAlive(upstreamPort),
    // 单独一组：设置页据此判断「从外面访问」是否已经就绪
    tailscale: all.filter((it) => isTailscaleAddress(it.address)).map(urlOf),
    // 地址 → SVG 二维码。手机扫码即可打开，不用手敲 IP。
    // 生成失败就是空对象，前端降级为只显示文字。
    // 多条地址时额外给 `pair` 那张（key 就是载荷原文），面板据此多渲染一张「一次加全部」。
    qrcodes: await qrMap(pair ? [...urls, pair] : urls),
  };
}

/**
 * 局域网「主动要地址」的 UDP 应答体（应答手机广播的 discover 请求）。
 *
 * 和 buildInfoPayload 的区别：**只读本地状态，不查 npm / GitHub / 二维码**。
 * 手机广播扫网时一个应答必须在几十毫秒内回去，公网慢或断网都不能拖住它。
 * 字段足够手机把设备认出来、补齐 LAN + Tailscale 两条通道并立刻尝试连接。
 */
export async function buildDiscoveryReply({ port, upstreamPort }, nonce, addresses = lanAddresses()) {
  const listening = typeof port === 'number' && Number.isFinite(port);
  const all = listening ? addresses : [];
  const urlOf = (it) => `http://${it.address}:${port}`;
  return {
    name: 'dshgo',
    type: 'discover-reply',
    proto: 1,
    nonce,
    listening,
    port: listening ? port : null,
    upstreamPort,
    version: currentVersion(),
    deviceId: deviceIdOf(),
    deviceName: deviceName(),
    addrs: {
      lan: all.filter((it) => !isTailscaleAddress(it.address)).map(urlOf),
      tail: all.filter((it) => isTailscaleAddress(it.address)).map(urlOf),
    },
    upstreamReachable: await upstreamAlive(upstreamPort),
  };
}

/** 只对 HTML 文档注入，别把二进制响应体读进内存。 */
function isHtml(contentType) {
  return String(contentType ?? '').toLowerCase().includes('text/html');
}

function acceptsHtml(accept) {
  return typeof accept === 'string' && accept.includes('text/html');
}

function decodeBody(buf, encoding) {
  switch (String(encoding ?? '').toLowerCase()) {
    case 'gzip':
    case 'x-gzip':
      return gunzipSync(buf);
    case 'deflate':
      return inflateSync(buf);
    case 'br':
      return brotliDecompressSync(buf);
    default:
      return buf;
  }
}

import { resolveTheme } from './theme.mjs';
export { resolveTheme };

/** 插到 `<head>` 之后（页面自己的脚本之前）；没有 head 就放最前面。 */
export function injectPolyfill(html, theme = '') {  if (html.includes(INJECT_MARK)) return html;
  // 手机端 WebView 不会把系统深色反映到 `prefers-color-scheme` 上（Android WebView 的已知行为），
  // 于是 DSH 的「跟随系统」永远是浅色。App 把自己当前的 uiMode 通过 X-Fnh-Theme 头带过来，
  // 这里在页面脚本之前把 matchMedia 的判定改成我们说了算。
  const injected = (theme === 'dark' || theme === 'light' ? themeScript(theme) : '') + POLYFILL;
  const m = /<head[^>]*>/i.exec(html);
  if (m) {
    const at = m.index + m[0].length;
    return html.slice(0, at) + injected + html.slice(at);
  }
  return injected + html;
}

/** 主题补丁：只改 `prefers-color-scheme` 这一个查询，其余 matchMedia 原样透传。 */
function themeScript(theme) {
  const dark = theme === 'dark';
  return `<script data-fnh-theme="${theme}">(function(){
try{
  var dark=${dark ? 'true' : 'false'};
  document.documentElement.style.colorScheme=dark?'dark':'light';
  var mm=window.matchMedia;
  if(typeof mm==='function'&&!mm.__fnhPatched){
    var patched=function(q){
      var r=mm.call(window,q);
      try{
        if(typeof q==='string'&&q.indexOf('prefers-color-scheme: dark')>=0){
          Object.defineProperty(r,'matches',{configurable:true,get:function(){return dark}});
        }else if(typeof q==='string'&&q.indexOf('prefers-color-scheme: light')>=0){
          Object.defineProperty(r,'matches',{configurable:true,get:function(){return !dark}});
        }
      }catch(e){}
      return r;
    };
    patched.__fnhPatched=true;
    window.matchMedia=patched;
  }
}catch(e){}
})();</script>`;
}

/**
 * 判断是不是 Tailscale 分配的地址。
 *
 * Tailscale 从 **100.64.0.0/10**（CGNAT 段）里发地址，所以第二个八位组落在
 * 64–127 就是它。这个判断让插件能主动告诉用户「公网访问已经就绪」，
 * 而不是只甩一段静态说明让人自己去对。
 *
 * 注意 100.64/10 严格来说不止 Tailscale 在用（部分运营商 CGNAT 也用），
 * 但落在这一段的网卡地址在实际使用中就是 Tailscale 隧道。
 */
export function isTailscaleAddress(address) {
  const m = /^100\.(\d{1,3})\.\d{1,3}\.\d{1,3}$/.exec(String(address ?? ''));
  if (m === null) return false;
  const second = Number(m[1]);
  return second >= 64 && second <= 127;
}

/**
 * 虚拟网卡的名字特征。
 *
 * TUN/TAP（Clash 的「Meta Tunnel」、OpenVPN、WireGuard）、Hyper-V/WSL、VMware、
 * VirtualBox、Docker、蓝牙 PAN、Wi-Fi Direct 都会带一个能 ping 通自己、但别的机器
 * 根本连不到的 IPv4。把它们当「局域网地址」报出去，用户就会照着一个只在电脑内部
 * 有效的地址去连 —— 生成的二维码扫过去永远是打不开。
 */
const VIRTUAL_IFACE = [
  /^meta$/i,
  /meta\s*tunnel/i,
  /tunnel/i,
  /^tun\d*$/i,
  /^tap\d*$/i,
  /^utun\d*$/i,
  /wintun/i,
  /^vethernet/i,
  /hyper-?v/i,
  /vmware/i,
  /virtualbox/i,
  /^vbox/i,
  /^wsl/i,
  /\bwsl\b/i,
  /docker/i,
  /^br-/i,
  /^veth/i,
  /tailscale/i,
  /zerotier/i,
  /hamachi/i,
  /radmin/i,
  /openvpn/i,
  /wireguard/i,
  /bluetooth/i,
  /wi-?fi\s*direct/i,
  /npcap/i,
];

/** 网卡名像不像虚拟网卡（TUN/TAP、虚拟机、容器、VPN…）。 */
export function isVirtualInterface(name) {
  const n = String(name ?? '');
  return VIRTUAL_IFACE.some((re) => re.test(n));
}

/**
 * 这个 IPv4 值不值得给用户。
 *
 * 去掉回环、组播/广播、链路本地（169.254/16，没拿到 DHCP 时的自配地址），
 * 以及 198.18.0.0/15 —— RFC 2544 的压测段，Clash/mihomo 的 TUN 拿它做 fake-ip
 * 网关（常见 198.18.0.1），在别的设备上属于「路由不到」的存在。
 */
function isUsableLanAddress(address) {
  const parts = String(address ?? '').split('.').map(Number);
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts;
  if (a === 0 || a === 127 || a >= 224) return false;
  if (a === 169 && b === 254) return false;
  if (a === 198 && (b === 18 || b === 19)) return false;
  return true;
}

/**
 * 真实局域网地址排前面：App/小组件拿的是列表里的第一条，
 * 以前它可能是 Clash TUN 的 198.18.0.1，现在要保证是 192.168/10/172.16 这些能连的。
 */
function addressRank(address) {
  const [a, b] = String(address).split('.').map(Number);
  if (a === 192 && b === 168) return 0;
  if (a === 10) return 1;
  if (a === 172 && b >= 16 && b <= 31) return 2;
  if (isTailscaleAddress(address)) return 3;
  return 4;
}

/**
 * 过滤 + 排序网卡列表（纯函数，便于单测）。
 *
 * Tailscale 的名字虽然也带「tailscale」，但它的地址是给外部用的通道，
 * 必须留下 —— 判定只按 IP 段，不看名字。
 */
export function usableLanAddresses(list) {
  const seen = new Set();
  const out = [];
  for (const it of list ?? []) {
    const address = String(it?.address ?? '');
    if (!isTailscaleAddress(address) && isVirtualInterface(it?.name)) continue;
    if (!isUsableLanAddress(address)) continue;
    if (seen.has(address)) continue;
    seen.add(address);
    out.push({ name: it.name, address });
  }
  return out.sort((x, y) => addressRank(x.address) - addressRank(y.address));
}

/** 本机所有非回环 IPv4，用来告诉用户该填哪个地址。 */
export function lanAddresses() {
  const out = [];
  try {
    for (const [name, list] of Object.entries(networkInterfaces() ?? {})) {
      for (const it of list ?? []) {
        if (it.family === 'IPv4' && !it.internal) out.push({ name, address: it.address });
      }
    }
  } catch {
    /* 取不到就算了，不是致命问题 */
  }
  return usableLanAddresses(out);
}

/**
 * 建立局域网转发代理。
 *
 * @param {object} options
 * @param {number} [options.port] 对外监听端口。
 * @param {string} [options.bind] 对外绑定地址，默认 0.0.0.0。
 * @param {{host:string,port:number}} [options.upstream] 上游（本机 dsh web）。
 * @param {() => string} [options.launchToken] 实时取 launch token。
 * @param {(msg:string)=>void} [options.warn] 日志（只报错，避免刷屏）。
 */
export function createLanProxy({
  /** 访问闸门；未设密码时它内部会直接放行。由 lib/index.js 传进来。 */
  gate = null,
  port = 3081,
  bind = '0.0.0.0',
  upstream = { host: '127.0.0.1', port: 3080 },
  launchToken = () => '',
  warn = () => {},
} = {}) {
  // 所有转发到上游的请求都用这一个 authority；cookie 绑定就靠它一致。
  const authority = `${upstream.host}:${upstream.port}`;

  /** 已详打过的请求形状 —— 客户端会不停重连，同一形状打一次就够。 */
  const loggedShapes = new Set();

  /** 把入站请求头改写成「看起来来自本机」的那一份。 */
  function loopbackHeaders(rawHeaders) {
    const headers = { ...rawHeaders };
    headers.host = authority;
    // 栅栏要求 Origin 与 Host 同源（缺 Origin 则放行）
    if (headers.origin !== undefined) headers.origin = `http://${authority}`;

    // ★ 标记「这个请求是从转发端口进来的」，用于区分「本机浏览器」和「网络来的」。
    //
    // 为什么不能只看 remoteAddress：代理转发给上游时**是从 127.0.0.1 发起的**，
    // 所以经由局域网的请求在插件看来也是"本机" —— 只判 remoteAddress 的话，
    // 同网络里任何人都能调那些"仅本机"的端点（比如改访问密码，把机主锁在门外）。
    //
    // 赋值而不是追加：**覆盖客户端自带的同名头**，否则这个标记可以伪造。
    headers['x-dshgo-proxied'] = '1';

    // 压缩交给上游决定，这里不干预
    return headers;
  }

  /** 首屏补一次 `?token=`，否则拿不到会话 cookie。 */
  function pathWithLaunchToken(url) {
    const parsed = new URL(url, `http://${authority}`);
    const token = (() => {
      try {
        return launchToken() || '';
      } catch {
        return '';
      }
    })();
    if (token) parsed.searchParams.set('token', token);
    return parsed.pathname + parsed.search;
  }

  const server = createServer(async (req, res) => {
    // 这个 listener 绑在 0.0.0.0 上，面对的是**随时会消失**的远程客户端：
    // 手机锁屏、切 Wi-Fi/流量、Tailscale 重连、App 被冻结，都会把一条正在读写的
    // 连接直接 RST。Node 的 Socket 默认会把这种 error 升级成 uncaughtException，
    // 一条 ECONNRESET 就能把整个 DSH 宿主带走（2026-11-09 15:24 就是这么崩的）。
    // 所以这里把「客户端没了」记成状态，所有写回都先看这个状态，而不是让事件冒泡。
    let clientGone = false;
    let activeProxyReq = null;
    const onClientGone = () => {
      clientGone = true;
      try { activeProxyReq?.destroy(); } catch { /* 已经关了 */ }
    };
    res.on('error', onClientGone);
    res.on('close', () => {
      if (!res.writableEnded) onClientGone();
    });
    req.on('error', onClientGone);
    req.on('aborted', onClientGone);

    try {
    // 注意：/__dshgo__/info 不在这里处理，直接转发给上游 ——
    // 那个端点由 web server 上的插件路由提供，这样本机直连 3080 也能拿到，
    // 而不是只有走代理端口才拿得到（早期版本就栽在这上面）。同一个处理器，
    // 一份数据源，不用两处同步。

    // ★ 闸门必须在**注入启动 token 之前**。
    //
    // 那个 token 一注入，请求就等于已经登录了 —— 顺序反了闸门就是摆设。
    // 这一条是整个功能的要害，见 lib/gate.mjs 顶部说明。
    if (gate !== null) {
      const gated = await gate(req, res);
      if (gated) return;
    }

    const reqUrl = new URL(req.url ?? '/', `http://${authority}`);
    // 首屏判定放宽：WebView / 部分浏览器发 `Accept: */*` 或不发 Accept，
    // 只认 text/html 会漏掉它们的顶层导航，请求便不带 token，直接吃 401。
    const isNavigation = req.method === 'GET'
      && (acceptsHtml(req.headers.accept) || !req.headers.accept || req.headers.accept.includes('*/*'));
    const isRootNavigation = isNavigation && reqUrl.pathname === '/';

    // 首屏补 token 的两条约束（上一版无条件补，实测导致 ERR_TOO_MANY_REDIRECTS）：
    // ① 已经带 token 的请求绝不能再补 —— 宿主换 cookie 后 303 回 /，再补就是死循环；
    // ② 已有会话 cookie 时先照常放行，只有真失效（401）才补 token 重试一次。
    const alreadyHasToken = reqUrl.searchParams.has('token');
    const hasAuthCookie = /(?:^|;\s*)dsh-auth[^=]*=/.test(String(req.headers.cookie ?? ''));
    const path = isRootNavigation && !alreadyHasToken && !hasAuthCookie
      ? pathWithLaunchToken(req.url ?? '/')
      : (req.url ?? '/');

    /** 上游响应统一的落地处理（HTML 注入 / 原样透传）。 */
    const handleUpstreamResponse = (upRes) => {
        const headers = { ...upRes.headers };

        if (!isHtml(headers['content-type'])) {
          // 非 HTML 原样透传（含大 JSON、SSE、资源文件）
          if (clientGone || res.writableEnded) {
            upRes.destroy();
            return;
          }
          res.writeHead(upRes.statusCode ?? 502, headers);
          // ★ 必须用 pipeline 而不是 pipe：pipe 不转发源流的 error，
          // 上游被 RST 时 `upRes` 会抛 error 且没人接 → 进程级崩溃（就是这次的崩因）。
          // pipeline 在任一端出错/关闭时会把两端都收掉，正好符合「客户端走了就别占着上游」。
          pipeline(upRes, res).catch((err) => {
            if (!clientGone) warn(`dshgo: 响应透传中断 —— ${err?.message ?? err}`);
          });
          return;
        }

        const chunks = [];
        let size = 0;
        // HTML 分支同样要接 error：注入失败可以退回原文，但上游被 RST 时
        // 这个流只会发 error、不会发 end，没人接就是 uncaughtException。
        upRes.on('error', (err) => {
          if (clientGone) return;
          warn(`dshgo: 上游响应中断 —— ${err?.message ?? err}`);
          if (!res.headersSent && !res.writableEnded) {
            res.writeHead(502, { 'content-type': 'text/plain; charset=utf-8' });
            res.end('dshgo: upstream reset');
          } else {
            try { res.destroy(); } catch { /* 已经关了 */ }
          }
        });
        upRes.on('data', (c) => {
          size += c.length;
          // 兜底：HTML 不该这么大，超了就放弃注入直接透传，别把内存吃光
          if (size > 8 * 1024 * 1024) {
            if (!clientGone && !res.writableEnded) {
              res.writeHead(upRes.statusCode ?? 502, headers);
              res.end(Buffer.concat(chunks));
            }
            upRes.destroy();
            return;
          }
          chunks.push(c);
        });
        upRes.on('end', () => {
          // 客户端已经走了就别再写；写回失败的 EPIPE 同样会变成进程级异常。
          if (clientGone || res.writableEnded || res.headersSent) return;
          try {
            const raw = decodeBody(Buffer.concat(chunks), headers['content-encoding']);
            const body = Buffer.from(injectPolyfill(raw.toString('utf8'), resolveTheme(req)), 'utf8');
            // 注入后长度变了：压缩编码、分块传输、原长度三个头全部失效。
            // 漏掉 transfer-encoding 会同时带上 content-length，
            // 客户端直接报 "Content-Length can't be present with Transfer-Encoding"。
            delete headers['content-encoding'];
            delete headers['content-length'];
            delete headers['transfer-encoding'];
            headers['content-length'] = String(body.length);
            headers['cache-control'] = 'no-store';
            res.writeHead(upRes.statusCode ?? 502, headers);
            res.end(body);
          } catch (err) {
            warn(`dshgo: HTML 注入失败，按原样返回 —— ${err?.message ?? err}`);
            try {
              if (!res.headersSent && !res.writableEnded) {
                res.writeHead(upRes.statusCode ?? 502, headers);
                res.end(Buffer.concat(chunks));
              }
            } catch {
              try { res.destroy(); } catch { /* 已经关了 */ }
            }
          }
        });
    };

    const sendUpstream = (targetPath, allowRetry) => {
      const proxyReq = httpRequest(
        {
          host: upstream.host,
          port: upstream.port,
          method: req.method,
          path: targetPath,
          headers: loopbackHeaders(req.headers),
          agent: false,
        },
        (upRes) => {
          // cookie 存的是旧 authority（桌面端换端口后失效）：401 时补 token 重试一次。
          if (allowRetry && upRes.statusCode === 401 && isNavigation
            && !res.headersSent && !clientGone) {
            // 旧响应会被丢掉，但它仍然可能抛 error（上游 RST / 客户端断开）。
            upRes.on('error', () => { /* 这条响应已经放弃，吞掉 */ });
            upRes.resume();
            warn('dshgo: 首屏 401，补 launch token 重试');
            sendUpstream(pathWithLaunchToken(req.url ?? '/'), false);
            return;
          }
          handleUpstreamResponse(upRes);
        },
      );

      activeProxyReq = proxyReq;

      proxyReq.on('error', (err) => {
        if (clientGone) return;
        warn(`dshgo: 转发失败 ${req.method} ${req.url} —— ${err?.message ?? err}`);
        try {
          if (!res.headersSent && !res.writableEnded) {
            res.writeHead(502, { 'content-type': 'text/plain; charset=utf-8' });
            res.end('dshgo: upstream unreachable');
          } else {
            res.destroy();
          }
        } catch { /* 客户端已经没了 */ }
      });

      // 请求体也可能在中途被重置（手机上传到一半切网），这个流的 error 同样要接。
      req.on('error', () => {
        try { proxyReq.destroy(); } catch { /* 已经关了 */ }
      });
      req.pipe(proxyReq);
    };

    // ③ 401 自愈对"任何顶层导航"都生效，不只 `/`：
    //    深链（?session=…）和路径导航同样会因为旧 cookie 的 authority 失效而 401，
    //    旧逻辑只救根路径，于是深链进来的页面卡在"认证失败"，用户得手点刷新。
    sendUpstream(path, isNavigation && !alreadyHasToken);
    } catch (err) {
      // 兜底：任何没预料到的异常都只影响这一个请求，不再升级成宿主级崩溃。
      warn(`dshgo: 请求处理异常 ${req.method} ${req.url} —— ${err?.message ?? err}`);
      try {
        if (!res.headersSent && !res.writableEnded) {
          res.writeHead(500, { 'content-type': 'text/plain; charset=utf-8' });
          res.end('dshgo: internal error');
        } else {
          res.destroy();
        }
      } catch { /* 客户端已经没了 */ }
    }
  });

  // WebSocket（`/api/remote.mux` 的事件流、流式输出）走 upgrade，必须原样穿透
  server.on('upgrade', (req, socket, head) => {
    const proxyReq = httpRequest({
      host: upstream.host,
      port: upstream.port,
      method: req.method,
      path: req.url ?? '/',
      headers: loopbackHeaders(req.headers),
      agent: false,
    });

    proxyReq.on('upgrade', (upRes, upSocket, upHead) => {
      const lines = [`HTTP/1.1 ${upRes.statusCode} ${upRes.statusMessage}`];
      const raw = upRes.rawHeaders;
      for (let i = 0; i < raw.length; i += 2) lines.push(`${raw[i]}: ${raw[i + 1]}`);
      socket.write(`${lines.join('\r\n')}\r\n\r\n`);
      if (upHead?.length) socket.write(upHead);
      // 双向对接。注意**不要**在 close 时 destroy 对端：
      // 上游写完就 end 的话，客户端这边可能还有没 flush 的写，
      // 立刻 destroy 会把数据丢掉（实测：客户端收到 101 却永远等不到内容）。
      // 正常收尾交给 pipe（默认 end: true），我们只在出错和客户端断开时动手。
      upSocket.pipe(socket);
      socket.pipe(upSocket);
      const bye = () => {
        try { socket.destroy(); } catch { /* 已关 */ }
        try { upSocket.destroy(); } catch { /* 已关 */ }
      };
      upSocket.on('error', bye);
      socket.on('error', bye);
      // 客户端先走 → 上游没必要留着
      socket.on('close', () => {
        try { upSocket.destroy(); } catch { /* 已关 */ }
      });
    });

    proxyReq.on('response', (upRes) => {
      // 上游没同意升级（401/403 最常见）：把它的响应**完整**回给客户端。
      //
      // 必须用 end/pipe，不能 write 完就 destroy —— destroy 会把还没 flush 的
      // 字节丢掉，客户端于是只看到 "unexpected end of stream"，看不到状态码，
      // 也就无从知道是被拒了还是路由不存在。
      const lines = [`HTTP/1.1 ${upRes.statusCode} ${upRes.statusMessage}`];
      const raw = upRes.rawHeaders;
      for (let i = 0; i < raw.length; i += 2) lines.push(`${raw[i]}: ${raw[i + 1]}`);
      socket.write(`${lines.join('\r\n')}\r\n\r\n`);
      upRes.pipe(socket);
      upRes.on('end', () => {
        try { socket.end(); } catch { /* 已关 */ }
      });
      upRes.on('error', () => {
        try { socket.destroy(); } catch { /* 已关 */ }
      });
    });

    proxyReq.on('error', (err) => {
      // 把请求本身的形状一起打出来。只报 "socket hang up" 是没法定位的 ——
      // 究竟是路径不对、方法不对、还是 upgrade 头没传过去，全在这些字段里。
      const h = req.headers;
      const brief = [
        req.method, req.url,
        `host=${h.host ?? '-'}`,
        `origin=${h.origin ?? '-'}`,
        `upgrade=${String(h.upgrade ?? '-')}`,
        `connection=${String(h.connection ?? '-')}`,
        `wsKey=${h['sec-websocket-key'] ? 'yes' : 'no'}`,
        `wsVer=${h['sec-websocket-version'] ?? '-'}`,
        `cookie=${h.cookie ? 'yes' : 'no'}`,
        `ext=${String(h['sec-websocket-extensions'] ?? '-')}`,
        `ua=${String(h['user-agent'] ?? '-').slice(0, 24)}`,
      ].join(' ');
      const seen = loggedShapes.has(brief);
      loggedShapes.add(brief);
      if (!seen) {
        warn(`dshgo: WebSocket 转发失败 ${req.url} —— ${err?.message ?? err}\n  [请求] ${brief}`);
      } else {
        warn(`dshgo: WebSocket 转发失败 ${req.url} —— ${err?.message ?? err}（同样的请求形状，详情见上面）`);
      }
      // 上游整个断了（没回任何东西）。至少给客户端一个 502，
      // 而不是留一个没有任何解释的断流。
      try {
        const body = 'dshgo: upstream closed the websocket upgrade';
        socket.end(
          'HTTP/1.1 502 Bad Gateway\r\n'
          + 'Connection: close\r\n'
          + 'Content-Type: text/plain; charset=utf-8\r\n'
          + `Content-Length: ${Buffer.byteLength(body)}\r\n\r\n`
          + body,
        );
      } catch { /* 已关 */ }
    });

    // 必须 end()：否则请求根本没发出去，客户端会一直挂着等 101
    if (head?.length) proxyReq.write(head);
    proxyReq.end();
  });

  server.on('clientError', (_err, socket) => {
    try { socket.destroy(); } catch { /* 已关 */ }
  });

  // 最后一道保险：Socket 上的 'error' 没人接就是 uncaughtException。
  // 这里只兜「连接被对端重置」这一类，不影响正常收发。
  server.on('connection', (socket) => {
    socket.on('error', () => { /* 客户端断开，交给各自的 close 逻辑收尾 */ });
  });

  return {
    authority,
    port,
    /** 真正开始监听；端口被占用时抛 EADDRINUSE。 */
    listen() {
      return new Promise((resolve, reject) => {
        server.once('error', reject);
        server.listen(port, bind, () => {
          server.off('error', reject);
          resolve(server.address());
        });
      });
    },
    close() {
      return new Promise((resolve) => {
        try {
          server.close(() => resolve());
        } catch {
          resolve();
        }
        // 挂着的长连接（WS）不会让 close 返回，直接断开
        try { server.closeAllConnections?.(); } catch { /* 老版本 Node */ }
      });
    },
  };
}
