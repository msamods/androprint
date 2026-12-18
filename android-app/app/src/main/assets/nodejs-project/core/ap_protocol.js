/**
 * ANDROPRINT v3.0 - AP/1 Protocol Engine, Per-Printer Serial Queue & Pairing
 * =========================================================================
 * - Versioned AP/1 envelope & state machine:
 *   RECEIVED -> VALIDATED -> QUEUED -> PRINTING -> COMPLETED | FAILED | UNKNOWN | PARTIAL_SUCCESS
 * - Per-printer serial FIFO queues (prevents interleaved ESC/POS bytes on same printer)
 * - Cross-printer parallel execution
 * - Idempotency key deduplication
 * - Short-lived one-time pairing codes -> scoped revocable bearer tokens
 * - androprint:// custom URI parser & builder
 */

const crypto = require('crypto');

const JOB_STATES = {
  RECEIVED: 'RECEIVED',
  VALIDATED: 'VALIDATED',
  QUEUED: 'QUEUED',
  PRINTING: 'PRINTING',
  COMPLETED: 'COMPLETED',
  FAILED: 'FAILED',
  UNKNOWN: 'UNKNOWN',
  PARTIAL_SUCCESS: 'PARTIAL_SUCCESS',
  CANCELLED: 'CANCELLED'
};

class APProtocolEngine {
  constructor(db, logger = null, broadcastFn = null) {
    this.db = db;
    this.logger = logger;
    this.broadcast = broadcastFn || (() => {});
    // Map<printerId, Promise> for per-printer serial FIFO chaining
    this.printerQueues = new Map();
    // Map<jobId, { cancelled: boolean }>
    this.activeFlags = new Map();
    // Map<pairingCode, { code, expiresAt, scopes, allowedPrinters, createdAt }>
    this.pairingCodes = new Map();
    // Replay protection cache: Map<nonce, expiresAt>
    this.seenNonces = new Map();
  }

  hashToken(rawToken) {
    return crypto.createHash('sha256').update(String(rawToken)).digest('hex');
  }

  /* ============ PAIRING & SCOPED TOKENS ============ */

  createPairingSession({ ttlSeconds = 300, scopes = ['print'], allowedPrinters = ['*'], canDrawer = false } = {}) {
    // 6-digit uppercase alphanumeric code
    const code = crypto.randomBytes(3).toString('hex').toUpperCase();
    const expiresAt = Date.now() + ttlSeconds * 1000;
    const session = {
      code,
      expiresAt,
      scopes,
      allowedPrinters,
      canDrawer: Boolean(canDrawer),
      createdAt: new Date().toISOString()
    };
    this.pairingCodes.set(code, session);
    return session;
  }

  redeemPairingCode(code, clientName = 'POS Web Client') {
    const normalized = String(code || '').trim().toUpperCase();
    const session = this.pairingCodes.get(normalized);
    if (!session) {
      return { success: false, error: 'Invalid or already used pairing code' };
    }
    if (Date.now() > session.expiresAt) {
      this.pairingCodes.delete(normalized);
      return { success: false, error: 'Pairing code expired' };
    }

    this.pairingCodes.delete(normalized);

    const clientId = 'cli_' + crypto.randomBytes(4).toString('hex');
    const rawToken = 'ap_live_' + crypto.randomBytes(24).toString('hex');
    const tokenHash = this.hashToken(rawToken);

    const clientRecord = {
      id: clientId,
      name: clientName,
      token_hash: tokenHash,
      scopes: session.scopes,
      allowedPrinters: session.allowedPrinters,
      can_drawer: session.canDrawer,
      can_buzzer: true,
      enabled: true,
      revoked: false
    };

    if (this.db && this.db.ready) {
      this.db.upsertClient(clientRecord);
    }

    return {
      success: true,
      clientId,
      token: rawToken,
      scopes: session.scopes,
      allowedPrinters: session.allowedPrinters,
      canDrawer: session.canDrawer
    };
  }

  verifyNonce(nonce, timestamp) {
    if (!nonce) return true; // Optional for legacy callers
    const now = Date.now();
    // Cleanup expired nonces
    for (const [k, exp] of this.seenNonces.entries()) {
      if (exp < now) this.seenNonces.delete(k);
    }
    if (timestamp && Math.abs(now - Number(timestamp)) > 5 * 60 * 1000) {
      return false;
    }
    if (this.seenNonces.has(nonce)) {
      return false;
    }
    this.seenNonces.set(nonce, now + 5 * 60 * 1000);
    return true;
  }

  canClientAccessPrinter(client, printerId, action = 'print') {
    if (!client) return true; // Auth disabled
    if (client.revoked || !client.enabled) return false;
    if (action === 'drawer' && !client.can_drawer) return false;
    const allowed = client.allowedPrinters || ['*'];
    if (allowed.includes('*')) return true;
    return allowed.includes(printerId);
  }

  /* ============ JOB QUEUE & IDEMPOTENCY ============ */

  checkIdempotency(idempotencyKey) {
    if (!idempotencyKey || !this.db || !this.db.ready) return null;
    return this.db.getJobByIdempotencyKey(idempotencyKey);
  }

  createJobRecord({ jobId, idempotencyKey, printerId, clientId, documentType, payload }) {
    const id = jobId || 'job_' + crypto.randomBytes(6).toString('hex');
    const record = {
      job_id: id,
      idempotency_key: idempotencyKey || null,
      printer_id: printerId || 'default',
      client_id: clientId || 'anonymous',
      document_type: documentType || 'receipt',
      status: JOB_STATES.RECEIVED,
      attempts: 0,
      payload
    };
    if (this.db && this.db.ready) {
      this.db.upsertJob(record);
    }
    this.activeFlags.set(id, { cancelled: false });
    this._emitJobState(id, JOB_STATES.RECEIVED, printerId);
    return id;
  }

  updateJobState(jobId, status, extra = {}) {
    if (this.db && this.db.ready) {
      const existing = this.db.getJobById(jobId);
      if (existing) {
        this.db.upsertJob({
          ...existing,
          status,
          attempts: extra.attempts !== undefined ? extra.attempts : existing.attempts,
          result: extra.result !== undefined ? extra.result : existing.result,
          error_reason: extra.errorReason !== undefined ? extra.errorReason : existing.error_reason
        });
      }
    }
    this._emitJobState(jobId, status, extra.printerId, extra);
  }

  cancelJob(jobId) {
    const flag = this.activeFlags.get(jobId);
    if (flag) flag.cancelled = true;
    const job = this.db && this.db.ready ? this.db.getJobById(jobId) : null;
    if (!job) return { success: false, error: 'Job not found' };
    if ([JOB_STATES.COMPLETED, JOB_STATES.FAILED, JOB_STATES.UNKNOWN].includes(job.status)) {
      return { success: false, error: `Cannot cancel job in state ${job.status}` };
    }
    this.updateJobState(jobId, JOB_STATES.CANCELLED, { errorReason: 'Cancelled by client' });
    return { success: true, jobId, status: JOB_STATES.CANCELLED };
  }

  /**
   * Enqueues work onto a printer-specific serial FIFO queue.
   * Different printers run concurrently; same printer never interleaves.
   */
  enqueueForPrinter(printerId, jobId, workerFn) {
    const key = printerId || 'default';
    this.updateJobState(jobId, JOB_STATES.QUEUED, { printerId: key });

    const prev = this.printerQueues.get(key) || Promise.resolve();
    const next = prev
      .catch(() => {})
      .then(async () => {
        const flag = this.activeFlags.get(jobId);
        if (flag && flag.cancelled) {
          return { success: false, jobId, status: JOB_STATES.CANCELLED };
        }
        this.updateJobState(jobId, JOB_STATES.PRINTING, { printerId: key, attempts: 1 });
        try {
          const result = await workerFn();
          if (result && result.unknown) {
            this.updateJobState(jobId, JOB_STATES.UNKNOWN, {
              printerId: key,
              result,
              errorReason: result.error || 'Write sent but acknowledgment lost'
            });
          } else if (result && result.success === false) {
            this.updateJobState(jobId, JOB_STATES.FAILED, {
              printerId: key,
              result,
              errorReason: result.error || 'Print failed'
            });
          } else {
            this.updateJobState(jobId, JOB_STATES.COMPLETED, { printerId: key, result });
          }
          return result;
        } catch (err) {
          const isUnknown = /ECONNRESET|ETIMEDOUT|EPIPE/i.test(err.code || err.message || '');
          const finalState = isUnknown ? JOB_STATES.UNKNOWN : JOB_STATES.FAILED;
          this.updateJobState(jobId, finalState, {
            printerId: key,
            errorReason: err.message
          });
          throw err;
        } finally {
          this.activeFlags.delete(jobId);
        }
      });

    this.printerQueues.set(key, next);
    return next;
  }

  _emitJobState(jobId, status, printerId, extra = {}) {
    this.broadcast({
      type: 'ap_job_state',
      protocol: 'AP/1',
      jobId,
      printerId,
      status,
      timestamp: new Date().toISOString(),
      ...extra
    });
  }

  /* ============ CUSTOM URI (androprint://) ============ */

  static buildUri(action, params = {}) {
    const qs = new URLSearchParams(params).toString();
    return `androprint://${action}${qs ? '?' + qs : ''}`;
  }

  static parseUri(uriString) {
    try {
      const parsed = new URL(uriString);
      if (parsed.protocol !== 'androprint:') return null;
      const action = parsed.hostname || parsed.pathname.replace(/^\/+/, '');
      const params = {};
      for (const [k, v] of parsed.searchParams.entries()) {
        params[k] = v;
      }
      return { scheme: 'androprint', action, params };
    } catch {
      return null;
    }
  }
}

APProtocolEngine.STATES = JOB_STATES;
module.exports = APProtocolEngine;
