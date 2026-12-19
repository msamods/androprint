/**
 * ANDROPRINT v3.0 - Universal /api/v1 & /v1 API Router
 * ====================================================
 * Provides:
 * - /api/v1/* and /v1/* aliases (works with http://system-ip:port/api/v1/,
 *   https://system-ip:port/api/v1/, and https://androprint.local:port/v1/)
 * - AP/1 Print & Batch Print (parallel / sequential) with Idempotency
 * - Pairing & Scoped Revocable Client Tokens
 * - NLM Layered Diagnostics & Multi-Subnet Discovery
 * - Virtual Printer Lab (80mm / 58mm / A4 simulation & error injection)
 * - Visual Workflows CRUD & Execution
 * - Settings toggles (enableCustomProtocol for androprint://, enableMdns, useSsl, backendSocketUrl)
 * - Cloud Socket Relay status & reconnect
 */

const express = require('express');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const APProtocolEngine = require('./ap_protocol');
const { regenerateSSLCertificates, getLocalIpAddresses } = require('../generate-ssl');

function mountV1Platform(app, ctx) {
  const {
    baseDir,
    db,
    ap,
    nlm,
    virtualLab,
    cloudSocket,
    mdns,
    authRequired,
    getServerInfo,
    executeLocalPrint,
    executeLocalRoute,
    loadPrintersCompat,
    savePrintersCompat,
    broadcast
  } = ctx;

  const router = express.Router();

  /* ============ STATUS & HEALTH ============ */

  router.get(['/status', '/health'], (req, res) => {
    const info = getServerInfo();
    const printers = db && db.ready ? db.listPrinters({ includeVirtual: true }) : loadPrintersCompat();
    const settings = db && db.ready ? db.getAllSettings(info.defaultSettings) : info.defaultSettings;
    const ips = getLocalIpAddresses();
    const scheme = info.useSsl ? 'https' : 'http';

    res.json({
      success: true,
      protocol: 'AP/1',
      version: '3.0.0',
      deviceId: info.serverId,
      uptimeMs: info.uptimeMs,
      sqliteReady: Boolean(db && db.ready),
      printersTotal: printers.length,
      printersOnline: printers.filter((p) => p.online).length,
      cloudSocket: cloudSocket.getState(),
      mdns: { enabled: Boolean(settings.enableMdns), hostname: 'androprint.local', running: mdns.running },
      customProtocol: {
        enabled: Boolean(settings.enableCustomProtocol),
        scheme: 'androprint://'
      },
      endpoints: {
        http: ips.map((ip) => `http://${ip}:${info.port}/api/v1`),
        https: info.useSsl ? ips.map((ip) => `https://${ip}:${info.port}/api/v1`) : [],
        lanLocal: `${scheme}://androprint.local:${info.port}/v1`,
        customUri: settings.enableCustomProtocol ? `androprint://status?deviceId=${info.serverId}` : null
      }
    });
  });

  /* ============ SETTINGS (PROTOCOL TOGGLES & BACKEND SOCKET) ============ */

  router.get('/settings', (req, res) => {
    const info = getServerInfo();
    const settings = db && db.ready ? db.getAllSettings(info.defaultSettings) : info.defaultSettings;
    res.json({ success: true, settings });
  });

  router.post('/settings', authRequired, (req, res) => {
    const info = getServerInfo();
    const current = db && db.ready ? db.getAllSettings(info.defaultSettings) : { ...info.defaultSettings };
    const body = req.body || {};

    const allowedKeys = [
      'enableCustomProtocol',
      'enableMdns',
      'useSsl',
      'backendSocketEnabled',
      'backendSocketUrl',
      'backendDeviceToken',
      'backendPairCode',
      'healthCheckIntervalMs'
    ];

    const updated = { ...current };
    for (const k of allowedKeys) {
      if (body[k] !== undefined) updated[k] = body[k];
    }

    if (db && db.ready) {
      for (const k of allowedKeys) {
        if (body[k] !== undefined) db.setSetting(k, updated[k]);
      }
    }

    // Apply live toggles
    if (body.enableMdns !== undefined) {
      if (updated.enableMdns) mdns.start();
      else mdns.stop();
    }

    if (
      body.backendSocketEnabled !== undefined ||
      body.backendSocketUrl !== undefined ||
      body.backendDeviceToken !== undefined ||
      body.backendPairCode !== undefined
    ) {
      cloudSocket.configure({
        enabled: updated.backendSocketEnabled,
        url: updated.backendSocketUrl,
        deviceId: info.serverId,
        token: updated.backendDeviceToken,
        pairCode: updated.backendPairCode
      });
    }

    if (body.healthCheckIntervalMs !== undefined) {
      const interval = Math.max(5000, parseInt(updated.healthCheckIntervalMs, 10) || 25000);
      nlm.startHealthMonitor(interval);
    }

    let restartRequired = false;
    if (body.useSsl !== undefined) {
      try {
        const envPath = path.join(baseDir, '.env');
        let env = fs.existsSync(envPath) ? fs.readFileSync(envPath, 'utf8') : '';
        const sslVal = updated.useSsl ? 'true' : 'false';
        if (/^USE_SSL=/m.test(env)) {
          env = env.replace(/^USE_SSL=.*/m, `USE_SSL=${sslVal}`);
        } else {
          env = (env.trim() ? env.trim() + '\n' : '') + `USE_SSL=${sslVal}\n`;
        }
        fs.writeFileSync(envPath, env.trim() + '\n');
        process.env.USE_SSL = sslVal;
        restartRequired = true;
      } catch {}
    }

    broadcast({ type: 'settings_updated', settings: updated });
    res.json({ success: true, settings: updated, restartRequired });
  });

  router.post('/ssl/regenerate', authRequired, (req, res) => {
    const result = regenerateSSLCertificates(baseDir);
    res.json(result);
  });

  /* ============ PRINTERS & ANI DISCOVERY ============ */

  router.get('/printers', (req, res) => {
    const includeVirtual = req.query.includeVirtual !== 'false';
    const printers = db && db.ready
      ? db.listPrinters({ includeVirtual })
      : loadPrintersCompat();
    res.json({ success: true, printers });
  });

  router.post('/printers', authRequired, (req, res) => {
    const p = req.body || {};
    if (!p.id && !p.name) {
      return res.status(400).json({ success: false, error: 'Printer id or name is required' });
    }
    const printer = {
      id: p.id || 'prt_' + crypto.randomBytes(4).toString('hex'),
      name: p.name || p.id,
      connection_type: p.connection_type || p.type || 'network',
      role: (p.role || 'CASHIER').toUpperCase(),
      host: p.host || p.ip || '',
      port: parseInt(p.port || 9100, 10) || 9100,
      paper_width: parseInt(p.paper_width || p.paperWidth || 80, 10) || 80,
      model: p.model || null,
      fallback_printer_id: p.fallback_printer_id || p.fallbackPrinterId || null,
      enabled: p.enabled !== false,
      is_virtual: Boolean(p.is_virtual || p.connection_type === 'virtual')
    };

    if (db && db.ready) db.upsertPrinter(printer);
    const list = loadPrintersCompat().filter((x) => x.id !== printer.id);
    list.push({
      ...printer,
      ip: printer.host,
      type: printer.connection_type,
      connection: { ip: printer.host, port: printer.port }
    });
    savePrintersCompat(list);

    res.json({ success: true, printer });
  });

  router.put('/printers/:id', authRequired, (req, res) => {
    const id = req.params.id;
    const existing = db && db.ready ? db.getPrinter(id) : loadPrintersCompat().find((x) => x.id === id);
    if (!existing) {
      return res.status(404).json({ success: false, error: 'Printer not found' });
    }
    const merged = { ...existing, ...req.body, id };
    if (db && db.ready) db.upsertPrinter(merged);
    res.json({ success: true, printer: merged });
  });

  router.delete('/printers/:id', authRequired, (req, res) => {
    const id = req.params.id;
    if (db && db.ready) db.deletePrinter(id);
    const list = loadPrintersCompat().filter((x) => x.id !== id);
    savePrintersCompat(list);
    res.json({ success: true, deleted: id });
  });

  router.post('/printers/discover', authRequired, async (req, res) => {
    const { subnets, ports, timeoutMs } = req.body || {};
    const result = await nlm.discoverPrinters({ subnets, ports, timeoutMs });
    res.json({ success: true, ...result });
  });

  /* ============ NLM DIAGNOSTICS ============ */

  router.get('/diagnostics/printer/:id', async (req, res) => {
    const printer = db && db.ready
      ? db.getPrinter(req.params.id)
      : loadPrintersCompat().find((p) => p.id === req.params.id);
    if (!printer) {
      return res.status(404).json({ success: false, error: 'Printer not found' });
    }
    const report = await nlm.diagnoseTarget({
      name: printer.name,
      host: printer.host || printer.ip,
      port: printer.port || 9100,
      connectionType: printer.connection_type || printer.type || 'network'
    });
    res.json({ success: true, printerId: printer.id, ...report });
  });

  router.post('/diagnostics/connection', async (req, res) => {
    const { host, port, connectionType, name } = req.body || {};
    const report = await nlm.diagnoseTarget({ host, port, connectionType, name });
    res.json({ success: true, ...report });
  });

  /* ============ AP/1 PRINTING & BATCH ============ */

  router.post('/print', authRequired, async (req, res) => {
    const body = req.body || {};
    const idempotencyKey = body.idempotencyKey || req.headers['x-idempotency-key'] || null;

    // Replay / nonce check
    if (!ap.verifyNonce(body.nonce, body.timestamp)) {
      return res.status(409).json({ success: false, error: 'Duplicate or expired request nonce' });
    }

    // Idempotency deduplication
    if (idempotencyKey) {
      const existing = ap.checkIdempotency(idempotencyKey);
      if (existing) {
        return res.json({
          success: true,
          deduplicated: true,
          jobId: existing.job_id,
          status: existing.status,
          result: existing.result
        });
      }
    }

    const targetPrinterId = (body.printer && body.printer.printerId) || body.printerId || 'auto';
    const actionScope = body.drawerKick ? 'drawer' : 'print';
    if (!ap.canClientAccessPrinter(req.apClient, targetPrinterId, actionScope)) {
      return res.status(403).json({ success: false, error: `Client not authorized for ${actionScope} on ${targetPrinterId}` });
    }

    const jobId = ap.createJobRecord({
      jobId: body.jobId,
      idempotencyKey,
      printerId: targetPrinterId,
      clientId: req.apClient ? req.apClient.id : 'anonymous',
      documentType: (body.document && body.document.format) || body.type || 'receipt',
      payload: body
    });

    ap.updateJobState(jobId, APProtocolEngine.STATES.VALIDATED, { printerId: targetPrinterId });

    try {
      const result = await ap.enqueueForPrinter(targetPrinterId, jobId, async () => {
        // Check if target is a Virtual Printer
        const printerRec = db && db.ready ? db.getPrinter(targetPrinterId) : null;
        if (printerRec && (printerRec.is_virtual || printerRec.connection_type === 'virtual')) {
          return virtualLab.simulatePrint(printerRec, body);
        }
        return executeLocalPrint(body, req.apClient);
      });

      const job = db && db.ready ? db.getJobById(jobId) : null;
      return res.json({
        success: result && result.success !== false,
        protocol: 'AP/1',
        jobId,
        status: job ? job.status : APProtocolEngine.STATES.COMPLETED,
        result
      });
    } catch (err) {
      const job = db && db.ready ? db.getJobById(jobId) : null;
      return res.status(500).json({
        success: false,
        protocol: 'AP/1',
        jobId,
        status: job ? job.status : APProtocolEngine.STATES.FAILED,
        error: err.message
      });
    }
  });

  router.post('/print/batch', authRequired, async (req, res) => {
    const { printers = [], mode = 'parallel', data = {}, text = '', idempotencyKey = null } = req.body || {};
    if (!Array.isArray(printers) || printers.length === 0) {
      return res.status(400).json({ success: false, error: 'printers array is required' });
    }

    const runOne = async (target, idx) => {
      const pid = typeof target === 'string' ? target : (target.id || target.printerId);
      const itemKey = idempotencyKey ? `${idempotencyKey}:${pid}:${idx}` : null;
      if (itemKey) {
        const dup = ap.checkIdempotency(itemKey);
        if (dup) return { printerId: pid, jobId: dup.job_id, status: dup.status, deduplicated: true };
      }

      const jobId = ap.createJobRecord({
        idempotencyKey: itemKey,
        printerId: pid,
        clientId: req.apClient ? req.apClient.id : 'anonymous',
        documentType: 'batch',
        payload: { printerId: pid, data, text, ...target }
      });

      try {
        const result = await ap.enqueueForPrinter(pid, jobId, async () => {
          const printerRec = db && db.ready ? db.getPrinter(pid) : null;
          if (printerRec && (printerRec.is_virtual || printerRec.connection_type === 'virtual')) {
            return virtualLab.simulatePrint(printerRec, { text, data, ...target });
          }
          return executeLocalPrint({ printerId: pid, text, data, ...target }, req.apClient);
        });
        const job = db && db.ready ? db.getJobById(jobId) : null;
        return { printerId: pid, jobId, status: job ? job.status : 'COMPLETED', result };
      } catch (err) {
        return { printerId: pid, jobId, status: 'FAILED', error: err.message };
      }
    };

    let results = [];
    if (mode === 'sequential') {
      for (let i = 0; i < printers.length; i++) {
        results.push(await runOne(printers[i], i));
      }
    } else {
      results = await Promise.all(printers.map((p, idx) => runOne(p, idx)));
    }

    const okCount = results.filter((r) => r.status === 'COMPLETED').length;
    const overallStatus = okCount === results.length
      ? APProtocolEngine.STATES.COMPLETED
      : okCount === 0
        ? APProtocolEngine.STATES.FAILED
        : APProtocolEngine.STATES.PARTIAL_SUCCESS;

    res.json({
      success: okCount > 0,
      protocol: 'AP/1',
      mode,
      status: overallStatus,
      results
    });
  });

  router.post('/print/route', authRequired, async (req, res) => {
    const result = await executeLocalRoute(req.body || {}, req.apClient);
    res.json(result);
  });

  /* ============ JOBS ============ */

  router.get('/jobs', (req, res) => {
    const limit = Math.min(200, parseInt(req.query.limit || '50', 10) || 50);
    const jobs = db && db.ready ? db.listJobs(limit) : [];
    res.json({ success: true, jobs });
  });

  router.get('/jobs/:id', (req, res) => {
    const job = db && db.ready ? db.getJobById(req.params.id) : null;
    if (!job) return res.status(404).json({ success: false, error: 'Job not found' });
    res.json({ success: true, job });
  });

  router.post('/jobs/:id/cancel', authRequired, (req, res) => {
    const result = ap.cancelJob(req.params.id);
    res.status(result.success ? 200 : 400).json(result);
  });

  /* ============ PAIRING & CLIENTS ============ */

  router.post('/pair/start', authRequired, (req, res) => {
    const { ttlSeconds, scopes, allowedPrinters, canDrawer } = req.body || {};
    const session = ap.createPairingSession({ ttlSeconds, scopes, allowedPrinters, canDrawer });
    const info = getServerInfo();
    const uri = APProtocolEngine.buildUri('pair', {
      code: session.code,
      deviceId: info.serverId,
      port: info.port
    });
    res.json({
      success: true,
      code: session.code,
      expiresAt: session.expiresAt,
      uri
    });
  });

  router.post('/pair', (req, res) => {
    const { code, clientName } = req.body || {};
    const result = ap.redeemPairingCode(code, clientName || 'Web POS Client');
    if (!result.success) return res.status(400).json(result);
    res.json(result);
  });

  router.get('/clients', (req, res) => {
    const clients = db && db.ready ? db.listClients().map((c) => ({
      ...c,
      token_hash: undefined,
      pin: undefined
    })) : [];
    res.json({ success: true, clients });
  });

  router.post('/clients/:id/revoke', authRequired, (req, res) => {
    if (db && db.ready) db.revokeClient(req.params.id);
    res.json({ success: true, revoked: req.params.id });
  });

  /* ============ VIRTUAL PRINTER LAB ============ */

  router.get('/virtual-printers', (req, res) => {
    res.json({
      success: true,
      states: require('./virtual_lab').STATES,
      printers: virtualLab.listVirtualPrinters()
    });
  });

  router.post('/virtual-printers', authRequired, (req, res) => {
    const p = req.body || {};
    const id = p.id || 'DEV-' + crypto.randomBytes(3).toString('hex').toUpperCase();
    const vp = {
      id,
      name: p.name || `Virtual ${p.paperWidth || 80}mm`,
      connection_type: 'virtual',
      role: (p.role || 'CASHIER').toUpperCase(),
      paper_width: parseInt(p.paperWidth || p.paper_width || 80, 10) || 80,
      model: p.model || 'Virtual ESC/POS',
      is_virtual: true,
      online: true
    };
    if (db && db.ready) db.upsertPrinter(vp);
    virtualLab.setState(id, 'ONLINE');
    res.json({ success: true, printer: vp });
  });

  router.post('/virtual-printers/:id/state', authRequired, (req, res) => {
    const result = virtualLab.setState(req.params.id, req.body && req.body.state);
    res.status(result.success ? 200 : 400).json(result);
  });

  router.get('/virtual-printers/:id/previews', (req, res) => {
    res.json({ success: true, printerId: req.params.id, previews: virtualLab.getPreviews(req.params.id) });
  });

  /* ============ WORKFLOWS ============ */

  router.get('/workflows', (req, res) => {
    const workflows = db && db.ready ? db.listWorkflows() : [];
    res.json({ success: true, workflows });
  });

  router.post('/workflows', authRequired, (req, res) => {
    const wf = req.body || {};
    const record = {
      id: wf.id || 'wf_' + crypto.randomBytes(4).toString('hex'),
      name: wf.name || 'Print Workflow',
      trigger_type: wf.trigger_type || wf.triggerType || 'order_confirmed',
      nodes: Array.isArray(wf.nodes) ? wf.nodes : [],
      enabled: wf.enabled !== false
    };
    if (db && db.ready) db.upsertWorkflow(record);
    res.json({ success: true, workflow: record });
  });

  router.delete('/workflows/:id', authRequired, (req, res) => {
    if (db && db.ready) db.deleteWorkflow(req.params.id);
    res.json({ success: true, deleted: req.params.id });
  });

  router.post('/workflows/:id/execute', authRequired, async (req, res) => {
    const wf = db && db.ready ? db.getWorkflow(req.params.id) : null;
    if (!wf || !wf.enabled) {
      return res.status(404).json({ success: false, error: 'Workflow not found or disabled' });
    }
    const input = req.body || {};
    const log = [];
    for (const node of wf.nodes || []) {
      if (node.type === 'printer' && node.printerId) {
        const printerRec = db && db.ready ? db.getPrinter(node.printerId) : null;
        const jobResult = printerRec && (printerRec.is_virtual || printerRec.connection_type === 'virtual')
          ? await virtualLab.simulatePrint(printerRec, { ...input, template: node.template })
          : await executeLocalPrint({ printerId: node.printerId, ...input, template: node.template }, req.apClient);
        log.push({ nodeId: node.id || node.type, printerId: node.printerId, result: jobResult });
      }
    }
    res.json({ success: true, workflowId: wf.id, executedNodes: log.length, log });
  });

  /* ============ CLOUD SOCKET RELAY ============ */

  router.get('/cloud-socket/status', (req, res) => {
    res.json({ success: true, ...cloudSocket.getState() });
  });

  router.post('/cloud-socket/reconnect', authRequired, (req, res) => {
    cloudSocket.connect();
    res.json({ success: true, ...cloudSocket.getState() });
  });

  /* ============ UPDATE CHECK ============ */

  router.get('/updates/check', async (req, res) => {
    const https = require('https');
    const pkgVersion = require('../package.json').version || '3.0.2';
    try {
      const release = await new Promise((resolve, reject) => {
        const request = https.get(
          'https://api.github.com/repos/msamods/androprint/releases/latest',
          { headers: { 'User-Agent': 'AndroPrint-App' }, timeout: 5000 },
          (resp) => {
            let data = '';
            resp.on('data', (c) => (data += c));
            resp.on('end', () => {
              if (resp.statusCode !== 200) return reject(new Error(`HTTP ${resp.statusCode}`));
              try { resolve(JSON.parse(data)); } catch (e) { reject(e); }
            });
          }
        );
        request.on('error', reject);
        request.on('timeout', () => request.destroy(new Error('Timeout')));
      });

      const latest = String(release.tag_name || '').replace(/^v/i, '');
      const hasUpdate = latest && latest !== pkgVersion && latest.localeCompare(pkgVersion, undefined, { numeric: true }) > 0;
      const assets = Array.isArray(release.assets) ? release.assets : [];
      const exeAsset = assets.find((a) => a.name && a.name.endsWith('.exe'));
      const apkAsset = assets.find((a) => a.name && a.name.endsWith('.apk'));

      res.json({
        success: true,
        currentVersion: pkgVersion,
        latestVersion: latest || pkgVersion,
        hasUpdate,
        releaseUrl: release.html_url || 'https://github.com/msamods/androprint/releases/latest',
        exeUrl: exeAsset ? exeAsset.browser_download_url : null,
        apkUrl: apkAsset ? apkAsset.browser_download_url : null,
        notes: release.body || ''
      });
    } catch (err) {
      res.json({
        success: false,
        currentVersion: pkgVersion,
        hasUpdate: false,
        error: err.message
      });
    }
  });

  // Mount under both /api/v1 and /v1 (supports https://androprint.local/v1/... and http://ip:port/api/v1/...)
  app.use('/api/v1', router);
  app.use('/v1', router);
}

module.exports = mountV1Platform;
