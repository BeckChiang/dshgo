// 局域网主动发现应答器（UDP）。
//
// 手机 App 在同一局域网里不知道电脑现在的地址（换路由器、DHCP 换了 IP、
// 之前的 LAN 地址已过期）时，会向 UDP 3081 广播一个小请求；
// 本模块在电脑端应答，把设备身份、当前 LAN / Tailscale 地址和 TCP 端口带回去。
// 手机拿到后即补齐地址并自动连接 —— 不需要先连上 Tailscale 才能「问」到局域网地址。
//
// 安全边界：应答内容与公开的 /__dshgo__/info 相同（网卡地址 + 设备名 + 版本），
// 不含任何凭据；真正的访问仍由代理的密码闸门把守。只回给请求来源，不做广播回应。

import { createSocket } from 'node:dgram';
import { buildDiscoveryReply } from './proxy.mjs';

/** 发现服务固定监听的 UDP 端口（与默认 TCP 端口一致，但不随 TCP 端口顺延）。 */
export const DISCOVERY_PORT = 3081;
export const DISCOVERY_PROTO = 1;
const NONCE_RE = /^[A-Za-z0-9_-]{8,64}$/;

/**
 * @param {object} opts
 * @param {() => ({port: number|null, upstreamPort: number})} opts.getState 实时取代理状态
 * @param {number} [opts.port] UDP 监听端口（测试可改）
 * @param {string} [opts.host] 绑定地址，默认 0.0.0.0
 * @param {(msg: string) => void} [opts.log]
 * @param {(msg: string) => void} [opts.warn]
 */
export function startDiscoveryResponder({ getState, port = DISCOVERY_PORT, host = '0.0.0.0', log = console.log, warn = console.warn } = {}) {
  const socket = createSocket({ type: 'udp4', reuseAddr: true });
  let closed = false;
  let pending = 0;

  const onMessage = (buf, rinfo) => {
    if (closed || pending > 16) return;
    let msg;
    try {
      msg = JSON.parse(buf.toString('utf8'));
    } catch {
      return;
    }
    // 只认本协议的发现请求；其它广播包一律忽略，也不回错误（避免被当反射源）。
    if (!msg || msg.name !== 'dshgo' || msg.type !== 'discover' || msg.proto !== DISCOVERY_PROTO) return;
    const nonce = msg.nonce;
    if (typeof nonce !== 'string' || !NONCE_RE.test(nonce)) return;
    pending += 1;
    Promise.resolve()
      .then(async () => {
        const state = getState?.();
        if (!state) return null;
        const reply = await buildDiscoveryReply({ port: state.port, upstreamPort: state.upstreamPort }, nonce);
        if (reply.listening !== true) return null;
        return reply;
      })
      .then((reply) => {
        if (!reply || closed) return;
        const data = Buffer.from(JSON.stringify(reply), 'utf8');
        socket.send(data, rinfo.port, rinfo.address, (err) => {
          if (err && !closed) warn(`dshgo: 发现应答发送失败 (${rinfo.address}:${rinfo.port})：${err.message}`);
        });
      })
      .catch((err) => {
        if (!closed) warn(`dshgo: 发现应答生成失败：${err?.message ?? err}`);
      })
      .finally(() => { pending -= 1; });
  };

  socket.on('message', onMessage);
  socket.on('error', (err) => {
    if (closed) return;
    warn(`dshgo: 局域网发现 UDP 服务异常（${port}）：${err?.message ?? err}；局域网自动发现不可用，已保存地址仍可直连`);
    try { socket.close(); } catch { /* 已关闭 */ }
  });

  const bound = new Promise((resolve) => {
    socket.once('listening', () => {
      const actual = socket.address()?.port ?? port;
      log(`dshgo: 局域网发现 UDP :${actual}（手机同网段会自动发现本机）`);
      resolve(actual);
    });
    socket.once('error', () => resolve(null));
    socket.bind(port, host);
  });

  return {
    port,
    bound,
    close() {
      if (closed) return Promise.resolve();
      closed = true;
      socket.removeListener('message', onMessage);
      return new Promise((resolve) => {
        try { socket.close(() => resolve()); } catch { resolve(); }
      });
    },
  };
}
