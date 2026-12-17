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
    call: (t, p = {}) => new Promise((res, rej) => { const id = ++n; wait.set(id, { res, rej }); ws.send(JSON.stringify({ id, t, p })); }),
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
    await assert.rejects(b.call('channel_create', { id: server.id, name: 'nope' }), /owner/); step('only owner edits server');
    await a.call('channel_create', { id: server.id, name: 'Memes Here' });
    const sv = await b.next(e => e.ev === 'server' && e.server.channels.some(c => c.name === 'memes-here')); step('new channel pushed to members');

    // voice relay
    const vc = server.channels.find(c => c.kind === 'voice');
    await a.call('voice_join', { cid: vc.id }); await b.call('voice_join', { cid: vc.id });
    a.ws.send(Buffer.alloc(320, 7));
    const au = await b.next(e => e.ev === 'audio'); assert.strictEqual(au.data[0], 5); assert.strictEqual(au.data.slice(1, 6).toString(), 'alice'); assert.strictEqual(au.data.length, 326); step('voice audio relayed');
    await b.call('voice_state', { deaf: true }); a.ws.send(Buffer.alloc(320, 7)); await sleep(200);
    assert(!b.events.some(e => e.ev === 'audio')); step('deafened user gets no audio');

    // presence + profile
    await a.call('profile', { bio: 'hi! i liek stars', color: '#123456' });
    const pr = await b.next(e => e.ev === 'profile' && e.user.u === 'alice'); assert.strictEqual(pr.user.bio, 'hi! i liek stars'); step('profile update pushed');
    await a.call('set_status', { status: 'invisible' });
    const pz = await b.next(e => e.ev === 'presence' && e.u === 'alice' && e.status === 'offline'); step('invisible shows offline');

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
    const sy = await e.call('sync'); assert.strictEqual(sy.servers.length, 1); assert(sy.dms.some(x => x.with === 'bob' && x.last.img === true)); step('data kept across a restart');
    const h3 = await e.call('dm_history', { with: 'bob' }); assert.strictEqual(h3.msgs[1].img, 'aGVsbG8gdHVybmlw'); step('picture kept across a restart');
    e.ws.close(); await stop(srv2);
    console.log(`all ${ok} checks passed`); process.exit(0);
  } catch (err) { console.error('FAILED:', err); try { process.env.WRANGLER ? process.kill(-srv.pid) : srv.kill(); } catch (_) {} process.exit(1); }
})();
