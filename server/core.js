// turnip chat core: accounts, friends, direct messages, servers with channels, and voice relay.
// Shared by the Node server (server.js) and the Cloudflare Worker (worker.js).
// Speaks JSON over one WebSocket per app. Voice audio travels as binary frames.
// A connection ("conn") is any object with send(stringOrBytes), close(code, reason) and persist().
'use strict';
const crypto = require('node:crypto');
const { Buffer } = require('node:buffer');

const VERSION = '0.3.0';
const USER_RE = /^[a-z0-9._]{3,20}$/;
const MAX_TEXT = 2000;
const MAX_IMG = 400 * 1024;      // base64 chars
const MAX_AVATAR = 120 * 1024;   // base64 chars
const CONV_CAP = 500;
const BOT = 'turnip';

function createHub(store) {
const users = new Map();     // username -> user record
const servers = new Map();   // server id -> server record
const convs = new Map();     // conversation id -> [messages]
const sessions = new Map();  // sha256(token) -> username
const sockets = new Map();   // username -> Set<conn>
const voice = new Map();     // channel id -> Set<username>
const loginFails = new Map();// username -> {n, until}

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
const clip = (s, n) => String(s == null ? '' : s).slice(0, n);
class Err extends Error {}
const fail = m => { throw new Err(m); };

function saveUser(u) { store.save('user:' + u.u, () => users.get(u.u)); }
function saveServer(s) { store.save('server:' + s.id, () => servers.get(s.id)); }
function saveConv(id) { store.save('conv:' + id, () => convs.get(id)); }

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
function pub(name) {
  const u = users.get(name);
  if (!u) return { u: name, name: name, deleted: true, status: 'offline' };
  return { u: u.u, name: u.name, bio: u.bio || '', color: u.color || '#F2C400', avatar: u.avatar || null,
    status: shownStatus(name), bot: name === BOT, since: u.created };
}
function send(c, obj) { try { c.send(JSON.stringify(obj)); } catch (_) {} }
function emit(name, obj) { const set = sockets.get(name); if (set) for (const c of set) send(c, obj); }
function emitMany(names, obj) { for (const n of new Set(names)) emit(n, obj); }
function friendsOf(name) {
  const u = users.get(name); if (!u) return [];
  return Object.entries(u.rel || {}).filter(([, r]) => r === 'friend').map(([k]) => k);
}
function serverPub(s, viewer) {
  return { id: s.id, name: s.name, desc: s.desc || '', color: s.color || '#F2C400', icon: s.icon || null,
    owner: s.owner, isPublic: !!s.isPublic, invite: viewer && s.members.includes(viewer) ? s.invite : undefined,
    channels: s.channels, members: s.members.map(m => ({ u: m, status: shownStatus(m) })),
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
function makeMsg(from, p) {
  const text = clip(p.text, MAX_TEXT).trim();
  const img = typeof p.img === 'string' && p.img.length <= MAX_IMG ? p.img : null;
  if (!text && !img) fail('empty message');
  const m = { id: rid(), from, text, ts: now() };
  if (img) m.img = img;
  if (p.replyTo) m.replyTo = clip(p.replyTo, 20);
  if (p.nonce) m.nonce = clip(p.nonce, 40);
  return m;
}

// ---------- the turnip bot ----------
const BOT_LINES = [
  'hey! i\'m turnip, the friendly root vegetable that lives in this app.',
  'tip: long-press a message to reply, copy or delete it.',
  'you can make your own server with the + on the left.',
  'your security key never leaves your phone in plain text, so keep a copy safe.',
  'color mode lives in settings > appearance. it changes the app icon too!',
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
const H = {};
function authed(fn) { return (c, p) => { if (!c.user) fail('not signed in'); return fn(c, p, users.get(c.user)); }; }
function newSession(c, name) {
  const token = rid(32); sessions.set(sha(token), name);
  const u = users.get(name); u.sessions = [...(u.sessions || []).slice(-9), sha(token)]; saveUser(u);
  attach(c, name); return token;
}
function attach(c, name) {
  if (c.user && c.user !== name) detach(c);
  c.user = name; if (!sockets.has(name)) sockets.set(name, new Set());
  const first = sockets.get(name).size === 0; sockets.get(name).add(c);
  c.persist(); if (first) broadcastPresence(name);
}
function lockCheck(name, limit, ms) {
  const f = loginFails.get(name); if (f && f.until > now()) fail('too many tries, wait ' + Math.ceil((f.until - now()) / 1000) + 's');
  return () => { const g = loginFails.get(name) || { n: 0, until: 0 }; g.n++; if (g.n >= limit) { g.until = now() + ms; g.n = 0; } loginFails.set(name, g); };
}

H.hello = () => ({ server: 'turnip', version: VERSION, storage: store.kind });
H.check_username = (c, p) => { const n = String(p.username || '').toLowerCase(); return { valid: USER_RE.test(n), taken: users.has(n) }; };
H.signup = (c, p) => {
  const n = String(p.username || '').toLowerCase();
  if (!USER_RE.test(n)) fail('usernames are 3 to 20 characters: a-z, 0-9, dot or underscore');
  if (users.has(n)) fail('that username is taken');
  if (typeof p.key !== 'string' || p.key.length < 20) fail('bad key');
  const salt = rid(12);
  const u = { u: n, name: clip(p.displayName || n, 32) || n, bio: '', color: '#F2C400', avatar: null, created: now(),
    keySalt: salt, keyHash: hashSecret(p.key, salt), rel: { [BOT]: 'friend' }, status: 'online', privacy: { requests: 'everyone', dms: 'friends' }, blocked: [] };
  users.set(n, u); saveUser(u);
  addMessage(dmId(n, BOT), { id: rid(), from: BOT, text: 'welcome to turnip, ' + u.name + '! i\'m your first friend. say hi!', ts: now() });
  return { token: newSession(c, n), me: H.me(c) };
};
H.login = (c, p) => {
  const n = String(p.username || '').toLowerCase(); const u = users.get(n);
  const bump = lockCheck('login:' + n, 5, 30000);
  if (!u || n === BOT || !checkSecret(String(p.key || ''), u.keySalt, u.keyHash)) { bump(); fail('that username and key don\'t match'); }
  loginFails.delete('login:' + n);
  return { token: newSession(c, n), me: H.me(c) };
};
H.resume = (c, p) => {
  const n = sessions.get(sha(String(p.token || ''))); if (!n || !users.has(n)) fail('session expired');
  attach(c, n); return { me: H.me(c) };
};
H.recover_question = (c, p) => {
  const u = users.get(String(p.username || '').toLowerCase());
  if (!u || !u.q) fail('no security question is set for that username');
  return { question: u.q };
};
H.recover = (c, p) => {
  const n = String(p.username || '').toLowerCase(); const u = users.get(n);
  const bump = lockCheck('recover:' + n, 3, 60000);
  if (!u || !u.q || !checkSecret(normAnswer(p.answer), u.aSalt, u.aHash)) { bump(); fail('that answer doesn\'t match'); }
  if (typeof p.newKey !== 'string' || p.newKey.length < 20) fail('bad key');
  loginFails.delete('recover:' + n);
  u.keySalt = rid(12); u.keyHash = hashSecret(p.newKey, u.keySalt);
  for (const s of u.sessions || []) sessions.delete(s); u.sessions = [];
  saveUser(u); return { token: newSession(c, n), me: H.me(c) };
};
H.me = authed((c, p, u) => ({ ...pub(u.u), statusPref: u.status || 'online', hasQuestion: !!u.q, question: u.q || null,
  privacy: u.privacy || {}, blocked: u.blocked || [] }));
H.set_question = authed((c, p, u) => {
  const q = clip(p.question, 120).trim(), a = normAnswer(p.answer);
  if (!q || a.length < 2) fail('pick a question and give an answer');
  u.q = q; u.aSalt = rid(12); u.aHash = hashSecret(a, u.aSalt); saveUser(u); return {};
});
H.change_key = authed((c, p, u) => {
  if (!checkSecret(String(p.oldKey || ''), u.keySalt, u.keyHash)) fail('your current key doesn\'t match');
  if (typeof p.newKey !== 'string' || p.newKey.length < 20) fail('bad key');
  u.keySalt = rid(12); u.keyHash = hashSecret(p.newKey, u.keySalt); saveUser(u); return {};
});
H.logout = authed((c, p, u) => {
  const t = sha(String(p.token || '')); sessions.delete(t); u.sessions = (u.sessions || []).filter(x => x !== t); saveUser(u);
  detach(c); return {};
});
H.logout_all = authed((c, p, u) => {
  for (const s of u.sessions || []) sessions.delete(s); u.sessions = []; saveUser(u);
  for (const o of [...(sockets.get(u.u) || [])]) if (o !== c) o.close(4001, 'signed out');
  detach(c); return {};
});
H.delete_account = authed((c, p, u) => {
  if (!checkSecret(String(p.key || ''), u.keySalt, u.keyHash)) fail('your key doesn\'t match');
  const name = u.u;
  for (const other of Object.keys(u.rel || {})) { const o = users.get(other); if (o?.rel) { delete o.rel[name]; saveUser(o); emit(other, { ev: 'rel', u: name, rel: null }); } }
  for (const s of memberServers(name)) {
    if (s.owner === name) { deleteServer(s); continue; }
    s.members = s.members.filter(m => m !== name); saveServer(s); pushServer(s);
  }
  leaveVoice(name);
  for (const t of u.sessions || []) sessions.delete(t);
  users.delete(name); store.remove('user:' + name);
  for (const id of [...convs.keys()]) if (id.startsWith('dm:') && id.slice(3).split('|').includes(name)) dropConv(id);
  for (const o of [...(sockets.get(name) || [])]) if (o !== c) o.close(4002, 'account deleted');
  sockets.delete(name); c.user = null; c.voice = null; c.persist(); return {};
});
H.profile = authed((c, p, u) => {
  if (p.name !== undefined) u.name = clip(p.name, 32).trim() || u.u;
  if (p.bio !== undefined) u.bio = clip(p.bio, 190);
  if (p.color !== undefined && /^#[0-9A-Fa-f]{6}$/.test(p.color)) u.color = p.color;
  if (p.avatar !== undefined) { if (p.avatar === null) u.avatar = null; else if (typeof p.avatar === 'string' && p.avatar.length <= MAX_AVATAR) u.avatar = p.avatar; else fail('that picture is too big'); }
  saveUser(u); broadcastProfile(u.u); return { me: H.me(c) };
});
H.set_status = authed((c, p, u) => {
  if (!['online', 'idle', 'dnd', 'invisible'].includes(p.status)) fail('bad status');
  u.status = p.status; saveUser(u); broadcastPresence(u.u); return {};
});
H.privacy = authed((c, p, u) => {
  u.privacy = u.privacy || {};
  if (['everyone', 'nobody'].includes(p.requests)) u.privacy.requests = p.requests;
  if (['everyone', 'friends'].includes(p.dms)) u.privacy.dms = p.dms;
  saveUser(u); return { privacy: u.privacy };
});
H.user = authed((c, p) => { const n = String(p.u || '').toLowerCase(); if (!users.has(n)) fail('no user with that name'); return { user: pub(n) }; });

// friends
function setRel(a, b, r) { const ua = users.get(a); ua.rel = ua.rel || {}; if (r) ua.rel[b] = r; else delete ua.rel[b]; saveUser(ua); emit(a, { ev: 'rel', u: b, rel: r, user: pub(b) }); }
H.friend_request = authed((c, p, u) => {
  const n = String(p.username || '').toLowerCase().replace(/^@/, '');
  if (n === u.u) fail('that\'s you!');
  const o = users.get(n); if (!o) fail('no one has that username');
  const cur = (u.rel || {})[n];
  if (cur === 'friend') fail('you\'re already friends');
  if (cur === 'out') fail('you already sent a request');
  if ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(n)) fail('you can\'t send a request to this person');
  if (cur === 'in') { setRel(u.u, n, 'friend'); setRel(n, u.u, 'friend'); return { result: 'accepted' }; }
  if ((o.privacy?.requests || 'everyone') === 'nobody') fail('this person isn\'t taking friend requests');
  setRel(u.u, n, 'out'); setRel(n, u.u, 'in'); return { result: 'sent' };
});
H.friend_accept = authed((c, p, u) => { const n = p.username; if ((u.rel || {})[n] !== 'in') fail('no request from them'); setRel(u.u, n, 'friend'); setRel(n, u.u, 'friend'); return {}; });
H.friend_remove = authed((c, p, u) => { const n = p.username; if (!(u.rel || {})[n]) return {}; if (n === BOT && p.force !== true) {} setRel(u.u, n, null); if (users.has(n)) setRel(n, u.u, null); return {}; });
H.block = authed((c, p, u) => {
  const n = String(p.username || ''); if (!users.has(n) || n === u.u) fail('can\'t block that');
  u.blocked = [...new Set([...(u.blocked || []), n])]; saveUser(u);
  if ((u.rel || {})[n]) { setRel(u.u, n, null); setRel(n, u.u, null); }
  return { blocked: u.blocked };
});
H.unblock = authed((c, p, u) => { u.blocked = (u.blocked || []).filter(x => x !== p.username); saveUser(u); return { blocked: u.blocked }; });

// snapshot of everything the app shows
H.sync = authed((c, p, u) => {
  const rel = Object.entries(u.rel || {}).map(([n, r]) => ({ u: n, rel: r, user: pub(n) }));
  const dms = [];
  for (const [id, arr] of convs) {
    if (!id.startsWith('dm:')) continue; const pair = id.slice(3).split('|'); if (!pair.includes(u.u)) continue;
    const other = pair[0] === u.u ? pair[1] : pair[0]; const last = arr[arr.length - 1];
    if (last) { const l = { ...last }; delete l.hasImg; if (last.hasImg) l.img = true; dms.push({ with: other, user: pub(other), last: l }); }
  }
  return { me: H.me(c), rel, dms, servers: memberServers(u.u).map(s => serverPub(s, u.u)) };
});

// direct messages
H.dm_send = authed((c, p, u) => {
  const to = String(p.to || ''); const o = users.get(to); if (!o) fail('no such user');
  if ((o.blocked || []).includes(u.u) || (u.blocked || []).includes(to)) fail('you can\'t message this person');
  const friends = (u.rel || {})[to] === 'friend';
  if (!friends && (o.privacy?.dms || 'friends') === 'friends') fail('you need to be friends to message them');
  const m = addMessage(dmId(u.u, to), makeMsg(u.u, p));
  emit(u.u, { ev: 'dm', with: to, msg: m }); emit(to, { ev: 'dm', with: u.u, msg: m });
  if (to === BOT) botReply(u.u, m.text);
  return { msg: m };
});
async function page(arr, before, n = 50) {
  let end = arr.length; if (before) { const i = arr.findIndex(m => m.id === before); if (i >= 0) end = i; }
  return { msgs: await Promise.all(arr.slice(Math.max(0, end - n), end).map(withImg)), more: end - n > 0 };
}
H.dm_history = authed((c, p, u) => page(convs.get(dmId(u.u, String(p.with || ''))) || [], p.before));
function findConvFor(c, id) {
  if (id.startsWith('dm:')) { if (!id.slice(3).split('|').includes(c.user)) fail('not yours'); return id; }
  const cid = id.slice(3); const s = serverOfChannel(cid); if (!s || !s.members.includes(c.user)) fail('not a member'); return id;
}
H.msg_delete = authed((c, p, u) => {
  const id = findConvFor(c, String(p.conv || '')); const arr = convs.get(id) || []; const i = arr.findIndex(m => m.id === p.id); if (i < 0) return {};
  const s = id.startsWith('ch:') ? serverOfChannel(id.slice(3)) : null;
  if (arr[i].from !== u.u && !(s && s.owner === u.u)) fail('you can only delete your own messages');
  dropImg(arr[i]); arr.splice(i, 1); saveConv(id); const ev = { ev: 'msg_deleted', conv: id, id: p.id };
  if (s) emitMany(s.members, ev); else emitMany(id.slice(3).split('|'), ev); return {};
});
H.msg_edit = authed(async (c, p, u) => {
  const id = findConvFor(c, String(p.conv || '')); const arr = convs.get(id) || []; const m = arr.find(x => x.id === p.id);
  if (!m || m.from !== u.u) fail('you can only edit your own messages');
  const text = clip(p.text, MAX_TEXT).trim(); if (!text) fail('empty message');
  m.text = text; m.edited = now(); saveConv(id);
  const ev = { ev: 'msg_edited', conv: id, msg: await withImg(m) }; const s = id.startsWith('ch:') ? serverOfChannel(id.slice(3)) : null;
  if (s) emitMany(s.members, ev); else emitMany(id.slice(3).split('|'), ev); return {};
});
H.typing = authed((c, p, u) => {
  if (p.to) { if ((u.rel || {})[p.to] === 'friend') emit(p.to, { ev: 'typing', conv: dmId(u.u, p.to), u: u.u }); }
  else if (p.cid) { const s = serverOfChannel(p.cid); if (s && s.members.includes(u.u)) emitMany(s.members.filter(m => m !== u.u), { ev: 'typing', conv: 'ch:' + p.cid, u: u.u }); }
  return {};
});

// servers
function newInvite() { let k; do k = rid(5).replace(/[-_]/g, 'x').toLowerCase(); while ([...servers.values()].some(s => s.invite === k)); return k; }
function ownServer(c, sid) { const s = servers.get(sid); if (!s) fail('that server is gone'); if (s.owner !== c.user) fail('only the owner can do that'); return s; }
function memberOf(c, sid) { const s = servers.get(sid); if (!s || !s.members.includes(c.user)) fail('you\'re not in that server'); return s; }
function deleteServer(s) {
  for (const ch of s.channels) { dropConv('ch:' + ch.id); for (const m of voice.get(ch.id) || []) leaveVoice(m); voice.delete(ch.id); }
  servers.delete(s.id); store.remove('server:' + s.id); emitMany(s.members, { ev: 'server_removed', id: s.id });
}
H.server_create = authed((c, p, u) => {
  const name = clip(p.name, 40).trim(); if (!name) fail('give your server a name');
  if (memberServers(u.u).filter(s => s.owner === u.u).length >= 20) fail('you own too many servers');
  const s = { id: rid(), name, desc: '', color: /^#[0-9A-Fa-f]{6}$/.test(p.color || '') ? p.color : '#F2C400', icon: null, owner: u.u,
    members: [u.u], invite: newInvite(), isPublic: false, created: now(),
    channels: [{ id: rid(), name: 'general', kind: 'text' }, { id: rid(), name: 'voice chat', kind: 'voice' }] };
  servers.set(s.id, s); saveServer(s);
  addMessage('ch:' + s.channels[0].id, { id: rid(), from: BOT, text: 'this is the start of #general. invite people with the code ' + s.invite + '.', ts: now() });
  return { server: serverPub(s, u.u) };
});
H.server_join = authed((c, p, u) => {
  const code = String(p.code || '').trim().toLowerCase().replace(/^.*\//, '');
  const s = p.id ? servers.get(p.id) : [...servers.values()].find(x => x.invite === code);
  if (!s || (p.id && !s.isPublic)) fail('that invite doesn\'t work');
  if (s.members.includes(u.u)) return { server: serverPub(s, u.u) };
  if ((s.banned || []).includes(u.u)) fail('you can\'t join this server');
  if (s.members.length >= 500) fail('that server is full');
  s.members.push(u.u); saveServer(s);
  addMessage('ch:' + s.channels.find(x => x.kind === 'text')?.id, { id: rid(), from: BOT, text: u.name + ' joined the server. say hi!', ts: now(), sys: true });
  pushServer(s); return { server: serverPub(s, u.u) };
});
H.server_leave = authed((c, p, u) => {
  const s = memberOf(c, p.id); if (s.owner === u.u) fail('you own this server. delete it instead');
  s.members = s.members.filter(m => m !== u.u); saveServer(s); leaveVoice(u.u); emit(u.u, { ev: 'server_removed', id: s.id }); pushServer(s); return {};
});
H.server_update = authed((c, p) => {
  const s = ownServer(c, p.id);
  if (p.name !== undefined) s.name = clip(p.name, 40).trim() || s.name;
  if (p.desc !== undefined) s.desc = clip(p.desc, 200);
  if (p.color && /^#[0-9A-Fa-f]{6}$/.test(p.color)) s.color = p.color;
  if (p.isPublic !== undefined) s.isPublic = !!p.isPublic;
  if (p.icon !== undefined) { if (p.icon === null || (typeof p.icon === 'string' && p.icon.length <= MAX_AVATAR)) s.icon = p.icon; else fail('that picture is too big'); }
  if (p.newInvite) s.invite = newInvite();
  saveServer(s); pushServer(s); return { server: serverPub(s, c.user) };
});
H.server_delete = authed((c, p) => { deleteServer(ownServer(c, p.id)); return {}; });
H.member_kick = authed((c, p) => {
  const s = ownServer(c, p.id); const n = String(p.u || ''); if (n === s.owner) fail('can\'t kick the owner');
  s.members = s.members.filter(m => m !== n); if (p.ban) s.banned = [...new Set([...(s.banned || []), n])];
  saveServer(s); leaveVoiceIn(n, s); emit(n, { ev: 'server_removed', id: s.id }); pushServer(s); return {};
});
H.channel_create = authed((c, p) => {
  const s = ownServer(c, p.id); if (s.channels.length >= 50) fail('too many channels');
  const name = clip(p.name, 30).trim().toLowerCase().replace(/\s+/g, '-'); if (!name) fail('give the channel a name');
  s.channels.push({ id: rid(), name, kind: p.kind === 'voice' ? 'voice' : 'text' }); saveServer(s); pushServer(s); return { server: serverPub(s, c.user) };
});
H.channel_update = authed((c, p) => {
  const s = ownServer(c, p.id); const ch = s.channels.find(x => x.id === p.cid); if (!ch) fail('no such channel');
  if (p.name) ch.name = clip(p.name, 30).trim().toLowerCase().replace(/\s+/g, '-') || ch.name;
  if (p.topic !== undefined) ch.topic = clip(p.topic, 120);
  saveServer(s); pushServer(s); return {};
});
H.channel_delete = authed((c, p) => {
  const s = ownServer(c, p.id); if (s.channels.length <= 1) fail('a server needs at least one channel');
  s.channels = s.channels.filter(x => x.id !== p.cid); dropConv('ch:' + p.cid);
  for (const m of voice.get(p.cid) || []) leaveVoice(m); voice.delete(p.cid);
  saveServer(s); pushServer(s); return {};
});
H.explore = authed((c) => ({ servers: [...servers.values()].filter(s => s.isPublic).sort((a, b) => b.members.length - a.members.length).slice(0, 50)
  .map(s => ({ id: s.id, name: s.name, desc: s.desc || '', color: s.color, icon: s.icon || null, count: s.members.length, joined: s.members.includes(c.user) })) }));
H.ch_send = authed((c, p, u) => {
  const s = serverOfChannel(String(p.cid || '')); if (!s || !s.members.includes(u.u)) fail('you\'re not in that server');
  const ch = s.channels.find(x => x.id === p.cid); if (ch.kind !== 'text') fail('that\'s a voice channel');
  const m = addMessage('ch:' + ch.id, makeMsg(u.u, p));
  emitMany(s.members, { ev: 'ch_msg', sid: s.id, cid: ch.id, msg: m }); return { msg: m };
});
H.ch_history = authed((c, p) => {
  const s = serverOfChannel(String(p.cid || '')); if (!s || !s.members.includes(c.user)) fail('you\'re not in that server');
  return page(convs.get('ch:' + p.cid) || [], p.before);
});

// voice
function voiceMembersEvent(s, cid) { emitMany(s.members, { ev: 'voice', sid: s.id, cid, users: [...(voice.get(cid) || [])] }); }
function leaveVoice(name) {
  for (const [cid, set] of voice) if (set.delete(name)) { const s = serverOfChannel(cid); if (s) voiceMembersEvent(s, cid); }
}
function leaveVoiceIn(name, s) { for (const ch of s.channels) if (voice.get(ch.id)?.delete(name)) voiceMembersEvent(s, ch.id); }
H.voice_join = authed((c, p, u) => {
  const s = serverOfChannel(String(p.cid || '')); if (!s || !s.members.includes(u.u)) fail('you\'re not in that server');
  const ch = s.channels.find(x => x.id === p.cid); if (ch.kind !== 'voice') fail('not a voice channel');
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
    else if (k.startsWith('server:')) servers.set(v.id, v);
    else if (k.startsWith('conv:')) convs.set(k.slice(5), v);
  }
  ensureBot();
}
// A new connection.
function open(c) {
  c.user = null; c.voice = null; c.deaf = false; c.bucket = 40; c.last = now();
  send(c, { ev: 'hello', version: VERSION });
}
// A connection that outlived a restart of the hub. Its user, voice channel and deafen state came back with it.
function restore(c) {
  c.bucket = 40; c.last = now();
  if (!c.user || !users.has(c.user)) { c.user = null; c.voice = null; return; }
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
  let msg; try { msg = JSON.parse(typeof data === 'string' ? data : new TextDecoder().decode(data)); } catch (_) { return; }
  if (!msg || typeof msg !== 'object') return;
  const fn = Object.prototype.hasOwnProperty.call(H, msg.t) ? H[msg.t] : null;
  try {
    if (!fn) fail('unknown request');
    const out = await fn(c, msg.p && typeof msg.p === 'object' ? msg.p : {});
    if (msg.id !== undefined) send(c, { re: msg.id, ok: true, d: out || {} });
  } catch (e) {
    if (!(e instanceof Err)) console.error('handler error', msg.t, e);
    if (msg.id !== undefined) send(c, { re: msg.id, ok: false, err: e instanceof Err ? e.message : 'server error' });
  }
}
function close(c) { detach(c); }

return { load, open, restore, message, close, stats: () => ({ users: users.size, servers: servers.size }) };
}

module.exports = { createHub, VERSION };
