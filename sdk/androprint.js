/**
 * AndroPrint Client SDK v3.0.0
 * ============================
 * Official Universal SDK for AndroPrint AP/1 Print Platform
 *
 * Supports:
 * - Local LAN HTTP / HTTPS (http://ip:port/api/v1, https://androprint.local:port/v1)
 * - Cloud MQTT Pub/Sub & Backend Socket Relay
 * - Built-in Browser Mock Mode (mode: 'mock') for testing without hardware
 * - Scoped Bearer Token (from QR/Code Pairing) & legacy Client PIN auth
 * - Idempotency keys, Parallel/Sequential Multi-Printer Batching, NLM Diagnostics
 * - androprint:// Custom URI parsing
 */

(function (root, factory) {
  if (typeof define === 'function' && define.amd) {
    define([], factory);
  } else if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AndroPrint = factory();
  }
}(typeof self !== 'undefined' ? self : this, function () {

  class AndroPrint {
    constructor(config = {}) {
      this.baseUrl = (config.baseUrl || '').replace(/\/+$/, '');
      this.clientId = config.clientId || 'default';
      this.printKey = config.printKey || config.pin || '';
      this.token = config.token || '';
      this.pairCode = config.pairCode || config.serverId || config.deviceId || '';
      this.broker = config.broker || 'mqtt://broker.hivemq.com:1883';
      this.topicPrefix = config.topicPrefix || 'androprint';
      this.timeout = config.timeout || 10000;
      this.printerProfile = config.printerProfile || 'thermal-80mm';
      this.mqttClient = null;
      this._listeners = new Map();
      this._mockJobs = new Map();

      if (config.mode) {
        this.mode = config.mode;
      } else if (this.pairCode && !this.baseUrl) {
        this.mode = 'mqtt';
      } else {
        this.mode = 'auto';
      }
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

    on(event, handler) {
      if (!this._listeners.has(event)) this._listeners.set(event, new Set());
      this._listeners.get(event).add(handler);
      return () => this.off(event, handler);
    }

    off(event, handler) {
      const set = this._listeners.get(event);
      if (set) set.delete(handler);
    }

    _emit(event, payload) {
      const set = this._listeners.get(event);
      if (!set) return;
      for (const fn of set) {
        try { fn(payload); } catch {}
      }
    }

    async connect() {
      if (this.mode === 'mock') {
        this._emit('connected', { mode: 'mock', profile: this.printerProfile });
        return { success: true, mode: 'mock', status: 'online' };
      }
      if (this.baseUrl) {
        try {
          const status = await this.getStatus();
          this._emit('connected', { mode: 'http', status });
          return { success: true, mode: 'http', status };
        } catch (err) {
          if (this.mode === 'auto' && this.pairCode) {
            await this._getMqttClient();
            this._emit('connected', { mode: 'mqtt', pairCode: this.pairCode });
            return { success: true, mode: 'mqtt' };
          }
          throw err;
        }
      }
      if (this.pairCode) {
        await this._getMqttClient();
        this._emit('connected', { mode: 'mqtt', pairCode: this.pairCode });
        return { success: true, mode: 'mqtt' };
      }
      throw new Error('AndroPrint: baseUrl or pairCode required to connect');
    }

    async pairWithCode(code, clientName = 'Web POS Client') {
      const res = await this._request('/api/v1/pair', { code, clientName }, 'POST');
      if (res && res.token) {
        this.token = res.token;
        this.clientId = res.clientId;
      }
      return res;
    }

    async _request(endpoint, body = null, method = 'POST') {
      if (!this.baseUrl) {
        throw new Error('AndroPrint: baseUrl is required for HTTP mode (e.g. http://192.168.1.100:3000)');
      }

      const headers = { 'Content-Type': 'application/json' };
      if (this.token) {
        headers['Authorization'] = `Bearer ${this.token}`;
      } else {
        headers['x-client-id'] = this.clientId;
        headers['x-print-key'] = this.printKey;
      }

      const options = { method, headers };
      if (body && (method === 'POST' || method === 'PUT')) {
        options.body = JSON.stringify(body);
      }

      const url = `${this.baseUrl}${endpoint.startsWith('/') ? '' : '/'}${endpoint}`;
      const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
      let timer = null;
      if (controller) {
        options.signal = controller.signal;
        timer = setTimeout(() => controller.abort(), this.timeout);
      }

      try {
        const response = await fetch(url, options);
        const text = await response.text();
        let data;
        try { data = JSON.parse(text); } catch { data = { raw: text }; }
        if (!response.ok) {
          const errorMsg = data.error || data.message || `HTTP ${response.status}: ${response.statusText}`;
          throw new Error(`AndroPrint Error: ${errorMsg}`);
        }
        return data;
      } finally {
        if (timer) clearTimeout(timer);
      }
    }

    async _getMqttClient() {
      if (this.mqttClient && this.mqttClient.connected) return this.mqttClient;
      let mqttLib;
      if (typeof window !== 'undefined' && window.mqtt) {
        mqttLib = window.mqtt;
      } else if (typeof require === 'function') {
        mqttLib = require('mqtt');
      } else {
        throw new Error('AndroPrint: MQTT library not found.');
      }

      return new Promise((resolve, reject) => {
        const client = mqttLib.connect(this.broker, {
          clientId: `androprint_client_${Math.random().toString(16).substring(2, 8)}`,
          clean: true,
          connectTimeout: 8000
        });
        client.on('connect', () => { this.mqttClient = client; resolve(client); });
        client.on('error', (err) => reject(new Error(`AndroPrint MQTT Connect Error: ${err.message}`)));
      });
    }

    async _publishMqtt(subTopic, payload) {
      if (!this.pairCode) throw new Error('AndroPrint: pairCode (or deviceId) is required for MQTT mode.');
      const client = await this._getMqttClient();
      const topic = `${this.topicPrefix}/${this.pairCode}/${subTopic}`;
      const payloadStr = typeof payload === 'string' ? payload : JSON.stringify(payload);
      return new Promise((resolve, reject) => {
        client.publish(topic, payloadStr, { qos: 1 }, (err) => {
          if (err) return reject(err);
          resolve({ success: true, mode: 'mqtt', topic });
        });
      });
    }

    async _sendWithAutoFallback(httpEndpoint, mqttSubTopic, payload) {
      if (this.mode === 'mock') {
        return this._simulateMockPrint(payload);
      }
      if (this.mode === 'mqtt') {
        return this._publishMqtt(mqttSubTopic, payload);
      }
      if (this.mode === 'http') {
        return this._request(httpEndpoint, payload, 'POST');
      }
      // mode === 'auto': prefer LAN HTTP/HTTPS, fallback to MQTT only if baseUrl fails
      if (this.baseUrl) {
        try {
          return await this._request(httpEndpoint, payload, 'POST');
        } catch (err) {
          if (this.pairCode) {
            return this._publishMqtt(mqttSubTopic, payload);
          }
          throw err;
        }
      }
      return this._publishMqtt(mqttSubTopic, payload);
    }

    _simulateMockPrint(payload) {
      const jobId = 'mock_' + Math.random().toString(16).slice(2, 10);
      const preview = [
        '================ MOCK RECEIPT ================',
        `PROFILE: ${this.printerProfile} | JOB: ${jobId}`,
        '----------------------------------------------',
        payload.text || JSON.stringify(payload.data || payload, null, 2),
        '=============================================='
      ].join('\n');
      const result = { success: true, mode: 'mock', jobId, status: 'COMPLETED', preview };
      this._mockJobs.set(jobId, result);
      this._emit('mock_print', result);
      return result;
    }

    async print(options = {}) {
      const payload = {
        protocol: 'AP/1',
        idempotencyKey: options.idempotencyKey || `idem_${Date.now()}_${Math.random().toString(16).slice(2, 8)}`,
        ...options
      };
      return this._sendWithAutoFallback('/api/v1/print', 'print', payload);
    }

    async printToMany({ printers = [], mode = 'parallel', data = {}, text = '', idempotencyKey = null } = {}) {
      if (this.mode === 'mock') {
        const results = printers.map((p) => this._simulateMockPrint({ printer: p, data, text }));
        return { success: true, mode: 'mock', status: 'COMPLETED', results };
      }
      return this._request('/api/v1/print/batch', { printers, mode, data, text, idempotencyKey }, 'POST');
    }

    async routeOrder(order = {}) {
      return this._sendWithAutoFallback('/api/print/route', 'route', order);
    }

    async printHtml(html, options = {}) {
      return this._request('/api/print/html', { html, ...options });
    }

    async printPdf(pdfBase64, options = {}) {
      return this._request('/api/print/pdf', { pdfBase64, ...options });
    }

    async printTemplate(templateIdOrObject, variables = {}, options = {}) {
      const payload = { variables, ...options };
      if (typeof templateIdOrObject === 'string') payload.templateId = templateIdOrObject;
      else payload.template = templateIdOrObject;
      return this._request('/api/template/render-and-print', payload);
    }

    async kickDrawer(printerId = null) {
      return this._sendWithAutoFallback('/api/printer/drawer-kick', 'print', { printerId, drawerKick: true, cut: false });
    }

    async soundBuzzer(printerId = null, count = 2) {
      return this._sendWithAutoFallback('/api/printer/buzzer', 'print', { printerId, buzzer: true, count, cut: false });
    }

    async printUpi(printerId, upiDetails, options = {}) {
      return this._request('/api/printer/qr', { printerId, qr: { upi: upiDetails }, ...options });
    }

    async cut(printerId, mode = 'full', feed = 3) {
      return this._request('/api/printer/cut', { printerId, mode, feed });
    }

    async getPrinters() {
      return this._request('/api/v1/printers', null, 'GET');
    }

    async discoverPrinters(subnet = null) {
      return this._request('/api/v1/printers/discover', { subnets: subnet ? [subnet] : null }, 'POST');
    }

    async diagnosePrinter(printerId) {
      return this._request(`/api/v1/diagnostics/printer/${encodeURIComponent(printerId)}`, null, 'GET');
    }

    async getStatus() {
      return this._request('/api/v1/status', null, 'GET');
    }

    async getJobs(limit = 50) {
      return this._request(`/api/v1/jobs?limit=${limit}`, null, 'GET');
    }

    async getJobStatus(jobId) {
      if (this.mode === 'mock') return this._mockJobs.get(jobId) || null;
      return this._request(`/api/v1/jobs/${encodeURIComponent(jobId)}`, null, 'GET');
    }

    async cancelJob(jobId) {
      return this._request(`/api/v1/jobs/${encodeURIComponent(jobId)}/cancel`, {}, 'POST');
    }

    disconnect() {
      if (this.mqttClient) {
        try { this.mqttClient.end(true); } catch {}
        this.mqttClient = null;
      }
      this._emit('disconnected', {});
    }
  }

  return AndroPrint;
}));
