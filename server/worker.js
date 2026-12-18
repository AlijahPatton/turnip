// turnip server on Cloudflare Workers. One Durable Object ("Hub") holds every connection and
// keeps its records in its own SQLite storage. Sockets use the hibernation API, so the hub
// sleeps between messages and costs nothing while idle.
import { DurableObject } from 'cloudflare:workers';
import core from './core.js';
const { createHub, VERSION } = core;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === '/ws') {
      if (request.headers.get('Upgrade') !== 'websocket') return new Response('expected a websocket', { status: 426 });
      // The hub only gets a short hash of the caller's address, used for per-address limits. It is never logged or stored.
      const ip = request.headers.get('CF-Connecting-IP') || '';
      const tag = ip ? await hashIp(ip) : '';
      const fwd = new Request(request, { headers: new Headers(request.headers) });
      fwd.headers.set('x-turnip-ip', tag);
      return env.HUB.get(env.HUB.idFromName('main')).fetch(fwd);
    }
    if (url.pathname === '/' || url.pathname === '/health') return new Response('turnip server ' + VERSION + ' ok\n', { headers: { 'x-content-type-options': 'nosniff', 'cache-control': 'no-store' } });
    return new Response('not found', { status: 404 });
  },
};

async function hashIp(ip) {
  const d = await crypto.subtle.digest('SHA-256', new TextEncoder().encode('turnip|' + ip));
  return [...new Uint8Array(d).slice(0, 8)].map(b => b.toString(16).padStart(2, '0')).join('');
}

export class Hub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    const storage = ctx.storage;
    this.conns = new Map(); // WebSocket -> conn
    this.hub = createHub({
      kind: 'cloudflare',
      save: (k, getter) => { const v = getter(); if (v === undefined) storage.delete(k); else storage.put(k, v); },
      remove: (k) => { storage.delete(k); },
      get: (k) => storage.get(k),
    }, { TURN_KEY_ID: env.TURN_KEY_ID, TURN_KEY_TOKEN: env.TURN_KEY_TOKEN, ATT_BUDGET_MB: env.ATT_BUDGET_MB });
    ctx.blockConcurrencyWhile(async () => {
      const all = [];
      for (const prefix of ['user:', 'server:', 'conv:', 'meta:', 'att:', 'bot:']) for (const e of await storage.list({ prefix })) all.push(e);
      this.hub.load(all);
      // Connections that stayed open while the hub slept come back with what they had saved.
      for (const ws of ctx.getWebSockets()) {
        const c = this.conn(ws, ws.deserializeAttachment() || {});
        this.hub.restore(c);
      }
    });
  }

  conn(ws, saved) {
    const c = {
      user: saved.user || null, voice: saved.voice || null, deaf: !!saved.deaf, ip: saved.ip || '',
      send: (d) => ws.send(d),
      close: (code, reason) => { try { ws.close(code, reason); } catch (_) {} },
      persist: () => { try { ws.serializeAttachment({ user: c.user, voice: c.voice, deaf: c.deaf, ip: c.ip }); } catch (_) {} },
    };
    this.conns.set(ws, c);
    return c;
  }

  async fetch(request) {
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    const c = this.conn(server, { ip: request.headers.get('x-turnip-ip') || '' });
    c.persist();
    this.hub.open(c);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    const c = this.conns.get(ws) || this.conn(ws, ws.deserializeAttachment() || {});
    if (typeof message === 'string') await this.hub.message(c, message, false);
    else await this.hub.message(c, new Uint8Array(message), true);
  }

  async webSocketClose(ws) { this.drop(ws); }
  async webSocketError(ws) { this.drop(ws); }
  drop(ws) {
    const c = this.conns.get(ws); if (!c) return;
    this.conns.delete(ws); this.hub.close(c);
  }
}
