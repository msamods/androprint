/**
 * ANDROPRINT v3.0 - SQLite Persistence Layer (sql.js)
 * ===================================================
 * Provides persistent storage in androprint.db with automatic one-time
 * migration from legacy JSON files (printer.json, clients.json, jobs.json).
 * Falls back gracefully if WASM cannot be loaded.
 */

const fs = require('fs');
const path = require('path');

class AndroPrintDatabase {
  constructor(baseDir = __dirname, logger = null, assetDir = null) {
    this.baseDir = baseDir;
    this.assetDir = assetDir || baseDir;
    this.logger = logger;
    this.dbPath = path.join(baseDir, 'androprint.db');
    this.db = null;
    this.ready = false;
    this._saveTimer = null;
  }

  log(level, msg) {
    if (this.logger && typeof this.logger[level] === 'function') {
      this.logger[level]('SQLITE', msg);
    } else {
      console.log(`[SQLITE] [${level.toUpperCase()}] ${msg}`);
    }
  }

  async init() {
    try {
      const initSqlJs = require('sql.js');
      const wasmCandidates = [
        path.join(this.baseDir, 'sql-wasm.wasm'),
        path.join(this.assetDir, 'sql-wasm.wasm'),
        path.join(this.assetDir, 'node_modules', 'sql.js', 'dist', 'sql-wasm.wasm'),
        path.join(this.baseDir, 'node_modules', 'sql.js', 'dist', 'sql-wasm.wasm'),
        path.join(__dirname, '..', 'node_modules', 'sql.js', 'dist', 'sql-wasm.wasm'),
        path.join(process.cwd(), 'node_modules', 'sql.js', 'dist', 'sql-wasm.wasm')
      ];
      const wasmPath = wasmCandidates.find((p) => fs.existsSync(p));

      const SQL = await initSqlJs(
        wasmPath ? { locateFile: () => wasmPath } : undefined
      );

      if (fs.existsSync(this.dbPath)) {
        const buffer = fs.readFileSync(this.dbPath);
        this.db = new SQL.Database(buffer);
      } else {
        this.db = new SQL.Database();
      }

      this._createSchema();
      this._migrateLegacyJsonIfNeeded();
      this.persistNow();
      this.ready = true;
      this.log('info', `SQLite database ready at ${this.dbPath}`);
      return true;
    } catch (err) {
      this.log('warn', `SQLite initialization fallback (${err.message})`);
      this.ready = false;
      return false;
    }
  }

  _createSchema() {
    this.db.run(`
      CREATE TABLE IF NOT EXISTS printers (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        connection_type TEXT NOT NULL DEFAULT 'network',
        role TEXT DEFAULT 'CASHIER',
        host TEXT,
        port INTEGER DEFAULT 9100,
        paper_width INTEGER DEFAULT 80,
        model TEXT,
        capabilities_json TEXT DEFAULT '{}',
        fallback_printer_id TEXT,
        enabled INTEGER DEFAULT 1,
        is_virtual INTEGER DEFAULT 0,
        online INTEGER DEFAULT 0,
        last_seen TEXT,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP,
        updated_at TEXT DEFAULT CURRENT_TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS printer_roles (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        role TEXT NOT NULL,
        printer_id TEXT NOT NULL,
        priority INTEGER DEFAULT 1,
        UNIQUE(role, printer_id)
      );

      CREATE TABLE IF NOT EXISTS print_jobs (
        job_id TEXT PRIMARY KEY,
        idempotency_key TEXT UNIQUE,
        printer_id TEXT,
        client_id TEXT,
        document_type TEXT,
        status TEXT NOT NULL,
        attempts INTEGER DEFAULT 0,
        payload_json TEXT,
        result_json TEXT,
        error_reason TEXT,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP,
        updated_at TEXT DEFAULT CURRENT_TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS clients (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        pin TEXT,
        token_hash TEXT,
        scopes_json TEXT DEFAULT '["print"]',
        allowed_printers_json TEXT DEFAULT '["*"]',
        can_drawer INTEGER DEFAULT 1,
        can_buzzer INTEGER DEFAULT 1,
        enabled INTEGER DEFAULT 1,
        revoked INTEGER DEFAULT 0,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS workflows (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        trigger_type TEXT NOT NULL DEFAULT 'order_confirmed',
        nodes_json TEXT NOT NULL DEFAULT '[]',
        enabled INTEGER DEFAULT 1,
        created_at TEXT DEFAULT CURRENT_TIMESTAMP,
        updated_at TEXT DEFAULT CURRENT_TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS settings (
        key TEXT PRIMARY KEY,
        value_json TEXT NOT NULL,
        updated_at TEXT DEFAULT CURRENT_TIMESTAMP
      );
    `);
  }

  _migrateLegacyJsonIfNeeded() {
    const migrated = this.getSetting('legacy_json_migrated', false);
    if (migrated) return;

    // 1. Migrate printer.json
    const printerFile = path.join(this.baseDir, 'printer.json');
    if (fs.existsSync(printerFile)) {
      try {
        const raw = JSON.parse(fs.readFileSync(printerFile, 'utf8'));
        const list = Array.isArray(raw) ? raw : (raw.printers || []);
        for (const p of list) {
          if (p && p.id) this.upsertPrinter(p);
        }
      } catch (e) {
        this.log('warn', `Legacy printer.json migration skipped: ${e.message}`);
      }
    }

    // 2. Migrate clients.json
    const clientFile = path.join(this.baseDir, 'clients.json');
    if (fs.existsSync(clientFile)) {
      try {
        const raw = JSON.parse(fs.readFileSync(clientFile, 'utf8'));
        const list = Array.isArray(raw) ? raw : (raw.clients || []);
        for (const c of list) {
          if (c && c.id) this.upsertClient(c);
        }
      } catch (e) {
        this.log('warn', `Legacy clients.json migration skipped: ${e.message}`);
      }
    }

    // 3. Migrate jobs.json
    const jobsFile = path.join(this.baseDir, 'jobs.json');
    if (fs.existsSync(jobsFile)) {
      try {
        const raw = JSON.parse(fs.readFileSync(jobsFile, 'utf8'));
        const list = Array.isArray(raw) ? raw : [];
        for (const j of list.slice(-200)) {
          this.upsertJob({
            job_id: j.id || j.jobId || `job-${Date.now()}-${Math.random().toString(16).slice(2, 6)}`,
            idempotency_key: j.idempotencyKey || null,
            printer_id: j.printerId || j.printer || 'default',
            client_id: j.clientId || 'legacy',
            document_type: j.type || 'receipt',
            status: (j.status || 'COMPLETED').toUpperCase(),
            attempts: j.attempts || 1,
            payload_json: JSON.stringify(j),
            error_reason: j.error || null,
            created_at: j.timestamp || new Date().toISOString()
          });
        }
      } catch (e) {
        this.log('warn', `Legacy jobs.json migration skipped: ${e.message}`);
      }
    }

    this.setSetting('legacy_json_migrated', true);
  }

  scheduleSave() {
    if (!this.db) return;
    if (this._saveTimer) clearTimeout(this._saveTimer);
    this._saveTimer = setTimeout(() => this.persistNow(), 250);
  }

  persistNow() {
    if (!this.db) return;
    try {
      const data = this.db.export();
      fs.writeFileSync(this.dbPath, Buffer.from(data));
    } catch (e) {
      this.log('error', `Failed to persist SQLite DB: ${e.message}`);
    }
  }

  _all(sql, params = []) {
    if (!this.ready && !this.db) return [];
    const stmt = this.db.prepare(sql);
    stmt.bind(params);
    const rows = [];
    while (stmt.step()) {
      rows.push(stmt.getAsObject());
    }
    stmt.free();
    return rows;
  }

  _get(sql, params = []) {
    const rows = this._all(sql, params);
    return rows.length ? rows[0] : null;
  }

  _run(sql, params = []) {
    if (!this.ready && !this.db) return;
    this.db.run(sql, params);
    this.scheduleSave();
  }

  /* ============ SETTINGS ============ */

  getSetting(key, defaultValue = null) {
    if (!this.db) return defaultValue;
    const row = this._get('SELECT value_json FROM settings WHERE key = ?', [key]);
    if (!row) return defaultValue;
    try {
      return JSON.parse(row.value_json);
    } catch {
      return defaultValue;
    }
  }

  setSetting(key, value) {
    if (!this.db) return;
    this._run(
      `INSERT INTO settings (key, value_json, updated_at) VALUES (?, ?, CURRENT_TIMESTAMP)
       ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, updated_at = CURRENT_TIMESTAMP`,
      [key, JSON.stringify(value)]
    );
  }

  getAllSettings(defaults = {}) {
    if (!this.db) return { ...defaults };
    const rows = this._all('SELECT key, value_json FROM settings');
    const out = { ...defaults };
    for (const r of rows) {
      try { out[r.key] = JSON.parse(r.value_json); } catch {}
    }
    return out;
  }

  /* ============ PRINTERS ============ */

  listPrinters({ includeVirtual = true } = {}) {
    const sql = includeVirtual
      ? 'SELECT * FROM printers ORDER BY created_at ASC'
      : 'SELECT * FROM printers WHERE is_virtual = 0 ORDER BY created_at ASC';
    return this._all(sql).map((r) => ({
      ...r,
      enabled: Boolean(r.enabled),
      is_virtual: Boolean(r.is_virtual),
      online: Boolean(r.online),
      capabilities: safeJsonParse(r.capabilities_json, {})
    }));
  }

  getPrinter(id) {
    const r = this._get('SELECT * FROM printers WHERE id = ?', [id]);
    if (!r) return null;
    return {
      ...r,
      enabled: Boolean(r.enabled),
      is_virtual: Boolean(r.is_virtual),
      online: Boolean(r.online),
      capabilities: safeJsonParse(r.capabilities_json, {})
    };
  }

  upsertPrinter(p) {
    const host = p.host || p.ip || '';
    const connType = p.connection_type || p.type || 'network';
    const width = parseInt(p.paper_width || p.paperWidth || p.width || 80, 10) || 80;
    const port = parseInt(p.port || 9100, 10) || 9100;
    this._run(
      `INSERT INTO printers (id, name, connection_type, role, host, port, paper_width, model, capabilities_json, fallback_printer_id, enabled, is_virtual, online, last_seen, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
       ON CONFLICT(id) DO UPDATE SET
         name = excluded.name,
         connection_type = excluded.connection_type,
         role = excluded.role,
         host = excluded.host,
         port = excluded.port,
         paper_width = excluded.paper_width,
         model = excluded.model,
         capabilities_json = excluded.capabilities_json,
         fallback_printer_id = excluded.fallback_printer_id,
         enabled = excluded.enabled,
         is_virtual = excluded.is_virtual,
         online = excluded.online,
         last_seen = COALESCE(excluded.last_seen, printers.last_seen),
         updated_at = CURRENT_TIMESTAMP`,
      [
        p.id,
        p.name || p.id,
        connType,
        (p.role || 'CASHIER').toUpperCase(),
        host,
        port,
        width,
        p.model || null,
        JSON.stringify(p.capabilities || {}),
        p.fallback_printer_id || p.fallbackPrinterId || null,
        p.enabled === false ? 0 : 1,
        p.is_virtual || p.isVirtual ? 1 : 0,
        p.online ? 1 : 0,
        p.last_seen || p.lastSeen || null
      ]
    );
    if (p.role) {
      this._run(
        `INSERT OR IGNORE INTO printer_roles (role, printer_id, priority) VALUES (?, ?, 1)`,
        [String(p.role).toUpperCase(), p.id]
      );
    }
  }

  updatePrinterHealth(id, online) {
    this._run(
      `UPDATE printers SET online = ?, last_seen = CASE WHEN ? = 1 THEN CURRENT_TIMESTAMP ELSE last_seen END, updated_at = CURRENT_TIMESTAMP WHERE id = ?`,
      [online ? 1 : 0, online ? 1 : 0, id]
    );
  }

  deletePrinter(id) {
    this._run('DELETE FROM printer_roles WHERE printer_id = ?', [id]);
    this._run('DELETE FROM printers WHERE id = ?', [id]);
  }

  /* ============ JOBS & IDEMPOTENCY ============ */

  getJobById(jobId) {
    const r = this._get('SELECT * FROM print_jobs WHERE job_id = ?', [jobId]);
    return r ? this._formatJob(r) : null;
  }

  getJobByIdempotencyKey(key) {
    if (!key) return null;
    const r = this._get('SELECT * FROM print_jobs WHERE idempotency_key = ?', [key]);
    return r ? this._formatJob(r) : null;
  }

  upsertJob(job) {
    this._run(
      `INSERT INTO print_jobs (job_id, idempotency_key, printer_id, client_id, document_type, status, attempts, payload_json, result_json, error_reason, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP)
       ON CONFLICT(job_id) DO UPDATE SET
         status = excluded.status,
         attempts = excluded.attempts,
         result_json = COALESCE(excluded.result_json, print_jobs.result_json),
         error_reason = excluded.error_reason,
         updated_at = CURRENT_TIMESTAMP`,
      [
        job.job_id || job.jobId,
        job.idempotency_key || job.idempotencyKey || null,
        job.printer_id || job.printerId || null,
        job.client_id || job.clientId || null,
        job.document_type || job.documentType || 'receipt',
        job.status || 'RECEIVED',
        job.attempts || 0,
        job.payload_json || (job.payload ? JSON.stringify(job.payload) : null),
        job.result_json || (job.result ? JSON.stringify(job.result) : null),
        job.error_reason || job.errorReason || null,
        job.created_at || null
      ]
    );
  }

  listJobs(limit = 50) {
    return this._all('SELECT * FROM print_jobs ORDER BY created_at DESC LIMIT ?', [limit]).map((r) =>
      this._formatJob(r)
    );
  }

  clearJobs() {
    this._run('DELETE FROM print_jobs');
  }

  _formatJob(r) {
    return {
      ...r,
      payload: safeJsonParse(r.payload_json, null),
      result: safeJsonParse(r.result_json, null)
    };
  }

  /* ============ CLIENTS & TOKENS ============ */

  listClients() {
    return this._all('SELECT * FROM clients ORDER BY created_at ASC').map((c) => ({
      ...c,
      enabled: Boolean(c.enabled),
      revoked: Boolean(c.revoked),
      can_drawer: Boolean(c.can_drawer),
      can_buzzer: Boolean(c.can_buzzer),
      scopes: safeJsonParse(c.scopes_json, ['print']),
      allowedPrinters: safeJsonParse(c.allowed_printers_json, ['*'])
    }));
  }

  getClientByTokenHash(tokenHash) {
    const c = this._get('SELECT * FROM clients WHERE token_hash = ? AND revoked = 0 AND enabled = 1', [tokenHash]);
    if (!c) return null;
    return {
      ...c,
      enabled: Boolean(c.enabled),
      revoked: Boolean(c.revoked),
      can_drawer: Boolean(c.can_drawer),
      can_buzzer: Boolean(c.can_buzzer),
      scopes: safeJsonParse(c.scopes_json, ['print']),
      allowedPrinters: safeJsonParse(c.allowed_printers_json, ['*'])
    };
  }

  upsertClient(c) {
    this._run(
      `INSERT INTO clients (id, name, pin, token_hash, scopes_json, allowed_printers_json, can_drawer, can_buzzer, enabled, revoked)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         name = excluded.name,
         pin = COALESCE(excluded.pin, clients.pin),
         token_hash = COALESCE(excluded.token_hash, clients.token_hash),
         scopes_json = excluded.scopes_json,
         allowed_printers_json = excluded.allowed_printers_json,
         can_drawer = excluded.can_drawer,
         can_buzzer = excluded.can_buzzer,
         enabled = excluded.enabled,
         revoked = excluded.revoked`,
      [
        c.id,
        c.name || c.id,
        c.pin || null,
        c.token_hash || c.tokenHash || null,
        JSON.stringify(c.scopes || ['print']),
        JSON.stringify(c.allowedPrinters || c.allowed_printers || ['*']),
        c.can_drawer === false || c.canDrawer === false ? 0 : 1,
        c.can_buzzer === false || c.canBuzzer === false ? 0 : 1,
        c.enabled === false ? 0 : 1,
        c.revoked ? 1 : 0
      ]
    );
  }

  revokeClient(id) {
    this._run('UPDATE clients SET revoked = 1, enabled = 0 WHERE id = ?', [id]);
  }

  /* ============ WORKFLOWS ============ */

  listWorkflows() {
    return this._all('SELECT * FROM workflows ORDER BY created_at DESC').map((w) => ({
      ...w,
      enabled: Boolean(w.enabled),
      nodes: safeJsonParse(w.nodes_json, [])
    }));
  }

  getWorkflow(id) {
    const w = this._get('SELECT * FROM workflows WHERE id = ?', [id]);
    if (!w) return null;
    return {
      ...w,
      enabled: Boolean(w.enabled),
      nodes: safeJsonParse(w.nodes_json, [])
    };
  }

  upsertWorkflow(w) {
    this._run(
      `INSERT INTO workflows (id, name, trigger_type, nodes_json, enabled, updated_at)
       VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
       ON CONFLICT(id) DO UPDATE SET
         name = excluded.name,
         trigger_type = excluded.trigger_type,
         nodes_json = excluded.nodes_json,
         enabled = excluded.enabled,
         updated_at = CURRENT_TIMESTAMP`,
      [
        w.id,
        w.name || 'Untitled Workflow',
        w.trigger_type || w.triggerType || 'order_confirmed',
        JSON.stringify(w.nodes || []),
        w.enabled === false ? 0 : 1
      ]
    );
  }

  deleteWorkflow(id) {
    this._run('DELETE FROM workflows WHERE id = ?', [id]);
  }
}

function safeJsonParse(str, fallback) {
  if (!str) return fallback;
  try {
    return JSON.parse(str);
  } catch {
    return fallback;
  }
}

module.exports = AndroPrintDatabase;
