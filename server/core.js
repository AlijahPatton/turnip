// turnip chat core: accounts, friends, direct messages, servers with roles and channels, and voice relay.
// Shared by the Node server (server.js) and the Cloudflare Worker (worker.js).
// Speaks JSON over one WebSocket per app. Voice audio travels as binary frames.
// A connection ("conn") is any object with send(stringOrBytes), close(code, reason), persist() and an optional ip.
// Nothing here trusts the app: every permission is checked again on the server.
'use strict';
const crypto = require('node:crypto');
const { Buffer } = require('node:buffer');

const VERSION = '0.8.0';
// turnip's own sticker packs ship inside the app; ids look like "t:pack/name".
const BUILTIN_STICKERS = new Set(require('./builtin-stickers.json'));
const RTC_KINDS = ['ring', 'accept', 'decline', 'busy', 'end', 'offer', 'answer', 'ice', 'media'];
const STUN = [{ urls: ['stun:stun.cloudflare.com:3478', 'stun:stun.l.google.com:19302'] }];
const USER_RE = /^[a-z0-9._]{3,20}$/;
const HEX_RE = /^#[0-9A-Fa-f]{6}$/;
const EMOJI_RE = /^[a-z0-9_]{2,24}$/;
const MAX_TEXT = 2000;
const MAX_IMG = 400 * 1024;      // base64 chars
const MAX_AVATAR = 120 * 1024;   // base64 chars
const MAX_BANNER = 300 * 1024;   // base64 chars
const MAX_EMOJI = 80 * 1024;     // base64 chars
const MAX_STICKER = 250 * 1024;  // base64 chars
const MAX_FRAME = 700 * 1024;    // characters in one request
const CONV_CAP = 500;
const BOT = 'turnip';
const OWNER = 'alijahpatton';    // the app's owner account
// Names nobody can sign up with. The owner's name can never be signed up again either.
const RESERVED = new Set([BOT, 'turns', 'sprout', 'radish', 'admin', 'administrator', 'turnip.app', 'turnip_app', 'turnipapp', 'official', 'staff', 'support', 'moderator', 'mod', 'system',
  'everyone', 'here', 'owner', 'root', 'null', 'undefined', '__proto__', 'constructor', 'prototype', 'hasownproperty']);
const DAY = 86400000;
const PUBLIC_RULES = { members: 5, ageDays: 7, descLen: 10 };
const GRANTABLE_BADGES = ['staff', 'supporter', 'bug_hunter', 'artist', 'tester'];
const PERMS = ['administrator', 'manage_server', 'manage_channels', 'manage_roles', 'manage_emojis', 'kick', 'ban', 'timeout',
  'manage_messages', 'mention_everyone', 'send_messages', 'attach_files', 'use_stickers', 'speak', 'create_invite', 'view_audit'];
const DEFAULT_PERMS = ['send_messages', 'attach_files', 'use_stickers', 'speak', 'create_invite'];
// Random looks for new servers: two colours and a banner pattern.
const THEMES = [['#F2C400', '#1A1A1A'], ['#A080C2', '#1B1426'], ['#8BB678', '#101A0C'], ['#EF4444', '#1F0A0A'], ['#3B82F6', '#0B1530'],
  ['#14B8A6', '#06201D'], ['#EC4899', '#250A18'], ['#F59E0B', '#24170A'], ['#9D74E0', '#F2C400'], ['#22C55E', '#0E1E14'], ['#FFFFFF', '#2B2B2B']];
const REPORT_REASONS = ['spam', 'harassment', 'hate', 'nsfw', 'violence', 'self_harm', 'scam', 'impersonation', 'underage', 'other'];
const PIN_CAP = 50;
// Videos, voice messages and files. The phone locks each one before upload (AES-GCM, with the key
// sealed for every device in the chat), so the server only ever stores unreadable pieces.
const ATT_KINDS = ['video', 'voice', 'file'];
const ATT_CHUNK = 384 * 1024;            // plain bytes in one piece; each locked piece is 16 bytes longer
const ATT_MAX = 16 * 1024 * 1024;        // locked bytes in one attachment
const ATT_DAILY = 200 * 1024 * 1024;     // what one person may upload in a day
const ATT_KEYS = 400;                    // devices one attachment can be sealed for
const B64_RE = /^[A-Za-z0-9+/_-]+={0,2}$/;
const PATTERNS = ['stripes', 'dots', 'waves', 'grid', 'diagonal', 'stars', 'plain', 'aurora'];

function createHub(store, env = {}) {
const users = new Map();     // username -> user record
const servers = new Map();   // server id -> server record
const convs = new Map();     // conversation id -> [messages]
const sessions = new Map();  // sha256(token) -> username
const sockets = new Map();   // username -> Set<conn>
const voice = new Map();     // channel id -> Set<username>
const limits = new Map();    // rate limit buckets: key -> {n, reset}
const slow = new Map();
const atts = new Map();     // attachment id -> {id, by, conv, kind, size, n, got, done, ts, used}
const ATT_BUDGET = (Number(env.ATT_BUDGET_MB) || 3000) * 1024 * 1024; // total stored, oldest go first      // `${cid}|${user}` -> last send time, for slow mode
let meta = { announce: null, update: null, reports: [] };

// ---------- helpers ----------
const now = () => Date.now();
const rid = (n = 9) => crypto.randomBytes(n).toString('base64url');
const sha = s => crypto.createHash('sha256').update(s).digest('hex');
function hashSecret(secret, salt) { return crypto.scryptSync(secret, salt, 32, { N: 8192 }).toString('hex'); }
function checkSecret(secret, salt, hash) {
  if (!salt || !hash) return false;
  const a = Buffer.from(hashSecret(secret, salt), 'hex'), b = Buffer.from(hash, 'hex');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}
const normAnswer = a => String(a || '').trim().toLowerCase().replace(/\s+/g, ' ');
const dmId = (a, b) => 'dm:' + [a, b].sort().join('|');
const clip = (s, n) => (typeof s === 'string' || typeof s === 'number') ? String(s).slice(0, n) : '';
const str = (v, n = 64) => (typeof v === 'string' || typeof v === 'number') ? String(v).slice(0, n) : '';
const hex = (v, d) => (typeof v === 'string' && HEX_RE.test(v)) ? v.toUpperCase() : d;
const pick = arr => arr[crypto.randomInt(arr.length)];
const has = (o, k) => !!o && Object.prototype.hasOwnProperty.call(o, k);
class Err extends Error {}
const fail = m => { throw new Err(m); };
const isOwner = name => name === OWNER && users.has(OWNER);

// A simple counter per key: at most n hits in ms. Returns false when over.
function allow(key, n, ms) {
  const t = now(); let b = limits.get(key);
  if (!b || b.reset < t) { b = { n: 0, reset: t + ms }; limits.set(key, b); }
  b.n++;
  if (limits.size > 20000) for (const [k, v] of limits) if (v.reset < t && !(v.until > t)) limits.delete(k);
  return b.n <= n;
}
function limit(key, n, ms, msg) { if (!allow(key, n, ms)) fail(msg || 'too many tries, wait a bit'); }

function saveUser(u) { store.save('user:' + u.u, () => users.get(u.u)); }
function saveServer(s) { store.save('server:' + s.id, () => servers.get(s.id)); }
function saveConv(id) { store.save('conv:' + id, () => convs.get(id)); }
function saveMeta() { store.save('meta:main', () => meta); }
function putAsset(data) { const id = rid(); store.save('asset:' + id, () => data); return id; }
function dropAsset(id) { if (id) store.remove('asset:' + id); }

function isOnline(name) {
  const u = users.get(name); if (!u) return false;
  if (isBot(name)) return true;
  return (sockets.get(name)?.size || 0) > 0 && u.status !== 'invisible';
}
function shownStatus(name) {
  if (isBot(name)) return 'online';
  const u = users.get(name); if (!u || !isOnline(name)) return 'offline';
  return u.status || 'online';
}
function badgesOf(u) {
  const b = [];
  if (u.u === OWNER) b.push('owner');
  if (isBot(u.u)) b.push(botOf(u.u)?.official ? 'bot' : 'app');
  for (const x of u.badges || []) if (GRANTABLE_BADGES.includes(x)) b.push(x);
  if (u.created && u.created < Date.UTC(2027, 0, 1)) b.push('early');
  return b;
}
function pub(name) {
  const u = users.get(name);
  if (!u) return { u: name, name: name, deleted: true, status: 'offline', badges: [] };
  return { u: u.u, name: u.name, bio: u.bio || '', pronouns: u.pronouns || '', color: u.color || '#9CA3AF', avatar: u.avatar || null,
    banner: u.banner || null, theme: u.theme || null, pattern: u.pattern || 'plain', anim: !!u.anim,
    status: shownStatus(name), bot: isBot(name), official: !!botOf(name)?.official, since: u.created, badges: badgesOf(u), suspended: !!u.suspended };
}
function send(c, obj) { try { c.send(JSON.stringify(obj)); } catch (_) {} }
function emit(name, obj) { const set = sockets.get(name); if (set) for (const c of set) send(c, obj); }
function emitMany(names, obj) { for (const n of new Set(names)) emit(n, obj); }
function friendsOf(name) {
  const u = users.get(name); if (!u) return [];
  return Object.entries(u.rel || {}).filter(([, r]) => r === 'friend').map(([k]) => k);
}

// ---------- servers: roles and permissions ----------
function rolesOf(s, name) { return has(s.memberRoles, name) ? s.memberRoles[name] : []; }
function timedOut(s, name) { const t = has(s.timeouts, name) ? s.timeouts[name] : 0; return t > now() ? t : 0; }
function permsOf(s, name) {
  if (!s || !s.members.includes(name)) return new Set();
  if (s.owner === name) return new Set(PERMS);
  let p = new Set(s.everyone || DEFAULT_PERMS);
  for (const r of s.roles || []) if (rolesOf(s, name).includes(r.id)) for (const x of r.perms) p.add(x);
  if (p.has('administrator')) p = new Set(PERMS);
  if (timedOut(s, name)) for (const x of ['send_messages', 'speak', 'attach_files', 'use_stickers']) p.delete(x);
  return p;
}
const can = (s, name, perm) => permsOf(s, name).has(perm);
// Rank: 0 is the owner, then roles in list order (first role is highest). No roles ranks last.
function rank(s, name) {
  if (s.owner === name) return 0;
  const mine = rolesOf(s, name); const list = s.roles || [];
  for (let i = 0; i < list.length; i++) if (mine.includes(list[i].id)) return i + 1;
  return list.length + 1;
}
function audit(s, by, what) { s.audit = [{ ts: now(), by, what: clip(what, 160) }, ...(s.audit || [])].slice(0, 60); }
// What keeps a server off explore. Checked again every time explore is listed.
function publicProblems(s) {
  const out = [];
  if (humans(s).length < PUBLIC_RULES.members) out.push('needs at least ' + PUBLIC_RULES.members + ' members');
  if (now() - (s.created || now()) < PUBLIC_RULES.ageDays * DAY) out.push('must be at least a week old');
  if (s.nsfw || s.channels.some(c => c.nsfw)) out.push('can\'t be marked NSFW or have NSFW channels');
  if ((s.desc || '').trim().length < PUBLIC_RULES.descLen) out.push('needs a description');
  if (!s.icon) out.push('needs a server icon');
  if ((s.verification || 'none') === 'none') out.push('needs a verification level of low or higher');
  if (!(s.rules || '').trim()) out.push('needs server rules');
  if (s.unlisted) out.push('was taken off explore by turnip');
  const o = users.get(s.owner); if (!o || o.suspended) out.push('owner account isn\'t in good standing');
  return out;
}
function serverPub(s, viewer) {
  const perms = [...permsOf(s, viewer)];
  const mod = perms.includes('manage_server') || perms.includes('kick') || perms.includes('ban');
  return { id: s.id, name: s.name, desc: s.desc || '', color: s.color || '#F2C400', icon: s.icon || null,
    banner: s.banner || null, theme: s.theme || null, pattern: s.pattern || 'stripes', anim: !!s.anim, created: s.created || 0,
    owner: s.owner, isPublic: !!s.isPublic && !s.unlisted, nsfw: !!s.nsfw, verification: s.verification || 'none',
    rules: s.rules || '', welcome: s.welcome || null, filter: mod ? (s.filter || []) : undefined,
    invite: perms.includes('create_invite') ? s.invite : undefined,
    invites: perms.includes('create_invite') ? liveInvites(s).filter(i => perms.includes('manage_server') || i.by === viewer) : undefined,
    channels: s.channels, roles: s.roles || [], everyone: s.everyone || DEFAULT_PERMS,
    members: s.members.map(m => ({ u: m, status: shownStatus(m), roles: rolesOf(s, m), timeout: timedOut(s, m) })),
    emojis: (s.emojis || []).map(e => ({ id: e.id, name: e.name })), stickers: (s.stickers || []).map(e => ({ id: e.id, name: e.name })),
    bans: mod ? (s.banned || []) : undefined, audit: perms.includes('view_audit') ? (s.audit || []).slice(0, 60) : undefined,
    perms, publicProblems: perms.includes('manage_server') ? publicProblems(s) : undefined,
    bots: Object.entries(s.bots || {}).map(([n, b]) => ({ u: n, kind: kindOf(n), perms: b.perms, by: b.by, cfg: perms.includes('manage_server') ? (b.cfg || {}) : undefined })),
    xpOn: !!botIn(s, 'sprout'),
    voice: Object.fromEntries(s.channels.filter(c => c.kind === 'voice').map(c => [c.id, [...(voice.get(c.id) || [])]])) };
}
function serverOfChannel(cid) { for (const s of servers.values()) if (s.channels.some(c => c.id === cid)) return s; return null; }
function memberServers(name) { return [...servers.values()].filter(s => s.members.includes(name)); }
function audience(name) { // everyone who should hear about this user's presence/profile
  const set = new Set(friendsOf(name));
  for (const s of memberServers(name)) for (const m of s.members) set.add(m);
  set.delete(name); return [...set];
}
function broadcastPresence(name) { emitMany(audience(name), { ev: 'presence', u: name, status: shownStatus(name) }); }
function broadcastProfile(name) { const p = pub(name); emitMany([...audience(name), name], { ev: 'profile', user: p }); }
function pushServer(s) { for (const m of s.members) emit(m, { ev: 'server', server: serverPub(s, m) }); }

// Pictures are stored under their own key so a conversation stays small.
function addMessage(convId, msg) {
  let arr = convs.get(convId); if (!arr) { arr = []; convs.set(convId, arr); }
  const kept = { ...msg };
  if (kept.img) { const img = kept.img; store.save('img:' + kept.id, () => img); delete kept.img; kept.hasImg = true; }
  arr.push(kept);
  if (arr.length > CONV_CAP) for (const old of arr.splice(0, arr.length - CONV_CAP)) dropImg(old);
  saveConv(convId); return msg;
}
function dropImg(m) { if (m && m.hasImg) store.remove('img:' + m.id); if (m && m.att) dropAtt(m.att.id); }
function dropAtt(id) {
  const a = atts.get(id); if (!a) return; atts.delete(id);
  store.remove('att:' + id); store.remove('attk:' + id);
  for (let i = 0; i < a.n; i++) store.remove('attc:' + id + ':' + i);
}
function saveAtt(a) { store.save('att:' + a.id, () => atts.get(a.id)); }
// Uploads that never finished or were never sent go after an hour. When storage is nearly full the oldest go first.
function tidyAtts(room) {
  const t = now();
  for (const a of [...atts.values()]) if ((!a.done || !a.used) && t - a.ts > 3600000) dropAtt(a.id);
  let total = 0; for (const a of atts.values()) total += a.size;
  if (total + room <= ATT_BUDGET) return true;
  for (const a of [...atts.values()].filter(x => x.used).sort((x, y) => x.ts - y.ts)) {
    dropAtt(a.id); total -= a.size; if (total + room <= ATT_BUDGET) return true;
  }
  return false;
}
function b64len(n) { return Math.ceil(n / 3) * 4; }
function dropConv(id) { for (const m of convs.get(id) || []) dropImg(m); convs.delete(id); store.remove('conv:' + id); }
async function withImg(m) {
  if (!m.hasImg) return m;
  const img = await store.get('img:' + m.id).catch(() => null);
  const out = { ...m }; delete out.hasImg; out.img = typeof img === 'string' ? img : true; return out;
}
// Stickers a person may send: those of every server they're in.
function stickerFor(name, id) {
  if (id.startsWith('t:')) return BUILTIN_STICKERS.has(id) ? { id, name: id.slice(id.indexOf('/') + 1).replace(/_/g, ' ') } : null;
  for (const s of memberServers(name)) { const st = (s.stickers || []).find(x => x.id === id); if (st) return st; }
  return null;
}
function filtered(s, text) { const low = text.toLowerCase(); return (s.filter || []).some(w => w && low.includes(w)); }
function makeMsg(from, p, s, conv) {
  let text = clip(p.text, MAX_TEXT).trim();
  const img = typeof p.img === 'string' && p.img.length <= MAX_IMG ? p.img : null;
  if (p.img && !img) fail('that picture is too big');
  let sticker = null;
  if (p.sticker) {
    const st = stickerFor(from, str(p.sticker, 60)); if (!st) fail('that sticker isn\'t available');
    if (s && !can(s, from, 'use_stickers')) fail('you can\'t use stickers here');
    sticker = { id: st.id, name: st.name };
  }
  let poll = null;
  if (p.poll && typeof p.poll === 'object') {
    const q = clip(p.poll.q, 120).trim();
    const opts = [...new Set((Array.isArray(p.poll.opts) ? p.poll.opts : []).map(o => clip(o, 60).trim()).filter(Boolean))].slice(0, 10);
    if (!q) fail('give your poll a question'); if (opts.length < 2) fail('a poll needs at least 2 answers');
    const hours = Math.max(1, Math.min(168, Number(p.poll.hours) || 24));
    poll = { q, opts, multi: !!p.poll.multi, ends: now() + hours * 3600000, votes: {} };
    if (s && filtered(s, q + ' ' + opts.join(' '))) fail('that poll has a word this server blocks');
  }
  let att = null;
  if (p.att) {
    const a = atts.get(str(p.att, 20));
    if (!a || a.by !== from || !a.done || a.used || a.conv !== conv) fail('that upload isn\'t ready, send it again');
    att = a;
  }
  if (!text && !img && !sticker && !poll && !att) fail('empty message');
  if (s) {
    if ((img || att) && !can(s, from, 'attach_files')) fail('you can\'t send files here');
    if (/@(everyone|here)\b/i.test(text) && !can(s, from, 'mention_everyone')) text = text.replace(/@(everyone|here)\b/gi, '@\u200b$1');
    if (filtered(s, text)) fail('that message has a word this server blocks');
  }
  const m = { id: rid(), from, text, ts: now() };
  if (img) m.img = img;
  if (sticker) m.sticker = sticker;
  if (poll) m.poll = poll;
  if (att) { att.used = m.id; saveAtt(att); m.att = { id: att.id, kind: att.kind, size: att.size }; }
  if (p.replyTo) m.replyTo = str(p.replyTo, 20);
  if (p.nonce) m.nonce = str(p.nonce, 40);
  return m;
}

// ---------- the turnip bot ----------
const BOT_LINES = [
  'hey! i\'m turnip, the friendly root vegetable that lives in this app.',
  'tip: long-press a message to reply, copy or delete it.',
  'you can make your own server with the + on the left.',
  'your security key never leaves your phone in plain text, so keep a copy safe.',
  'color mode lives in settings > appearance. it changes the app icon too!',
  'make your profile yours with a banner and your own colors in settings > my profile.',
];
function botReply(to, text) {
  const t = text.toLowerCase();
  let line = BOT_LINES[Math.floor(Math.random() * BOT_LINES.length)];
  if (/\b(hi|hey|hello|yo|sup|wsp)\b/.test(t)) line = 'hey ' + (users.get(to)?.name || to) + '! how\'s it going?';
  else if (/help/.test(t)) line = 'add friends from the friends tab, join servers with an invite code, and tweak everything in settings.';
  setTimeout(() => {
    if (!users.has(to)) return;
    const m = addMessage(dmId(to, BOT), { id: rid(), from: BOT, text: line, ts: now() });
    emit(to, { ev: 'dm', with: BOT, msg: m });
  }, 900);
}
function ensureBot() {
  if (!users.has(BOT)) {
    users.set(BOT, { u: BOT, name: 'turnip', bio: 'the official turnip helper bot', color: '#8B5CF6', created: now(), rel: {}, status: 'online' });
    saveUser(users.get(BOT));
  }
}

// ---------- request handlers ----------
const H = Object.create(null);
// Requests that work before signing in. Everything else needs an account.
const OPEN = new Set(['hello', 'check_username', 'signup', 'login', 'resume', 'recover_question', 'recover']);
function authed(fn) {
  return (c, p) => {
    if (!c.user) fail('not signed in');
    const u = users.get(c.user); if (!u) fail('not signed in');
    if (u.suspended) fail('this account is suspended');
    return fn(c, p, u);
  };
}
const ownerOnly = fn => authed((c, p, u) => { if (!isOwner(u.u)) fail('only the turnip owner can do that'); return fn(c, p, u); });
function newSession(c, name) {
  const token = rid(32); sessions.set(sha(token), name);
  const u = users.get(name); u.sessions = [...(u.sessions || []).slice(-9), sha(token)];
  for (const old of Object.keys(Object.fromEntries(sessions))) if (sessions.get(old) === name && !u.sessions.includes(old)) sessions.delete(old);
  saveUser(u); attach(c, name); return token;
}
function attach(c, name) {
  if (c.user && c.user !== name) detach(c);
  c.user = name; if (!sockets.has(name)) sockets.set(name, new Set());
  const set = sockets.get(name);
  if (!set.has(c) && set.size >= 6) { const oldest = set.values().next().value; set.delete(oldest); try { oldest.close(4003, 'signed in somewhere else'); } catch (_) {} }
  const first = set.size === 0; set.add(c);
  c.persist(); if (first) broadcastPresence(name);
}
function lockCheck(name, limitN, ms) {
  const f = limits.get('lock:' + name); if (f && f.until > now()) fail('too many tries, wait ' + Math.ceil((f.until - now()) / 1000) + 's');
  return () => { const g = limits.get('lock:' + name) || { n: 0, until: 0, reset: now() + 3600000 }; g.n++; g.reset = now() + 3600000; if (g.n >= limitN) { g.until = now() + ms; g.n = 0; } limits.set('lock:' + name, g); };
}
const ipKey = c => 'ip:' + (c.ip || 'unknown');
function goodKey(k) { return typeof k === 'string' && k.length >= 20 && k.length <= 200; }

H.hello = () => ({ server: 'turnip', version: VERSION, update: meta.update || null });
H.check_username = (c, p) => {
  limit(ipKey(c) + ':check', 120, 60000);
  const n = str(p.username, 40).toLowerCase();
  return { valid: USER_RE.test(n) && !RESERVED.has(n), taken: users.has(n) || RESERVED.has(n) || n === OWNER };
};
H.signup = (c, p) => {
  limit(ipKey(c) + ':signup-try', 30, 3600000);
  const made = limits.get(ipKey(c) + ':signup');
  if (made && made.reset > now() && made.n >= 5) fail('too many new accounts from here, try again later');
  const n = str(p.username, 40).toLowerCase();
  if (!USER_RE.test(n)) fail('usernames are 3 to 20 characters: a-z, 0-9, dot or underscore');
  if (RESERVED.has(n) || n === OWNER || users.has(n)) fail('that username is taken');
  if (!goodKey(p.key)) fail('bad key');
  const salt = rid(12);
  const u = { u: n, name: clip(p.displayName, 32).trim() || n, bio: '', color: '#9CA3AF', avatar: null, created: now(),
    keySalt: salt, keyHash: hashSecret(p.key, salt), rel: { [BOT]: 'friend' }, status: 'online', privacy: { requests: 'everyone', dms: 'friends' }, blocked: [], apps: [BOT] };
  users.set(n, u); saveUser(u); allow(ipKey(c) + ':signup', 5, 3600000);
  addMessage(dmId(n, BOT), { id: rid(), from: BOT, text: 'welcome to turnip, ' + u.name + '! i\'m your first friend. say hi!', ts: now() });
  return { token: newSession(c, n), me: H.me(c) };
};
H.login = (c, p) => {
  limit(ipKey(c) + ':login', 30, 600000);
  const n = str(p.username, 40).toLowerCase(); const u = users.get(n);
  const bump = lockCheck('login:' + n, 5, 30000);
  if (!u || isBot(n) || !checkSecret(str(p.key, 200), u.keySalt, u.keyHash)) { bump(); fail('that username and key don\'t match'); }
  if (u.suspended) fail('this account is suspended');
  limits.delete('lock:login:' + n);
  return { token: newSession(c, n), me: H.me(c) };
};
H.resume = (c, p) => {
  limit(ipKey(c) + ':resume', 60, 60000);
  const n = sessions.get(sha(str(p.token, 200))); if (!n || !users.has(n)) fail('session expired');
  if (users.get(n).suspended) fail('session expired');
  attach(c, n); return { me: H.me(c) };
};
H.recover_question = (c, p) => {
  limit(ipKey(c) + ':recover', 20, 600000);
  const u = users.get(str(p.username, 40).toLowerCase());
  if (!u || !u.q) fail('no security question is set for that username');
  return { question: u.q };
};
H.recover = (c, p) => {
  limit(ipKey(c) + ':recover', 20, 600000);
  const n = str(p.username, 40).toLowerCase(); const u = users.get(n);
  const bump = lockCheck('recover:' + n, 3, 60000);
  if (!u || !u.q || !checkSecret(normAnswer(p.answer), u.aSalt, u.aHash)) { bump(); fail('that answer doesn\'t match'); }
  if (u.suspended) fail('this account is suspended');
  if (!goodKey(p.newKey)) fail('bad key');
  limits.delete('lock:recover:' + n);
  u.keySalt = rid(12); u.keyHash = hashSecret(p.newKey, u.keySalt);
  for (const s of u.sessions || []) sessions.delete(s); u.sessions = [];
  saveUser(u); return { token: newSession(c, n), me: H.me(c) };
};
H.me = authed((c, p, u) => ({ ...pub(u.u), statusPref: u.status || 'online', hasQuestion: !!u.q, question: u.q || null,
  privacy: u.privacy || {}, blocked: u.blocked || [], isOwner: isOwner(u.u), apps: u.apps || [] }));
H.set_question = authed((c, p, u) => {
  const q = clip(p.question, 120).trim(), a = normAnswer(p.answer);
  if (!q || a.length < 2) fail('pick a question and give an answer');
  u.q = q; u.aSalt = rid(12); u.aHash = hashSecret(a, u.aSalt); saveUser(u); return {};
});
H.change_key = authed((c, p, u) => {
  limit('user:' + u.u + ':key', 10, 600000);
  if (!checkSecret(str(p.oldKey, 200), u.keySalt, u.keyHash)) fail('your current key doesn\'t match');
  if (!goodKey(p.newKey)) fail('bad key');
  u.keySalt = rid(12); u.keyHash = hashSecret(p.newKey, u.keySalt); saveUser(u); return {};
});
H.logout = authed((c, p, u) => {
  const t = sha(str(p.token, 200)); sessions.delete(t); u.sessions = (u.sessions || []).filter(x => x !== t); saveUser(u);
  detach(c); return {};
});
H.logout_all = authed((c, p, u) => {
  for (const s of u.sessions || []) sessions.delete(s); u.sessions = []; saveUser(u);
  for (const o of [...(sockets.get(u.u) || [])]) if (o !== c) o.close(4001, 'signed out');
  detach(c); return {};
});
function removeUser(name) {
  const u = users.get(name); if (!u) return;
  for (const other of Object.keys(u.rel || {})) { const o = users.get(other); if (o?.rel && has(o.rel, name)) { delete o.rel[name]; saveUser(o); emit(other, { ev: 'rel', u: name, rel: null }); } }
  for (const s of memberServers(name)) {
    if (s.owner === name) { deleteServer(s); continue; }
    s.members = s.members.filter(m => m !== name); if (has(s.memberRoles, name)) delete s.memberRoles[name]; saveServer(s); pushServer(s);
  }
  leaveVoice(name);
  for (const t of u.sessions || []) sessions.delete(t);
  dropAsset(u.banner);
  for (const b of [...bots.values()]) if (!b.official && b.owner === name) removeBot(b.u);
  users.delete(name); store.remove('user:' + name);
  for (const id of [...convs.keys()]) if (id.startsWith('dm:') && id.slice(3).split('|').includes(name)) dropConv(id);
}
H.delete_account = authed((c, p, u) => {
  if (u.u === OWNER) fail('the owner account can\'t be deleted from the app');
  if (!checkSecret(str(p.key, 200), u.keySalt, u.keyHash)) fail('your key doesn\'t match');
  const name = u.u;
  removeUser(name);
  for (const o of [...(sockets.get(name) || [])]) if (o !== c) o.close(4002, 'account deleted');
  sockets.delete(name); c.user = null; c.voice = null; c.persist(); return {};
});
function setTheme(target, v) {
  if (v === null) { target.theme = null; return; }
  if (Array.isArray(v) && v.length === 2 && v.every(x => typeof x === 'string' && HEX_RE.test(x))) target.theme = v.map(x => x.toUpperCase());
  else fail('bad theme colors');
}
function setBanner(target, v) {
  if (v === null) { dropAsset(target.banner); target.banner = null; return; }
  if (typeof v === 'string' && v.length > 10 && v.length <= MAX_BANNER) { dropAsset(target.banner); target.banner = putAsset(v); return; }
  fail('that banner is too big');
}
H.profile = authed((c, p, u) => {
  limit('user:' + u.u + ':profile', 30, 60000);
  if (p.name !== undefined) u.name = clip(p.name, 32).trim() || u.u;
  if (p.bio !== undefined) u.bio = clip(p.bio, 190);
  if (p.pronouns !== undefined) u.pronouns = clip(p.pronouns, 40).trim();
  if (p.color !== undefined) u.color = hex(p.color, u.color);
  if (p.theme !== undefined) setTheme(u, p.theme);
  if (p.pattern !== undefined) { if (!PATTERNS.includes(p.pattern)) fail('bad pattern'); u.pattern = p.pattern; }
  if (p.avatar !== undefined) { if (p.avatar === null) u.avatar = null; else if (typeof p.avatar === 'string' && p.avatar.length <= MAX_AVATAR) u.avatar = p.avatar; else fail('that picture is too big'); }
  if (p.banner !== undefined) setBanner(u, p.banner);
  if (p.anim !== undefined) u.anim = !!p.anim;
  saveUser(u); broadcastProfile(u.u); return { me: H.me(c) };
});
H.set_status = authed((c, p, u) => {
  if (!['online', 'idle', 'dnd', 'invisible'].includes(p.status)) fail('bad status');
  u.status = p.status; saveUser(u); broadcastPresence(u.u); return {};
});
H.privacy = authed((c, p, u) => {
  u.privacy = u.privacy || {};
  if (['everyone', 'nobody', 'servers'].includes(p.requests)) u.privacy.requests = p.requests;
  if (['everyone', 'friends', 'servers'].includes(p.dms)) u.privacy.dms = p.dms;
  saveUser(u); return { privacy: u.privacy };
});
H.user = authed((c, p) => { const n = str(p.u, 40).toLowerCase(); if (!users.has(n)) fail('no user with that name'); return { user: pub(n) }; });
// Banners, custom emojis and stickers, by id. Only ids that are in use can be read.
H.asset = authed(async (c, p, u) => {
  const id = str(p.id, 20); if (!id) fail('no such picture');
  limit('user:' + u.u + ':asset', 400, 60000);
  let ok = false;
  for (const x of users.values()) if (x.banner === id) { ok = true; break; }
  if (!ok) for (const s of servers.values()) {
    if (s.banner === id || (s.emojis || []).some(e => e.id === id) || (s.stickers || []).some(e => e.id === id)) { ok = true; break; }
  }
  if (!ok) fail('no such picture');
  const data = await store.get('asset:' + id).catch(() => null);
  if (typeof data !== 'string') fail('no such picture');
  return { id, data };
});

// friends
function shareServer(a, b) { return memberServers(a).some(s => s.members.includes(b)); }
function setRel(a, b, r) { const ua = users.get(a); ua.rel = ua.rel || {}; if (r) ua.rel[b] = r; else delete ua.rel[b]; saveUser(ua); emit(a, { ev: 'rel', u: b, rel: r, user: pub(b) }); }
H.friend_request = authed((c, p, u) => {
  limit('user:' + u.u + ':friend', 30, 600000, 'you\'re sending a lot of requests, wait a bit');
  const n = str(p.username, 40).toLowerCase().replace(/^@/, '');
  if (n === u.u) fail('that\'s you!');
  const o = users.get(n); if (!o || o.suspended) fail('no one has that username');
  const cur = has(u.rel, n) ? u.rel[n] : null;
  if (cur === 'friend') fail('you\'re already friends');
  if (cur === 'out') fail('you already sent a request');
  if ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(n)) fail('you can\'t send a request to this person');
  if (cur === 'in') { setRel(u.u, n, 'friend'); setRel(n, u.u, 'friend'); return { result: 'accepted' }; }
  const pr = o.privacy?.requests || 'everyone';
  if (pr === 'nobody' || (pr === 'servers' && !shareServer(u.u, n))) fail('this person isn\'t taking friend requests');
  setRel(u.u, n, 'out'); setRel(n, u.u, 'in'); return { result: 'sent' };
});
H.friend_accept = authed((c, p, u) => { const n = str(p.username, 40); if (!has(u.rel, n) || u.rel[n] !== 'in' || !users.has(n)) fail('no request from them'); setRel(u.u, n, 'friend'); setRel(n, u.u, 'friend'); return {}; });
H.friend_remove = authed((c, p, u) => { const n = str(p.username, 40); if (!has(u.rel, n)) return {}; setRel(u.u, n, null); if (users.has(n)) setRel(n, u.u, null); return {}; });
H.block = authed((c, p, u) => {
  const n = str(p.username, 40); if (!users.has(n) || n === u.u || botOf(n)?.official) fail('can\'t block that');
  u.blocked = [...new Set([...(u.blocked || []), n])].slice(-500); saveUser(u);
  if (has(u.rel, n)) { setRel(u.u, n, null); setRel(n, u.u, null); }
  return { blocked: u.blocked };
});
H.unblock = authed((c, p, u) => { const n = str(p.username, 40); u.blocked = (u.blocked || []).filter(x => x !== n); saveUser(u); return { blocked: u.blocked }; });

// snapshot of everything the app shows
H.sync = authed((c, p, u) => {
  const rel = Object.entries(u.rel || {}).filter(([n]) => users.has(n)).map(([n, r]) => ({ u: n, rel: r, user: pub(n) }));
  const dms = [];
  for (const [id, arr] of convs) {
    if (!id.startsWith('dm:')) continue; const pair = id.slice(3).split('|'); if (!pair.includes(u.u)) continue;
    const other = pair[0] === u.u ? pair[1] : pair[0]; const last = arr[arr.length - 1];
    if (last) { const l = { ...last }; delete l.hasImg; if (last.hasImg) l.img = true; dms.push({ with: other, user: pub(other), last: l }); }
  }
  return { me: H.me(c), rel, dms, servers: memberServers(u.u).map(s => serverPub(s, u.u)), announce: meta.announce };
});

// direct messages
function msgLimit(u) { limit('user:' + u.u + ':msg', 40, 20000, 'you\'re sending messages too fast'); }
function dmCheck(u, o, what) {
  if ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(o.u)) fail('you can\'t ' + what + ' this person');
  const friends = has(u.rel, o.u) && u.rel[o.u] === 'friend';
  const pd = o.privacy?.dms || 'friends';
  if (!friends && !(pd === 'everyone' || (pd === 'servers' && shareServer(u.u, o.u)))) fail('you need to be friends to ' + what + ' them');
}
H.dm_send = authed((c, p, u) => {
  msgLimit(u);
  const to = str(p.to, 40); const o = users.get(to); if (!o || o.suspended || to === u.u) fail('no such user');
  const toBot = isBot(to);
  if (toBot) { if (!(u.apps || []).includes(to)) fail('authorize ' + o.name + ' first. find it in explore > bots'); }
  else dmCheck(u, o, 'message');
  const conv = dmId(u.u, to); const text = clip(p.text, MAX_TEXT).trim();
  if (text.startsWith('/') && !p.img && !p.att && !p.sticker && !p.poll && runCommand(u, conv, null, null, text)) return { cmd: true };
  const m = addMessage(conv, makeMsg(u.u, p, null, conv));
  emit(u.u, { ev: 'dm', with: to, msg: m }); emit(to, { ev: 'dm', with: u.u, msg: m });
  if (toBot && m.text) botDm(u, to, m.text);
  return { msg: m };
});
async function page(arr, before, n = 50) {
  let end = arr.length; if (before) { const i = arr.findIndex(m => m.id === before); if (i >= 0) end = i; }
  return { msgs: await Promise.all(arr.slice(Math.max(0, end - n), end).map(withImg)), more: end - n > 0 };
}
H.dm_history = authed((c, p, u) => page(convs.get(dmId(u.u, str(p.with, 40))) || [], str(p.before, 20)));
function findConvFor(c, id) {
  if (id.startsWith('dm:')) { if (!id.slice(3).split('|').includes(c.user)) fail('not yours'); return { id, s: null }; }
  if (!id.startsWith('ch:')) fail('not yours');
  const s = serverOfChannel(id.slice(3)); if (!s || !s.members.includes(c.user)) fail('not a member'); return { id, s };
}
H.msg_delete = authed((c, p, u) => {
  const { id, s } = findConvFor(c, str(p.conv, 80)); const mid = str(p.id, 20);
  const arr = convs.get(id) || []; const i = arr.findIndex(m => m.id === mid); if (i < 0) return {};
  const mine = arr[i].from === u.u;
  if (!mine && !(s && can(s, u.u, 'manage_messages')) && !isOwner(u.u)) fail('you can only delete your own messages');
  if (!mine && s) { audit(s, u.u, 'deleted a message from @' + arr[i].from); saveServer(s); turnsLog(s, '@' + u.u + ' deleted a message from @' + arr[i].from + '.'); }
  dropImg(arr[i]); arr.splice(i, 1); saveConv(id); const ev = { ev: 'msg_deleted', conv: id, id: mid };
  if (s) emitMany(s.members, ev); else emitMany(id.slice(3).split('|'), ev); return {};
});
H.msg_edit = authed(async (c, p, u) => {
  limit('user:' + u.u + ':edit', 30, 60000);
  const { id, s } = findConvFor(c, str(p.conv, 80)); const mid = str(p.id, 20);
  const arr = convs.get(id) || []; const m = arr.find(x => x.id === mid);
  if (!m || m.from !== u.u) fail('you can only edit your own messages');
  let text = clip(p.text, MAX_TEXT).trim(); if (!text) fail('empty message');
  if (s) {
    if (filtered(s, text)) fail('that message has a word this server blocks');
    if (/@(everyone|here)\b/i.test(text) && !can(s, u.u, 'mention_everyone')) text = text.replace(/@(everyone|here)\b/gi, '@\u200b$1');
  }
  m.text = text; m.edited = now(); saveConv(id);
  const ev = { ev: 'msg_edited', conv: id, msg: await withImg(m) };
  if (s) emitMany(s.members, ev); else emitMany(id.slice(3).split('|'), ev); return {};
});
// reactions, pins, polls and search, for any message the person can see
function msgFor(c, p) {
  const { id, s } = findConvFor(c, str(p.conv, 80)); const mid = str(p.id, 20);
  const m = (convs.get(id) || []).find(x => x.id === mid); if (!m) fail('that message is gone');
  return { id, s, m };
}
const convMembers = (id, s) => s ? s.members : id.slice(3).split('|');
function dmOpen(u, id) {
  const other = id.slice(3).split('|').find(x => x !== u.u); const o = users.get(other);
  if (o && ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(o.u))) fail('you can\'t do that with this person');
}
const CUSTOM_REACT = /^c:[A-Za-z0-9_-]{6,20}$/;
function goodReaction(e, s) {
  if (CUSTOM_REACT.test(e)) { if (!s || !(s.emojis || []).some(x => x.id === e.slice(2))) fail('that emoji isn\'t from this server'); return; }
  const cps = [...e];
  if (!cps.length || cps.length > 12 || /[\s<>:@#A-Za-z0-9]/.test(e.replace(/[\u0023\u002A\u0030-\u0039]\uFE0F?\u20E3/g, ''))) fail('that isn\'t an emoji');
  if (!cps.some(ch => ch.codePointAt(0) >= 0x2000 || ch === '\u00A9' || ch === '\u00AE')) fail('that isn\'t an emoji');
}
H.msg_react = authed((c, p, u) => {
  limit('user:' + u.u + ':react', 60, 60000, 'slow down a little');
  const { id, s, m } = msgFor(c, p);
  if (s && (!can(s, u.u, 'send_messages') || timedOut(s, u.u))) fail('you can\'t react here right now');
  if (!s) dmOpen(u, id);
  const e = str(p.emoji, 32); goodReaction(e, s);
  const r = m.reacts || {}; const list = has(r, e) ? r[e] : [];
  const on = p.on === undefined ? !list.includes(u.u) : !!p.on;
  if (on && !list.includes(u.u)) {
    if (!has(r, e) && Object.keys(r).length >= 20) fail('this message has too many reactions');
    r[e] = [...list, u.u].slice(-500);
  } else if (!on) { const left = list.filter(x => x !== u.u); if (left.length) r[e] = left; else delete r[e]; }
  if (Object.keys(r).length) m.reacts = r; else delete m.reacts;
  if (s) onReact(s, id, m, u.u, e, on);
  saveConv(id); emitMany(convMembers(id, s), { ev: 'msg_reacts', conv: id, id: m.id, reacts: m.reacts || {} }); return {};
});
H.msg_pin = authed((c, p, u) => {
  const { id, s, m } = msgFor(c, p);
  if (s && !can(s, u.u, 'manage_messages')) fail('you need manage messages to pin');
  if (!s) dmOpen(u, id);
  if (p.on) {
    if ((convs.get(id) || []).filter(x => x.pinned).length >= PIN_CAP && !m.pinned) fail('you can pin up to ' + PIN_CAP + ' messages, unpin one first');
    m.pinned = { by: u.u, ts: now() };
  } else delete m.pinned;
  if (s) { audit(s, u.u, (p.on ? 'pinned' : 'unpinned') + ' a message from @' + m.from); saveServer(s); }
  saveConv(id); emitMany(convMembers(id, s), { ev: 'msg_pinned', conv: id, id: m.id, pinned: m.pinned || null, by: u.u }); return {};
});
H.pins = authed(async (c, p) => {
  const { id } = findConvFor(c, str(p.conv, 80));
  return { msgs: await Promise.all((convs.get(id) || []).filter(m => m.pinned).sort((a, b) => b.pinned.ts - a.pinned.ts).map(withImg)) };
});
H.msg_search = authed(async (c, p, u) => {
  limit('user:' + u.u + ':search', 30, 60000, 'slow down a little');
  const { id } = findConvFor(c, str(p.conv, 80));
  const q = clip(p.q, 80).trim().toLowerCase(); const from = str(p.from, 40).toLowerCase().replace(/^@/, '');
  if (q.length < 2 && !from) fail('type at least 2 letters');
  const hits = (convs.get(id) || []).filter(m => (!from || m.from === from) && (!q || (m.text || '').toLowerCase().includes(q) || (m.poll && m.poll.q.toLowerCase().includes(q))));
  return { msgs: await Promise.all(hits.slice(-50).reverse().map(withImg)), total: hits.length };
});
H.poll_vote = authed((c, p, u) => {
  limit('user:' + u.u + ':vote', 60, 60000, 'slow down a little');
  const { id, s, m } = msgFor(c, p); if (!m.poll) fail('that isn\'t a poll');
  if (s && (!can(s, u.u, 'send_messages') || timedOut(s, u.u))) fail('you can\'t vote here right now');
  if (!s) dmOpen(u, id);
  if (m.poll.ends <= now()) fail('this poll has ended');
  const picks = (Array.isArray(p.opts) ? p.opts : [p.opt]).map(Number).filter(n => Number.isInteger(n) && n >= 0 && n < m.poll.opts.length);
  const chosen = [...new Set(m.poll.multi ? picks : picks.slice(0, 1))];
  if (chosen.length) m.poll.votes[u.u] = chosen; else delete m.poll.votes[u.u];
  saveConv(id); emitMany(convMembers(id, s), { ev: 'msg_poll', conv: id, id: m.id, poll: m.poll }); return { poll: m.poll };
});
H.poll_end = authed((c, p, u) => {
  const { id, s, m } = msgFor(c, p); if (!m.poll) fail('that isn\'t a poll');
  if (m.from !== u.u && !(s && can(s, u.u, 'manage_messages'))) fail('only the person who made the poll can end it');
  m.poll.ends = Math.min(m.poll.ends, now()); saveConv(id);
  emitMany(convMembers(id, s), { ev: 'msg_poll', conv: id, id: m.id, poll: m.poll }); return { poll: m.poll };
});

// ---------- videos, voice messages and files ----------
// Each phone makes its own key pair and shares only the public half. The server never sees a private key
// or an unlocked file: it stores locked pieces and hands each device only the sealed key meant for it.
H.device_key = authed((c, p, u) => {
  const pubKey = str(p.pub, 200);
  if (!B64_RE.test(pubKey) || pubKey.length < 80) fail('bad key');
  const id = sha('dk|' + pubKey).slice(0, 12);
  const isNew = !(u.dkeys || []).some(k => k.id === id);
  u.dkeys = [...(u.dkeys || []).filter(k => k.id !== id), { id, pub: pubKey, ts: now() }].slice(-5); saveUser(u);
  if (isNew) askToShareFor(u.u);
  return { id };
});
function chatDevices(id, s) {
  const out = [];
  for (const n of convMembers(id, s)) { const x = users.get(n); if (x && !x.bot && n !== BOT) for (const k of x.dkeys || []) out.push({ u: n, id: k.id, pub: k.pub }); }
  return out;
}
H.chat_keys = authed((c, p) => {
  const { id, s } = findConvFor(c, str(p.conv, 80)); const keys = chatDevices(id, s);
  if (keys.length > ATT_KEYS) fail('videos and files work in chats with up to about 200 people for now');
  return { keys };
});
function attConvCheck(c, u, conv) {
  const { id, s } = findConvFor(c, conv);
  if (s) {
    const ch = s.channels.find(x => 'ch:' + x.id === id);
    if (!ch || ch.type === 'voice' || !can(s, u.u, 'send_messages') || !can(s, u.u, 'attach_files') || timedOut(s, u.u)) fail('you can\'t send files here');
  } else {
    const other = id.slice(3).split('|').find(x => x !== u.u); const o = users.get(other);
    if (!o || o.suspended) fail('no such user'); dmCheck(u, o, 'message');
  }
  return { id, s };
}
H.att_begin = authed((c, p, u) => {
  limit('user:' + u.u + ':att', 30, 3600000, 'you\'ve sent a lot of files, wait a bit');
  const { id, s } = attConvCheck(c, u, str(p.conv, 80));
  const kind = str(p.kind, 10); if (!ATT_KINDS.includes(kind)) fail('bad file');
  const size = Math.floor(Number(p.size)), n = Math.floor(Number(p.n));
  if (!(size > 0) || size > ATT_MAX) fail('that\'s too big, the limit is 16 MB');
  if (!(n >= 1) || n !== Math.ceil(size / (ATT_CHUNK + 16))) fail('bad file');
  const eph = str(p.eph, 200), metaBox = str(p.meta, 60000);
  if (!B64_RE.test(eph) || !B64_RE.test(metaBox)) fail('bad file');
  const allowed = new Set(chatDevices(id, s).map(k => k.id));
  const keys = {};
  if (!p.keys || typeof p.keys !== 'object' || Array.isArray(p.keys)) fail('bad file');
  for (const [kid, w] of Object.entries(p.keys)) {
    if (Object.keys(keys).length >= ATT_KEYS) break;
    if (allowed.has(kid) && typeof w === 'string' && w.length <= 120 && B64_RE.test(w)) keys[kid] = w;
  }
  if (!Object.keys(keys).length) fail('nobody in this chat can open files yet, update turnip');
  const day = Math.floor(now() / DAY);
  if (!u.attDay || u.attDay.d !== day) u.attDay = { d: day, b: 0 };
  if (u.attDay.b + size > ATT_DAILY) fail('you\'ve sent 200 MB of files today, try again tomorrow');
  if (!tidyAtts(size)) fail('turnip\'s storage is full right now, try again later');
  u.attDay.b += size; saveUser(u);
  const a = { id: rid(), by: u.u, conv: id, kind, size, n, got: '0'.repeat(n), recv: 0, done: false, ts: now(), used: null, kids: Object.keys(keys) };
  atts.set(a.id, a); saveAtt(a);
  store.save('attk:' + a.id, () => ({ eph, keys, meta: metaBox }));
  return { id: a.id, chunk: ATT_CHUNK };
});
H.att_chunk = authed((c, p, u) => {
  const a = atts.get(str(p.id, 20)); if (!a || a.by !== u.u || a.done) fail('that upload is gone, send it again');
  const i = Math.floor(Number(p.i)); if (!(i >= 0 && i < a.n)) fail('bad piece');
  const data = typeof p.data === 'string' ? p.data : '';
  if (!data || data.length > b64len(ATT_CHUNK + 16) || !B64_RE.test(data)) fail('bad piece');
  const bytes = Buffer.from(data, 'base64').length;
  if (bytes < 17 || bytes > ATT_CHUNK + 16 || (i < a.n - 1 && bytes !== ATT_CHUNK + 16)) fail('bad piece');
  if (a.got[i] !== '1') a.recv += bytes;
  a.got = a.got.slice(0, i) + '1' + a.got.slice(i + 1);
  store.save('attc:' + a.id + ':' + i, () => data); saveAtt(a);
  return { got: i };
});
H.att_end = authed((c, p, u) => {
  const a = atts.get(str(p.id, 20)); if (!a || a.by !== u.u) fail('that upload is gone, send it again');
  if (a.got.includes('0')) fail('some of the file is missing, send it again');
  if (a.recv !== a.size) fail('the file didn\'t arrive right, send it again');
  a.done = true; saveAtt(a); return { id: a.id };
});
function attFor(c, idIn) {
  const a = atts.get(str(idIn, 20)); if (!a || !a.done) fail('this has expired');
  findConvFor(c, a.conv); // only people in that chat can fetch it
  return a;
}
H.att_info = authed(async (c, p, u) => {
  const a = attFor(c, p.id); const k = await store.get('attk:' + a.id).catch(() => null); if (!k) fail('this has expired');
  const mine = {}, ephs = {};
  for (const d of u.dkeys || []) if (has(k.keys, d.id)) { mine[d.id] = k.keys[d.id]; if (k.ephs && has(k.ephs, d.id)) ephs[d.id] = k.ephs[d.id]; }
  return { id: a.id, kind: a.kind, size: a.size, n: a.n, eph: k.eph, ephs, keys: mine, meta: k.meta };
});
H.att_list = authed((c, p) => {
  const { id } = findConvFor(c, str(p.conv, 80));
  return { msgs: (convs.get(id) || []).filter(m => m.att && atts.has(m.att.id)).slice(-100).reverse().map(m => { const o = { ...m }; delete o.hasImg; return o; }) };
});
H.att_get = authed(async (c, p) => {
  const a = attFor(c, p.id); const i = Math.floor(Number(p.i)); if (!(i >= 0 && i < a.n)) fail('bad piece');
  const data = await store.get('attc:' + a.id + ':' + i).catch(() => null); if (typeof data !== 'string') fail('this has expired');
  return { i, data };
});

// Handing keys to people who joined later and to new phones. A phone that can already open an attachment
// seals its key again for the devices that can't, so the server still never holds an unlocked key.
async function attKids(a) {
  if (Array.isArray(a.kids)) return a.kids;
  const k = await store.get('attk:' + a.id).catch(() => null);
  a.kids = k && k.keys ? Object.keys(k.keys) : []; saveAtt(a); return a.kids;
}
function convsOf(name) {
  const out = new Map();
  for (const id of convs.keys()) if (id.startsWith('dm:') && id.slice(3).split('|').includes(name)) out.set(id, null);
  for (const s of memberServers(name)) for (const ch of s.channels) if (ch.kind === 'text') out.set('ch:' + ch.id, s);
  return out;
}
H.att_needs = authed(async (c, p, u) => {
  limit('user:' + u.u + ':attneeds', 30, 60000, 'slow down a little');
  const mine = new Set((u.dkeys || []).map(k => k.id)); if (!mine.size) return { items: [] };
  const my = convsOf(u.u); const items = []; const devs = new Map();
  for (const a of atts.values()) {
    if (items.length >= 20) break;
    if (!a.done || !a.used || !my.has(a.conv)) continue;
    const kids = await attKids(a); if (!kids.some(k => mine.has(k))) continue;
    if (!devs.has(a.conv)) devs.set(a.conv, chatDevices(a.conv, my.get(a.conv)));
    const room = ATT_KEYS - kids.length; if (room <= 0) continue;
    const need = devs.get(a.conv).filter(d => !kids.includes(d.id)).slice(0, Math.min(room, 50));
    if (need.length) items.push({ id: a.id, need });
  }
  return { items };
});
H.att_share = authed(async (c, p, u) => {
  limit('user:' + u.u + ':attshare', 120, 60000, 'slow down a little');
  const a = attFor(c, p.id); const kids = await attKids(a);
  const mine = (u.dkeys || []).map(k => k.id); if (!kids.some(k => mine.includes(k))) fail('this phone can\'t open that');
  const eph = str(p.eph, 200); if (!B64_RE.test(eph) || eph.length < 80) fail('bad key');
  if (!p.keys || typeof p.keys !== 'object' || Array.isArray(p.keys)) fail('bad key');
  const { s } = findConvFor(c, a.conv); const allowed = new Map(chatDevices(a.conv, s).map(d => [d.id, d.u]));
  const k = await store.get('attk:' + a.id).catch(() => null); if (!k) fail('this has expired');
  k.ephs = k.ephs || {}; const added = new Set();
  for (const [kid, w] of Object.entries(p.keys)) {
    if (kids.length >= ATT_KEYS) break;
    if (!allowed.has(kid) || kids.includes(kid) || typeof w !== 'string' || w.length > 120 || !B64_RE.test(w)) continue;
    k.keys[kid] = w; k.ephs[kid] = eph; kids.push(kid); added.add(allowed.get(kid));
  }
  if (added.size) { store.save('attk:' + a.id, () => k); a.kids = kids; saveAtt(a); for (const n of added) emit(n, { ev: 'att_shared', id: a.id }); }
  return { added: added.size };
});
// Tells the people who can open a chat's attachments that someone new needs keys. At most once a minute per chat.
const askedShare = new Map();
function askToShare(conv, s, except) {
  if (![...atts.values()].some(a => a.conv === conv && a.used)) return;
  const t = now(); if ((askedShare.get(conv) || 0) > t - 60000) return;
  if (askedShare.size > 5000) askedShare.clear();
  askedShare.set(conv, t);
  emitMany(convMembers(conv, s).filter(n => n !== except), { ev: 'att_share' });
}
function askToShareFor(name) { for (const [conv, s] of convsOf(name)) askToShare(conv, s, name); }

// reports go to the turnip owner, who can act on them from the owner page
H.report = authed((c, p, u) => {
  limit('user:' + u.u + ':report', 12, 3600000, 'you\'ve sent a lot of reports, wait a bit');
  const kind = str(p.kind, 10), reason = str(p.reason, 20), note = clip(p.note, 500).trim();
  if (!REPORT_REASONS.includes(reason)) fail('pick a reason');
  let target, snap;
  if (kind === 'msg') {
    const { id, s, m } = msgFor(c, p); if (m.from === u.u) fail('you can\'t report your own message');
    target = { conv: id, id: m.id, sid: s ? s.id : null };
    snap = { from: m.from, text: clip(m.text || '', 600), ts: m.ts, sticker: m.sticker ? m.sticker.name : null, img: !!(m.img || m.hasImg), att: m.att ? m.att.kind : null, poll: m.poll ? m.poll.q : null, server: s ? s.name : null };
  } else if (kind === 'user') {
    const n = str(p.u, 40).toLowerCase(); const x = users.get(n); if (!x || n === u.u || botOf(n)?.official) fail('you can\'t report that account');
    target = { u: n }; snap = { name: x.name, bio: clip(x.bio || '', 200), pronouns: x.pronouns || '' };
  } else if (kind === 'server') {
    const s = servers.get(str(p.sid, 20)); if (!s || !(s.members.includes(u.u) || s.isPublic)) fail('no such server');
    target = { sid: s.id }; snap = { name: s.name, owner: s.owner, desc: clip(s.desc || '', 200), count: s.members.length };
  } else fail('bad report');
  const key = kind + ':' + (target.id || target.u || target.sid);
  meta.reports = meta.reports || [];
  if (meta.reports.some(r => r.by === u.u && r.key === key && !r.done)) return { already: true };
  meta.reports.unshift({ id: rid(), key, kind, target, snap, reason, note, by: u.u, ts: now(), done: false });
  meta.reports = meta.reports.slice(0, 300); saveMeta();
  emit(OWNER, { ev: 'reports', open: meta.reports.filter(r => !r.done).length });
  return {};
});
H.typing = authed((c, p, u) => {
  if (!allow('user:' + u.u + ':typing', 30, 60000)) return {};
  if (p.to) { const to = str(p.to, 40); if (has(u.rel, to) && u.rel[to] === 'friend') emit(to, { ev: 'typing', conv: dmId(u.u, to), u: u.u }); }
  else if (p.cid) { const cid = str(p.cid, 20); const s = serverOfChannel(cid); if (s && can(s, u.u, 'send_messages')) emitMany(s.members.filter(m => m !== u.u), { ev: 'typing', conv: 'ch:' + cid, u: u.u }); }
  return {};
});

// servers
const INVITE_RE = /^[a-z0-9-]{3,24}$/;
function inviteTaken(k) { return [...servers.values()].some(s => s.invite === k || (s.invites || []).some(i => i.code === k)); }
function newInvite() { let k; do k = rid(5).replace(/[-_]/g, 'x').toLowerCase(); while (inviteTaken(k)); return k; }
function liveInvites(s) { const t = now(); s.invites = (s.invites || []).filter(i => (!i.expires || i.expires > t) && (!i.max || i.uses < i.max)); return s.invites; }
function need(c, sid, perm) {
  const s = servers.get(str(sid, 20)); if (!s || !s.members.includes(c.user)) fail('that server is gone');
  if (perm && !can(s, c.user, perm)) fail('you don\'t have permission to do that');
  return s;
}
function ownServer(c, sid) { const s = need(c, sid); if (s.owner !== c.user) fail('only the owner can do that'); return s; }
function deleteServer(s) {
  for (const ch of s.channels) { dropConv('ch:' + ch.id); for (const m of voice.get(ch.id) || []) leaveVoice(m); voice.delete(ch.id); }
  dropAsset(s.banner); for (const e of [...(s.emojis || []), ...(s.stickers || [])]) dropAsset(e.id);
  servers.delete(s.id); store.remove('server:' + s.id); emitMany(s.members, { ev: 'server_removed', id: s.id });
}
H.server_create = authed((c, p, u) => {
  limit('user:' + u.u + ':mkserver', 10, 3600000, 'you made a lot of servers, wait a bit');
  const name = clip(p.name, 40).trim(); if (!name) fail('give your server a name');
  if (memberServers(u.u).filter(s => s.owner === u.u).length >= 20) fail('you own too many servers');
  if (memberServers(u.u).length >= 100) fail('you\'re in too many servers');
  // every new server gets its own random look until someone changes it
  const theme = pick(THEMES);
  const s = { id: rid(), name, desc: '', color: theme[0], icon: null, owner: u.u, theme: [...theme], pattern: pick(PATTERNS.slice(0, 6)),
    members: [u.u], invite: newInvite(), isPublic: false, created: now(), verification: 'none', nsfw: false, rules: '',
    roles: [], everyone: [...DEFAULT_PERMS], memberRoles: {}, emojis: [], stickers: [], audit: [], banned: [], timeouts: {}, invites: [],
    channels: [{ id: rid(), name: 'general', kind: 'text' }, { id: rid(), name: 'voice chat', kind: 'voice' }] };
  servers.set(s.id, s); saveServer(s);
  addMessage('ch:' + s.channels[0].id, { id: rid(), from: BOT, text: 'this is the start of #general. invite people with the code ' + s.invite + '.', ts: now() });
  return { server: serverPub(s, u.u) };
});
H.server_join = authed((c, p, u) => {
  limit('user:' + u.u + ':join', 20, 600000);
  const code = str(p.code, 80).trim().toLowerCase().replace(/^.*\//, '');
  let s = null, used = null;
  if (p.id) {
    s = servers.get(str(p.id, 20));
    // joining from explore: only servers that are listed there
    if (!s || !s.isPublic || publicProblems(s).filter(x => !/members/.test(x)).length) s = null;
  } else if (code) {
    s = [...servers.values()].find(x => x.invite === code) || null;
    if (!s) for (const x of servers.values()) { const inv = liveInvites(x).find(i => i.code === code); if (inv) { s = x; used = inv; break; } }
  }
  if (!s) fail('that invite doesn\'t work');
  if (s.members.includes(u.u)) return { server: serverPub(s, u.u) };
  if ((s.banned || []).includes(u.u)) fail('you can\'t join this server');
  if (humans(s).length >= 500) fail('that server is full');
  if (memberServers(u.u).length >= 100) fail('you\'re in too many servers');
  s.members.push(u.u); if (used) used.uses = (used.uses || 0) + 1; saveServer(s);
  const text = s.channels.find(x => x.kind === 'text');
  if (text) addMessage('ch:' + text.id, { id: rid(), from: BOT, text: u.name + ' joined the server. say hi!', ts: now(), sys: true });
  onJoin(s, u.u);
  pushServer(s); return { server: serverPub(s, u.u), welcome: s.welcome && s.welcome.on ? s.welcome : null };
});
H.server_leave = authed((c, p, u) => {
  const s = need(c, p.id); if (s.owner === u.u) fail('you own this server. delete it or give it to someone first');
  s.members = s.members.filter(m => m !== u.u); if (has(s.memberRoles, u.u)) delete s.memberRoles[u.u];
  saveServer(s); leaveVoiceIn(u.u, s); emit(u.u, { ev: 'server_removed', id: s.id }); onLeave(s, u.u, 'left'); pushServer(s); return {};
});
H.server_update = authed((c, p, u) => {
  limit('user:' + u.u + ':srvupd', 60, 60000);
  const s = need(c, p.id, 'manage_server');
  if (p.name !== undefined) { const n = clip(p.name, 40).trim(); if (n && n !== s.name) { audit(s, u.u, 'renamed the server to ' + n); s.name = n; } }
  if (p.desc !== undefined) s.desc = clip(p.desc, 200);
  if (p.rules !== undefined) s.rules = clip(p.rules, 1500);
  if (p.color !== undefined) s.color = hex(p.color, s.color);
  if (p.theme !== undefined) { setTheme(s, p.theme); if (s.theme) s.color = s.theme[0]; }
  if (p.pattern !== undefined) { if (!PATTERNS.includes(p.pattern)) fail('bad pattern'); s.pattern = p.pattern; }
  if (p.randomLook) { const t = pick(THEMES); s.theme = [...t]; s.color = t[0]; s.pattern = pick(PATTERNS.slice(0, 6)); dropAsset(s.banner); s.banner = null; }
  if (p.icon !== undefined) { if (p.icon === null || (typeof p.icon === 'string' && p.icon.length <= MAX_AVATAR)) s.icon = p.icon; else fail('that picture is too big'); }
  if (p.banner !== undefined) setBanner(s, p.banner);
  if (p.anim !== undefined) s.anim = !!p.anim;
  if (p.verification !== undefined) { if (!['none', 'low', 'medium', 'high'].includes(p.verification)) fail('bad level'); s.verification = p.verification; audit(s, u.u, 'set verification to ' + p.verification); }
  if (p.nsfw !== undefined) { s.nsfw = !!p.nsfw; if (s.nsfw) s.isPublic = false; audit(s, u.u, s.nsfw ? 'marked the server NSFW' : 'unmarked NSFW'); }
  if (p.welcome !== undefined) {
    if (p.welcome === null || typeof p.welcome !== 'object') s.welcome = null;
    else s.welcome = { on: !!p.welcome.on, title: clip(p.welcome.title, 60).trim(), text: clip(p.welcome.text, 500).trim() };
  }
  if (p.filter !== undefined) {
    if (!Array.isArray(p.filter)) fail('bad word list');
    s.filter = [...new Set(p.filter.map(w => clip(w, 30).trim().toLowerCase()).filter(Boolean))].slice(0, 60);
    audit(s, u.u, 'changed the blocked words');
  }
  if (p.everyone !== undefined) {
    if (!can(s, u.u, 'manage_roles')) fail('you don\'t have permission to do that');
    if (!Array.isArray(p.everyone)) fail('bad permissions');
    s.everyone = p.everyone.filter(x => PERMS.includes(x) && x !== 'administrator'); audit(s, u.u, 'changed @everyone permissions');
  }
  if (p.isPublic !== undefined) {
    if (p.isPublic) { const probs = publicProblems(s); if (probs.length) fail('this server can\'t be public yet: it ' + probs.join(', ')); }
    s.isPublic = !!p.isPublic; audit(s, u.u, s.isPublic ? 'made the server public' : 'made the server private');
  }
  if (p.newInvite) { if (!can(s, u.u, 'create_invite')) fail('you don\'t have permission to do that'); s.invite = newInvite(); audit(s, u.u, 'made a new invite code'); }
  // a server that no longer meets the rules leaves explore by itself
  if (s.isPublic && publicProblems(s).filter(x => !/members/.test(x)).length) s.isPublic = false;
  saveServer(s); pushServer(s); return { server: serverPub(s, c.user) };
});
// Extra invite links: a custom name (needs manage server), how long it lasts and how many people can use it.
H.invite_create = authed((c, p, u) => {
  limit('user:' + u.u + ':invite', 20, 600000);
  const s = need(c, p.id, 'create_invite');
  if (liveInvites(s).length >= 25) fail('a server can have 25 extra invites');
  let code = '';
  if (p.code) {
    if (!can(s, u.u, 'manage_server')) fail('you need manage server to pick a custom invite');
    code = str(p.code, 40).trim().toLowerCase();
    if (!INVITE_RE.test(code)) fail('custom invites are 3 to 24 letters, numbers or dashes');
    if (RESERVED.has(code) || inviteTaken(code)) fail('that invite name is taken');
  } else code = newInvite();
  const hours = Math.max(0, Math.min(24 * 30, Math.floor(Number(p.hours) || 0)));
  const max = Math.max(0, Math.min(1000, Math.floor(Number(p.max) || 0)));
  const inv = { code, by: u.u, uses: 0, max, expires: hours ? now() + hours * 3600000 : 0, created: now() };
  s.invites.push(inv); audit(s, u.u, 'made invite ' + code); saveServer(s); pushServer(s); return { invite: inv };
});
H.invite_delete = authed((c, p, u) => {
  const s = need(c, p.id, 'create_invite'); const code = str(p.code, 40);
  const inv = liveInvites(s).find(i => i.code === code); if (!inv) return {};
  if (inv.by !== u.u && !can(s, u.u, 'manage_server')) fail('you can only remove your own invites');
  s.invites = s.invites.filter(i => i !== inv); audit(s, u.u, 'removed invite ' + code); saveServer(s); pushServer(s); return {};
});
H.server_transfer = authed((c, p, u) => {
  const s = ownServer(c, p.id); const to = str(p.u, 40);
  if (!s.members.includes(to) || to === u.u) fail('pick someone in the server');
  if (!checkSecret(str(p.key, 200), u.keySalt, u.keyHash)) fail('your key doesn\'t match');
  s.owner = to; audit(s, u.u, 'gave the server to @' + to); saveServer(s); pushServer(s); return {};
});
H.server_delete = authed((c, p) => { deleteServer(ownServer(c, p.id)); return {}; });
function canActOn(s, actor, target) {
  if (target === s.owner || target === actor) return false;
  if (actor === s.owner) return true;
  return rank(s, actor) < rank(s, target);
}
H.member_kick = authed((c, p, u) => {
  const s = need(c, p.id, p.ban ? 'ban' : 'kick'); const n = str(p.u, 40);
  if (!users.has(n)) fail('no such user');
  if (!s.members.includes(n) && !p.ban) fail('they\'re not in this server');
  if (!canActOn(s, u.u, n)) fail('you can\'t do that to someone with an equal or higher role');
  s.members = s.members.filter(m => m !== n); if (has(s.memberRoles, n)) delete s.memberRoles[n];
  if (p.ban && !isBot(n)) s.banned = [...new Set([...(s.banned || []), n])].slice(-1000);
  if (s.bots && has(s.bots, n)) delete s.bots[n];
  audit(s, u.u, (p.ban ? 'banned @' : 'kicked @') + n + (p.reason ? ': ' + clip(p.reason, 80) : ''));
  saveServer(s); leaveVoiceIn(n, s); emit(n, { ev: 'server_removed', id: s.id }); if (!isBot(n)) onLeave(s, n, p.ban ? 'ban' : 'kick'); pushServer(s); return {};
});
H.member_unban = authed((c, p, u) => {
  const s = need(c, p.id, 'ban'); const n = str(p.u, 40);
  s.banned = (s.banned || []).filter(x => x !== n); audit(s, u.u, 'unbanned @' + n); saveServer(s); pushServer(s); return {};
});
H.member_timeout = authed((c, p, u) => {
  const s = need(c, p.id, 'timeout'); const n = str(p.u, 40);
  if (!s.members.includes(n)) fail('they\'re not in this server');
  if (!canActOn(s, u.u, n)) fail('you can\'t do that to someone with an equal or higher role');
  const mins = Math.max(0, Math.min(60 * 24 * 7, Math.floor(Number(p.minutes) || 0)));
  s.timeouts = s.timeouts || {};
  for (const [k, v] of Object.entries(s.timeouts)) if (v < now()) delete s.timeouts[k];
  if (mins === 0) delete s.timeouts[n]; else s.timeouts[n] = now() + mins * 60000;
  audit(s, u.u, mins ? 'timed out @' + n + ' for ' + mins + ' minutes' : 'ended the timeout for @' + n);
  if (mins) leaveVoiceIn(n, s);
  saveServer(s); pushServer(s); return {};
});
H.member_roles = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_roles'); const n = str(p.u, 40);
  if (!s.members.includes(n)) fail('they\'re not in this server');
  if (!Array.isArray(p.roles)) fail('bad roles');
  const list = s.roles || [];
  const wanted = [...new Set(p.roles.map(x => str(x, 20)))].filter(id => list.some(r => r.id === id));
  const before = rolesOf(s, n);
  if (u.u !== s.owner) {
    if (n !== u.u && !canActOn(s, u.u, n)) fail('you can\'t change roles for someone with an equal or higher role');
    // you can only give or take roles that sit below your own
    const myRank = rank(s, u.u); const pos = id => list.findIndex(r => r.id === id) + 1;
    for (const id of new Set([...wanted, ...before])) if (wanted.includes(id) !== before.includes(id) && pos(id) <= myRank) fail('you can only give or take roles below your own');
  }
  s.memberRoles = s.memberRoles || {};
  if (wanted.length) s.memberRoles[n] = wanted; else delete s.memberRoles[n];
  audit(s, u.u, 'changed roles for @' + n); saveServer(s); pushServer(s); return {};
});
function cleanRole(p, old) {
  const perms = Array.isArray(p.perms) ? [...new Set(p.perms.filter(x => PERMS.includes(x)))] : (old ? old.perms : []);
  return { id: old ? old.id : rid(), name: clip(p.name !== undefined ? p.name : old?.name, 30).trim() || 'new role',
    color: hex(p.color, old ? old.color : '#9CA3AF'), perms, hoist: p.hoist !== undefined ? !!p.hoist : !!old?.hoist };
}
H.role_save = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_roles'); s.roles = s.roles || [];
  const myRank = rank(s, u.u); const myPerms = permsOf(s, u.u);
  const i = p.rid ? s.roles.findIndex(r => r.id === p.rid) : -1;
  if (p.rid && i < 0) fail('that role is gone');
  if (i >= 0 && u.u !== s.owner && i + 1 <= myRank) fail('you can only edit roles below your own');
  const r = cleanRole(p, i >= 0 ? s.roles[i] : null);
  if (u.u !== s.owner) for (const x of r.perms) if (!myPerms.has(x)) fail('you can\'t give a permission you don\'t have');
  if (i >= 0) s.roles[i] = r; else { if (s.roles.length >= 30) fail('a server can have 30 roles'); s.roles.push(r); }
  audit(s, u.u, (i >= 0 ? 'edited role ' : 'made role ') + r.name); saveServer(s); pushServer(s); return { role: r };
});
H.role_move = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_roles'); const list = s.roles || [];
  const i = list.findIndex(r => r.id === p.rid); if (i < 0) fail('that role is gone');
  const j = i + (p.dir === 'up' ? -1 : 1); if (j < 0 || j >= list.length) return {};
  if (u.u !== s.owner && Math.min(i, j) + 1 <= rank(s, u.u)) fail('you can only move roles below your own');
  [list[i], list[j]] = [list[j], list[i]]; saveServer(s); pushServer(s); return {};
});
H.role_delete = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_roles'); const list = s.roles || [];
  const i = list.findIndex(r => r.id === p.rid); if (i < 0) return {};
  if (u.u !== s.owner && i + 1 <= rank(s, u.u)) fail('you can only delete roles below your own');
  const [r] = list.splice(i, 1);
  for (const k of Object.keys(s.memberRoles || {})) { s.memberRoles[k] = s.memberRoles[k].filter(x => x !== r.id); if (!s.memberRoles[k].length) delete s.memberRoles[k]; }
  audit(s, u.u, 'deleted role ' + r.name); saveServer(s); pushServer(s); return {};
});
H.emoji_add = authed((c, p, u) => {
  limit('user:' + u.u + ':emoji', 30, 600000);
  const sticker = !!p.sticker;
  const s = need(c, p.id, 'manage_emojis'); const list = sticker ? (s.stickers = s.stickers || []) : (s.emojis = s.emojis || []);
  const name = str(p.name, 30).toLowerCase().replace(/[^a-z0-9_]/g, '_');
  if (!EMOJI_RE.test(name)) fail('names are 2 to 24 letters, numbers or _');
  if (list.some(e => e.name === name)) fail('that name is already used');
  if (list.length >= (sticker ? 20 : 50)) fail(sticker ? 'a server can have 20 stickers' : 'a server can have 50 emojis');
  if (typeof p.img !== 'string' || p.img.length < 10 || p.img.length > (sticker ? MAX_STICKER : MAX_EMOJI)) fail('that picture is too big');
  const id = putAsset(p.img); list.push({ id, name, by: u.u });
  audit(s, u.u, (sticker ? 'added sticker ' : 'added emoji ') + name); saveServer(s); pushServer(s); return { id };
});
H.emoji_remove = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_emojis'); const id = str(p.eid, 20);
  for (const k of ['emojis', 'stickers']) { const list = s[k] || []; const i = list.findIndex(e => e.id === id); if (i >= 0) { const [e] = list.splice(i, 1); dropAsset(e.id); audit(s, u.u, 'removed ' + e.name); } }
  saveServer(s); pushServer(s); return {};
});
H.emoji_rename = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_emojis'); const id = str(p.eid, 20);
  const name = str(p.name, 30).toLowerCase().replace(/[^a-z0-9_]/g, '_'); if (!EMOJI_RE.test(name)) fail('names are 2 to 24 letters, numbers or _');
  for (const k of ['emojis', 'stickers']) for (const e of s[k] || []) if (e.id === id) e.name = name;
  saveServer(s); pushServer(s); return {};
});
H.channel_create = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_channels'); if (s.channels.length >= 50) fail('too many channels');
  const name = clip(p.name, 30).trim().toLowerCase().replace(/\s+/g, '-'); if (!name) fail('give the channel a name');
  s.channels.push({ id: rid(), name, kind: p.kind === 'voice' ? 'voice' : 'text' }); audit(s, u.u, 'made channel ' + name);
  saveServer(s); pushServer(s); return { server: serverPub(s, c.user) };
});
H.channel_update = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_channels'); const ch = s.channels.find(x => x.id === p.cid); if (!ch) fail('no such channel');
  if (p.name) ch.name = clip(p.name, 30).trim().toLowerCase().replace(/\s+/g, '-') || ch.name;
  if (p.topic !== undefined) ch.topic = clip(p.topic, 120);
  if (p.slow !== undefined) ch.slow = Math.max(0, Math.min(21600, Math.floor(Number(p.slow) || 0)));
  if (p.nsfw !== undefined) { ch.nsfw = !!p.nsfw; if (ch.nsfw) s.isPublic = false; }
  if (p.readonly !== undefined) ch.readonly = !!p.readonly;
  if (p.move === 'up' || p.move === 'down') { const i = s.channels.indexOf(ch), j = i + (p.move === 'up' ? -1 : 1); if (j >= 0 && j < s.channels.length) [s.channels[i], s.channels[j]] = [s.channels[j], s.channels[i]]; }
  audit(s, u.u, 'edited channel ' + ch.name); saveServer(s); pushServer(s); return {};
});
H.channel_delete = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_channels'); if (s.channels.length <= 1) fail('a server needs at least one channel');
  const ch = s.channels.find(x => x.id === p.cid); if (!ch) return {};
  s.channels = s.channels.filter(x => x.id !== ch.id); dropConv('ch:' + ch.id);
  for (const m of voice.get(ch.id) || []) leaveVoice(m); voice.delete(ch.id);
  audit(s, u.u, 'deleted channel ' + ch.name); saveServer(s); pushServer(s); return {};
});
H.explore = authed((c) => ({ rules: PUBLIC_RULES, servers: [...servers.values()].filter(s => s.isPublic && publicProblems(s).length === 0).sort((a, b) => b.members.length - a.members.length).slice(0, 50)
  .map(s => ({ id: s.id, name: s.name, desc: s.desc || '', color: s.color, icon: s.icon || null, banner: s.banner || null, theme: s.theme || null, pattern: s.pattern || 'stripes', count: humans(s).length, joined: s.members.includes(c.user) })) }));
H.ch_send = authed((c, p, u) => {
  msgLimit(u);
  const cid = str(p.cid, 20); const s = serverOfChannel(cid); if (!s || !s.members.includes(u.u)) fail('you\'re not in that server');
  const ch = s.channels.find(x => x.id === cid); if (ch.kind !== 'text') fail('that\'s a voice channel');
  const to = timedOut(s, u.u); if (to) fail('you\'re timed out in this server for ' + Math.ceil((to - now()) / 60000) + ' more minutes');
  if (!can(s, u.u, 'send_messages')) fail('you can\'t send messages here');
  if (ch.readonly && !can(s, u.u, 'manage_channels')) fail('only moderators can post in this channel');
  const age = now() - (u.created || 0), level = s.verification || 'none';
  if (s.owner !== u.u) {
    if (level === 'low' && age < 10 * 60000) fail('your account needs to be 10 minutes old to talk here');
    if (level === 'medium' && age < DAY) fail('your account needs to be a day old to talk here');
    if (level === 'high' && age < 7 * DAY) fail('your account needs to be a week old to talk here');
  }
  if (ch.slow && !can(s, u.u, 'manage_messages')) {
    const k = ch.id + '|' + u.u, last = slow.get(k) || 0, wait = ch.slow * 1000 - (now() - last);
    if (wait > 0) fail('slow mode is on, wait ' + Math.ceil(wait / 1000) + 's');
    slow.set(k, now()); if (slow.size > 20000) slow.clear();
  }
  const text = clip(p.text, MAX_TEXT).trim();
  if (text.startsWith('/') && !p.img && !p.att && !p.sticker && !p.poll && runCommand(u, 'ch:' + ch.id, s, ch, text)) return { cmd: true };
  automod(s, ch, u, text);
  const m = addMessage('ch:' + ch.id, makeMsg(u.u, p, s, 'ch:' + ch.id));
  emitMany(s.members, { ev: 'ch_msg', sid: s.id, cid: ch.id, msg: m });
  afterChannelMessage(s, ch, u, m);
  return { msg: m };
});
H.ch_history = authed((c, p) => {
  const cid = str(p.cid, 20); const s = serverOfChannel(cid); if (!s || !s.members.includes(c.user)) fail('you\'re not in that server');
  return page(convs.get('ch:' + cid) || [], str(p.before, 20));
});

// ---------- bots and apps ----------
// Bots are accounts that run inside turnip. Four are official: turnip (the helper), turns (server tools),
// sprout (levels) and radish (fun). Anyone can build their own with commands, keyword replies and a manual.
// A bot does nothing for you until you authorize it, and nothing in a server until someone with
// manage server adds it and picks what it may do.
const BOT_PERMS = ['send_messages', 'read_messages', 'manage_messages', 'manage_roles', 'manage_channels'];
const SAFE_ROLE = new Set(DEFAULT_PERMS);     // roles a bot may hand out: no moderator powers
const CMD_RE = /^[a-z0-9_-]{1,32}$/;
const BOT_RULES = { descLen: 20, commands: 2, ageHours: 24 };
const MY_BOTS = 5;
const bots = new Map();      // bot username -> bot record
const OFFICIAL = {};         // kind -> username
const xpLast = new Map();    // `${sid}|${user}` -> last time they earned xp
const spamSeen = new Map();  // `${sid}|${user}` -> recent messages, for turns' spam filter
const trigLast = new Map();  // `${bot}|${conv}` -> last keyword reply

const isBot = n => n === BOT || !!users.get(n)?.bot;
const botOf = n => bots.get(n) || null;
const kindOf = n => botOf(n)?.kind || (n === BOT ? 'helper' : null);
const humans = s => s.members.filter(m => !isBot(m));
const granted = (s, b) => (s.bots && has(s.bots, b)) ? s.bots[b].perms : [];
const botCan = (s, b, perm) => granted(s, b).includes(perm);
const botIn = (s, kind) => { const n = OFFICIAL[kind]; return n && s.bots && has(s.bots, n) ? n : null; };
const cfgOf = (s, n) => (s.bots && has(s.bots, n)) ? (s.bots[n].cfg = s.bots[n].cfg || {}) : {};
function saveBot(b) { store.save('bot:' + b.u, () => bots.get(b.u)); }

// What each official bot can do. args is the hint shown in the app; perm is what the person using it needs.
const OFFICIAL_DEFS = {
  helper: { name: 'turnip', color: '#8B5CF6', desc: 'the official turnip helper. tips, help with every command, and manuals for your bots.', perms: [],
    commands: [
      { name: 'help', desc: 'list every command you can use here' },
      { name: 'manual-setup', desc: 'get a bot\'s manual back as a PDF', args: '[@bot]' },
      { name: 'tip', desc: 'a random turnip tip' },
      { name: 'about', desc: 'what turnip is' },
    ] },
  turns: { name: 'turns', color: '#F2C400', desc: 'everything for running a server, free: reaction roles, welcome and goodbye messages, auto roles, auto-mod, logs and your own commands.', perms: BOT_PERMS.slice(),
    commands: [
      { name: 'purge', desc: 'delete the last messages in this channel', args: '<1-50>', perm: 'manage_messages' },
      { name: 'slowmode', desc: 'set slow mode for this channel', args: '<seconds>', perm: 'manage_channels' },
      { name: 'lock', desc: 'only moderators can post here', perm: 'manage_channels' },
      { name: 'unlock', desc: 'everyone can post here again', perm: 'manage_channels' },
      { name: 'say', desc: 'turns posts your message', args: '<text>', perm: 'manage_messages' },
      { name: 'welcome-test', desc: 'see your welcome message', perm: 'manage_server' },
      { name: 'turns', desc: 'what turns is set to do in this server' },
    ] },
  sprout: { name: 'sprout', color: '#22C55E', desc: 'levels for your server. people earn xp by chatting, level up, and can unlock roles.', perms: ['send_messages', 'read_messages', 'manage_roles'],
    commands: [
      { name: 'rank', desc: 'your level and xp, or someone else\'s', args: '[@user]' },
      { name: 'leaderboard', desc: 'the top 10 in this server' },
      { name: 'levels', desc: 'which roles you unlock at which level' },
      { name: 'xp-reset', desc: 'set someone\'s xp back to 0', args: '<@user>', perm: 'manage_server' },
    ] },
  radish: { name: 'radish', color: '#EC4899', desc: 'quick games and fun: dice, coin flips, the magic 8 ball, rock paper scissors and more.', perms: ['send_messages'],
    commands: [
      { name: 'roll', desc: 'roll dice, like 20 or 2d6', args: '[dice]' },
      { name: 'flip', desc: 'flip a coin' },
      { name: '8ball', desc: 'ask the magic 8 ball', args: '<question>' },
      { name: 'choose', desc: 'pick one for you', args: '<a, b, c>' },
      { name: 'rps', desc: 'rock paper scissors', args: '<rock|paper|scissors>' },
      { name: 'rate', desc: 'rate anything out of 10', args: '<thing>' },
      { name: 'ship', desc: 'how well two things go together', args: '<a> and <b>' },
      { name: 'number', desc: 'a random number', args: '[min] [max]' },
    ] },
};
const MANUALS = {
  helper: { intro: 'turnip is the friendly helper that lives in the app. it\'s your first friend, it answers in your DMs, and it keeps the manuals for every bot.',
    sections: [
      ['getting started', 'turnip is already authorized on every new account, so you can DM it right away. say hi, ask for help, or type / to see commands.'],
      ['manuals', 'every bot comes with a PDF manual like this one. when you authorize a bot, or add one to a server, its manual arrives in your DMs. tap download to save it.\n\nif you lost a manual or deleted it, type /manual-setup in any chat. if there\'s only one bot, that\'s all you need. if you have more than one, name the bot, like /manual-setup @turns.'],
      ['authorized apps', 'bots can only talk to you after you authorize them. see and remove them in settings > authorized apps.'],
    ] },
  turns: { intro: 'turns runs your server for you. it\'s free, and everything is set up from server settings > bots > turns.',
    sections: [
      ['adding turns', 'open discover > bots, pick turns, and tap add to a server. you need manage server there. turns asks to send messages, read messages, manage messages, manage roles and manage channels. you can untick any of them, but the features that need it will stop working.'],
      ['welcome and goodbye messages', 'turn them on in the turns settings, pick a channel and write the message. you can use {user} for their name, {mention} for an @mention, {server} for the server name and {members} for how many people are in it. /welcome-test shows how it looks.'],
      ['auto roles', 'pick roles that everyone gets when they join. turns needs manage roles. it only hands out roles without moderator powers, so nobody gets kick, ban or admin by accident.'],
      ['reaction roles', 'in the turns settings tap new reaction role message. pick a channel, write the message, and pair emojis with roles. turns posts it and adds the reactions. people react to get a role and take the reaction back to lose it.'],
      ['auto-mod', 'turns can stop links, invites, messages in ALL CAPS, messages with too many @mentions, and the same message sent over and over. moderators are never stopped. blocked messages show the person why.'],
      ['logs', 'pick a log channel and turns writes down joins, leaves, kicks, bans, deleted messages and auto-mod blocks there.'],
      ['your own commands', 'make up to 30 commands of your own, like /rules or /socials, each with the reply turns should give. the same {user} style words work here, plus {args} for whatever was typed after the command.'],
    ] },
  sprout: { intro: 'sprout gives your server levels. people earn xp for chatting and level up over time.',
    sections: [
      ['earning xp', 'each message earns 15 to 25 xp, at most once a minute, so spamming doesn\'t help. you can turn xp off in some channels from the sprout settings.'],
      ['levels', 'level 1 takes 100 xp, and each level after takes a little more. /rank shows your level and how close you are to the next one. /leaderboard shows the top 10.'],
      ['level up messages', 'sprout says when someone levels up, in the same channel, in a channel you pick, or not at all. write your own message with {user}, {mention} and {level}.'],
      ['role rewards', 'give a role at a level, like regulars at level 5. sprout needs manage roles, and it only gives roles without moderator powers.'],
    ] },
  radish: { intro: 'radish is for fun. it only needs to send messages, so it\'s safe to add anywhere.',
    sections: [
      ['dice and numbers', '/roll on its own rolls a 6 sided die. /roll 20 rolls a 20 sided one, and /roll 2d6 rolls two 6 sided dice and adds them up. /number gives a random number, from 1 to 100 or between two numbers you pick.'],
      ['choices', '/flip flips a coin. /choose pizza, tacos, sushi picks one for you. /8ball answers yes or no questions, mysteriously.'],
      ['games', '/rps rock plays rock paper scissors against radish. /rate pineapple pizza gives it a score out of 10, and /ship cats and dogs says how well two things go together. the same question always gets the same answer.'],
    ] },
};
const TIPS = BOT_LINES.slice(1).concat(['type / in any chat to see the commands you can use there.', 'bots can do more in servers. find them in explore > bots.']);

function ensureBots() {
  const make = (kind, want) => {
    let n = want; const ex = users.get(n);
    if (ex && !ex.bot && n !== BOT) n = want + '.bot';
    const d = OFFICIAL_DEFS[kind];
    if (!users.has(n)) { users.set(n, { u: n, name: d.name, bio: d.desc, color: d.color, created: now(), rel: {}, status: 'online', bot: true }); saveUser(users.get(n)); }
    const u = users.get(n); if (n !== BOT) u.bot = true;
    const old = bots.get(n) || {};
    bots.set(n, { ...old, u: n, kind, official: true, owner: OWNER, desc: d.desc, perms: d.perms, commands: d.commands, listed: kind !== 'helper',
      manual: { intro: MANUALS[kind].intro, sections: MANUALS[kind].sections.map(([title, text]) => ({ title, text })) }, created: old.created || now() });
    OFFICIAL[kind] = n;
  };
  make('helper', BOT); make('turns', 'turns'); make('sprout', 'sprout'); make('radish', 'radish');
}
function botProblems(b) {
  if (b.official) return [];
  const out = []; const u = users.get(b.u);
  if ((b.desc || '').trim().length < BOT_RULES.descLen) out.push('needs a description of at least ' + BOT_RULES.descLen + ' letters');
  if ((b.commands || []).length < BOT_RULES.commands) out.push('needs at least ' + BOT_RULES.commands + ' commands');
  if (!u || !u.avatar) out.push('needs a picture');
  if (!(b.manual && (b.manual.sections || []).length)) out.push('needs a manual with at least one section');
  if (now() - (b.created || now()) < BOT_RULES.ageHours * 3600000) out.push('must be at least a day old');
  if (b.unlisted) out.push('was taken off discover by turnip');
  const o = users.get(b.owner); if (!o || o.suspended) out.push('owner account isn\'t in good standing');
  return out;
}
function serverCount(n) { let k = 0; for (const s of servers.values()) if (s.bots && has(s.bots, n)) k++; return k; }
function botPub(n, viewer) {
  const b = botOf(n); const u = users.get(n); if (!b || !u) return null;
  const mine = b.owner === viewer && !b.official;
  return { u: n, name: u.name, desc: b.desc || '', color: u.color || '#9CA3AF', avatar: u.avatar || null, official: !!b.official, kind: b.kind,
    owner: b.official ? 'turnip' : b.owner, perms: b.perms || [], commands: (b.commands || []).map(c => ({ name: c.name, desc: c.desc || '', args: c.args || '' })),
    listed: !!b.listed && botProblems(b).length === 0, servers: serverCount(n), created: b.created || 0,
    authorized: (users.get(viewer)?.apps || []).includes(n), mine,
    full: mine ? { commands: b.commands || [], triggers: b.triggers || [], welcome: b.welcome || null, manual: b.manual || null, problems: botProblems(b), listedWanted: !!b.listed } : undefined };
}
function fill(tpl, ctx) {
  return clip(String(tpl || '').replace(/\{random:([^}]{1,300})\}/g, (_, list) => pick(list.split('|')))
    .replace(/\{(user|mention|username|server|channel|members|args|level|date)\}/g, (_, k) => {
      if (k === 'user') return ctx.user ? (users.get(ctx.user)?.name || ctx.user) : '';
      if (k === 'mention' || k === 'username') return ctx.user ? (k === 'mention' ? '@' : '') + ctx.user : '';
      if (k === 'server') return ctx.s ? ctx.s.name : '';
      if (k === 'channel') return ctx.ch ? '#' + ctx.ch.name : '';
      if (k === 'members') return ctx.s ? String(humans(ctx.s).length) : '';
      if (k === 'level') return String(ctx.level || '');
      if (k === 'date') return new Date().toISOString().slice(0, 10);
      return ctx.args || '';
    }), MAX_TEXT) || '...';
}
// A bot posts in a channel or a DM. eph: only `to` sees it, and it isn't kept.
function botPost(bot, conv, s, text, extra = {}, eph = null) {
  const m = { id: rid(), from: bot, text: clip(text, MAX_TEXT), ts: now(), ...extra };
  if (eph) {
    m.eph = true;
    if (s) emit(eph, { ev: 'ch_msg', sid: s.id, cid: conv.slice(3), msg: m });
    else { const pair = conv.slice(3).split('|'); emit(eph, { ev: 'dm', with: pair[0] === eph ? pair[1] : pair[0], msg: m }); }
    return m;
  }
  addMessage(conv, m);
  if (s) emitMany(s.members, { ev: 'ch_msg', sid: s.id, cid: conv.slice(3), msg: m });
  else { const [a, b] = conv.slice(3).split('|'); emit(a, { ev: 'dm', with: b, msg: m }); emit(b, { ev: 'dm', with: a, msg: m }); }
  return m;
}
function firstText(s) { return s.channels.find(c => c.kind === 'text') || null; }
function chOf(s, cid) { return cid ? s.channels.find(c => c.id === cid && c.kind === 'text') || null : null; }
// Sends someone a bot's manual card in a DM. The phone turns it into a PDF.
function sendManual(to, botName, from, text) {
  const via = from || BOT;
  botPost(via, dmId(to, via), null, text || ('here\'s the manual for ' + (users.get(botName)?.name || botName) + '. tap download to save it as a PDF.'), { manual: [botName] });
}
function giveRole(s, bot, name, roleId, on) {
  const r = (s.roles || []).find(x => x.id === roleId); if (!r || !r.perms.every(x => SAFE_ROLE.has(x))) return false;
  if (!botCan(s, bot, 'manage_roles') || !s.members.includes(name) || isBot(name)) return false;
  const cur = rolesOf(s, name); if (on === cur.includes(roleId)) return false;
  s.memberRoles = s.memberRoles || {};
  const next = on ? [...cur, roleId] : cur.filter(x => x !== roleId);
  if (next.length) s.memberRoles[name] = next; else delete s.memberRoles[name];
  return true;
}
function turnsLog(s, text) {
  const t = botIn(s, 'turns'); if (!t || !botCan(s, t, 'send_messages')) return;
  const ch = chOf(s, cfgOf(s, t).log); if (ch) botPost(t, 'ch:' + ch.id, s, text, { sys: true });
}

// ---- what happens around messages ----
const LINK_RE = /(https?:\/\/|www\.)\S+/i;
const INVITE_LINK_RE = /turnip:\/\/invite\/|discord\.gg\//i;
function automod(s, ch, u, text) {
  const t = botIn(s, 'turns'); if (!t || !text) return;
  const am = cfgOf(s, t).automod; if (!am || !botCan(s, t, 'read_messages')) return;
  if (s.owner === u.u || can(s, u.u, 'manage_messages')) return;
  let why = null;
  if (am.invites && INVITE_LINK_RE.test(text)) why = 'invites aren\'t allowed here';
  else if (am.links && LINK_RE.test(text)) why = 'links aren\'t allowed here';
  else if (am.caps && text.replace(/[^A-Za-z]/g, '').length >= 10) { const letters = text.replace(/[^A-Za-z]/g, ''); if (letters.replace(/[^A-Z]/g, '').length / letters.length > 0.7) why = 'please don\'t write in all caps'; }
  if (!why && am.mentions) { const n = (text.match(/@[a-z0-9._]{3,20}/g) || []).length; if (n >= am.mentions) why = 'that\'s too many @mentions in one message'; }
  if (!why && am.spam) {
    const k = s.id + '|' + u.u; const list = (spamSeen.get(k) || []).filter(x => now() - x.t < 30000);
    if (list.filter(x => x.text === text.toLowerCase()).length >= 2) why = 'you sent that a few times already';
    list.push({ t: now(), text: text.toLowerCase() }); spamSeen.set(k, list.slice(-6)); if (spamSeen.size > 20000) spamSeen.clear();
  }
  if (why) { turnsLog(s, 'auto-mod stopped a message from @' + u.u + ' in #' + ch.name + ': ' + why); fail('turns stopped this: ' + why); }
}
function levelOf(xp) { let lv = 0, need = 100; while (xp >= need) { xp -= need; lv++; need = 5 * lv * lv + 50 * lv + 100; } return { lv, into: xp, need }; }
function afterChannelMessage(s, ch, u, m) {
  // sprout: xp and levels
  const sp = botIn(s, 'sprout');
  if (sp && botCan(s, sp, 'read_messages')) {
    const cfg = cfgOf(s, sp); const k = s.id + '|' + u.u;
    if (!(cfg.noxp || []).includes(ch.id) && now() - (xpLast.get(k) || 0) >= 60000) {
      xpLast.set(k, now()); if (xpLast.size > 50000) xpLast.clear();
      s.xp = s.xp || {}; const before = levelOf(s.xp[u.u] || 0).lv;
      s.xp[u.u] = (s.xp[u.u] || 0) + 15 + crypto.randomInt(11);
      const after = levelOf(s.xp[u.u]).lv; let changed = false;
      if (after > before) {
        for (const r of cfg.rewards || []) if (r.level <= after && giveRole(s, sp, u.u, r.role, true)) changed = true;
        const where = cfg.announce === 'off' ? null : cfg.announce && cfg.announce !== 'here' ? chOf(s, cfg.announce) : ch;
        if (where && botCan(s, sp, 'send_messages')) botPost(sp, 'ch:' + where.id, s, fill(cfg.text || 'gg {mention}, you reached level {level}!', { user: u.u, s, ch: where, level: after }));
      }
      saveServer(s); if (changed) pushServer(s);
    }
  }
  // keyword replies from people's own bots
  for (const n of Object.keys(s.bots || {})) {
    const b = botOf(n); if (!b || b.official || !(b.triggers || []).length) continue;
    if (!botCan(s, n, 'read_messages') || !botCan(s, n, 'send_messages')) continue;
    trigger(n, b, 'ch:' + ch.id, s, ch, u, m.text);
  }
}
function trigger(n, b, conv, s, ch, u, text) {
  const low = ' ' + String(text || '').toLowerCase().replace(/[^a-z0-9@#' ]/g, ' ') + ' ';
  const hit = (b.triggers || []).find(t => t.word && low.includes(' ' + t.word + ' '));
  if (!hit) return;
  const k = n + '|' + conv; if (now() - (trigLast.get(k) || 0) < 8000) return;
  trigLast.set(k, now()); if (trigLast.size > 20000) trigLast.clear();
  setTimeout(() => { if (users.has(n)) botPost(n, conv, s, fill(hit.reply, { user: u.u, s, ch })); }, 400);
}
function onJoin(s, name) {
  const t = botIn(s, 'turns');
  if (t) {
    const cfg = cfgOf(s, t); let changed = false;
    for (const r of cfg.autoroles || []) if (giveRole(s, t, name, r, true)) changed = true;
    if (changed) saveServer(s);
    if (cfg.welcome && cfg.welcome.on && botCan(s, t, 'send_messages')) { const ch = chOf(s, cfg.welcome.cid) || firstText(s); if (ch) botPost(t, 'ch:' + ch.id, s, fill(cfg.welcome.text || 'welcome to {server}, {mention}!', { user: name, s, ch })); }
    turnsLog(s, '@' + name + ' joined. there are ' + humans(s).length + ' people here now.');
  }
  for (const n of Object.keys(s.bots || {})) {
    const b = botOf(n); if (!b || b.official || !b.welcome || !b.welcome.on || !botCan(s, n, 'send_messages')) continue;
    const ch = firstText(s); if (ch) botPost(n, 'ch:' + ch.id, s, fill(b.welcome.text, { user: name, s, ch }));
  }
  for (const ch of s.channels) if (ch.kind === 'text') askToShare('ch:' + ch.id, s, name);
}
function onLeave(s, name, how) {
  const t = botIn(s, 'turns'); if (!t) return;
  const cfg = cfgOf(s, t);
  if (how === 'left' && cfg.goodbye && cfg.goodbye.on && botCan(s, t, 'send_messages')) { const ch = chOf(s, cfg.goodbye.cid) || firstText(s); if (ch) botPost(t, 'ch:' + ch.id, s, fill(cfg.goodbye.text || '{user} left {server}.', { user: name, s, ch })); }
  turnsLog(s, '@' + name + (how === 'left' ? ' left.' : how === 'ban' ? ' was banned.' : ' was kicked.'));
}
function onReact(s, id, m, name, e, on) {
  const t = botIn(s, 'turns'); if (!t) return;
  const rr = (cfgOf(s, t).rr || []).find(x => x.mid === m.id); if (!rr) return;
  const pair = rr.pairs.find(x => x.emoji === e); if (!pair) return;
  if (giveRole(s, t, name, pair.role, on)) { saveServer(s); pushServer(s); }
}

// ---- commands ----
function commandsFor(name, conv, s) {
  const out = []; const add = (n, list) => { for (const c of list) out.push({ ...c, bot: n, botName: users.get(n)?.name || n }); };
  add(BOT, OFFICIAL_DEFS.helper.commands);
  if (s) {
    for (const n of Object.keys(s.bots || {})) {
      const b = botOf(n); if (!b || !botCan(s, n, 'send_messages')) continue;
      add(n, b.commands || []);
      if (b.kind === 'turns') add(n, (cfgOf(s, n).commands || []).map(c => ({ name: c.name, desc: 'a command made for this server' })));
    }
  } else if (conv.startsWith('dm:')) {
    const other = conv.slice(3).split('|').find(x => x !== name);
    const b = botOf(other); if (b && other !== BOT && (users.get(name)?.apps || []).includes(other)) add(other, (b.commands || []).filter(c => !['turns', 'sprout'].includes(b.kind)));
  }
  const seen = new Set(); return out.filter(c => !seen.has(c.name) && seen.add(c.name));
}
function runCommand(u, conv, s, ch, text) {
  const mt = /^\/([a-z0-9_-]{1,32})(?:\s+([\s\S]*))?$/i.exec(text.trim()); if (!mt) return false;
  const name = mt[1].toLowerCase(), args = (mt[2] || '').trim();
  const cmd = commandsFor(u.u, conv, s).find(c => c.name === name); if (!cmd) return false;
  const bot = cmd.bot, kind = kindOf(bot);
  const head = { cmd: { u: u.u, name } };
  const say = (t, eph = false, extra = {}) => botPost(bot, conv, s, t, { ...head, ...extra }, eph ? u.u : null);
  if (cmd.perm && s && !can(s, u.u, cmd.perm)) { say('you need the ' + cmd.perm.replace(/_/g, ' ') + ' permission to use /' + name + '.', true); return true; }
  if (kind === 'helper') helperCommand(u, conv, s, name, args, say);
  else if (kind === 'turns') turnsCommand(u, conv, s, ch, bot, name, args, say);
  else if (kind === 'sprout') sproutCommand(u, s, bot, name, args, say);
  else if (kind === 'radish') radishCommand(u, name, args, say);
  else { const c = (botOf(bot).commands || []).find(x => x.name === name); if (c) say(fill(c.reply, { user: u.u, s, ch, args }), !!c.eph); }
  return true;
}
function helperCommand(u, conv, s, name, args, say) {
  if (name === 'help') {
    const list = commandsFor(u.u, conv, s);
    const by = new Map(); for (const c of list) { if (!by.has(c.botName)) by.set(c.botName, []); by.get(c.botName).push('/' + c.name + (c.args ? ' ' + c.args : '') + ': ' + c.desc); }
    say([...by].map(([b, l]) => b + '\n' + l.join('\n')).join('\n\n'), true); return;
  }
  if (name === 'manual-setup') {
    const want = args.toLowerCase().replace(/^@/, '');
    let names;
    if (want) { const hit = [...bots.keys()].find(n => n === want || (users.get(n)?.name || '').toLowerCase() === want); if (!hit) { say('i couldn\'t find a bot called ' + want + '. try /manual-setup @botname.', true); return; } names = [hit]; }
    else {
      const other = !s && conv.startsWith('dm:') ? conv.slice(3).split('|').find(x => x !== u.u) : null;
      // in a bot's own DM it's that bot; in a server it's the bots there; anywhere else it's the bots you've authorized
      const pool = other && bots.has(other) ? [other] : s ? Object.keys(s.bots || {}).filter(n => bots.has(n)) : (u.apps || []).filter(n => n !== BOT && bots.has(n));
      if (pool.length > 1) {
        say((s ? 'this server has ' : 'you have ') + pool.length + ' bots: ' + pool.map(n => '@' + n).join(', ') + '. type /manual-setup @botname to get one manual back, like /manual-setup @' + pool[0] + '.', true);
        return;
      }
      names = pool.length ? pool : [BOT];
    }
    const words = 'here\'s the manual for ' + (users.get(names[0])?.name || names[0]) + ' again. tap download to save it as a PDF.';
    if (!s && conv.startsWith('dm:')) say(words, false, { manual: names });
    else say(words, true, { manual: names });
    return;
  }
  if (name === 'tip') { say(pick(TIPS), true); return; }
  if (name === 'about') { say('turnip ' + VERSION + ': chat, servers, calls and bots, made by @' + OWNER + '. bots run inside turnip and only do what you authorize.', true); }
}
function turnsCommand(u, conv, s, ch, bot, name, args, say) {
  if (!s) { say('turns works in servers. add it from explore > bots.', true); return; }
  const cfg = cfgOf(s, bot);
  const custom = (cfg.commands || []).find(c => c.name === name);
  if (custom && !OFFICIAL_DEFS.turns.commands.some(c => c.name === name)) { say(fill(custom.reply, { user: u.u, s, ch, args })); return; }
  const need = p => { if (!botCan(s, bot, p)) { say('turns wasn\'t given the ' + p.replace(/_/g, ' ') + ' permission here. change it in server settings > bots.', true); return false; } return true; };
  if (name === 'purge') {
    if (!need('manage_messages')) return;
    const n = Math.max(1, Math.min(50, parseInt(args, 10) || 0)); if (!parseInt(args, 10)) { say('tell me how many, like /purge 10.', true); return; }
    const arr = convs.get(conv) || []; const gone = arr.splice(Math.max(0, arr.length - n), n);
    for (const m of gone) { dropImg(m); emitMany(s.members, { ev: 'msg_deleted', conv, id: m.id }); }
    saveConv(conv); audit(s, u.u, 'used /purge in #' + ch.name + ' (' + gone.length + ')'); saveServer(s);
    turnsLog(s, '@' + u.u + ' deleted ' + gone.length + ' messages in #' + ch.name + '.');
    say('deleted ' + gone.length + ' messages.', true); return;
  }
  if (name === 'slowmode') {
    if (!need('manage_channels')) return;
    const sec = Math.max(0, Math.min(21600, parseInt(args, 10) || 0)); ch.slow = sec; audit(s, u.u, 'set slow mode in #' + ch.name + ' with turns'); saveServer(s); pushServer(s);
    say(sec ? 'slow mode is on: one message every ' + sec + ' seconds.' : 'slow mode is off.'); return;
  }
  if (name === 'lock' || name === 'unlock') {
    if (!need('manage_channels')) return;
    ch.readonly = name === 'lock'; audit(s, u.u, name + 'ed #' + ch.name + ' with turns'); saveServer(s); pushServer(s);
    say(ch.readonly ? 'this channel is locked. only moderators can post.' : 'this channel is open again.'); return;
  }
  if (name === 'say') {
    if (!args) { say('tell me what to say, like /say hello everyone.', true); return; }
    let t = args; if (/@(everyone|here)\b/i.test(t) && !can(s, u.u, 'mention_everyone')) t = t.replace(/@(everyone|here)\b/gi, '@\u200b$1');
    if (filtered(s, t)) { say('that has a word this server blocks.', true); return; }
    botPost(bot, conv, s, t); return;
  }
  if (name === 'welcome-test') { const w = cfg.welcome; say(w && w.on ? fill(w.text || 'welcome to {server}, {mention}!', { user: u.u, s, ch }) : 'the welcome message is off. turn it on in server settings > bots > turns.', true); return; }
  if (name === 'turns') {
    const am = cfg.automod || {}; const on = [];
    if (cfg.welcome?.on) on.push('welcome messages'); if (cfg.goodbye?.on) on.push('goodbye messages');
    if ((cfg.autoroles || []).length) on.push((cfg.autoroles || []).length + ' auto roles'); if ((cfg.rr || []).length) on.push((cfg.rr || []).length + ' reaction role messages');
    const mods = ['links', 'invites', 'caps', 'spam'].filter(k => am[k]); if (am.mentions) mods.push(am.mentions + '+ mentions'); if (mods.length) on.push('auto-mod for ' + mods.join(', '));
    if (chOf(s, cfg.log)) on.push('logs in #' + chOf(s, cfg.log).name); if ((cfg.commands || []).length) on.push((cfg.commands || []).length + ' custom commands');
    say(on.length ? 'turns is doing: ' + on.join(', ') + '.' : 'turns isn\'t set up yet. open server settings > bots > turns.', true);
  }
}
function sproutCommand(u, s, bot, name, args, say) {
  if (!s) { say('sprout works in servers. add it from explore > bots.', true); return; }
  const cfg = cfgOf(s, bot); s.xp = s.xp || {};
  const who = (args.match(/@?([a-z0-9._]{3,20})/i) || [])[1]?.toLowerCase();
  if (name === 'rank') {
    const n = who && s.members.includes(who) ? who : u.u; const xp = s.xp[n] || 0; const l = levelOf(xp);
    const order = Object.entries(s.xp).filter(([k]) => s.members.includes(k)).sort((a, b) => b[1] - a[1]); const pos = order.findIndex(([k]) => k === n) + 1;
    say((users.get(n)?.name || n) + ' is level ' + l.lv + ' with ' + xp + ' xp' + (pos ? ' (#' + pos + ' here)' : '') + '. ' + (l.need - l.into) + ' xp to level ' + (l.lv + 1) + '.'); return;
  }
  if (name === 'leaderboard') {
    const top = Object.entries(s.xp).filter(([k]) => s.members.includes(k)).sort((a, b) => b[1] - a[1]).slice(0, 10);
    say(top.length ? 'top in ' + s.name + '\n' + top.map(([k, v], i) => (i + 1) + '. ' + (users.get(k)?.name || k) + ': level ' + levelOf(v).lv + ' (' + v + ' xp)').join('\n') : 'nobody has xp yet. start chatting!'); return;
  }
  if (name === 'levels') {
    const r = (cfg.rewards || []).map(x => 'level ' + x.level + ': ' + ((s.roles || []).find(y => y.id === x.role)?.name || 'a deleted role'));
    say(r.length ? 'role rewards\n' + r.join('\n') : 'there are no role rewards yet.', true); return;
  }
  if (name === 'xp-reset') {
    if (!who || !s.members.includes(who)) { say('tell me who, like /xp-reset @name.', true); return; }
    delete s.xp[who]; audit(s, u.u, 'reset xp for @' + who); saveServer(s); say('xp for ' + who + ' is back to 0.', true);
  }
}
const EIGHT = ['yes.', 'no.', 'definitely.', 'not a chance.', 'ask again later.', 'probably.', 'i wouldn\'t count on it.', 'without a doubt.', 'the turnips say yes.', 'very doubtful.', 'maybe. who knows.', 'signs point to yes.'];
function seeded(text, n) { return parseInt(sha('radish|' + text.toLowerCase().trim()).slice(0, 8), 16) % n; }
function radishCommand(u, name, args, say) {
  if (name === 'roll') {
    const d = /^(\d{1,2})?d(\d{1,4})$/i.exec(args) || (/^\d{1,4}$/.test(args) ? [null, '1', args] : null);
    const count = Math.max(1, Math.min(20, parseInt(d ? d[1] || '1' : '1', 10))), sides = Math.max(2, Math.min(1000, parseInt(d ? d[2] : '6', 10)));
    const rolls = Array.from({ length: count }, () => 1 + crypto.randomInt(sides));
    say('🎲 ' + (count > 1 ? rolls.join(' + ') + ' = ' + rolls.reduce((a, b) => a + b, 0) : 'you rolled ' + rolls[0]) + ' (d' + sides + ')'); return;
  }
  if (name === 'flip') { say('🪙 ' + (crypto.randomInt(2) ? 'heads' : 'tails') + '!'); return; }
  if (name === '8ball') { say(args ? '🎱 ' + pick(EIGHT) : 'ask me a question, like /8ball will it snow?', !args); return; }
  if (name === 'choose') { const o = args.split(/,|\bor\b/).map(x => x.trim()).filter(Boolean); say(o.length >= 2 ? 'i pick ' + pick(o) + '.' : 'give me a few choices, like /choose pizza, tacos, sushi', o.length < 2); return; }
  if (name === 'rps') {
    const all = ['rock', 'paper', 'scissors']; const me = all.indexOf(args.toLowerCase().trim());
    if (me < 0) { say('pick rock, paper or scissors, like /rps rock', true); return; }
    const r = crypto.randomInt(3); const res = r === me ? 'a tie!' : (me - r + 3) % 3 === 1 ? 'you win!' : 'i win!';
    say('you picked ' + all[me] + ', i picked ' + all[r] + '. ' + res); return;
  }
  if (name === 'rate') { say(args ? 'i give ' + args + ' a ' + seeded(args, 11) + '/10.' : 'tell me what to rate, like /rate pineapple pizza', !args); return; }
  if (name === 'ship') {
    const parts = args.split(/\s+and\s+|\s*\+\s*|\s*&\s*|\s*,\s*/).map(x => x.trim()).filter(Boolean);
    if (parts.length < 2) { say('give me two things, like /ship cats and dogs', true); return; }
    const pct = seeded([...parts].sort().join('|'), 101);
    say('💞 ' + parts[0] + ' and ' + parts[1] + ': ' + pct + '%. ' + (pct > 80 ? 'a perfect match!' : pct > 50 ? 'pretty good together.' : pct > 20 ? 'it could work.' : 'yikes.')); return;
  }
  if (name === 'number') {
    const nums = (args.match(/-?\d+/g) || []).map(Number); let lo = 1, hi = 100;
    if (nums.length === 1) hi = nums[0]; else if (nums.length >= 2) { lo = Math.min(nums[0], nums[1]); hi = Math.max(nums[0], nums[1]); }
    if (hi <= lo) hi = lo + 1; lo = Math.max(-1e9, lo); hi = Math.min(1e9, hi);
    say('your number is ' + (lo + crypto.randomInt(hi - lo + 1)) + '.');
  }
}
// A message to a bot in its DM that isn't a command.
function botDm(u, bot, text) {
  if (bot === BOT) { botReply(u.u, text); return; }
  const b = botOf(bot); if (!b) return;
  if (!b.official) {
    const hit = (b.triggers || []).find(t => t.word && (' ' + text.toLowerCase() + ' ').includes(' ' + t.word + ' '));
    setTimeout(() => { if (users.has(bot) && users.has(u.u)) botPost(bot, dmId(u.u, bot), null, hit ? fill(hit.reply, { user: u.u }) : 'type / to see what i can do.'); }, 600);
    return;
  }
  setTimeout(() => { if (users.has(u.u)) botPost(bot, dmId(u.u, bot), null, b.kind === 'radish' ? 'type / to play. try /roll or /8ball.' : 'i work in servers. add me from explore > bots, then set me up in server settings > bots. /manual-setup brings back my manual.'); }, 600);
}

// ---- requests ----
H.bots_discover = authed((c, p, u) => {
  const q = clip(p.q, 40).trim().toLowerCase();
  const list = [...bots.values()].filter(b => b.listed && botProblems(b).length === 0 && users.has(b.u))
    .filter(b => !q || b.u.includes(q) || (users.get(b.u).name || '').toLowerCase().includes(q) || (b.desc || '').toLowerCase().includes(q))
    .sort((a, b) => (b.official - a.official) || (serverCount(b.u) - serverCount(a.u))).slice(0, 60);
  return { bots: list.map(b => botPub(b.u, u.u)), rules: BOT_RULES };
});
H.bot_info = authed((c, p, u) => {
  const n = str(p.u, 40).toLowerCase(); const b = botPub(n, u.u); if (!b) fail('no bot with that name');
  const where = memberServers(u.u).filter(s => can(s, u.u, 'manage_server')).map(s => ({ id: s.id, name: s.name, has: !!(s.bots && has(s.bots, n)), perms: granted(s, n) }));
  return { bot: b, servers: where, manual: botOf(n).manual || null };
});
H.bot_manual = authed((c, p) => {
  const n = str(p.u, 40).toLowerCase(); const b = botOf(n); if (!b) fail('no bot with that name');
  return { u: n, name: users.get(n)?.name || n, official: !!b.official, owner: b.official ? 'turnip' : b.owner, desc: b.desc || '', perms: b.perms || [],
    commands: (b.commands || []).map(x => ({ name: x.name, desc: x.desc || '', args: x.args || '' })), manual: b.manual || { intro: '', sections: [] }, version: VERSION };
});
H.bot_authorize = authed((c, p, u) => {
  limit('user:' + u.u + ':auth', 30, 600000);
  const n = str(p.u, 40).toLowerCase(); const b = botOf(n); if (!b) fail('no bot with that name');
  const o = users.get(b.owner); if (!b.official && b.owner !== u.u && (!o || o.suspended || b.unlisted)) fail('this bot isn\'t available');
  if ((u.apps || []).includes(n)) return { authorized: true };
  u.apps = [...new Set([...(u.apps || []), n])].slice(-100); saveUser(u);
  botPost(n, dmId(u.u, n), null, 'thanks for authorizing me, ' + u.name + '! here\'s my manual. tap download to save it as a PDF. type / to see what i can do.', { manual: [n] });
  return { authorized: true };
});
H.bot_deauthorize = authed((c, p, u) => {
  const n = str(p.u, 40).toLowerCase(); u.apps = (u.apps || []).filter(x => x !== n); saveUser(u); return { authorized: false };
});
H.my_apps = authed((c, p, u) => ({ bots: (u.apps || []).map(n => botPub(n, u.u)).filter(Boolean) }));
function cleanGrant(b, list) { return Array.isArray(list) ? [...new Set(list.filter(x => (b.perms || []).includes(x)))] : (b.perms || []).slice(); }
H.bot_add = authed((c, p, u) => {
  limit('user:' + u.u + ':botadd', 30, 600000);
  const s = need(c, p.id, 'manage_server'); const n = str(p.u, 40).toLowerCase(); const b = botOf(n);
  if (!b || n === BOT) fail('that bot can\'t be added to servers');
  const o = users.get(b.owner); if (!b.official && b.owner !== u.u && (!o || o.suspended || b.unlisted || !b.listed)) fail('this bot isn\'t available');
  if (s.members.includes(n)) fail('it\'s already in this server');
  if (Object.keys(s.bots || {}).length >= 15) fail('a server can have 15 bots');
  s.bots = s.bots || {}; s.bots[n] = { perms: cleanGrant(b, p.perms), by: u.u, ts: now(), cfg: {} };
  s.members.push(n); audit(s, u.u, 'added the bot ' + n); saveServer(s);
  const ch = firstText(s);
  if (ch) addMessage('ch:' + ch.id, { id: rid(), from: n, text: (users.get(n)?.name || n) + ' was added by ' + u.name + '. type / to see what it can do.', ts: now(), sys: true });
  pushServer(s);
  sendManual(u.u, n, BOT, 'you added ' + (users.get(n)?.name || n) + ' to ' + s.name + '. here\'s its manual. tap download to save it as a PDF.');
  return { server: serverPub(s, u.u) };
});
H.bot_remove = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_server'); const n = str(p.u, 40).toLowerCase();
  if (!s.bots || !has(s.bots, n)) return {};
  delete s.bots[n]; s.members = s.members.filter(m => m !== n); if (has(s.memberRoles, n)) delete s.memberRoles[n];
  audit(s, u.u, 'removed the bot ' + n); saveServer(s); pushServer(s); return {};
});
H.bot_perms = authed((c, p, u) => {
  const s = need(c, p.id, 'manage_server'); const n = str(p.u, 40).toLowerCase(); const b = botOf(n);
  if (!b || !s.bots || !has(s.bots, n)) fail('that bot isn\'t in this server');
  s.bots[n].perms = cleanGrant(b, p.perms); audit(s, u.u, 'changed what ' + n + ' can do'); saveServer(s); pushServer(s); return {};
});
function cleanCommands(list, cap, withDesc) {
  if (!Array.isArray(list)) fail('bad commands');
  const out = []; const seen = new Set();
  for (const x of list.slice(0, cap)) {
    if (!x || typeof x !== 'object') continue;
    const name = clip(x.name, 32).trim().toLowerCase().replace(/^\//, '');
    if (!CMD_RE.test(name)) fail('command names are 1 to 32 letters, numbers, - or _');
    if (seen.has(name)) fail('two commands are called /' + name); seen.add(name);
    const reply = clip(x.reply, 1500).trim(); if (!reply) fail('/' + name + ' needs a reply');
    const c = { name, reply }; if (withDesc) { c.desc = clip(x.desc, 80).trim(); c.eph = !!x.eph; }
    out.push(c);
  }
  return out;
}
H.bot_config = authed((c, p, u) => {
  limit('user:' + u.u + ':botcfg', 60, 60000);
  const s = need(c, p.id, 'manage_server'); const n = str(p.u, 40).toLowerCase(); const kind = kindOf(n);
  if (!s.bots || !has(s.bots, n) || !['turns', 'sprout'].includes(kind)) fail('that bot has no settings');
  const cfg = cfgOf(s, n); const v = p.cfg && typeof p.cfg === 'object' ? p.cfg : {};
  const role = id => (s.roles || []).some(r => r.id === id && r.perms.every(x => SAFE_ROLE.has(x)));
  const msg = (o, d) => o === null ? null : (o && typeof o === 'object' ? { on: !!o.on, cid: chOf(s, str(o.cid, 20)) ? str(o.cid, 20) : null, text: clip(o.text, 500).trim() || d } : undefined);
  if (kind === 'turns') {
    if (has(v, 'welcome')) cfg.welcome = msg(v.welcome, 'welcome to {server}, {mention}!');
    if (has(v, 'goodbye')) cfg.goodbye = msg(v.goodbye, '{user} left {server}.');
    if (has(v, 'autoroles')) { if (!Array.isArray(v.autoroles)) fail('bad roles'); cfg.autoroles = [...new Set(v.autoroles.map(x => str(x, 20)))].filter(role).slice(0, 10); }
    if (has(v, 'automod')) { const a = v.automod || {}; cfg.automod = { links: !!a.links, invites: !!a.invites, caps: !!a.caps, spam: !!a.spam, mentions: Math.max(0, Math.min(50, Math.floor(Number(a.mentions) || 0))) }; }
    if (has(v, 'log')) cfg.log = chOf(s, str(v.log, 20)) ? str(v.log, 20) : null;
    if (has(v, 'commands')) { cfg.commands = cleanCommands(v.commands, 30, false); for (const x of cfg.commands) if (OFFICIAL_DEFS.turns.commands.some(y => y.name === x.name) || OFFICIAL_DEFS.helper.commands.some(y => y.name === x.name)) fail('/' + x.name + ' is already a turns or turnip command'); }
    if (has(v, 'rrRemove')) cfg.rr = (cfg.rr || []).filter(x => x.mid !== str(v.rrRemove, 20));
  } else {
    if (has(v, 'announce')) { const a = str(v.announce, 20); cfg.announce = a === 'off' || a === 'here' ? a : chOf(s, a) ? a : 'here'; }
    if (has(v, 'text')) cfg.text = clip(v.text, 300).trim() || null;
    if (has(v, 'noxp')) { if (!Array.isArray(v.noxp)) fail('bad channels'); cfg.noxp = v.noxp.map(x => str(x, 20)).filter(x => chOf(s, x)).slice(0, 50); }
    if (has(v, 'rewards')) {
      if (!Array.isArray(v.rewards)) fail('bad rewards');
      cfg.rewards = v.rewards.map(x => ({ level: Math.max(1, Math.min(200, Math.floor(Number(x && x.level) || 0))), role: str(x && x.role, 20) })).filter(x => role(x.role)).slice(0, 25).sort((a, b) => a.level - b.level);
    }
  }
  audit(s, u.u, 'changed ' + n + ' settings'); saveServer(s); pushServer(s); return { cfg };
});
H.bot_rr_post = authed((c, p, u) => {
  limit('user:' + u.u + ':rr', 10, 600000);
  const s = need(c, p.id, 'manage_server'); const t = botIn(s, 'turns'); if (!t) fail('add turns to this server first');
  if (!botCan(s, t, 'send_messages') || !botCan(s, t, 'manage_roles')) fail('turns needs send messages and manage roles for this');
  const ch = chOf(s, str(p.cid, 20)); if (!ch) fail('pick a text channel');
  const text = clip(p.text, 1000).trim(); if (!text) fail('write the message people will react to');
  if (!Array.isArray(p.pairs) || !p.pairs.length) fail('add at least one emoji and role');
  const pairs = []; for (const x of p.pairs.slice(0, 20)) {
    const e = str(x && x.emoji, 32); goodReaction(e, s);
    const r = (s.roles || []).find(y => y.id === str(x.role, 20)); if (!r) fail('one of those roles is gone');
    if (!r.perms.every(y => SAFE_ROLE.has(y))) fail('turns can\'t give ' + r.name + ' because it has moderator powers');
    if (pairs.some(y => y.emoji === e)) fail('each emoji can only be used once'); pairs.push({ emoji: e, role: r.id });
  }
  const cfg = cfgOf(s, t); if ((cfg.rr || []).length >= 20) fail('turns can keep 20 reaction role messages');
  const lines = pairs.map(x => x.emoji.startsWith('c:') ? ':' + ((s.emojis || []).find(e => e.id === x.emoji.slice(2))?.name || 'emoji') + ':' : x.emoji).map((e, i) => e + '  ' + (s.roles.find(r => r.id === pairs[i].role)?.name || ''));
  const m = { id: rid(), from: t, text: text + '\n\n' + lines.join('\n'), ts: now(), reacts: Object.fromEntries(pairs.map(x => [x.emoji, [t]])) };
  addMessage('ch:' + ch.id, m); emitMany(s.members, { ev: 'ch_msg', sid: s.id, cid: ch.id, msg: m });
  cfg.rr = [...(cfg.rr || []), { mid: m.id, cid: ch.id, pairs }]; audit(s, u.u, 'posted a reaction role message in #' + ch.name); saveServer(s); pushServer(s);
  return { mid: m.id };
});
H.bot_commands = authed((c, p, u) => {
  const conv = str(p.conv, 80); const { s } = findConvFor(c, conv);
  return { commands: commandsFor(u.u, conv, s).map(x => ({ name: x.name, desc: x.desc || '', args: x.args || '', bot: x.bot, botName: x.botName })) };
});
// people's own bots
H.my_bots = authed((c, p, u) => ({ bots: [...bots.values()].filter(b => !b.official && b.owner === u.u).map(b => botPub(b.u, u.u)), rules: BOT_RULES, max: MY_BOTS }));
H.bot_create = authed((c, p, u) => {
  limit('user:' + u.u + ':mkbot', 10, 3600000, 'you made a lot of bots, wait a bit');
  if ([...bots.values()].filter(b => b.owner === u.u && !b.official).length >= MY_BOTS) fail('you can make up to ' + MY_BOTS + ' bots');
  const n = str(p.username, 40).toLowerCase().replace(/^@/, '');
  if (!USER_RE.test(n)) fail('bot usernames are 3 to 20 characters: a-z, 0-9, dot or underscore');
  if (RESERVED.has(n) || n === OWNER || users.has(n) || /^(turnip|turns|sprout|radish)/.test(n)) fail('that username is taken');
  const name = clip(p.name, 32).trim() || n;
  users.set(n, { u: n, name, bio: '', color: hex(p.color, '#9CA3AF'), avatar: null, created: now(), rel: {}, status: 'online', bot: true }); saveUser(users.get(n));
  const b = { u: n, kind: 'custom', official: false, owner: u.u, desc: '', perms: ['send_messages'], commands: [], triggers: [], welcome: null, manual: { intro: '', sections: [] }, listed: false, created: now() };
  bots.set(n, b); saveBot(b);
  u.apps = [...new Set([...(u.apps || []), n])]; saveUser(u);
  return { bot: botPub(n, u.u) };
});
function myBot(u, n) { const b = botOf(str(n, 40).toLowerCase()); if (!b || b.official || b.owner !== u.u) fail('that\'s not your bot'); return b; }
H.bot_update = authed((c, p, u) => {
  limit('user:' + u.u + ':botupd', 60, 60000);
  const b = myBot(u, p.u); const bu = users.get(b.u);
  if (p.name !== undefined) bu.name = clip(p.name, 32).trim() || b.u;
  if (p.color !== undefined) bu.color = hex(p.color, bu.color);
  if (p.avatar !== undefined) { if (p.avatar === null) bu.avatar = null; else if (typeof p.avatar === 'string' && p.avatar.length <= MAX_AVATAR) bu.avatar = p.avatar; else fail('that picture is too big'); }
  if (p.desc !== undefined) { b.desc = clip(p.desc, 300).trim(); bu.bio = clip(b.desc, 190); }
  if (p.commands !== undefined) b.commands = cleanCommands(p.commands, 25, true);
  if (p.commands !== undefined) for (const x of b.commands) if (OFFICIAL_DEFS.helper.commands.some(y => y.name === x.name)) fail('/' + x.name + ' belongs to turnip, pick another name');
  if (p.triggers !== undefined) {
    if (!Array.isArray(p.triggers)) fail('bad keyword replies');
    b.triggers = p.triggers.slice(0, 25).map(x => ({ word: clip(x && x.word, 30).trim().toLowerCase().replace(/[^a-z0-9@#' ]/g, ''), reply: clip(x && x.reply, 1000).trim() })).filter(x => x.word && x.reply);
  }
  if (p.welcome !== undefined) b.welcome = p.welcome && typeof p.welcome === 'object' ? { on: !!p.welcome.on, text: clip(p.welcome.text, 500).trim() || 'welcome, {mention}!' } : null;
  if (p.manual !== undefined) {
    const m = p.manual && typeof p.manual === 'object' ? p.manual : {};
    b.manual = { intro: clip(m.intro, 1000).trim(), sections: (Array.isArray(m.sections) ? m.sections : []).slice(0, 20).map(x => ({ title: clip(x && x.title, 60).trim(), text: clip(x && x.text, 3000).trim() })).filter(x => x.title && x.text) };
  }
  b.perms = ['send_messages', ...(b.triggers.length ? ['read_messages'] : [])];
  if (p.listed !== undefined) { if (p.listed && botProblems(b).length) fail('your bot can\'t be on discover yet: it ' + botProblems(b).join(', ')); b.listed = !!p.listed; }
  saveUser(bu); saveBot(b); broadcastProfile(b.u);
  for (const s of servers.values()) if (s.bots && has(s.bots, b.u)) { s.bots[b.u].perms = s.bots[b.u].perms.filter(x => b.perms.includes(x)); saveServer(s); }
  return { bot: botPub(b.u, u.u) };
});
function removeBot(n) {
  for (const s of servers.values()) if (s.bots && has(s.bots, n)) { delete s.bots[n]; s.members = s.members.filter(m => m !== n); saveServer(s); pushServer(s); }
  for (const x of users.values()) if ((x.apps || []).includes(n)) { x.apps = x.apps.filter(a => a !== n); saveUser(x); }
  bots.delete(n); store.remove('bot:' + n); users.delete(n); store.remove('user:' + n);
  for (const id of [...convs.keys()]) if (id.startsWith('dm:') && id.slice(3).split('|').includes(n)) dropConv(id);
}
H.bot_delete = authed((c, p, u) => { const b = myBot(u, p.u); removeBot(b.u); return {}; });
H.owner_bot_unlist = ownerOnly((c, p) => { const b = botOf(str(p.u, 40)); if (!b || b.official) fail('no such bot'); b.unlisted = !!p.on; saveBot(b); return {}; });

// ---------- the app owner's tools ----------
H.owner_stats = ownerOnly(() => ({ users: [...users.values()].filter(x => !x.bot && x.u !== BOT).length, bots: bots.size, servers: servers.size, online: sockets.size,
  publicServers: [...servers.values()].filter(s => s.isPublic).length, announce: meta.announce, update: meta.update || null,
  reports: (meta.reports || []).filter(r => !r.done).length }));
H.owner_find = ownerOnly((c, p) => {
  const q = str(p.q, 40).toLowerCase();
  const us = [...users.values()].filter(x => x.u !== BOT && (x.u.includes(q) || (x.name || '').toLowerCase().includes(q))).slice(0, 30).map(x => pub(x.u));
  const ss = [...servers.values()].filter(s => s.name.toLowerCase().includes(q)).slice(0, 30).map(s => ({ id: s.id, name: s.name, owner: s.owner, count: s.members.length, isPublic: !!s.isPublic, unlisted: !!s.unlisted }));
  return { users: us, servers: ss };
});
H.owner_suspend = ownerOnly((c, p) => {
  const n = str(p.u, 40); const x = users.get(n); if (!x || n === OWNER || n === BOT) fail('can\'t suspend that account');
  x.suspended = !!p.on; saveUser(x);
  if (x.suspended) { for (const t of x.sessions || []) sessions.delete(t); x.sessions = []; for (const o of [...(sockets.get(n) || [])]) o.close(4001, 'suspended'); }
  broadcastProfile(n); return { user: pub(n) };
});
H.owner_badge = ownerOnly((c, p) => {
  const n = str(p.u, 40); const x = users.get(n); if (!x) fail('no such user');
  const b = str(p.badge, 20); if (!GRANTABLE_BADGES.includes(b)) fail('pick one of: ' + GRANTABLE_BADGES.join(', '));
  x.badges = (x.badges || []).filter(y => y !== b); if (p.on) x.badges.push(b);
  saveUser(x); broadcastProfile(n); return { user: pub(n) };
});
H.owner_unlist = ownerOnly((c, p, u) => {
  const s = servers.get(str(p.id, 20)); if (!s) fail('no such server');
  s.unlisted = !!p.on; if (s.unlisted) s.isPublic = false; audit(s, u.u, s.unlisted ? 'turnip took this server off explore' : 'turnip allowed this server on explore');
  saveServer(s); pushServer(s); return {};
});
H.owner_delete_server = ownerOnly((c, p) => { const s = servers.get(str(p.id, 20)); if (!s) fail('no such server'); deleteServer(s); return {}; });
H.owner_announce = ownerOnly((c, p) => {
  if (p.clear) { meta.announce = null; saveMeta(); return {}; }
  const title = clip(p.title, 60).trim(), text = clip(p.text, 800).trim(); if (!title || !text) fail('give it a title and some text');
  meta.announce = { id: rid(), title, text, ts: now() }; saveMeta();
  for (const n of sockets.keys()) emit(n, { ev: 'announce', announce: meta.announce });
  return { announce: meta.announce };
});

H.owner_reports = ownerOnly(async (c, p) => {
  const list = (meta.reports || []).filter(r => p.all ? true : !r.done).slice(0, 100);
  return { open: (meta.reports || []).filter(r => !r.done).length, reports: await Promise.all(list.map(async r => {
    const out = { ...r }; delete out.key;
    if (r.kind === 'msg') { const m = (convs.get(r.target.conv) || []).find(x => x.id === r.target.id); out.gone = !m; if (m && m.hasImg && !r.done) out.img = (await withImg(m)).img; }
    return out;
  })) };
});
H.owner_report_done = ownerOnly((c, p) => {
  const r = (meta.reports || []).find(x => x.id === str(p.id, 20)); if (!r) fail('no such report');
  r.done = true; r.doneTs = now(); r.action = clip(p.action, 80); saveMeta(); return { open: meta.reports.filter(x => !x.done).length };
});
H.owner_delete_msg = ownerOnly((c, p, u) => {
  const id = str(p.conv, 80), mid = str(p.id, 20); const arr = convs.get(id) || []; const i = arr.findIndex(m => m.id === mid); if (i < 0) return {};
  const s = id.startsWith('ch:') ? serverOfChannel(id.slice(3)) : null;
  if (s) { audit(s, u.u, 'turnip removed a message from @' + arr[i].from); saveServer(s); }
  dropImg(arr[i]); arr.splice(i, 1); saveConv(id); const ev = { ev: 'msg_deleted', conv: id, id: mid };
  if (s) emitMany(s.members, ev); else if (id.startsWith('dm:')) emitMany(id.slice(3).split('|'), ev); return {};
});
// the "a new version is out" notice every app shows; the link must be https
H.owner_update = ownerOnly((c, p) => {
  if (p.clear) { meta.update = null; saveMeta(); return {}; }
  const version = str(p.version, 20).trim(), url = str(p.url, 300).trim(), notes = clip(p.notes, 600).trim();
  if (!/^\d+\.\d+(\.\d+)?$/.test(version)) fail('version should look like 0.6.1');
  if (!/^https:\/\/[^\s/$.?#][^\s]*$/i.test(url)) fail('the download link has to start with https://');
  meta.update = { version, url, notes, ts: now() }; saveMeta();
  for (const n of sockets.keys()) emit(n, { ev: 'update', update: meta.update });
  return { update: meta.update };
});

// voice
function voiceMembersEvent(s, cid) { emitMany(s.members, { ev: 'voice', sid: s.id, cid, users: [...(voice.get(cid) || [])] }); }
function leaveVoice(name) {
  for (const [cid, set] of voice) if (set.delete(name)) { const s = serverOfChannel(cid); if (s) voiceMembersEvent(s, cid); }
}
function leaveVoiceIn(name, s) { for (const ch of s.channels) if (voice.get(ch.id)?.delete(name)) voiceMembersEvent(s, ch.id); }
H.voice_join = authed((c, p, u) => {
  const cid = str(p.cid, 20); const s = serverOfChannel(cid); if (!s || !s.members.includes(u.u)) fail('you\'re not in that server');
  const ch = s.channels.find(x => x.id === cid); if (ch.kind !== 'voice') fail('not a voice channel');
  if (!can(s, u.u, 'speak')) fail('you can\'t join voice here right now');
  leaveVoice(u.u); if (!voice.has(ch.id)) voice.set(ch.id, new Set());
  if (voice.get(ch.id).size >= 10) fail('this voice chat is full');
  voice.get(ch.id).add(u.u); c.voice = ch.id; c.deaf = false; c.persist(); voiceMembersEvent(s, ch.id); return { users: [...voice.get(ch.id)] };
});
H.voice_leave = authed((c, p, u) => { leaveVoice(u.u); c.voice = null; c.persist(); return {}; });
H.voice_state = authed((c, p, u) => {
  c.deaf = !!p.deaf; c.persist(); const s = c.voice && serverOfChannel(c.voice);
  if (s) emitMany(s.members, { ev: 'voice_state', cid: c.voice, u: u.u, muted: !!p.muted, deaf: !!p.deaf }); return {};
});
function relayAudio(c, data) {
  if (!c.user || !c.voice || data.length > 4000) return;
  const set = voice.get(c.voice); if (!set || !set.has(c.user)) return;
  const name = new TextEncoder().encode(c.user);
  const out = new Uint8Array(1 + name.length + data.length); out[0] = name.length; out.set(name, 1); out.set(data, 1 + name.length);
  for (const other of set) {
    if (other === c.user) continue;
    for (const o of sockets.get(other) || []) if (o.voice === c.voice && !o.deaf && !(o.busy && o.busy())) { try { o.send(out); } catch (_) {} }
  }
}

// Video calls and screen sharing. Phones talk to each other directly (WebRTC); the server only
// passes the setup notes between them, and only between people who are allowed to reach each other.
H.rtc = authed((c, p, u) => {
  limit('user:' + u.u + ':rtc', 900, 60000, 'slow down');
  const kind = str(p.kind, 12); if (!RTC_KINDS.includes(kind)) fail('bad call signal');
  const room = str(p.room, 40), to = str(p.to, 40);
  const data = p.data == null ? null : String(p.data);
  if (data && data.length > 16000) fail('call signal too big');
  if (to === u.u) fail('bad call signal');
  if (room.startsWith('dm:')) {
    const pair = room.slice(3).split('|');
    if (pair.length !== 2 || !pair.includes(u.u) || !pair.includes(to) || dmId(pair[0], pair[1]) !== room) fail('not your call');
    const o = users.get(to); if (!o || o.suspended || to === BOT) fail('you can\'t call this person');
    if (kind === 'ring') { limit('user:' + u.u + ':ring', 12, 60000, 'too many calls, wait a bit'); dmCheck(u, o, 'call'); }
    else if ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(to)) fail('you can\'t call this person');
  } else if (room.startsWith('vc:')) {
    const set = voice.get(room.slice(3));
    if (!set || !set.has(u.u) || !set.has(to)) fail('you\'re not both in that voice channel');
    if (c.voice !== room.slice(3)) fail('join the voice channel on this device first');
  } else fail('not your call');
  emit(to, { ev: 'rtc', from: u.u, room, kind, data });
  return {};
});
// Ways for two phones to find each other. A relay (TURN) is only used when the server owner has added a
// Cloudflare TURN key; without one, calls still work on most networks through STUN.
H.rtc_ice = authed(async (c, p, u) => {
  limit('user:' + u.u + ':ice', 20, 60000);
  if (env.TURN_KEY_ID && env.TURN_KEY_TOKEN && typeof fetch === 'function') {
    try {
      const r = await fetch('https://rtc.live.cloudflare.com/v1/turn/keys/' + encodeURIComponent(env.TURN_KEY_ID) + '/credentials/generate-ice-servers', {
        method: 'POST', headers: { Authorization: 'Bearer ' + env.TURN_KEY_TOKEN, 'Content-Type': 'application/json' }, body: JSON.stringify({ ttl: 6 * 3600 }) });
      if (r.ok) { const j = await r.json(); const list = Array.isArray(j.iceServers) ? j.iceServers : j.iceServers ? [j.iceServers] : null; if (list) return { ice: list, relay: true }; }
    } catch (_) {}
  }
  return { ice: STUN, relay: false };
});

// ---------- connection plumbing ----------
function detach(c) {
  if (!c.user) return; const name = c.user; c.user = null;
  const set = sockets.get(name); if (set) { set.delete(c); if (set.size === 0) { sockets.delete(name); leaveVoice(name); broadcastPresence(name); } }
  else leaveVoice(name);
  c.voice = null; c.persist();
}

// Loads saved records: a Map or array of [key, value]. Pictures are left out and read when needed.
function load(entries) {
  for (const [k, v] of entries) {
    if (k.startsWith('user:')) { users.set(v.u, v); for (const s of v.sessions || []) sessions.set(s, v.u); }
    else if (k.startsWith('server:')) {
      // servers made before roles existed
      v.roles = v.roles || []; v.everyone = v.everyone || [...DEFAULT_PERMS]; v.memberRoles = v.memberRoles || {};
      v.emojis = v.emojis || []; v.stickers = v.stickers || []; v.created = v.created || now(); v.timeouts = v.timeouts || {}; v.invites = v.invites || [];
      if (!v.theme) { const t = THEMES.find(x => x[0] === String(v.color || '').toUpperCase()) || pick(THEMES); v.theme = [...t]; v.pattern = v.pattern || pick(PATTERNS.slice(0, 6)); }
      servers.set(v.id, v);
    }
    else if (k.startsWith('conv:')) convs.set(k.slice(5), v);
    else if (k.startsWith('att:')) { if (v && v.id) atts.set(v.id, v); }
    else if (k.startsWith('bot:')) { if (v && v.u) bots.set(v.u, v); }
    else if (k === 'meta:main') meta = { announce: null, update: null, reports: [], ...v };
  }
  ensureBot(); ensureBots();
  // accounts from before bots needed authorizing already had the turnip helper
  for (const x of users.values()) if (!x.bot && x.u !== BOT && !Array.isArray(x.apps)) x.apps = [BOT];
}
// How many open sockets each address has, so one place can't open hundreds.
const perIp = new Map();
function countIp(c, d) { const k = c.ip || 'unknown'; const n = (perIp.get(k) || 0) + d; if (n <= 0) perIp.delete(k); else perIp.set(k, n); return n; }
// A new connection.
function open(c) {
  c.user = null; c.voice = null; c.deaf = false; c.bucket = 40; c.last = now(); c.opened = now(); c.anon = 0; c.counted = true;
  if (countIp(c, 1) > 20 && c.ip) { try { c.close(4029, 'too many connections'); } catch (_) {} return; }
  send(c, { ev: 'hello', version: VERSION, update: meta.update || null });
}
// A connection that outlived a restart of the hub. Its user, voice channel and deafen state came back with it.
function restore(c) {
  c.bucket = 40; c.last = now(); c.opened = now(); c.anon = 0; c.counted = true; countIp(c, 1);
  if (!c.user || !users.has(c.user) || users.get(c.user).suspended) { c.user = null; c.voice = null; return; }
  if (!sockets.has(c.user)) sockets.set(c.user, new Set()); sockets.get(c.user).add(c);
  if (c.voice) {
    if (serverOfChannel(c.voice)) { if (!voice.has(c.voice)) voice.set(c.voice, new Set()); voice.get(c.voice).add(c.user); }
    else c.voice = null;
  }
}
async function message(c, data, isBinary) {
  if (isBinary) { relayAudio(c, data); return; }
  const size = typeof data === 'string' ? data.length : data.byteLength;
  if (size > MAX_FRAME) { send(c, { ev: 'slow_down' }); return; }
  let msg; try { msg = JSON.parse(typeof data === 'string' ? data : new TextDecoder().decode(data)); } catch (_) { return; }
  if (!msg || typeof msg !== 'object' || Array.isArray(msg)) return;
  // too many requests at once: say so, and answer the request so the app isn't left waiting
  const t = now(); c.bucket = Math.min(40, c.bucket + (t - c.last) / 250); c.last = t;
  if (c.bucket < 1) {
    send(c, { ev: 'slow_down' });
    if (typeof msg.id === 'number' || typeof msg.id === 'string') send(c, { re: msg.id, ok: false, err: 'too many requests, slow down a little' });
    return;
  }
  c.bucket -= 1;
  const name = typeof msg.t === 'string' ? msg.t : '';
  // signed-out sockets get a limited number of requests and a limited time, then they're closed
  if (!c.user) {
    c.anon = (c.anon || 0) + 1;
    if (c.anon > 60 || now() - (c.opened || now()) > 10 * 60000) { try { c.close(4008, 'sign in first'); } catch (_) {} return; }
  }
  const id = (typeof msg.id === 'number' || typeof msg.id === 'string') ? msg.id : undefined;
  try {
    const fn = H[name];
    if (typeof fn !== 'function') fail('unknown request');
    if (!c.user && !OPEN.has(name)) fail('not signed in');
    const out = await fn(c, msg.p && typeof msg.p === 'object' && !Array.isArray(msg.p) ? msg.p : {});
    if (id !== undefined) send(c, { re: id, ok: true, d: out || {} });
  } catch (e) {
    if (!(e instanceof Err)) console.error('handler error in', name, e && e.message);
    if (id !== undefined) send(c, { re: id, ok: false, err: e instanceof Err ? e.message : 'server error' });
  }
}
function close(c) {
  if (c.counted) { c.counted = false; countIp(c, -1); }
  detach(c);
}

return { load, open, restore, message, close, stats: () => ({ users: users.size, servers: servers.size }) };
}

module.exports = { createHub, VERSION };
