import test from 'node:test';
import assert from 'node:assert/strict';
import { createSocket } from 'node:dgram';
import { startDiscoveryResponder } from '../lib/discovery.mjs';

function ask(port, payload, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const s = createSocket({ type: 'udp4' });
    const timer = setTimeout(() => { try { s.close(); } catch {} resolve(null); }, timeoutMs);
    s.on('message', (buf) => {
      clearTimeout(timer);
      let msg = null;
      try { msg = JSON.parse(buf.toString('utf8')); } catch {}
      try { s.close(); } catch {}
      resolve(msg);
    });
    s.on('error', () => { clearTimeout(timer); resolve(null); });
    s.send(Buffer.from(JSON.stringify(payload)), port, '127.0.0.1');
  });
}

test('发现应答器：合法请求收到带同一 nonce 的应答', async () => {
  const responder = startDiscoveryResponder({
    getState: () => ({ port: 3081, upstreamPort: 1 }),
    port: 0,
    host: '127.0.0.1',
    log: () => {},
    warn: () => {},
  });
  const port = await responder.bound;
  assert.ok(port > 0, 'UDP 端口应绑定成功');
  try {
    const reply = await ask(port, { name: 'dshgo', type: 'discover', proto: 1, nonce: 'abcdefgh12345678' });
    assert.ok(reply, '应收到应答');
    assert.equal(reply.name, 'dshgo');
    assert.equal(reply.type, 'discover-reply');
    assert.equal(reply.proto, 1);
    assert.equal(reply.nonce, 'abcdefgh12345678');
    assert.equal(reply.listening, true);
    assert.equal(reply.port, 3081);
    assert.ok(Array.isArray(reply.addrs.lan));
    assert.ok(Array.isArray(reply.addrs.tail));
    assert.equal(typeof reply.upstreamReachable, 'boolean');
    assert.equal(JSON.stringify(reply).includes('password'), false);
  } finally {
    await responder.close();
  }
});

test('发现应答器：非本协议/坏 nonce/错误类型一律不回应', async () => {
  const responder = startDiscoveryResponder({
    getState: () => ({ port: 3081, upstreamPort: 1 }),
    port: 0,
    host: '127.0.0.1',
    log: () => {},
    warn: () => {},
  });
  const port = await responder.bound;
  assert.ok(port > 0);
  try {
    assert.equal(await ask(port, { hello: 'world' }, 250), null);
    assert.equal(await ask(port, { name: 'dshgo', type: 'discover', proto: 1, nonce: 'bad' }, 250), null);
    assert.equal(await ask(port, { name: 'dshgo', type: 'other', proto: 1, nonce: 'abcdefgh12345678' }, 250), null);
    assert.equal(await ask(port, { name: 'dshgo', type: 'discover', proto: 2, nonce: 'abcdefgh12345678' }, 250), null);
  } finally {
    await responder.close();
  }
});
