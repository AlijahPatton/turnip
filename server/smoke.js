// Quick check of a live turnip server: opens /ws, waits for hello, asks a harmless question.
// Usage: node smoke.js https://turnip-server.example.workers.dev
'use strict';
const WebSocket = require('ws');
const base = (process.argv[2] || '').replace(/\/+$/, '').replace(/^http/, 'ws');
if (!base) { console.error('give the server address'); process.exit(2); }
const ws = new WebSocket(base + '/ws');
const timer = setTimeout(() => { console.error('no answer in 15s'); process.exit(1); }, 15000);
ws.on('message', (d) => {
  const m = JSON.parse(d.toString());
  if (m.ev === 'hello') { console.log('hello from turnip server', m.version); ws.send(JSON.stringify({ id: 1, t: 'check_username', p: { username: 'turnip' } })); }
  if (m.re === 1) {
    clearTimeout(timer); ws.close();
    if (m.ok && m.d.taken === true) { console.log('websocket chat works'); ws2check(); return; }
    console.error('unexpected answer', JSON.stringify(m)); process.exit(1);
  }
});
// Checks that the server refuses requests from someone who hasn't signed in.
function ws2check() {
  const w = new WebSocket(base + '/ws');
  const t = setTimeout(() => { console.error('no answer to the sign-in check'); process.exit(1); }, 15000);
  w.on('message', (d) => {
    const m = JSON.parse(d.toString());
    if (m.ev === 'hello') w.send(JSON.stringify({ id: 1, t: 'sync', p: {} }));
    if (m.re === 1) {
      clearTimeout(t); w.close();
      if (!m.ok && m.err === 'not signed in') { console.log('signed-out requests are refused'); process.exit(0); }
      console.error('signed-out request was not refused', JSON.stringify(m)); process.exit(1);
    }
  });
  w.on('error', (e) => { console.error('websocket error:', e.message); process.exit(1); });
}
ws.on('error', (e) => { console.error('websocket error:', e.message); process.exit(1); });
