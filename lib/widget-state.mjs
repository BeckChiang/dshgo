/**
 * 小组件数据端点：把「工作区 / 会话 / 上下文占比 / 定时任务 / 账户余额」聚合成一份 JSON，
 * 供 Android 两个 3×2 组件（会话组件、定时组件）拉取。
 *
 * 设计要点：
 * - 所有数据源都通过 Cordis 硬依赖注入拿到（见 index.js 的 ctx.inject），未注入的服务取不到。
 * - 每个数据源独立 try/catch，单个失败只让对应字段为 null，并把原因写进 sources，
 *   绝不因为「余额登录态过期」就让整个端点 500。
 * - 会话与工作区的归属靠 cwd 反查（SessionHeader 没有 workspaceId）。
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { WIDGET_STATE_PATH } from './proxy.mjs';

/**
 * 内部会话的 id 前缀。
 *
 * 插件会自己开后台会话干活（dsh-mnemon 的空闲审查每跑一次就建一个
 * `mnemon-review-v1-<uuid>`，另有一条自建 run 路径建 `mnemon-run-v1-<uuid>`），
 * 它们躺在会话存储里、有标题、也算「会话」，但用户眼里只有真实对话。
 * 小组件列全量会把它们铺满首页。
 *
 * 已知两族都在本机实测出现过（2026-11-20：review 63 个、run 35 个）；
 * 只写 review 会漏掉 run，那批正是「过滤后列表里还剩一堆」的来源。
 */
const INTERNAL_SESSION_PREFIXES = ['mnemon-review-owner-v1-', 'mnemon-review-v1-', 'mnemon-run-v1-'];

/** 这个会话是不是插件自己开的后台会话（不是用户说的「对话」）。 */
export function isInternalSession(id) {
  const value = String(id ?? '');
  return INTERNAL_SESSION_PREFIXES.some((prefix) => value.startsWith(prefix));
}

const DEFAULT_SESSION_LIMIT = 5;
const MAX_SESSION_LIMIT = 20;
/** 手机全量列表（sessions=all）每个工作区最多返回的会话数；排序与侧栏一致，取前 N 条。 */
const ALL_SESSIONS_LIMIT = 10;
/** 为凑够 ALL_SESSIONS_LIMIT 条有标题会话，最多读取这么多条候选的标题快照。 */
const ALL_SESSION_CANDIDATES = Math.max(ALL_SESSIONS_LIMIT * 6, 24);
/** 摘要给足内容：手机通知、小组件和列表都直接用这一份。 */
const SUMMARY_MAX = 240;
/** 「最近活动」窗口：一小时内有过消息（或正在跑）的会话才进入活动列表。 */
const ACTIVE_WINDOW_MS = 60 * 60 * 1000;
const ACTIVE_LIMIT = 16;
const ACTIVE_CANDIDATES = 64;
/** 每个工作区最多对前 N 条会话做完整日志读取（摘要 / 上下文占比）；其余走轻量路径或缓存。 */
const HEAVY_CANDIDATES = 12;
/** 单次构建里完整重放会话日志的总预算：工作区再多、会话再多也不会把事件循环拖到手机超时。 */
const HEAVY_BUDGET = 24;
const MAX_SCHEDULES = 20;
/** 非活跃会话的上下文占比要读一次日志，缓存两分钟，避免手机每次刷新都重读。 */
const CONTEXT_TTL_MS = 120_000;
const contextCache = new Map();
/** 正在后台刷新的会话 id，避免每次轮询都给同一会话重复排队。 */
const contextRefreshing = new Set();
/** 后台刷新队列：一次只补一条，避免把刚修好的请求高峰挪成后台日志读取高峰。 */
const warmQueue = [];
let warmActive = 0;
let warmTimer = null;
/** 正在进行的同步/异步状态构建数；构建期间暂停后台预热，避免和响应争抢日志读取。 */
let buildsActive = 0;
const WARM_CONCURRENCY = 1;

/**
 * 置顶 / 归档不在 workspaceRegistry 的公开接口里（那个服务只有 pinSession/unpinSession），
 * 但 DSH 自己的 workspace 存储文件里有：$DSH_HOME/storages/workspace.json 的
 * global.pinnedSessionIds（最近置顶的排最前）与 global.archivedSessionIds。
 * 按 mtime+size 缓存，文件没变就不重新解析；解析失败沿用上一份，别让小组件因此空掉。
 */
let workspaceMetaCache = { key: '', pinnedOrder: new Map(), archived: new Set() };

function workspaceStoragePath() {
  const home = process.env.DSH_HOME ?? path.join(os.homedir(), '.dsh');
  return path.join(home, 'storages', 'workspace.json');
}

function readWorkspaceMeta() {
  const file = workspaceStoragePath();
  let stat;
  try {
    stat = fs.statSync(file);
  } catch {
    return workspaceMetaCache;
  }
  const key = `${stat.mtimeMs}:${stat.size}`;
  if (key === workspaceMetaCache.key) return workspaceMetaCache;
  try {
    const parsed = JSON.parse(fs.readFileSync(file, 'utf8'));
    const global = parsed?.global ?? {};
    const pinned = Array.isArray(global.pinnedSessionIds) ? global.pinnedSessionIds.map(String) : [];
    const archived = Array.isArray(global.archivedSessionIds) ? global.archivedSessionIds.map(String) : [];
    workspaceMetaCache = {
      key,
      pinnedOrder: new Map(pinned.map((id, index) => [id, index])),
      archived: new Set(archived),
    };
  } catch {
    /* 读失败沿用上一份缓存 */
  }
  return workspaceMetaCache;
}

/** 统一路径比较：大小写、斜杠方向、结尾斜杠都不该造成「同一个工作区」被判成两个。 */function normalizePath(value) {
  if (typeof value !== 'string' || value.trim() === '') return null;
  let text = value.trim().replace(/\//g, '\\').replace(/\\+$/, '');
  if (/^[a-zA-Z]:/.test(text)) text = text[0].toUpperCase() + text.slice(1);
  return text.toLowerCase();
}

function clampLimit(raw) {  const value = Number.parseInt(String(raw ?? ''), 10);
  if (!Number.isFinite(value) || value <= 0) return DEFAULT_SESSION_LIMIT;
  return Math.min(value, MAX_SESSION_LIMIT);
}

/** 结构化失败：让 sources 里留下「哪个源坏了、为什么」。 */
function fail(sources, key, err) {
  const message = String(err?.message ?? err ?? 'unknown');
  sources[key] = `error: ${message}`;
  return null;
}

/**
 * DeepSeek 的高峰/低峰时段（北京时间）：低峰 00:30–08:30，其余为高峰。
 * 只用于展示，不参与计费；算错最多是小字写错，所以不引时区库。
 */
/**
 * 高峰 / 空闲。
 *
 * 口径跟本机 cost-meter 插件（`plugins/cost-meter/client.js` 的 `beijingPeak`）一致：
 * 工作日 09:00–12:00、14:00–18:00 是高峰，其余时间与周末全天是空闲。
 * 之前按「低峰 00:30–08:30」算，晚上 18 点后还会显示高峰，是错的。
 */
function pricingNow(now = new Date()) {
  const bj = new Date(now.getTime() + 8 * 3600 * 1000);
  const minutes = bj.getUTCHours() * 60 + bj.getUTCMinutes();
  const weekday = bj.getUTCDay(); // 0 = 周日
  const isWeekend = weekday === 0 || weekday === 6;
  const peak = !isWeekend && ((minutes >= 540 && minutes < 720) || (minutes >= 840 && minutes < 1080));
  return {
    peak,
    label: peak ? '高峰' : '空闲',
    window: '工作日 09:00–12:00 / 14:00–18:00',
    detail: peak ? '高峰 · 工作日 09:00–12:00 / 14:00–18:00' : '空闲 · 工作日 09:00–12:00 / 14:00–18:00',
  };
}

export function pickBalance(detail) {
  if (!detail || detail.status !== 'ready') return null;
  const wallets = Array.isArray(detail.value) ? detail.value : [];
  const wallet = wallets.find((item) => item?.currency === 'CNY') ?? wallets[0];
  if (!wallet) return null;
  const amount = Number.parseFloat(String(wallet.balance));
  if (!Number.isFinite(amount)) return null;
  return { amount, currency: wallet.currency };
}

/** 单条消息取纯文本：只取「正文」块，思考 / 工具调用一律跳过。 */
function messageText(message) {
  if (!message) return '';
  const raw = message.content ?? message.segments ?? message.parts ?? message.text ?? '';
  if (typeof raw === 'string') return raw;
  if (!Array.isArray(raw)) return '';
  return raw
    .filter((block) => {
      if (typeof block === 'string') return true;
      const kind = String(block?.kind ?? block?.type ?? '').toLowerCase();
      // DSH 把 reasoning / thinking / tool 都塞在同一条消息的段里，
      // 只有 text 段是用户真正看到的正文。
      if (kind.includes('reason') || kind.includes('think') || kind.includes('tool')) return false;
      return typeof (block?.text ?? block?.content) === 'string';
    })
    .map((block) => (typeof block === 'string' ? block : block?.text ?? block?.content ?? ''))
    .join('\n');
}

/**
 * 从一条回答里切出「摘要」和「待完成」两节。
 * 约定：`摘要：…`（小组件显示）与 `待完成：1. …`（通知显示）；
 * 缺这两节时退回老行为：第一段当摘要。
 */
/** 去掉 Markdown 噪音，留下人能读的正文。 */
function cleanMarkdown(text) {
  return String(text ?? '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/`([^`]*)`/g, '$1')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/^#{1,6}\s*/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '')
    .replace(/[*_~]{1,3}/g, '')
    .trim();
}

const HEAD_WORDS = [
  ['summary', ['摘要', 'Summary', '**摘要**', '## 摘要']],
  ['todo', ['待完成', '待办', 'TODO', '**待完成**', '## 待完成']],
];
function headKind(line) {
  const t = line.trim();
  for (const [kind, words] of HEAD_WORDS) {
    for (const w of words) {
      if (t === w) return { kind, inline: '' };
      if (t.startsWith(w + '：') || t.startsWith(w + ':')) {
        return { kind, inline: t.slice(w.length + 1).trim() };
      }
      if (w.startsWith('**') && t.startsWith(w)) {
        const rest = t.slice(w.length).replace(/^[：:]\s*/, '').trim();
        return { kind, inline: rest };
      }
    }
  }
  const capped = t.replace(/^#{1,6}\s*/, '');
  if (capped && capped !== t) {
    if (capped.startsWith('摘要')) return { kind: 'summary', inline: capped.slice(2).replace(/^[：:]\s*/, '') };
    if (capped.startsWith('待完成')) return { kind: 'todo', inline: capped.slice(3).replace(/^[：:]\s*/, '') };
    if (capped.startsWith('正文')) return { kind: 'body', inline: '' };
  }
  return null;
}
/** 一节的边界：空行、分隔线、或者另一个像标题的行。 */
function isSectionBreak(line) {
  const t = line.trim();
  if (t === '') return true;
  if (/^-{3,}$/.test(t)) return true;
  if (/^#{1,6}\s/.test(t)) return true;
  if (/^\*\*[^*]+\*\*\s*$/.test(t)) return true;
  if (/^\*\*[^*]+\*\*\s*[：:]/.test(t)) return true;
  return false;
}

/**
 * 摘要里的噪音：用户要的是「做了什么」，不是时间轴与消息编号。
 * 例：`起 15:37 → 止 15:38`、`（m00343 指令）`、`（m00123–m00456）`。
 */
const TIME_BOUND = /^(起|开始|止|结束)\s*[:：]?\s*\d{1,2}[:：]\d{2}|→\s*止\s*\d{1,2}[:：]\d{2}|^\s*\d{1,2}[:：]\d{2}\s*$/;
const MSG_REF = /[（(]\s*m\d{3,}[^）)]*[）)]/g;
/**
 * 「起」「止」是两个纯标记：单独成行、后面什么都不写。
 * 中间那段才是用户要看到的摘要，标记本身不进卡片。
 */
const MARK_START = /^(起|开始)\s*[:：]?$/;
const MARK_END = /^(止|结束)\s*[:：]?$/;

function scrubSummaryLine(line) {
  const t = String(line ?? '').replace(MSG_REF, '').trim();
  if (t === '') return '';
  if (TIME_BOUND.test(t)) return '';
  return t;
}

/** 只去消息编号，其余原样 —— 用在「起…止」之间，那里每句话都是正主。 */
function stripRefs(line) {
  return String(line ?? '').replace(MSG_REF, '').trim();
}

function splitSections(text) {
  const raw = String(text ?? '');
  if (raw.trim() === '') return { summary: null, todo: [] };
  const lines = raw.split(/\r?\n/);
  const buckets = { summary: [], todo: [] };
  let mode = null;
  let inBlock = false; // 处于「起」「止」之间
  for (let i = 0; i < lines.length; i += 1) {
    const head = headKind(lines[i]);
    if (head) {
      mode = head.kind === 'body' ? null : head.kind;
      if (mode && head.inline) {
        const keep = mode === 'summary' ? scrubSummaryLine(head.inline) : head.inline;
        if (keep !== '') buckets[mode].push(keep);
      }
      continue;
    }
    if (!mode) continue;
    const trimmed = lines[i].trim();
    if (mode === 'summary') {
      if (MARK_START.test(trimmed)) { inBlock = true; continue; }
      if (MARK_END.test(trimmed)) { inBlock = false; mode = null; continue; }
      if (inBlock) {
        const keepIn = stripRefs(trimmed);
        if (keepIn !== '') buckets.summary.push(keepIn);
        continue;
      }
    }
    if (isSectionBreak(lines[i])) {
      // 摘要只取紧跟着的一两行；遇到空行就收工，等下一个标题。
      if (mode === 'summary' && buckets.summary.length > 0) mode = null;
      continue;
    }
    const line = lines[i].trim();
    const keep = mode === 'summary' ? scrubSummaryLine(line) : line;
    if (keep === '') continue;
    buckets[mode].push(keep);
  }
  const clean = (arr) => cleanMarkdown(arr.join('\n')).replace(/\s+/g, ' ').trim();
  let summary = clean(buckets.summary);
  if (summary === '') {
    // 兜底：没有「摘要」标题时取第一段，但同样要剥掉时间轴与消息编号。
    summary = cleanMarkdown(raw)
      .split(/\n\s*\n/)[0]
      .split(/\r?\n/)
      .map(scrubSummaryLine)
      .filter(Boolean)
      .join(' ')
      .replace(/\s+/g, ' ')
      .trim();
  }
  const todoText = cleanMarkdown(buckets.todo).trim();
  const todo = todoText === ''
    ? []
    : todoText.split(/(?<=\S)\s*(?=\d+[.、)])/).map((s) => s.trim().replace(/[,，、;；]$/, '')).filter(Boolean).slice(0, 3);
  return { summary: summary === '' ? null : summary, todo };
}

/** 取「摘要」那一节；没有就退回第一段。 */
function clipSummary(text) {
  const { summary } = splitSections(text);
  if (!summary) return null;
  return summary.length > SUMMARY_MAX ? `${summary.slice(0, SUMMARY_MAX)}…` : summary;
}

function eventTimeMs(value) {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value !== '') {
    const asNumber = Number(value);
    if (Number.isFinite(asNumber)) return asNumber;
    const parsed = Date.parse(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return 0;
}

/**
 * 并发跑一段异步映射，但限住同时在跑的数量。
 *
 * 会话指标要逐条读投影（`observeSession` + `projectionMode: 'all'`），串行时
 * 20 条会话就是 8~18 秒 —— 手机端 5 秒读超时，小组件永远「未连接」。这里按
 * 小并发跑，凭经验 6 条就能把单次构建压到 1~2 秒，又不会把宿主 IO 打满。
 */
async function mapLimit(items, limit, fn) {
  const list = Array.isArray(items) ? items : [];
  const out = new Array(list.length);
  let cursor = 0;
  const workers = Array.from({ length: Math.max(1, Math.min(limit, list.length)) }, async () => {
    while (true) {
      const index = cursor;
      cursor += 1;
      if (index >= list.length) return;
      out[index] = await fn(list[index], index);
    }
  });
  await Promise.all(workers);
  return out;
}

/**
 * 一条会话的运行状态与上下文占比。
 * 活着的会话走 agents + tokenMeter（最准）；已落盘的会话退一步用 observeSession 的投影，
 * 投影里没有就返回 null —— 不为了一个百分比去整份重放日志。
 */
async function sessionMetrics(services, sessionId, options = {}) {
  const { sessionQuery, tokenMeter, agents, probe } = services ?? {};
  let status = 'idle';
  let contextPercent = null;
  let summary = null;
  let todo = [];
  let lastActiveAt = 0;

  const agent = agents?.get?.(sessionId);
  if (agent) {
    status = 'live';
    try {
      const session = agent.session;
      if (session) {
        const boundary = agents.turnBoundaryOf(session);
        status = boundary?.openTurnStartSeq === null || boundary?.openTurnStartSeq === undefined
          ? 'idle'
          : 'running';
        if (typeof tokenMeter?.contextPressure === 'function') {
          const pressure = tokenMeter.contextPressure(session);
          const used = Number(pressure?.pressureTokens);
          const total = Number(pressure?.contextWindow);
          if (Number.isFinite(used) && Number.isFinite(total) && total > 0) {
            contextPercent = Math.round((used / total) * 100);
          }
        }
      }
    } catch {
      status = 'live';
    }
    // 注意：这里**不能**直接 return —— 运行中的会话也要摘要。
    // 之前的写法在 live 分支提前返回，导致「从小组件点进对话后摘要整行消失」。
  }

  // 非活跃会话：只观察一份日志，从事件里推上下文占比（不整份重放，不依赖投影是否存在）。
  const cached = contextCache.get(sessionId);
  // 全量会话列表里排在后面的旧会话只做「轻量读取」：状态与上下文占比用内存里的，
  // 已经缓存过的摘要/待办照常带上，不再为它们重放整份日志 —— 工作区可能有上百条会话，
  // 每条都完整 observeSession 会让首次构建超过手机端超时。最近活动汇总仍会对前 64 条完整读取。
  if (options.light) {
    return {
      status,
      contextPercent: contextPercent ?? cached?.percent ?? null,
      summary: cached?.summary ?? null,
      todo: cached?.todo ?? [],
      lastActiveAt: cached?.lastActiveAt ?? 0,
    };
  }
  if (!options.fresh && cached) {
    const fromCache = () => ({
      status,
      contextPercent: contextPercent ?? cached.percent,
      summary: cached.summary ?? null,
      todo: cached.todo ?? [],
      lastActiveAt: cached.lastActiveAt ?? 0,
    });
    if (Date.now() - cached.at < CONTEXT_TTL_MS) return fromCache();
    if (options.staleOk) {
      // stale-while-revalidate：先返回旧值让本次响应立刻完成，后台再补读日志。
      warmSessionMetrics(services, sessionId);
      return fromCache();
    }
  }

  try {
    if (typeof sessionQuery?.observeSession !== 'function') {
      return { status, contextPercent, summary, todo, lastActiveAt };
    }
    const observation = await sessionQuery.observeSession(sessionId, { projectionMode: 'all' });
    try {
      const values = observation?.projections?.values ?? {};
      if (probe && probe.length === 0) probe.push(...Object.keys(values));
      const meta = values?.sessionListMetadata;
      lastActiveAt = Math.max(
        lastActiveAt,
        eventTimeMs(meta?.lastPromptAt),
        eventTimeMs(meta?.updatedAt),
      );

      // 投影里就有 contextPressure 时直接用，省掉一遍事件扫描。
      const projected = values?.contextPressure ?? values?.tokenUsage;
      if (projected) {
        const used = Number(projected.pressureTokens ?? projected.inputTokens);
        const total = Number(projected.contextWindow);
        if (Number.isFinite(used) && Number.isFinite(total) && total > 0) {
          contextPercent = Math.round((used / total) * 100);
        }
      }

      // 事件列表只扫一遍：末尾往前找「最后一条能读的文本」当摘要，
      // 顺便补 pressure / window（投影里没有时才需要）。
      const events = Array.isArray(observation?.events) ? observation.events : [];
      let pressure = null;
      let window = null;
      for (let i = events.length - 1; i >= 0; i -= 1) {
        const event = events[i];
        lastActiveAt = Math.max(lastActiveAt, eventTimeMs(event?.time ?? event?.timestamp ?? event?.at));
        if (summary === null) {
          const text = messageText(event?.data?.message);
          if (text !== '') {
            const sec = splitSections(text);
            summary = sec.summary === null
              ? null
              : (sec.summary.length > SUMMARY_MAX ? `${sec.summary.slice(0, SUMMARY_MAX)}…` : sec.summary);
            if (todo.length === 0 && sec.todo.length > 0) todo = sec.todo;
          }
        }
        if (pressure === null && event?.type === 'assistant/message' && event.data?.usage) {
          const used = Number(event.data.usage.inputTokens);
          if (Number.isFinite(used) && used > 0) pressure = used;
        }
        if (window === null && event?.type === 'request/context') {
          const size = Number(event.data?.contextWindow);
          if (Number.isFinite(size) && size > 0) window = size;
        }
        // 不提前停：继续扫到最早一条事件，才能拿到最近活动时间。
      }
      if (contextPercent === null && pressure !== null && window !== null) {
        contextPercent = Math.round((pressure / window) * 100);
      }
    } finally {
      observation?.dispose?.();
    }
  } catch {
    // 忽略：观察失败就是没有百分比
  }
  if (contextPercent !== null || summary !== null || lastActiveAt > 0) {
    if (contextCache.size > 400) contextCache.clear();
    contextCache.set(sessionId, {
      percent: contextPercent ?? contextCache.get(sessionId)?.percent ?? null,
      summary,
      todo,
      lastActiveAt,
      at: Date.now(),
    });
  }
  return { status, contextPercent, summary, todo, lastActiveAt };
}

/** 后台刷新一条会话摘要；不阻塞当前请求，失败静默，下次轮询再试。 */
function warmSessionMetrics(services, sessionId) {
  const id = String(sessionId ?? '');
  if (id === '' || contextRefreshing.has(id)) return;
  contextRefreshing.add(id);
  warmQueue.push({ services, id });
  pumpWarmQueue();
}

function pumpWarmQueue() {
  if (buildsActive > 0 || warmTimer || warmActive >= WARM_CONCURRENCY || warmQueue.length === 0) return;
  warmTimer = setTimeout(() => {
    warmTimer = null;
    if (buildsActive > 0) return;
    const next = warmQueue.shift();
    if (!next) return;
    warmActive += 1;
    Promise.resolve()
      .then(() => sessionMetrics(next.services, next.id, { fresh: true }))
      .catch(() => {})
      .finally(() => {
        contextRefreshing.delete(next.id);
        warmActive -= 1;
        pumpWarmQueue();
      });
  }, 0);
  if (typeof warmTimer?.unref === 'function') warmTimer.unref();
}

/**
 * 聚合小组件状态。
 * @param {object} services 已注入 Cordis 服务的 ctx（workspaceRegistry / sessionQuery / tokenMeter / agents / schedule / deepseekAccount）
 * @param {{sessionLimit?: number, allSessions?: boolean, fresh?: boolean}} options
 *   `allSessions: true` 时每个工作区按原排序返回最多 10 条有标题会话（不受 sessionLimit 截断），供小组件滚动列表使用。
 */
export async function buildWidgetState(services, options = {}) {
  buildsActive += 1;
  try {
    return await buildWidgetStateInner(services, options);
  } finally {
    buildsActive -= 1;
    pumpWarmQueue();
  }
}

async function buildWidgetStateInner(services, options = {}) {
  const {
    workspaceRegistry,
    sessionQuery,
    tokenMeter,
    agents,
    schedule,
    deepseekAccount,
  } = services ?? {};

  const limit = clampLimit(options.sessionLimit);
  const allSessions = options.allSessions === true;
  const forceFresh = Boolean(options.fresh);
  const sources = {};
  // 高峰/低峰只在展示层用；每请求重算一次，跨时段自然就对了。
  const pricing = pricingNow();

  // 1) 工作区（同步返回）
  let workspaces = [];
  try {
    const list = await workspaceRegistry?.list?.();
    workspaces = (Array.isArray(list) ? list : []).map((ws) => ({
      id: String(ws?.id ?? ws?.workspaceId ?? ''),
      title: String(ws?.title ?? '未命名工作区'),
      path: String(ws?.path ?? ''),
      sessionCount: 0,
      sessions: [],
    }));
    sources.workspaces = workspaces.length > 0 ? 'ok' : 'empty';
  } catch (err) {
    workspaces = [];
    fail(sources, 'workspaces', err);
  }

  // 2) 会话（完整语料，newest-first），再按 cwd 归到工作区
  let records = [];
  try {
    if (typeof sessionQuery?.listSessions !== 'function') throw new Error('sessionQuery.listSessions 不可用');
    const list = await sessionQuery.listSessions();
    records = Array.isArray(list) ? list : [];
    sources.sessions = records.length > 0 ? 'ok' : 'empty';
  } catch (err) {
    records = [];
    fail(sources, 'sessions', err);
  }

  const byPath = new Map();
  for (const ws of workspaces) {
    const key = normalizePath(ws.path);
    if (key) byPath.set(key, ws);
  }

  const resolvedCache = new Map();
  async function workspaceForCwd(cwd) {
    const key = normalizePath(cwd);
    if (!key) return null;
    if (byPath.has(key)) return byPath.get(key);
    if (resolvedCache.has(key)) return resolvedCache.get(key);
    let found = null;
    try {
      const ws = await workspaceRegistry?.resolveByPath?.(cwd);
      if (ws) {
        const id = String(ws.id ?? ws.workspaceId ?? '');
        found = workspaces.find((item) => item.id === id) ?? null;
        if (found) byPath.set(key, found);
      }
    } catch {
      found = null;
    }
    resolvedCache.set(key, found);
    return found;
  }

  const grouped = new Map(workspaces.map((ws) => [ws.id, []]));
  // 侧栏可见会话全集：通知层只对这张白名单里的会话弹「回答完成 / 出错」。
  // 注意它不受下面 limit（每工作区 5 条）与「有标题」截断影响，否则排在后面的
  // 可见会话跑完时会被误判成后台会话而漏通知。
  const visibleSessionIds = [];
  for (const record of records) {
    const header = record?.header;
    // 子代理会话 / 预置会话不是用户眼里的「对话」，混进来就是一堆看不懂的标题。
    if (!header) continue;
    if (header.isSeeded) continue;
    if (header.parentSession) continue;
    if (Number(header.delegationDepth ?? 0) > 0) continue;
    // 插件的后台会话（Mnemon 空闲审查等）不算用户眼里的对话。
    if (isInternalSession(header.id)) continue;
    const ws = await workspaceForCwd(header.cwd);
    if (!ws) continue;
    // 已归档的会话在侧边栏里也是收起的，小组件不显示。
    if (readWorkspaceMeta().archived.has(String(header.id))) continue;
    const bucket = grouped.get(ws.id);
    if (bucket) {
      bucket.push(record);
      visibleSessionIds.push(String(header.id));
    }
  }

  // 3) 每个工作区取前 N 条会话，补标题 / 状态 / 上下文占比
  //    排序口径与侧边栏一致：置顶在前，其余按创建时间从新到旧。
  const sessionTitles = new Map();
  const probe = [];
  const isPinned = (record) => Boolean(record?.pinned ?? record?.header?.pinned ?? record?.pinnedAt);
  // 置顶顺序取 DSH 自己的存储文件（workspaceRegistry 没有读 pin 的接口）：
  // global.pinnedSessionIds 里最近置顶的排最前，与侧边栏一致。
  const meta = readWorkspaceMeta();
  const pinnedOrder = meta.pinnedOrder;

  // 「正在跑」= 有 live agent 的会话，口径与 sessionMetrics 里判 running 一致。
  // 「有 agent」不等于「在跑」：agents.get() 只说明会话被加载着，
  // 真正的运行态要看 turnBoundaryOf(session).openTurnStartSeq 是否为 null
  // （和 sessionMetrics 里判 running 用的是同一个判据）。
  const isRunningAgent = (agent) => {
    try {
      const session = agent?.session;
      if (!session) return false;
      const boundary = agents?.turnBoundaryOf?.(session);
      return boundary ? boundary.openTurnStartSeq !== null : false;
    } catch {
      return false;
    }
  };
  const liveIds = new Set();
  try {
    for (const agent of agents?.list?.() ?? []) {
      if (!isRunningAgent(agent)) continue;
      const id = String(agent?.id ?? agent?.session?.header?.id ?? '');
      if (id !== '') liveIds.add(id);
    }
  } catch {
    /* 拿不到就当没有在跑的会话 */
  }

  // 用户要的顺序：正在跑且置顶 > 正在跑 > 置顶 > 一般。
  const rankOf = (record) => {
    const id = String(record?.header?.id ?? '');
    const pinned = pinnedOrder.has(id) || isPinned(record);
    // agents.list() 在某些宿主实现里可能拿不到，兜底再问一次 agents.get(id)，
    // 保证「正在跑」的判定和 sessionMetrics 用同一口径。
    let running = liveIds.has(id);
    if (!running) {
      try {
        running = isRunningAgent(agents?.get?.(id));
      } catch {
        running = false;
      }
    }
    if (running && pinned) return 3;
    if (running) return 2;
    if (pinned) return 1;
    return 0;
  };
  // 基准顺序 = 宿主 listSessions 的顺序（它已经是电脑端侧栏的顺序）。
  // 以前这里又按 createdAt 重排：刚聊过、但创建很早的会话会被挤到 cutoff 之外，
  // 小组件里直接消失（用户 20:34 报的「检查 dshops 插件功能」就是这么丢的）。
  const baseIndex = new Map(records.map((record, i) => [String(record?.header?.id ?? ''), i]));
  const computedMetrics = new Map();
  const metricServices = { sessionQuery, tokenMeter, agents, probe };
  let heavyBudget = HEAVY_BUDGET;
  const byRecency = (a, b) => {
    const rank = rankOf(b) - rankOf(a);
    if (rank !== 0) return rank;
    const ai = baseIndex.get(String(a?.header?.id ?? '')) ?? Number.MAX_SAFE_INTEGER;
    const bi = baseIndex.get(String(b?.header?.id ?? '')) ?? Number.MAX_SAFE_INTEGER;
    return ai - bi;
  };
  for (const ws of workspaces) {
    const bucket = (grouped.get(ws.id) ?? []).sort(byRecency);
    ws.sessionCount = bucket.length;
    // 默认只多取一批再按「有标题」过滤，最后截断到 limit；手机小组件请求
    // sessions=all 时也最多读取 ALL_SESSION_CANDIDATES 条标题快照，再取排序后的
    // 前 ALL_SESSIONS_LIMIT（10）条有标题会话 —— 工作区历史再长也不会把整份列表
    // 的标题/日志都读一遍拖垮后台请求。
    const candidates = allSessions
      ? bucket.slice(0, ALL_SESSION_CANDIDATES)
      : bucket.slice(0, Math.max(limit * 6, 24));

    let titles = new Map();
    try {
      if (candidates.length > 0 && typeof sessionQuery?.readTitleSnapshots === 'function') {
        const results = await sessionQuery.readTitleSnapshots(candidates.map((item) => item.header.id));
        for (const result of Array.isArray(results) ? results : []) {
          if (result?.status === 'fulfilled') {
            const title = result.value?.title?.title;
            if (typeof title === 'string' && title.trim() !== '') titles.set(result.sessionId, title.trim());
          }
        }
        for (const [id, title] of titles) sessionTitles.set(id, title);
        sources.titles = 'ok';
      }
    } catch (err) {
      titles = new Map();
      fail(sources, 'titles', err);
    }

    // 只保留有标题的会话：没有标题的通常是刚建出来、还没说一句话的空会话，
    // 显示成「未命名会话」只会让人以为数据错了。
    const titled = candidates.filter((item) => titles.has(String(item.header.id)));
    const shown = allSessions ? titled.slice(0, ALL_SESSIONS_LIMIT) : titled.slice(0, limit);

    // 每条会话要读一次完整投影，串行跑 20 条能到十几秒；限并发 6 条后是秒级。
    // 顺序不能乱（小组件按数组顺序渲染），所以按索引回填。
    const metricsList = await mapLimit(shown, 6, async (record, index) => {
      const id = String(record.header.id);
      // 以前这里是 index >= ACTIVE_CANDIDATES（64）：全量列表首次构建要重放最多 64 份会话日志，
      // 手机 7 秒超时时就会看到「进后台就刷新失败 / 偶尔 502」。运行中与最近活跃的会话排序在前，
      // 全量列表已限制每区最多 10 条，完整读取前 HEAVY_CANDIDATES 条 + 全请求共享 24 条硬预算，
      // 足够覆盖小组件要显示的状态；
      // 旧会话只带缓存占比，不再拖慢整次构建。
      const light = heavyBudget <= 0 || (allSessions && index >= HEAVY_CANDIDATES);
      if (!light) heavyBudget -= 1;
      const metrics = await sessionMetrics(
        metricServices,
        id,
        { fresh: forceFresh, light },
      );
      if (!light) computedMetrics.set(id, metrics);
      return metrics;
    });

    ws.sessions = shown.map((record, index) => {
      const id = String(record.header.id);
      const metrics = metricsList[index] ?? { status: 'idle', summary: null, todo: [] };
      return {
        id,
        title: titles.get(id) ?? '未命名会话',
        summary: metrics.status === 'running' || metrics.status === 'live' ? (metrics.summary ?? '运行中') : (metrics.summary ?? null),
        todo: Array.isArray(metrics.todo) ? metrics.todo : [],
        status: metrics.status,
        persisted: Boolean(record.persisted),
        createdAt: Number(record.header.createdAt ?? 0) || null,
        contextPercent: metrics.contextPercent,
      };
    });
  }

  if (records.length > 0 && sources.context === undefined) {
    sources.context = agents ? 'ok' : 'agents unavailable';
  }

  // 3.5) 跨工作区活动会话：不是「当前工作区前 N 条」，而是全电脑最近一小时
  //      有活动的会话 + 正在运行的会话，按活动时间/运行态排序，带工作区名。
  //      手机小组件、通知和 App 内切换器都以这份为准，不受每工作区 limit 限制。
  let activeSessions = [];
  try {
    const nowMs = Date.now();
    const activeCandidates = [];
    for (const ws of workspaces) {
      for (const record of grouped.get(ws.id) ?? []) {
        activeCandidates.push({ record, ws });
      }
    }
    activeCandidates.sort((a, b) => (
      (baseIndex.get(String(a.record?.header?.id ?? '')) ?? Number.MAX_SAFE_INTEGER)
      - (baseIndex.get(String(b.record?.header?.id ?? '')) ?? Number.MAX_SAFE_INTEGER)
    ));
    const picked = activeCandidates.slice(0, ACTIVE_CANDIDATES);
    const missingTitles = picked
      .map((item) => String(item.record?.header?.id ?? ''))
      .filter((id) => id && !sessionTitles.has(id));
    if (missingTitles.length > 0 && typeof sessionQuery?.readTitleSnapshots === 'function') {
      const results = await sessionQuery.readTitleSnapshots(missingTitles);
      for (const result of Array.isArray(results) ? results : []) {
        if (result?.status === 'fulfilled') {
          const title = result.value?.title?.title;
          if (typeof title === 'string' && title.trim() !== '') sessionTitles.set(result.sessionId, title.trim());
        }
      }
    }
    const withTitles = picked.filter((item) => sessionTitles.has(String(item.record?.header?.id ?? '')));
    // 活动补扫与工作区展示共用同一份重读预算：本次构建完整读日志的会话总数不超过 HEAVY_BUDGET。
    const activeColdBudget = Math.max(0, heavyBudget);
    let activeCold = 0;
    const activeMetrics = await mapLimit(withTitles, 6, async (item) => {
      const id = String(item.record.header.id);
      const hit = computedMetrics.get(id);
      if (hit) return hit;
      const cached = contextCache.get(id);
      // 冷启动补扫与工作区展示共享 HEAVY_BUDGET；超出预算的先入后台队列，等下一次轮询再用缓存判活跃。
      // fresh=1 时即使有旧缓存也要重读，同样算占用预算，避免通知高峰把所有会话日志一次重放。
      const needsBlocking = forceFresh || !cached;
      if (needsBlocking && activeCold >= activeColdBudget) {
        warmSessionMetrics(metricServices, id);
        const status = liveIds.has(id) || isRunningAgent(agents?.get?.(id)) ? 'running' : 'idle';
        if (cached) {
          return {
            status,
            contextPercent: cached.percent ?? null,
            summary: cached.summary ?? null,
            todo: Array.isArray(cached.todo) ? cached.todo : [],
            lastActiveAt: cached.lastActiveAt ?? 0,
          };
        }
        return { status, contextPercent: null, summary: null, todo: [], lastActiveAt: 0 };
      }
      if (needsBlocking) {
        activeCold += 1;
        heavyBudget -= 1;
      }
      const metrics = await sessionMetrics(
        metricServices,
        id,
        { fresh: forceFresh, staleOk: !forceFresh, light: false },
      );
      computedMetrics.set(id, metrics);
      return metrics;
    });
    const rows = [];
    withTitles.forEach((item, index) => {
      const id = String(item.record.header.id);
      const metrics = activeMetrics[index] ?? { status: 'idle', summary: null };
      const running = metrics.status === 'running' || metrics.status === 'live';
      const lastActiveAt = Number(metrics.lastActiveAt ?? 0)
        || Number(item.record?.header?.updatedAt ?? item.record?.header?.createdAt ?? 0)
        || 0;
      const recent = lastActiveAt > 0 && nowMs - lastActiveAt <= ACTIVE_WINDOW_MS;
      if (!running && !recent) return;
      rows.push({
        id,
        title: sessionTitles.get(id) ?? '未命名会话',
        workspaceId: item.ws.id,
        workspaceTitle: item.ws.title,
        workspacePath: item.ws.path,
        status: metrics.status,
        running,
        summary: running ? (metrics.summary ?? null) : (metrics.summary ?? null),
        todo: Array.isArray(metrics.todo) ? metrics.todo : [],
        lastActiveAt: lastActiveAt || null,
        order: baseIndex.get(id) ?? Number.MAX_SAFE_INTEGER,
      });
    });
    rows.sort((a, b) => {
      if (a.running !== b.running) return a.running ? -1 : 1;
      const activeDiff = (b.lastActiveAt ?? 0) - (a.lastActiveAt ?? 0);
      if (activeDiff !== 0) return activeDiff;
      return a.order - b.order;
    });
    activeSessions = rows.slice(0, ACTIVE_LIMIT).map(({ order, ...row }) => row);
    sources.activeSessions = activeSessions.length > 0 ? 'ok' : 'empty';
  } catch (err) {
    activeSessions = [];
    fail(sources, 'activeSessions', err);
  }

  // 4) 定时任务：catalog 拿全量，按 target 的 sessionId / create.cwd 归到工作区
  let schedules = [];
  try {
    if (typeof schedule?.catalog !== 'function') throw new Error('schedule.catalog 不可用');
    const list = await schedule.catalog();
    const recordById = new Map(records.map((item) => [String(item.header.id), item]));
    const items = Array.isArray(list) ? list : [];

    // 定时任务指向的会话常常不在「工作区前几条」里，单独补一次标题
    const missing = [...new Set(
      items.map((item) => String(item?.target?.sessionId ?? '')).filter((id) => id && !sessionTitles.has(id)),
    )].slice(0, MAX_SCHEDULES);
    if (missing.length > 0 && typeof sessionQuery?.readTitleSnapshots === 'function') {
      const results = await sessionQuery.readTitleSnapshots(missing);
      for (const result of Array.isArray(results) ? results : []) {
        if (result?.status === 'fulfilled') {
          const title = result.value?.title?.title;
          if (typeof title === 'string' && title.trim() !== '') sessionTitles.set(result.sessionId, title.trim());
        }
      }
    }
    schedules = [];
    for (const item of items) {
      if (schedules.length >= MAX_SCHEDULES) break;
      // 只给"还在跑/被暂停"的任务：ended 是已结束或已删除，用户删掉的任务不该再出现。
      const rawStatus = String(item?.status ?? '');
      if (rawStatus === 'ended' || rawStatus === 'deleted') continue;
      const target = item?.target;
      const sessionId = String(target?.sessionId ?? item?.involvedSessionIds?.[0] ?? '');
      const cwd = target?.create?.cwd ?? recordById.get(sessionId)?.header?.cwd;
      const ws = cwd ? await workspaceForCwd(cwd) : null;
      const session = sessionId ? recordById.get(sessionId) : null;
      schedules.push({
        id: String(item?.id ?? ''),
        title: String(item?.title ?? '未命名任务'),
        status: String(item?.status ?? 'unknown'),
        kind: String(item?.kind ?? target?.kind ?? ''),
        scheduledAt: typeof item?.scheduledAt === 'string' ? item.scheduledAt : null,
        workspaceId: ws?.id ?? null,
        workspaceTitle: ws?.title ?? '',
        sessionId: sessionId || null,
        sessionTitle: sessionId ? (sessionTitles.get(sessionId) ?? '') : '',
      });
    }
    sources.schedule = items.length > 0 ? 'ok' : 'empty';
  } catch (err) {
    schedules = [];
    fail(sources, 'schedule', err);
  }

  // 5) 账户余额（host 侧直接调，不需要浏览器上下文）
  let balance = null;
  try {
    if (typeof deepseekAccount?.getBalance !== 'function') throw new Error('deepseekAccount.getBalance 不可用');
    const detail = await deepseekAccount.getBalance({
      version: '4.4.3-dshgo',
      locale: 'zh-CN',
      timezoneOffsetSeconds: -new Date().getTimezoneOffset() * 60,
    });
    balance = pickBalance(detail);
    sources.balance = balance ? 'ok' : 'signed-out';
  } catch (err) {
    balance = null;
    fail(sources, 'balance', err);
  }

  return {
    workspaces,
    activeSessions,
    visibleSessionIds,
    schedules,
    balance,
    updatedAt: new Date().toISOString(),
    pricing,
    pricingLabel: pricing.label,
    sources,
    projectionKeys: probe,
  };
}

/**
 * 注册小组件数据端点。挂在宿主 webServer 上，局域网代理会把它一起转出去，
 * 所以手机经 3081 也能直接拉到同一份 JSON。
 */
export function registerWidgetState(ctx, { info = () => {} } = {}) {
  // 手机随时可能把连接掐掉（切后台、锁屏、组件刷新被打断）。宿主的 http.Server
  // 不会替我们兜 res 的 'error'，一旦 writeHead/end 落在已断开的 socket 上就是
  // uncaughtException —— 整个 dsh 进程会被带走。这里逐层兜住：
  //   1. res 上挂 error 监听，绝不外溢；
  //   2. 写之前检查 destroyed / writableEnded；
  //   3. 所有写操作包 try/catch；
  //   4. handler 本体同步返回，异步体自己 catch（避免 unhandledRejection）。
  const safeRespond = (res, payload) => {
    if (res.destroyed || res.writableEnded) return;
    let text;
    try {
      text = JSON.stringify(payload);
    } catch {
      text = '{"error":{"code":"widget-state-serialize"}}';
    }
    try {
      res.writeHead(200, {
        'content-type': 'application/json; charset=utf-8',
        'content-length': Buffer.byteLength(text),
        'cache-control': 'no-store',
      });
      res.end(text);
    } catch {
      try { res.destroy(); } catch { /* 已关 */ }
    }
  };

  // 桌面小组件亮屏时约 10 秒拉一次，多台手机还会同时拉。
  // 旧 20 秒 TTL 比拉取周期还长，桌面会看到 20~30 秒前的旧数据；
  // 缩短到 4 秒：单次构建很快（重量会话读取已限流），并发仍由 inflight 合并。
  const CACHE_MS = 4_000;
  let cache = null; // { at, limit, all, payload }
  let inflight = null; // { limit, all, fresh, promise }

  const handler = (req, res) => {
    if (typeof res?.on === 'function') res.on('error', () => { /* 客户端断开是常态，吞掉 */ });
    let limit = DEFAULT_SESSION_LIMIT;
    let all = false;
    let fresh = false;
    try {
      const query = new URL(req.url ?? '/', 'http://127.0.0.1').searchParams;
      all = query.get('sessions') === 'all';
      limit = all ? DEFAULT_SESSION_LIMIT : clampLimit(query.get('sessions'));
      fresh = query.get('fresh') === '1';
    } catch {
      /* URL 解析失败就用默认条数 */
    }
    const build = () => {
      const promise = buildWidgetState(ctx, { sessionLimit: limit, allSessions: all, fresh })
        .then((payload) => {
          if (!fresh) cache = { at: Date.now(), limit, all, payload };
          return payload;
        })
        .finally(() => {
          if (inflight !== null && inflight.promise === promise) inflight = null;
        });
      inflight = { limit, all, fresh, promise };
      return promise;
    };
    const cacheHit = !fresh && cache !== null && cache.limit === limit && cache.all === all && Date.now() - cache.at < CACHE_MS;
    const promise = cacheHit
      ? Promise.resolve(cache.payload)
      : inflight !== null && inflight.limit === limit && inflight.all === all && inflight.fresh === fresh ? inflight.promise : build();
    promise
      .then((payload) => {
        safeRespond(res, payload);
        info(`dshgo: 小组件状态 ${WIDGET_STATE_PATH} 被读取`);
      })
      .catch((err) => {
        safeRespond(res, {
          error: { code: 'widget-state-failed', message: String(err?.message ?? err) },
          workspaces: [],
          schedules: [],
          balance: null,
        });
      });
  };

  return ctx.effect(() => ctx.webServer.register({
    kind: 'exact',
    path: WIDGET_STATE_PATH,
    handler,
  }), 'dshgo: 小组件数据端点');
}
