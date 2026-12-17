// turnip server for Node.js (local testing or any Node host). The Cloudflare version is worker.js.
'use strict';
const http = require('http');
const { WebSocketServer } = require('ws');
const { Store } = require('./store');
const { createHub, VERSION } = require('./core');

const PORT = Number(process.env.PORT || 8080);
const store = new Store();
const hub = createHub(store, { TURN_KEY_ID: process.env.TURN_KEY_ID, TURN_KEY_TOKEN: process.env.TURN_KEY_TOKEN });

const server = http.createServer((req, res) => {
  if (req.url === '/' || req.url === '/health') { res.writeHead(200, { 'content-type': 'text/plain' }); res.end('turnip server ' + VERSION + ' ok\n'); return; }
  res.writeHead(404); res.end();
});
const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 1024 * 1024 });
wss.on('connection', (ws, req) => {
  const addr = String((process.env.TRUST_PROXY && req.headers['x-forwarded-for']) || req.socket.remoteAddress || '').split(',')[0].trim();
  const c = {
    ip: addr ? require('crypto').createHash('sha256').update('turnip|' + addr).digest('hex').slice(0, 16) : '',
    send: (d) => { if (ws.readyState === 1) ws.send(d); },
    close: (code, reason) => ws.close(code, reason),
    busy: () => ws.bufferedAmount > 256 * 1024,
    persist: () => {},
  };
  ws._alive = true;
  ws.on('pong', () => { ws._alive = true; });
  ws.on('message', (data, isBinary) => { hub.message(c, isBinary ? new Uint8Array(data) : data.toString(), isBinary); });
  ws.on('close', () => hub.close(c));
  hub.open(c);
});
setInterval(() => { for (const ws of wss.clients) { if (!ws._alive) { ws.terminate(); continue; } ws._alive = false; ws.ping(); } }, 30000);

(async () => {
  hub.load(await store.loadAll());
  server.listen(PORT, '0.0.0.0', () => console.log(`turnip server ${VERSION} on :${PORT}, storage: ${store.kind}, users: ${hub.stats().users}`));
})();
const shutdown = async () => { await store.flush(); process.exit(0); };
process.on('SIGTERM', shutdown); process.on('SIGINT', shutdown);
