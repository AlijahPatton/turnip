// turnip chat core: accounts, friends, direct messages, servers with roles and channels, and voice relay.
// Shared by the Node server (server.js) and the Cloudflare Worker (worker.js).
// Speaks JSON over one WebSocket per app. Voice audio travels as binary frames.
// A connection ("conn") is any object with send(stringOrBytes), close(code, reason), persist() and an optional ip.
// Nothing here trusts the app: every permission is checked again on the server.
'use strict';
const crypto = require('node:crypto');
const { Buffer } = require('node:buffer');

const VERSION = '0.5.0';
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
const RESERVED = new Set([BOT, 'admin', 'administrator', 'turnip.app', 'turnip_app', 'turnipapp', 'official', 'staff', 'support', 'moderator', 'mod', 'system',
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
const PATTERNS = ['stripes', 'dots', 'waves', 'grid', 'diagonal', 'stars', 'plain', 'aurora'];

function createHub(store, env = {}) {
const users = new Map();     // username -> user record
const servers = new Map();   // server id -> server record
const convs = new Map();     // conversation id -> [messages]
const sessions = new Map();  // sha256(token) -> username
const sockets = new Map();   // username -> Set<conn>
const voice = new Map();     // channel id -> Set<username>
const limits = new Map();    // rate limit buckets: key -> {n, reset}
const slow = new Map();      // `${cid}|${user}` -> last send time, for slow mode
let meta = { announce: null };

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
  if (name === BOT) return true;
  return (sockets.get(name)?.size || 0) > 0 && u.status !== 'invisible';
}
function shownStatus(name) {
  if (name === BOT) return 'online';
  const u = users.get(name); if (!u || !isOnline(name)) return 'offline';
  return u.status || 'online';
}
function badgesOf(u) {
  const b = [];
  if (u.u === OWNER) b.push('owner');
  if (u.u === BOT) b.push('bot');
  for (const x of u.badges || []) if (GRANTABLE_BADGES.includes(x)) b.push(x);
  if (u.created && u.created < Date.UTC(2027, 0, 1)) b.push('early');
  return b;
}
function pub(name) {
  const u = users.get(name);
  if (!u) return { u: name, name: name, deleted: true, status: 'offline', badges: [] };
  return { u: u.u, name: u.name, bio: u.bio || '', pronouns: u.pronouns || '', color: u.color || '#9CA3AF', avatar: u.avatar || null,
    banner: u.banner || null, theme: u.theme || null, pattern: u.pattern || 'plain', anim: !!u.anim,
    status: shownStatus(name), bot: name === BOT, since: u.created, badges: badgesOf(u), suspended: !!u.suspended };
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
  if (s.members.length < PUBLIC_RULES.members) out.push('needs at least ' + PUBLIC_RULES.members + ' members');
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
function dropImg(m) { if (m && m.hasImg) store.remove('img:' + m.id); }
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
function makeMsg(from, p, s) {
  let text = clip(p.text, MAX_TEXT).trim();
  const img = typeof p.img === 'string' && p.img.length <= MAX_IMG ? p.img : null;
  if (p.img && !img) fail('that picture is too big');
  let sticker = null;
  if (p.sticker) {
    const st = stickerFor(from, str(p.sticker, 60)); if (!st) fail('that sticker isn\'t available');
    if (s && !can(s, from, 'use_stickers')) fail('you can\'t use stickers here');
    sticker = { id: st.id, name: st.name };
  }
  if (!text && !img && !sticker) fail('empty message');
  if (s) {
    if (img && !can(s, from, 'attach_files')) fail('you can\'t send pictures here');
    if (/@(everyone|here)\b/i.test(text) && !can(s, from, 'mention_everyone')) text = text.replace(/@(everyone|here)\b/gi, '@\u200b$1');
    if (filtered(s, text)) fail('that message has a word this server blocks');
  }
  const m = { id: rid(), from, text, ts: now() };
  if (img) m.img = img;
  if (sticker) m.sticker = sticker;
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

H.hello = () => ({ server: 'turnip', version: VERSION });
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
    keySalt: salt, keyHash: hashSecret(p.key, salt), rel: { [BOT]: 'friend' }, status: 'online', privacy: { requests: 'everyone', dms: 'friends' }, blocked: [] };
  users.set(n, u); saveUser(u); allow(ipKey(c) + ':signup', 5, 3600000);
  addMessage(dmId(n, BOT), { id: rid(), from: BOT, text: 'welcome to turnip, ' + u.name + '! i\'m your first friend. say hi!', ts: now() });
  return { token: newSession(c, n), me: H.me(c) };
};
H.login = (c, p) => {
  limit(ipKey(c) + ':login', 30, 600000);
  const n = str(p.username, 40).toLowerCase(); const u = users.get(n);
  const bump = lockCheck('login:' + n, 5, 30000);
  if (!u || n === BOT || !checkSecret(str(p.key, 200), u.keySalt, u.keyHash)) { bump(); fail('that username and key don\'t match'); }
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
  privacy: u.privacy || {}, blocked: u.blocked || [], isOwner: isOwner(u.u) }));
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
  const n = str(p.username, 40); if (!users.has(n) || n === u.u || n === BOT) fail('can\'t block that');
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
  dmCheck(u, o, 'message');
  const m = addMessage(dmId(u.u, to), makeMsg(u.u, p, null));
  emit(u.u, { ev: 'dm', with: to, msg: m }); emit(to, { ev: 'dm', with: u.u, msg: m });
  if (to === BOT) botReply(u.u, m.text);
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
  if (!mine && s) { audit(s, u.u, 'deleted a message from @' + arr[i].from); saveServer(s); }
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
  if (s.members.length >= 500) fail('that server is full');
  if (memberServers(u.u).length >= 100) fail('you\'re in too many servers');
  s.members.push(u.u); if (used) used.uses = (used.uses || 0) + 1; saveServer(s);
  const text = s.channels.find(x => x.kind === 'text');
  if (text) addMessage('ch:' + text.id, { id: rid(), from: BOT, text: u.name + ' joined the server. say hi!', ts: now(), sys: true });
  pushServer(s); return { server: serverPub(s, u.u), welcome: s.welcome && s.welcome.on ? s.welcome : null };
});
H.server_leave = authed((c, p, u) => {
  const s = need(c, p.id); if (s.owner === u.u) fail('you own this server. delete it or give it to someone first');
  s.members = s.members.filter(m => m !== u.u); if (has(s.memberRoles, u.u)) delete s.memberRoles[u.u];
  saveServer(s); leaveVoiceIn(u.u, s); emit(u.u, { ev: 'server_removed', id: s.id }); pushServer(s); return {};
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
  if (p.ban) s.banned = [...new Set([...(s.banned || []), n])].slice(-1000);
  audit(s, u.u, (p.ban ? 'banned @' : 'kicked @') + n + (p.reason ? ': ' + clip(p.reason, 80) : ''));
  saveServer(s); leaveVoiceIn(n, s); emit(n, { ev: 'server_removed', id: s.id }); pushServer(s); return {};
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
  .map(s => ({ id: s.id, name: s.name, desc: s.desc || '', color: s.color, icon: s.icon || null, banner: s.banner || null, theme: s.theme || null, pattern: s.pattern || 'stripes', count: s.members.length, joined: s.members.includes(c.user) })) }));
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
  const m = addMessage('ch:' + ch.id, makeMsg(u.u, p, s));
  emitMany(s.members, { ev: 'ch_msg', sid: s.id, cid: ch.id, msg: m }); return { msg: m };
});
H.ch_history = authed((c, p) => {
  const cid = str(p.cid, 20); const s = serverOfChannel(cid); if (!s || !s.members.includes(c.user)) fail('you\'re not in that server');
  return page(convs.get('ch:' + cid) || [], str(p.before, 20));
});

// ---------- the app owner's tools ----------
H.owner_stats = ownerOnly(() => ({ users: users.size - 1, servers: servers.size, online: sockets.size,
  publicServers: [...servers.values()].filter(s => s.isPublic).length, announce: meta.announce }));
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
    else if (k === 'meta:main') meta = { announce: null, ...v };
  }
  ensureBot();
}
// How many open sockets each address has, so one place can't open hundreds.
const perIp = new Map();
function countIp(c, d) { const k = c.ip || 'unknown'; const n = (perIp.get(k) || 0) + d; if (n <= 0) perIp.delete(k); else perIp.set(k, n); return n; }
// A new connection.
function open(c) {
  c.user = null; c.voice = null; c.deaf = false; c.bucket = 40; c.last = now(); c.opened = now(); c.anon = 0; c.counted = true;
  if (countIp(c, 1) > 20 && c.ip) { try { c.close(4029, 'too many connections'); } catch (_) {} return; }
  send(c, { ev: 'hello', version: VERSION });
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
  const t = now(); c.bucket = Math.min(40, c.bucket + (t - c.last) / 250); c.last = t;
  if (c.bucket < 1) { send(c, { ev: 'slow_down' }); return; } c.bucket -= 1;
  const size = typeof data === 'string' ? data.length : data.byteLength;
  if (size > MAX_FRAME) { send(c, { ev: 'slow_down' }); return; }
  let msg; try { msg = JSON.parse(typeof data === 'string' ? data : new TextDecoder().decode(data)); } catch (_) { return; }
  if (!msg || typeof msg !== 'object' || Array.isArray(msg)) return;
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
