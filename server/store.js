// Key-value storage. Uses Postgres when DATABASE_URL is set, otherwise JSON files in DATA_DIR.
'use strict';
const fs = require('fs');
const path = require('path');

class FileStore {
  constructor(dir) { this.dir = dir; fs.mkdirSync(dir, { recursive: true }); }
  file(k) { return path.join(this.dir, encodeURIComponent(k) + '.json'); }
  async loadAll() {
    const out = new Map();
    for (const f of fs.readdirSync(this.dir)) {
      if (!f.endsWith('.json') || f.startsWith('img%3A') || f.startsWith('asset%3A') || f.startsWith('attc%3A') || f.startsWith('attk%3A')) continue;
      try { out.set(decodeURIComponent(f.slice(0, -5)), JSON.parse(fs.readFileSync(path.join(this.dir, f), 'utf8'))); }
      catch (e) { console.error('skip bad file', f, e.message); }
    }
    return out;
  }
  async get(k) { try { return JSON.parse(fs.readFileSync(this.file(k), 'utf8')); } catch (_) { return null; } }
  async put(k, v) { const f = this.file(k); fs.writeFileSync(f + '.tmp', JSON.stringify(v)); fs.renameSync(f + '.tmp', f); }
  async del(k) { try { fs.unlinkSync(this.file(k)); } catch (_) {} }
}

class PgStore {
  constructor(url) {
    const { Pool } = require('pg');
    const ssl = /sslmode=disable/.test(url) ? false : { rejectUnauthorized: false };
    this.pool = new Pool({ connectionString: url, ssl, max: 3 });
  }
  async loadAll() {
    await this.pool.query('CREATE TABLE IF NOT EXISTS turnip_kv (k text PRIMARY KEY, v jsonb NOT NULL)');
    const r = await this.pool.query("SELECT k, v FROM turnip_kv WHERE k NOT LIKE 'img:%' AND k NOT LIKE 'asset:%' AND k NOT LIKE 'attc:%' AND k NOT LIKE 'attk:%'");
    return new Map(r.rows.map(x => [x.k, x.v]));
  }
  async get(k) { const r = await this.pool.query('SELECT v FROM turnip_kv WHERE k = $1', [k]); return r.rows[0] ? r.rows[0].v : null; }
  async put(k, v) {
    await this.pool.query('INSERT INTO turnip_kv (k, v) VALUES ($1, $2) ON CONFLICT (k) DO UPDATE SET v = EXCLUDED.v', [k, JSON.stringify(v)]);
  }
  async del(k) { await this.pool.query('DELETE FROM turnip_kv WHERE k = $1', [k]); }
}

class Store {
  constructor() {
    this.backend = process.env.DATABASE_URL ? new PgStore(process.env.DATABASE_URL)
      : new FileStore(process.env.DATA_DIR || path.join(__dirname, 'data'));
    this.kind = process.env.DATABASE_URL ? 'postgres' : 'files';
    this.dirty = new Map(); // key -> getter or null (delete)
    this.timer = null;
  }
  async loadAll() { return this.backend.loadAll(); }
  save(k, getter) { this.dirty.set(k, getter); this.schedule(); }
  async get(k) { if (this.dirty.has(k)) { const g = this.dirty.get(k); return g ? g() : null; } return this.backend.get(k); }
  remove(k) { this.dirty.set(k, null); this.schedule(); }
  schedule() { if (!this.timer) this.timer = setTimeout(() => this.flush(), 800); }
  async flush() {
    this.timer = null;
    const batch = [...this.dirty.entries()]; this.dirty.clear();
    for (const [k, g] of batch) {
      try { if (g) await this.backend.put(k, g()); else await this.backend.del(k); }
      catch (e) { console.error('save failed', k, e.message); this.dirty.set(k, g); this.schedule(); }
    }
  }
}
module.exports = { Store };
