// 小组件数据端点的行为测试：重点是「哪些会话该出现在首页」。
//
// 跑法：node test/widget-state.test.mjs

import { test } from 'node:test';
import assert from 'node:assert/strict';

import { buildWidgetState, isInternalSession } from '../lib/widget-state.mjs';

const HOME = 'C:\\Users\\recko\\DSH';

/** 造一条 sessionQuery.listSessions() 的记录。 */
function record(id, title, extra = {}) {
  return {
    header: { id, cwd: HOME, createdAt: 1_700_000_000_000, ...extra.header },
    ...extra,
    __title: title,
  };
}

/**
 * 最小可用的服务桩：一个工作区、若干会话、标题快照。
 * 没有 agents / tokenMeter 时 sessionMetrics 会走 `sessionQuery.observeSession`
 * 不存在的分支，直接返回 idle，不额外读日志。
 */
function services(records) {
  return {
    workspaceRegistry: {
      list: async () => [{ id: 'ws-1', title: 'DSH', path: HOME }],
      resolveByPath: async () => null,
    },
    sessionQuery: {
      listSessions: async () => records,
      readTitleSnapshots: async (ids) =>
        ids.map((id) => {
          const hit = records.find((r) => r.header.id === id);
          return { sessionId: id, status: 'fulfilled', value: { title: { title: hit?.__title ?? '' } } };
        }),
    },
  };
}

test('内部会话前缀识别', () => {
  assert.equal(isInternalSession('mnemon-review-owner-v1-0f62f101-4560-4317-a2b5-530bf461fb2b'), true, 'owner 族同样要挡');
  assert.equal(isInternalSession('mnemon-review-v1-0f62f101-4560-4317-a2b5-530bf461fb2b'), true);
  assert.equal(isInternalSession('mnemon-run-v1-0d961c4f-08c4-4bf7-8177-3214036cc065'), true, 'run 这一族同样要挡');
  assert.equal(isInternalSession('dsh-mnemon-review'), false, '只是含关键字，不以前缀开头就不算');
  assert.equal(isInternalSession('9f2c1a4e-1111-2222-3333-444455556666'), false);
  assert.equal(isInternalSession(''), false);
  assert.equal(isInternalSession(null), false);
});

test('小组件不显示插件后台会话，真实对话照常显示', async () => {
  const records = [
    record('mnemon-review-v1-aaa', 'Mnemon · idle review'),
    record('s-real-1', '检查 dshops 插件功能'),
    record('mnemon-review-v1-bbb', 'Mnemon · idle review'),
    record('s-real-2', 'Fnh Go 小组件改版'),
  ];

  const state = await buildWidgetState(services(records), { sessionLimit: 5 });
  const ws = state.workspaces.find((item) => item.id === 'ws-1');
  assert.ok(ws, '工作区应该存在');

  const ids = ws.sessions.map((item) => item.id);
  assert.deepEqual(ids, ['s-real-1', 's-real-2'], '后台会话必须被滤掉，顺序保持原样');
  assert.equal(ws.sessionCount, 2, '计数也要按过滤后的算');
});

test('全部都是后台会话时，工作区里是空列表而不是报错', async () => {
  const records = [
    record('mnemon-review-v1-ccc', 'Mnemon · idle review'),
    record('mnemon-review-v1-ddd', 'Mnemon · idle review'),
  ];

  const state = await buildWidgetState(services(records), { sessionLimit: 5 });
  const ws = state.workspaces.find((item) => item.id === 'ws-1');
  assert.deepEqual(ws.sessions, []);
  assert.equal(ws.sessionCount, 0);
});

test('visibleSessionIds 是侧栏可见会话的全集，不受 limit 与后台过滤影响', async () => {
  const records = [
    record('s-1', '会话 1'),
    record('s-2', '会话 2'),
    record('s-3', '会话 3'),
    record('s-4', '会话 4'),
    record('mnemon-review-owner-v1-aaa', 'Mnemon · owner review'),
    record('child-session', '子代理', { header: { parentSession: 's-1', delegationDepth: 1 } }),
    record('seeded', '预置', { header: { isSeeded: true } }),
    record('s-5', '会话 5'),
  ];

  const state = await buildWidgetState(services(records), { sessionLimit: 2 });
  const ws = state.workspaces.find((item) => item.id === 'ws-1');
  assert.equal(ws.sessions.length, 2, '小组件展示仍按 limit 截断');
  assert.deepEqual(
    state.visibleSessionIds.slice().sort(),
    ['s-1', 's-2', 's-3', 's-4', 's-5'],
    '所有真实会话都在白名单里；后台/子代理/预置会话不在',
  );
});

test('allSessions 每工作区最多返回 10 条有标题会话且保持原排序', async () => {
  const records = Array.from({ length: 15 }, (_, i) => record(`s-${i + 1}`, `会话 ${i + 1}`));
  // 空标题会话夹在中间：必须跳过，并由后面的有标题会话补足第 10 条。
  records.splice(2, 0, record('s-empty-title', ''));
  const limited = await buildWidgetState(services(records), { sessionLimit: 2 });
  assert.equal(limited.workspaces[0].sessions.length, 2, '默认仍按 limit 截断');
  const all = await buildWidgetState(services(records), { sessionLimit: 2, allSessions: true });
  const ws = all.workspaces[0];
  assert.equal(ws.sessions.length, 10, 'allSessions 每个工作区最多返回 10 条');
  const expected = records.filter((r) => r.__title !== '').slice(0, 10).map((r) => r.header.id);
  assert.deepEqual(ws.sessions.map((s) => s.id), expected, '顺序仍是宿主侧栏顺序，空标题跳过');
  assert.ok(ws.sessions.every((s) => s.id !== 's-empty-title'));
  assert.equal(ws.sessionCount, 16, 'sessionCount 仍是工作区全部真实会话数');
});

test('activeSessions 汇总最近一小时有活动的会话，跨工作区且不受每区 limit 限制', async () => {
  const now = Date.now();
  const longSummary = '摘要：' + '甲'.repeat(150);
  const A = 'C:\\work\\alpha';
  const B = 'C:\\work\\beta';
  const mk = (id, cwd, title) => ({
    header: { id, cwd, createdAt: 1_700_000_000_000 },
    __title: title,
  });
  const records = [
    mk('a-1', A, 'Alpha 最近'),
    mk('a-old', A, 'Alpha 旧会话'),
    mk('b-1', B, 'Beta 最近'),
    mk('b-2', B, 'Beta 第二条'),
  ];
  const svc = services(records);
  svc.workspaceRegistry = {
    list: async () => [
      { id: 'ws-a', title: 'Alpha', path: A },
      { id: 'ws-b', title: 'Beta', path: B },
    ],
    resolveByPath: async (p) => (p === A ? { id: 'ws-a', title: 'Alpha', path: A } : { id: 'ws-b', title: 'Beta', path: B }),
  };
  svc.sessionQuery.observeSession = async (id) => ({
    projections: { values: {} },
    events: [
      {
        type: 'assistant/message',
        time: id === 'a-old' ? now - 2 * 60 * 60 * 1000 : now - 5 * 60 * 1000,
        data: { message: { content: [{ type: 'text', text: id === 'a-1' ? longSummary : `摘要：${id} 摘要` }] } },
      },
    ],
    dispose() {},
  });
  const state = await buildWidgetState(svc, { sessionLimit: 1 });
  const ids = state.activeSessions.map((s) => s.id);
  assert.ok(ids.includes('a-1'), 'Alpha 的最近会话虽然在每区 limit 之外也必须进活动列表');
  assert.ok(ids.includes('b-2'), 'Beta 的第二条同样要进');
  assert.ok(!ids.includes('a-old'), '两小时前的旧会话不该出现');
  const a1 = state.activeSessions.find((s) => s.id === 'a-1');
  assert.equal(a1.workspaceTitle, 'Alpha');
  assert.ok(a1.summary.length > 100, '摘要长度放宽到 240，不再截在 100 字');

  // fresh=1：跳过 contextCache，同一会话有新回答时必须立刻看到新摘要
  const before = state.activeSessions.find((s) => s.id === 'b-1').summary;
  svc.sessionQuery.observeSession = async (id) => ({
    projections: { values: {} },
    events: [{
      type: 'assistant/message',
      time: now,
      data: { message: { content: [{ type: 'text', text: id === 'b-1' ? '摘要：完成后的新答案' : '摘要：普通' }] } },
    }],
    dispose() {},
  });
  const cached = await buildWidgetState(svc, { sessionLimit: 1 });
  assert.equal(cached.activeSessions.find((s) => s.id === 'b-1').summary, before, '默认走 120 秒缓存');
  const fresh = await buildWidgetState(svc, { sessionLimit: 1, fresh: true });
  assert.equal(fresh.activeSessions.find((s) => s.id === 'b-1').summary, '完成后的新答案', 'fresh 必须绕过缓存拿最新摘要');
});

test('allSessions 冷构建最多返回 10 条且完整读取日志的会话数仍有上限', async () => {
  // 以前全量列表会给前 64 条逐一重放整份日志；工作区历史一长，首次构建就超过手机 7 秒请求超时。
  const records = Array.from({ length: 60 }, (_, i) => record(`budget-${i}`, `会话 ${i}`));
  const svc = services(records);
  let reads = 0;
  const old = Date.now() - 2 * 60 * 60 * 1000;
  svc.sessionQuery.observeSession = async (id) => {
    reads += 1;
    await new Promise((resolve) => setTimeout(resolve, 2));
    return {
      projections: { values: {} },
      events: [{
        type: 'assistant/message',
        time: old,
        data: { message: { content: [{ type: 'text', text: `摘要：${id}` }] } },
      }],
      dispose() {},
    };
  };
  const state = await buildWidgetState(svc, { sessionLimit: 5, allSessions: true, fresh: true });
  assert.equal(state.workspaces[0].sessions.length, 10, '工作区历史再多也只返回前 10 条有标题会话');
  assert.ok(reads <= 24, `单次构建最多完整读 24 条日志，实际 ${reads}`);
  assert.ok(state.workspaces[0].sessions[0].summary !== null, '排在前面的会话仍带完整摘要');
});
