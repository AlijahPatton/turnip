// End-to-end check: starts the server on a temp folder, then drives two users through it.
// node test.js checks the Node server. WRANGLER=/path/to/wrangler node test.js checks the Cloudflare Worker locally.
'use strict';
const { spawn } = require('child_process');
const os = require('os'), fs = require('fs'), path = require('path');
const WebSocket = require('ws');
const assert = require('assert');

const PORT = 18000 + Math.floor(Math.random() * 1000);
const DATA = fs.mkdtempSync(path.join(os.tmpdir(), 'turnip-'));
const key = () => require('crypto').randomBytes(24).toString('base64url').slice(0, 33);

function client() {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/ws`);
  let n = 0; const wait = new Map(); const events = [];
  const waiters = [];
  ws.on('message', (d, bin) => {
    if (bin) { events.push({ ev: 'audio', data: d }); }
    else {
      const m = JSON.parse(d.toString());
      if (m.re !== undefined) { const w = wait.get(m.re); wait.delete(m.re); m.ok ? w.res(m.d) : w.rej(new Error(m.err)); return; }
      events.push(m);
    }
    for (const w of [...waiters]) { const i = events.findIndex(w.f); if (i >= 0) { waiters.splice(waiters.indexOf(w), 1); w.res(events.splice(i, 1)[0]); } }
  });
  return {
    ws, events,
    open: () => new Promise(r => ws.on('open', r)),
    call: async function call(t, p = {}, tries = 0) {
      try { return await new Promise((res, rej) => { const id = ++n; wait.set(id, { res, rej }); ws.send(JSON.stringify({ id, t, p })); }); }
      catch (e) { if (e.message === 'too many requests, slow down a little' && tries < 20) { await new Promise(r => setTimeout(r, 300)); return call(t, p, tries + 1); } throw e; }
    },
    next: (f, ms = 3000) => new Promise((res, rej) => {
      const i = events.findIndex(f); if (i >= 0) return res(events.splice(i, 1)[0]);
      const w = { f, res }; waiters.push(w); setTimeout(() => rej(new Error('timeout waiting for event')), ms);
    }),
  };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));

function start() {
  const w = process.env.WRANGLER;
  const p = w
    ? spawn(w, ['dev', '--port', String(PORT), '--ip', '127.0.0.1', '--persist-to', DATA, '--log-level', 'warn', '--show-interactive-dev-session=false'], { cwd: __dirname, detached: true, env: { ...process.env, WRANGLER_SEND_METRICS: 'false' }, stdio: ['ignore', 'pipe', 'inherit'] })
    : spawn(process.execPath, [path.join(__dirname, 'server.js')], { env: { ...process.env, PORT, DATA_DIR: DATA, DATABASE_URL: '' }, stdio: ['ignore', 'pipe', 'inherit'] });
  const ready = w ? () => fetch(`http://127.0.0.1:${PORT}/health`).then(r => r.ok, () => false) : null;
  return new Promise(r => {
    if (!w) { p.stdout.on('data', d => { if (/on :/.test(d)) r(p); }); return; }
    p.stdout.on('data', () => {});
    const t = setInterval(async () => { if (await ready()) { clearInterval(t); r(p); } }, 500);
  });
}
function stop(p) {
  return new Promise(r => { p.on('exit', r); try { process.env.WRANGLER ? process.kill(-p.pid, 'SIGTERM') : p.kill('SIGTERM'); } catch (_) { r(); } });
}

(async () => {
  const srv = await start();
  let ok = 0; const step = (name) => { ok++; console.log('  ok', name); };
  try {
    const a = client(), b = client(); await a.open(); await b.open();
    const ka = key(), kb = key();
    await assert.rejects(a.call('sync'), /not signed in/); step('signed-out requests refused');
    await assert.rejects(a.call('signup', { username: 'alijahpatton', key: ka }), /taken/);
    await assert.rejects(a.call('signup', { username: 'admin', key: ka }), /taken/);
    await assert.rejects(a.call('signup', { username: '__proto__', key: ka }), /taken|characters/); step('owner and reserved names can\'t be signed up');
    await assert.rejects(a.call('nope_not_real'), /unknown/); await assert.rejects(a.call('constructor'), /unknown/); step('unknown requests refused');
    assert.deepStrictEqual(await a.call('check_username', { username: 'alice' }), { valid: true, taken: false });
    const sa = await a.call('signup', { username: 'alice', key: ka, displayName: 'Alice' }); assert(sa.token); step('signup');
    await assert.rejects(b.call('signup', { username: 'alice', key: kb }), /taken/); step('taken username refused');
    const sb = await b.call('signup', { username: 'bob', key: kb }); step('second signup');
    await a.call('set_question', { question: 'first pet?', answer: ' Rex ' }); step('security question');

    // friends
    assert.strictEqual((await a.call('friend_request', { username: 'bob' })).result, 'sent');
    const relEv = await b.next(e => e.ev === 'rel' && e.u === 'alice'); assert.strictEqual(relEv.rel, 'in');
    await b.call('friend_accept', { username: 'alice' });
    await a.next(e => e.ev === 'rel' && e.u === 'bob' && e.rel === 'friend'); step('friend request + accept');

    // dm
    await a.call('dm_send', { to: 'bob', text: 'yo wsp', nonce: 'n1' });
    const dm = await b.next(e => e.ev === 'dm' && e.with === 'alice'); assert.strictEqual(dm.msg.text, 'yo wsp'); step('dm delivered live');
    const hist = await b.call('dm_history', { with: 'alice' }); assert.strictEqual(hist.msgs.length, 1); step('dm history');
    await a.call('dm_send', { to: 'bob', img: 'aGVsbG8gdHVybmlw' });
    const pic = await b.next(e => e.ev === 'dm' && e.msg.img); assert.strictEqual(pic.msg.img, 'aGVsbG8gdHVybmlw');
    const h2 = await b.call('dm_history', { with: 'alice' }); assert.strictEqual(h2.msgs[1].img, 'aGVsbG8gdHVybmlw'); step('picture sent and kept');
    await b.call('typing', { to: 'alice' }); await a.next(e => e.ev === 'typing' && e.u === 'bob'); step('typing indicator');

    // bot
    await a.call('dm_send', { to: 'turnip', text: 'hi' });
    await a.next(e => e.ev === 'dm' && e.with === 'turnip' && e.msg.from === 'turnip' && /hey/.test(e.msg.text)); step('bot replies');

    // servers
    const { server } = await a.call('server_create', { name: "alice's lounge" });
    assert.strictEqual(server.channels.length, 2); assert(server.invite);
    const j = await b.call('server_join', { code: server.invite }); assert.strictEqual(j.server.members.length, 2); step('create + join server by invite');
    const general = server.channels.find(c => c.kind === 'text');
    await b.call('ch_send', { cid: general.id, text: '@everyone just testing this out lol' });
    const cm = await a.next(e => e.ev === 'ch_msg' && e.msg.from === 'bob'); assert(/testing/.test(cm.msg.text)); step('channel message');
    const ch = await a.call('ch_history', { cid: general.id }); assert(ch.msgs.length >= 2); step('channel history');
    await assert.rejects(b.call('channel_create', { id: server.id, name: 'nope' }), /permission/); step('members without a role can\'t edit the server');
    await a.call('channel_create', { id: server.id, name: 'Memes Here' });
    const sv = await b.next(e => e.ev === 'server' && e.server.channels.some(c => c.name === 'memes-here')); step('new channel pushed to members');

    // looks: every new server gets a random theme and pattern; profiles start grey (no theme)
    assert(Array.isArray(server.theme) && server.theme.length === 2 && server.pattern); step('new server has its own random look');
    assert.strictEqual(sa.me.theme, null); step('profiles start with the default grey look');
    await a.call('profile', { banner: 'YmFubmVyIHBpY3R1cmU=', theme: ['#F2C400', '#1A1A1A'], pronouns: 'she/her', pattern: 'stars' });
    const pb = await b.next(e => e.ev === 'profile' && e.user.u === 'alice' && e.user.banner);
    assert.strictEqual(pb.user.pronouns, 'she/her'); assert.deepStrictEqual(pb.user.theme, ['#F2C400', '#1A1A1A']);
    assert.strictEqual((await b.call('asset', { id: pb.user.banner })).data, 'YmFubmVyIHBpY3R1cmU='); step('profile banner and theme');
    await assert.rejects(a.call('profile', { theme: ['red', 'blue'] }), /bad theme/); step('bad colors refused');
    await assert.rejects(b.call('asset', { id: 'made-up-id' }), /no such/); step('unknown pictures refused');

    // roles and permissions, checked on the server
    await assert.rejects(b.call('role_save', { id: server.id, name: 'mods', perms: ['administrator'] }), /permission/);
    const { role } = await a.call('role_save', { id: server.id, name: 'mods', color: '#22C55E', perms: ['manage_channels', 'manage_messages', 'manage_emojis', 'manage_roles', 'kick'] });
    await a.call('member_roles', { id: server.id, u: 'bob', roles: [role.id] });
    await b.next(e => e.ev === 'server' && e.server.perms.includes('manage_channels'));
    await b.call('channel_create', { id: server.id, name: 'bob made this' }); step('role gives permissions');
    await assert.rejects(b.call('member_kick', { id: server.id, u: 'alice' }), /higher/); step('can\'t act on the owner');
    await assert.rejects(b.call('role_save', { id: server.id, name: 'boss', perms: ['ban'] }), /permission you don't have/); step('can\'t hand out permissions you lack');
    await assert.rejects(b.call('member_roles', { id: server.id, u: 'bob', roles: [] }), /below your own/); step('can\'t change your own top role');
    const { id: emo } = await b.call('emoji_add', { id: server.id, name: 'turnip_wave', img: 'ZW1vamkgcGljdHVyZQ==' });
    const { id: stk } = await b.call('emoji_add', { id: server.id, name: 'big_wave', img: 'c3RpY2tlciBwaWN0dXJl', sticker: true });
    await a.call('ch_send', { cid: general.id, sticker: stk });
    const sm = await b.next(e => e.ev === 'ch_msg' && e.msg.sticker); assert.strictEqual(sm.msg.sticker.name, 'big_wave');
    assert.strictEqual((await a.call('asset', { id: emo })).data, 'ZW1vamkgcGljdHVyZQ=='); step('custom emojis and stickers');
    const builtin = require('./builtin-stickers.json')[0];
    await b.call('ch_send', { cid: general.id, sticker: builtin });
    const bm = await a.next(e => e.ev === 'ch_msg' && e.msg.sticker && e.msg.sticker.id === builtin); assert(bm.msg.sticker.name);
    await assert.rejects(b.call('ch_send', { cid: general.id, sticker: 't:faces/not_a_real_one' }), /isn't available/); step('turnip sticker packs');
    await a.call('ch_send', { cid: general.id, text: '@everyone owner ping' });
    const ping = await b.next(e => e.ev === 'ch_msg' && /owner ping/.test(e.msg.text)); assert(/^@everyone/.test(ping.msg.text));
    await a.call('server_update', { id: server.id, filter: ['badword'] });
    await assert.rejects(b.call('ch_send', { cid: general.id, text: 'a BadWord here' }), /blocks/); step('blocked words');
    await a.call('member_timeout', { id: server.id, u: 'bob', minutes: 5 });
    await assert.rejects(b.call('ch_send', { cid: general.id, text: 'hello?' }), /timed out/);
    await a.call('member_timeout', { id: server.id, u: 'bob', minutes: 0 }); step('timeouts');

    // reactions, pins, search, polls, reports
    await sleep(3000);
    const conv = 'ch:' + general.id;
    const target = (await a.call('ch_history', { cid: general.id })).msgs.find(m => m.from === 'bob' && /testing/.test(m.text));
    await a.call('msg_react', { conv, id: target.id, emoji: '👍' });
    const re1 = await b.next(e => e.ev === 'msg_reacts' && e.id === target.id); assert.deepStrictEqual(re1.reacts, { '👍': ['alice'] });
    await b.call('msg_react', { conv, id: target.id, emoji: '👍' }); await a.next(e => e.ev === 'msg_reacts' && e.reacts['👍'] && e.reacts['👍'].length === 2);
    await a.call('msg_react', { conv, id: target.id, emoji: 'c:' + emo });
    await a.call('msg_react', { conv, id: target.id, emoji: '1️⃣' });
    await assert.rejects(a.call('msg_react', { conv, id: target.id, emoji: 'lol' }), /isn't an emoji/);
    await assert.rejects(a.call('msg_react', { conv, id: target.id, emoji: 'c:madeupemoji1' }), /isn't from this server/);
    await a.call('msg_react', { conv, id: target.id, emoji: '👍' });
    await b.next(e => e.ev === 'msg_reacts' && e.reacts['👍'] && e.reacts['👍'].length === 1 && e.reacts['c:' + emo]); step('reactions, with server emojis too');
    await b.call('msg_pin', { conv, id: target.id, on: true });
    await a.next(e => e.ev === 'msg_pinned' && e.id === target.id && e.pinned);
    assert.strictEqual((await a.call('pins', { conv })).msgs[0].id, target.id); step('pinned messages');
    const found = await a.call('msg_search', { conv, q: 'TESTING' }); assert.strictEqual(found.msgs[0].id, target.id);
    await assert.rejects(a.call('msg_search', { conv: 'dm:bob|carol', q: 'hi' }), /not yours/); step('search inside a conversation');
    await assert.rejects(a.call('ch_send', { cid: general.id, poll: { q: 'pizza?', opts: ['yes'] } }), /2 answers/);
    const { msg: pm } = await a.call('ch_send', { cid: general.id, poll: { q: 'best root?', opts: ['turnip', 'carrot', 'turnip'], hours: 2 } });
    assert.deepStrictEqual(pm.poll.opts, ['turnip', 'carrot']);
    await b.call('poll_vote', { conv, id: pm.id, opt: 0 });
    const pv = await a.next(e => e.ev === 'msg_poll' && e.id === pm.id); assert.deepStrictEqual(pv.poll.votes, { bob: [0] });
    await a.call('poll_end', { conv, id: pm.id });
    await assert.rejects(b.call('poll_vote', { conv, id: pm.id, opt: 1 }), /ended/); step('polls');
    await assert.rejects(b.call('report', { kind: 'msg', conv, id: target.id, reason: 'spam' }), /your own/);
    await assert.rejects(a.call('report', { kind: 'msg', conv, id: target.id, reason: 'because' }), /reason/);
    await a.call('report', { kind: 'msg', conv, id: target.id, reason: 'spam', note: 'just a test' });
    assert((await a.call('report', { kind: 'msg', conv, id: target.id, reason: 'spam' })).already);
    await a.call('report', { kind: 'user', u: 'bob', reason: 'harassment' });
    await assert.rejects(a.call('owner_reports'), /owner/); step('reports, and only the owner can read them');
    await sleep(3000);
    await assert.rejects(a.call('owner_update', { version: '0.6.1', url: 'https://example.com' }), /owner/);
    assert.strictEqual((await a.call('hello')).update, null); step('update notice is owner-only');

    // custom invite links
    await assert.rejects(b.call('invite_create', { id: server.id, code: 'cozy-club' }), /manage server/);
    const { invite } = await a.call('invite_create', { id: server.id, code: 'Cozy-Club', max: 1, hours: 24 });
    assert.strictEqual(invite.code, 'cozy-club');
    await assert.rejects(a.call('invite_create', { id: server.id, code: 'cozy-club' }), /taken/);
    const cc = client(); await cc.open(); await cc.call('signup', { username: 'carol', key: key() });
    assert.strictEqual((await cc.call('server_join', { code: 'cozy-club' })).server.id, server.id);
    const dd = client(); await dd.open(); await dd.call('signup', { username: 'dave', key: key() });
    await assert.rejects(dd.call('server_join', { code: 'cozy-club' }), /doesn't work/); cc.ws.close(); dd.ws.close(); step('custom invites with a use limit');

    // public listing rules
    await a.call('server_update', { id: server.id, desc: 'a cozy place to hang out', rules: 'be nice', verification: 'low', icon: 'aWNvbg==' });
    await assert.rejects(a.call('server_update', { id: server.id, isPublic: true }), /5 members.*week old/); step('public needs 5 members and a week');
    await assert.rejects(a.call('server_join', { id: server.id }), /doesn't work/); step('private servers can\'t be joined from explore');
    assert.strictEqual((await b.call('explore')).servers.length, 0); step('explore only lists servers that meet the rules');
    await assert.rejects(a.call('owner_stats'), /owner/); await assert.rejects(b.call('owner_announce', { title: 'x', text: 'y' }), /owner/); step('owner tools refused for everyone else');

    // voice relay
    const vc = server.channels.find(c => c.kind === 'voice');
    await a.call('voice_join', { cid: vc.id }); await b.call('voice_join', { cid: vc.id });
    a.ws.send(Buffer.alloc(320, 7));
    const au = await b.next(e => e.ev === 'audio'); assert.strictEqual(au.data[0], 5); assert.strictEqual(au.data.slice(1, 6).toString(), 'alice'); assert.strictEqual(au.data.length, 326); step('voice audio relayed');
    await a.call('rtc', { room: 'vc:' + vc.id, to: 'bob', kind: 'offer', data: 'v=0 offer' });
    const sig = await b.next(e => e.ev === 'rtc' && e.kind === 'offer'); assert.strictEqual(sig.from, 'alice'); assert.strictEqual(sig.data, 'v=0 offer');
    await assert.rejects(a.call('rtc', { room: 'vc:' + vc.id, to: 'carol', kind: 'offer', data: 'x' }), /not both/); step('video setup passed only between voice members');
    await a.call('rtc', { room: 'dm:alice|bob', to: 'bob', kind: 'ring', data: '{"video":true}' });
    const ring = await b.next(e => e.ev === 'rtc' && e.kind === 'ring'); assert.strictEqual(ring.room, 'dm:alice|bob');
    await b.call('rtc', { room: 'dm:alice|bob', to: 'alice', kind: 'accept' }); await a.next(e => e.ev === 'rtc' && e.kind === 'accept');
    await assert.rejects(a.call('rtc', { room: 'dm:alice|bob', to: 'carol', kind: 'ring' }), /not your call/);
    await assert.rejects(a.call('rtc', { room: 'dm:bob|carol', to: 'carol', kind: 'ring' }), /not your call/);
    await assert.rejects(a.call('rtc', { room: 'dm:alice|bob', to: 'bob', kind: 'hack' }), /bad call/); step('calls only between people who can message');
    const ice = await a.call('rtc_ice'); assert(ice.ice.length >= 1 && ice.relay === false); step('call setup works without a relay key');
    const an = await a.call('profile', { anim: true }); assert.strictEqual(an.me.anim, true); await b.next(e => e.ev === 'profile' && e.user.u === 'alice' && e.user.anim); step('animated profile background');
    await b.call('voice_state', { deaf: true }); a.ws.send(Buffer.alloc(320, 7)); await sleep(200);
    assert(!b.events.some(e => e.ev === 'audio')); step('deafened user gets no audio');

    // presence + profile
    await a.call('profile', { bio: 'hi! i liek stars', color: '#123456' });
    const pr = await b.next(e => e.ev === 'profile' && e.user.u === 'alice'); assert.strictEqual(pr.user.bio, 'hi! i liek stars'); step('profile update pushed');
    await a.call('set_status', { status: 'invisible' });
    const pz = await b.next(e => e.ev === 'presence' && e.u === 'alice' && e.status === 'offline'); step('invisible shows offline');

    // videos and files: locked pieces only, fetched only by people in the chat
    await sleep(2500);
    const pk = n => Buffer.alloc(91, n).toString('base64');
    const dka = await a.call('device_key', { pub: pk(1) }), dkb = await b.call('device_key', { pub: pk(2) });
    const ck = await a.call('chat_keys', { conv: 'dm:alice|bob' }); assert.strictEqual(ck.keys.length, 2); step('chat device keys listed');
    const big = require('crypto').randomBytes(384 * 1024 + 16), tail = require('crypto').randomBytes(50);
    const keys = { [dka.id]: 'c2VhbGVk', [dkb.id]: 'Ym9ic2tleQ', nobody: 'eA' };
    await assert.rejects(a.call('att_begin', { conv: 'dm:alice|bob', kind: 'video', size: 17 * 1024 * 1024, n: 44, eph: 'ZXBo', meta: 'bWV0YQ', keys }), /too big/);
    const at = await a.call('att_begin', { conv: 'dm:alice|bob', kind: 'video', size: big.length + tail.length, n: 2, eph: 'ZXBo', meta: 'bWV0YQ', keys });
    await assert.rejects(a.call('att_end', { id: at.id }), /missing/);
    await assert.rejects(a.call('dm_send', { to: 'bob', att: at.id }), /isn't ready/);
    await a.call('att_chunk', { id: at.id, i: 0, data: big.toString('base64') });
    await a.call('att_chunk', { id: at.id, i: 1, data: tail.toString('base64') });
    await a.call('att_end', { id: at.id }); step('upload in locked pieces');
    const zkey = key(); const cz = client(); await cz.open(); await cz.call('signup', { username: 'zed', key: zkey });
    await assert.rejects(cz.call('att_info', { id: at.id }), /not yours/); cz.ws.close(); step('people outside the chat can\'t fetch it');
    const vm = await a.call('dm_send', { to: 'bob', att: at.id, text: 'look' }); assert.strictEqual(vm.msg.att.kind, 'video');
    await assert.rejects(a.call('dm_send', { to: 'bob', att: at.id }), /isn't ready/); step('upload used by one message only');
    const inf = await b.call('att_info', { id: at.id }); assert.deepStrictEqual(Object.keys(inf.keys), [dkb.id]); assert.strictEqual(inf.n, 2);
    const g0 = await b.call('att_get', { id: at.id, i: 0 }); assert.strictEqual(g0.data, big.toString('base64')); step('each device gets only its own sealed key');
    globalThis.videoId = at.id;
    // a new phone gets keys for older videos from a phone that can already open them
    const dkb2 = await b.call('device_key', { pub: pk(3) });
    await a.next(e => e.ev === 'att_share'); step('people who can open a video hear about a new phone');
    const nd = await a.call('att_needs'); const item = nd.items.find(x => x.id === at.id);
    assert(item && item.need.length === 1 && item.need[0].id === dkb2.id); step('which devices still need keys');
    const z2 = client(); await z2.open(); await z2.call('login', { username: 'zed', key: zkey });
    await assert.rejects(z2.call('att_share', { id: at.id, eph: pk(9), keys: {} }), /not yours|can't open/); z2.ws.close();
    const sh = await a.call('att_share', { id: at.id, eph: pk(5), keys: { [dkb2.id]: 'bmV3a2V5', [dka.id]: 'aGFjaw', fake: 'eA' } }); assert.strictEqual(sh.added, 1);
    await b.next(e => e.ev === 'att_shared' && e.id === at.id);
    const inf2 = await b.call('att_info', { id: at.id }); assert.strictEqual(inf2.keys[dkb2.id], 'bmV3a2V5'); assert.strictEqual(inf2.ephs[dkb2.id], pk(5)); assert.strictEqual(inf2.keys[dkb.id], 'Ym9ic2tleQ');
    assert.strictEqual((await a.call('att_needs')).items.length, 0); step('a new phone can open older videos, keys still sealed');

    // bots
    const disc = await a.call('bots_discover'); const names = disc.bots.map(x => x.u);
    assert(['turns', 'sprout', 'radish'].every(n => names.includes(n)) && disc.bots.every(x => x.official)); step('official bots on discover');
    await assert.rejects(a.call('dm_send', { to: 'radish', text: 'hi' }), /authorize/); step('bots need authorizing first');
    await a.call('bot_authorize', { u: 'radish' });
    const man = await a.next(e => e.ev === 'dm' && e.with === 'radish' && e.msg.manual); assert.deepStrictEqual(man.msg.manual, ['radish']); step('authorizing gives the manual');
    const r1 = await a.call('dm_send', { to: 'radish', text: '/roll 2d6' }); assert(r1.cmd);
    const roll = await a.next(e => e.ev === 'dm' && e.with === 'radish' && e.msg.cmd); assert(/= \d+/.test(roll.msg.text)); step('slash commands in a bot DM');
    const bman = await a.call('bot_manual', { u: 'turns' }); assert(bman.manual.sections.length >= 5 && bman.commands.some(x => x.name === 'purge')); step('bot manuals');
    await assert.rejects(b.call('bot_add', { id: server.id, u: 'turns' }), /permission/); step('only manage server can add bots');
    await a.call('bot_add', { id: server.id, u: 'turns', perms: ['send_messages', 'read_messages', 'manage_roles', 'manage_messages', 'manage_channels', 'administrator'] });
    const sv9 = (await a.call('sync')).servers.find(x => x.id === server.id); const tb = sv9.bots.find(x => x.u === 'turns');
    assert(tb && !tb.perms.includes('administrator') && sv9.members.some(m => m.u === 'turns')); step('bot added with only the permissions it asked for');
    await a.next(e => e.ev === 'dm' && e.with === 'turnip' && e.msg.manual && e.msg.manual[0] === 'turns'); step('manual sent when a bot joins a server');
    const gen = sv9.channels.find(x => x.kind === 'text');
    await a.call('bot_add', { id: server.id, u: 'sprout' }); await a.call('bot_add', { id: server.id, u: 'radish' });
    const cmds = await b.call('bot_commands', { conv: 'ch:' + gen.id }); const cn = cmds.commands.map(x => x.name);
    assert(['help', 'manual-setup', 'purge', 'rank', 'roll'].every(x => cn.includes(x))); step('commands listed for a channel');
    await a.call('server_update', { id: server.id, verification: 'none' });
    const ms = await b.call('ch_send', { cid: gen.id, text: '/manual-setup' }); assert(ms.cmd);
    const ask = await b.next(e => e.ev === 'ch_msg' && e.msg.eph && /manual-setup @botname/.test(e.msg.text)); assert(!ask.msg.manual);
    await b.call('ch_send', { cid: gen.id, text: '/manual-setup @turns' });
    const mse = await b.next(e => e.ev === 'ch_msg' && e.msg.eph && e.msg.manual); assert.deepStrictEqual(mse.msg.manual, ['turns']);
    await sleep(200); assert(!a.events.some(e => e.ev === 'ch_msg' && e.msg.eph)); step('/manual-setup @botname brings one manual back, only for you');
    await a.call('member_roles', { id: server.id, u: 'bob', roles: [] });
    await a.call('bot_config', { id: server.id, u: 'turns', cfg: { automod: { links: true }, commands: [{ name: 'socials', reply: 'hi {user}, args: {args}' }] } });
    await assert.rejects(b.call('ch_send', { cid: gen.id, text: 'go to https://example.com' }), /turns stopped this: links/);
    await a.call('ch_send', { cid: gen.id, text: 'mods can https://example.com' }); step('turns auto-mod, moderators skip it');
    await b.call('ch_send', { cid: gen.id, text: '/socials yo' });
    const soc = await b.next(e => e.ev === 'ch_msg' && e.msg.from === 'turns' && e.msg.cmd && e.msg.cmd.name === 'socials'); assert(/args: yo/.test(soc.msg.text)); step('turns custom commands');
    await assert.rejects(a.call('bot_config', { id: server.id, u: 'turns', cfg: { commands: [{ name: 'purge', reply: 'x' }] } }), /already/);
    const { role: fan } = await a.call('role_save', { id: server.id, name: 'fans', perms: ['send_messages'] });
    await assert.rejects(a.call('bot_rr_post', { id: server.id, cid: gen.id, text: 'pick', pairs: [{ emoji: '⭐', role: role.id }] }), /moderator powers/);
    const rp = await a.call('bot_rr_post', { id: server.id, cid: gen.id, text: 'pick a role', pairs: [{ emoji: '⭐', role: fan.id }] });
    await b.call('msg_react', { conv: 'ch:' + gen.id, id: rp.mid, emoji: '⭐', on: true }); await sleep(150);
    let sv2 = (await b.call('sync')).servers.find(x => x.id === server.id); assert(sv2.members.find(m => m.u === 'bob').roles.includes(fan.id));
    await b.call('msg_react', { conv: 'ch:' + gen.id, id: rp.mid, emoji: '⭐', on: false }); await sleep(150);
    sv2 = (await b.call('sync')).servers.find(x => x.id === server.id); assert(!sv2.members.find(m => m.u === 'bob').roles.includes(fan.id)); step('reaction roles give and take a role');
    await b.call('ch_send', { cid: gen.id, text: 'chatting for xp' });
    await b.call('ch_send', { cid: gen.id, text: '/rank' }); const rk = await b.next(e => e.ev === 'ch_msg' && e.msg.from === 'sprout' && e.msg.cmd);
    assert(/level 0 with (1[5-9]|2[0-5]) xp/.test(rk.msg.text)); step('sprout xp and /rank');
    await b.call('ch_send', { cid: gen.id, text: '/purge 3' }); const pg = await b.next(e => e.ev === 'ch_msg' && e.msg.from === 'turns' && e.msg.eph); assert(/permission/.test(pg.msg.text)); step('commands check your permissions');
    await b.call('ch_send', { cid: gen.id, text: '/notacommand hello' }); await b.next(e => e.ev === 'ch_msg' && e.msg.text === '/notacommand hello'); step('unknown commands are sent as normal messages');
    // people's own bots
    const mk = await b.call('bot_create', { username: 'bobsbot', name: 'bob bot' });
    await assert.rejects(b.call('bot_create', { username: 'sprout2' }), /taken/);
    await b.call('bot_update', { u: 'bobsbot', desc: 'a bot that says hello to everyone', commands: [{ name: 'hello', desc: 'say hi', reply: 'hello {user}!' }, { name: 'dice', reply: '{random:1|2|3}' }], triggers: [{ word: 'pizza', reply: 'did someone say pizza?' }], manual: { intro: 'hi', sections: [{ title: 'use', text: 'type /hello' }] } });
    await assert.rejects(b.call('bot_update', { u: 'bobsbot', listed: true }), /picture|day old/); step('own bots need to meet the rules for discover');
    await assert.rejects(a.call('bot_update', { u: 'bobsbot', name: 'mine now' }), /not your bot/);
    await assert.rejects(a.call('bot_add', { id: server.id, u: 'bobsbot' }), /isn't available/);
    await b.call('dm_send', { to: 'bobsbot', text: '/hello' }); const hb = await b.next(e => e.ev === 'dm' && e.with === 'bobsbot' && e.msg.cmd); assert.strictEqual(hb.msg.text, 'hello bob!'); step('your own bot answers its commands');
    await b.call('dm_send', { to: 'bobsbot', text: 'i love pizza' }); await b.next(e => e.ev === 'dm' && e.with === 'bobsbot' && e.msg.text === 'did someone say pizza?'); step('keyword replies');
    await b.call('bot_delete', { u: 'bobsbot' }); await assert.rejects(b.call('bot_info', { u: 'bobsbot' }), /no bot/); step('delete your own bot');
    await a.call('bot_remove', { id: server.id, u: 'sprout' });
    assert(!(await a.call('sync')).servers.find(x => x.id === server.id).members.some(m => m.u === 'sprout')); step('remove a bot from a server');
    // login, lockout, recovery
    const c = client(); await c.open();
    await assert.rejects(c.call('login', { username: 'alice', key: 'wrong-key-wrong-key-wrong' }), /match/);
    const li = await c.call('login', { username: 'alice', key: ka }); assert(li.token); step('login with key');
    const d = client(); await d.open();
    const q = await d.call('recover_question', { username: 'alice' }); assert.strictEqual(q.question, 'first pet?');
    await assert.rejects(d.call('recover', { username: 'alice', answer: 'cat', newKey: key() }), /match/);
    const nk = key(); const rc = await d.call('recover', { username: 'alice', answer: 'rex', newKey: nk }); assert(rc.token); step('recover with security answer');
    await assert.rejects(d.call('resume', { token: sa.token }), /expired/); step('old sessions end after recovery');

    // restart keeps data
    for (const x of [a, b, c, d]) x.ws.close();
    await stop(srv);
    const srv2 = await start();
    const e = client(); await e.open();
    const r2 = await e.call('resume', { token: rc.token }); assert.strictEqual(r2.me.u, 'alice');
    const sy = await e.call('sync'); assert.strictEqual(sy.servers.length, 1); assert(sy.dms.some(x => x.with === 'bob' && x.last.att && x.last.att.kind === 'video')); step('data kept across a restart');
    const h3 = await e.call('dm_history', { with: 'bob' }); assert(h3.msgs.some(m => m.img === 'aGVsbG8gdHVybmlw')); step('picture kept across a restart');
    const g1 = await e.call('att_get', { id: globalThis.videoId, i: 1 }); assert.strictEqual(Buffer.from(g1.data, 'base64').length, 50); step('video kept across a restart');
    e.ws.close(); await stop(srv2);
    console.log(`all ${ok} checks passed`); process.exit(0);
  } catch (err) { console.error('FAILED:', err); try { process.env.WRANGLER ? process.kill(-srv.pid) : srv.kill(); } catch (_) {} process.exit(1); }
})();
