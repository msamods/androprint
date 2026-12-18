/**
 * ANDROPRINT v3.0 - Persistent Cloud Socket Relay & LAN mDNS Responder
 * =====================================================================
 * 1. Outbound Backend WebSocket Relay (zero extra npm dependencies):
 *    - Connects from the Hub phone/PC to your Cloud Backend (ws:// or wss://)
 *    - Authenticates with deviceId (SERVER_ID) + deviceToken
 *    - Stays connected with Ping/Pong heartbeat & automatic reconnect
 *    - Receives remote print jobs (e.g. from off-network parcel/delivery users)
 *      and returns AP/1 job status acknowledgments
 * 2. Zero-Hosting LAN mDNS Responder (UDP 224.0.0.251:5353):
 *    - Resolves `androprint.local` -> Hub LAN IP on the local network
 *      so https://androprint.local:PORT/v1/... works without external hosting
 */

const http = require('http');
const https = require('https');
const crypto = require('crypto');
const dgram = require('dgram');
const os = require('os');
const EventEmitter = require('events');

class CloudSocketRelay extends EventEmitter {
  constructor(logger = null) {
    super();
    this.logger = logger;
    this.url = '';
    this.deviceId = '';
    this.token = '';
    this.enabled = false;
    this.status = 'disconnected'; // disconnected | connecting | connected | error
    this.lastError = null;
    this.lastConnectedAt = null;
    this.socket = null;
    this._reconnectTimer = null;
    this._heartbeatTimer = null;
    this._buffer = Buffer.alloc(0);
    this._reconnectAttempt = 0;
  }

  log(level, msg) {
    if (this.logger && typeof this.logger[level] === 'function') {
      this.logger[level]('CLOUD_SOCKET', msg);
    } else {
      console.log(`[CLOUD_SOCKET] [${level.toUpperCase()}] ${msg}`);
    }
  }

  configure({ enabled = false, url = '', deviceId = '', token = '', pairCode = '' }) {
    this.enabled = Boolean(enabled && url);
    this.url = String(url || '').trim();
    this.deviceId = deviceId;
    this.token = token || '';
    this.pairCode = String(pairCode || '').trim();
    if (this.enabled) {
      this.connect();
    } else {
      this.disconnect();
    }
  }

  getState() {
    return {
      enabled: this.enabled,
      status: this.status,
      url: this.url ? this.url.replace(/\/\/([^:]+):([^@]+)@/, '//***:***@') : '',
      deviceId: this.deviceId,
      lastConnectedAt: this.lastConnectedAt,
      lastError: this.lastError
    };
  }

  disconnect() {
    if (this._reconnectTimer) {
      clearTimeout(this._reconnectTimer);
      this._reconnectTimer = null;
    }
    if (this._heartbeatTimer) {
      clearInterval(this._heartbeatTimer);
      this._heartbeatTimer = null;
    }
    if (this.socket) {
      try { this.socket.destroy(); } catch {}
      this.socket = null;
    }
    this.status = 'disconnected';
    this.emit('status', this.getState());
  }

  connect() {
    if (!this.enabled || !this.url) return;
    if (this._reconnectTimer) {
      clearTimeout(this._reconnectTimer);
      this._reconnectTimer = null;
    }
    if (this.socket) {
      try { this.socket.destroy(); } catch {}
      this.socket = null;
    }

    let parsed;
    try {
      parsed = new URL(this.url);
    } catch (err) {
      this.status = 'error';
      this.lastError = 'Invalid WebSocket URL: ' + err.message;
      this.emit('status', this.getState());
      return;
    }

    const isSecure = parsed.protocol === 'wss:' || parsed.protocol === 'https:';
    const port = parsed.port ? parseInt(parsed.port, 10) : (isSecure ? 443 : 80);
    const wsKey = crypto.randomBytes(16).toString('base64');

    this.status = 'connecting';
    this.lastError = null;
    this.emit('status', this.getState());

    const transport = isSecure ? https : http;
    const req = transport.request({
      hostname: parsed.hostname,
      port,
      path: (parsed.pathname || '/') + (parsed.search || ''),
      method: 'GET',
      headers: {
        Connection: 'Upgrade',
        Upgrade: 'websocket',
        'Sec-WebSocket-Key': wsKey,
        'Sec-WebSocket-Version': '13',
        'X-AndroPrint-Device-Id': this.deviceId,
        ...(this.pairCode ? { 'X-AndroPrint-Pair-Code': this.pairCode } : {}),
        ...(this.token ? { Authorization: `Bearer ${this.token}` } : {})
      },
      timeout: 10000
    });

    req.on('upgrade', (res, socket, head) => {
      this.socket = socket;
      this._buffer = head && head.length ? Buffer.from(head) : Buffer.alloc(0);
      this._reconnectAttempt = 0;
      this.status = 'connected';
      this.lastConnectedAt = new Date().toISOString();
      this.lastError = null;
      this.log('info', `Connected to Backend Socket Relay: ${this.url}`);
      this.emit('status', this.getState());

      // Send initial registration envelope
      this.sendJson({
        protocol: 'AP/1',
        type: 'hub_register',
        deviceId: this.deviceId,
        pairCode: this.pairCode || null,
        timestamp: new Date().toISOString()
      });

      this._startHeartbeat();

      socket.on('data', (chunk) => this._onData(chunk));
      socket.on('close', () => {
        this.status = 'disconnected';
        this.emit('status', this.getState());
        this._scheduleReconnect();
      });
      socket.on('error', (err) => {
        this.status = 'error';
        this.lastError = err.message;
        this.emit('status', this.getState());
      });
    });

    req.on('response', (res) => {
      this.status = 'error';
      this.lastError = `Unexpected HTTP ${res.statusCode} during WebSocket upgrade`;
      this.emit('status', this.getState());
      this._scheduleReconnect();
    });

    req.on('error', (err) => {
      this.status = 'error';
      this.lastError = err.message;
      this.emit('status', this.getState());
      this._scheduleReconnect();
    });

    req.on('timeout', () => {
      req.destroy(new Error('WebSocket handshake timeout'));
    });

    req.end();
  }

  _startHeartbeat() {
    if (this._heartbeatTimer) clearInterval(this._heartbeatTimer);
    this._heartbeatTimer = setInterval(() => {
      if (this.status === 'connected' && this.socket && !this.socket.destroyed) {
        this._sendFrame(0x9, Buffer.from('ping'));
      }
    }, 25000);
  }

  _scheduleReconnect() {
    if (!this.enabled) return;
    if (this._heartbeatTimer) {
      clearInterval(this._heartbeatTimer);
      this._heartbeatTimer = null;
    }
    if (this._reconnectTimer) return;
    this._reconnectAttempt = Math.min(this._reconnectAttempt + 1, 6);
    const delayMs = Math.min(30000, 2000 * Math.pow(1.5, this._reconnectAttempt));
    this._reconnectTimer = setTimeout(() => {
      this._reconnectTimer = null;
      this.connect();
    }, delayMs);
  }

  sendJson(obj) {
    if (!this.socket || this.socket.destroyed || this.status !== 'connected') return false;
    const payload = Buffer.from(JSON.stringify(obj), 'utf8');
    this._sendFrame(0x1, payload);
    return true;
  }

  _sendFrame(opcode, payloadBuffer) {
    if (!this.socket || this.socket.destroyed) return;
    const len = payloadBuffer.length;
    const maskKey = crypto.randomBytes(4);
    let header;
    if (len < 126) {
      header = Buffer.alloc(6);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | len;
      maskKey.copy(header, 2);
    } else if (len < 65536) {
      header = Buffer.alloc(8);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 126;
      header.writeUInt16BE(len, 2);
      maskKey.copy(header, 4);
    } else {
      header = Buffer.alloc(14);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 127;
      header.writeBigUInt64BE(BigInt(len), 2);
      maskKey.copy(header, 10);
    }
    const masked = Buffer.alloc(len);
    for (let i = 0; i < len; i++) {
      masked[i] = payloadBuffer[i] ^ maskKey[i % 4];
    }
    try {
      this.socket.write(Buffer.concat([header, masked]));
    } catch {}
  }

  _onData(chunk) {
    this._buffer = Buffer.concat([this._buffer, chunk]);
    while (this._buffer.length >= 2) {
      const b0 = this._buffer[0];
      const b1 = this._buffer[1];
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let payloadLen = b1 & 0x7f;
      let offset = 2;

      if (payloadLen === 126) {
        if (this._buffer.length < 4) return;
        payloadLen = this._buffer.readUInt16BE(2);
        offset = 4;
      } else if (payloadLen === 127) {
        if (this._buffer.length < 10) return;
        payloadLen = Number(this._buffer.readBigUInt64BE(2));
        offset = 10;
      }

      const maskOffset = masked ? 4 : 0;
      if (this._buffer.length < offset + maskOffset + payloadLen) return;

      let payload = this._buffer.slice(offset + maskOffset, offset + maskOffset + payloadLen);
      if (masked) {
        const mask = this._buffer.slice(offset, offset + 4);
        for (let i = 0; i < payload.length; i++) {
          payload[i] ^= mask[i % 4];
        }
      }

      this._buffer = this._buffer.slice(offset + maskOffset + payloadLen);

      if (opcode === 0x8) {
        this.socket.end();
        return;
      } else if (opcode === 0x9) {
        this._sendFrame(0xA, payload); // Pong
      } else if (opcode === 0x1) {
        const text = payload.toString('utf8');
        try {
          const msg = JSON.parse(text);
          this.emit('message', msg);
        } catch {
          this.emit('message', { type: 'raw', text });
        }
      }
    }
  }
}

/**
 * Zero-Hosting Local Network mDNS Responder (androprint.local -> Hub IP)
 */
class MdnsResponder {
  constructor(hostname = 'androprint.local', logger = null) {
    this.hostname = hostname.toLowerCase();
    this.logger = logger;
    this.socket = null;
    this.running = false;
  }

  _getPrimaryIpv4() {
    const ifs = os.networkInterfaces();
    for (const list of Object.values(ifs)) {
      for (const info of list || []) {
        if (info.family === 'IPv4' && !info.internal) return info.address;
      }
    }
    return '127.0.0.1';
  }

  start() {
    if (this.running) return;
    try {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      this.socket = sock;

      sock.on('error', (err) => {
        if (this.logger) this.logger.warn('MDNS', `mDNS responder notice: ${err.message}`);
      });

      sock.on('message', (msg, rinfo) => {
        if (msg.length < 12) return;
        const qdcount = msg.readUInt16BE(4);
        if (qdcount === 0) return;

        // Parse first DNS question name
        let pos = 12;
        const labels = [];
        while (pos < msg.length && msg[pos] !== 0) {
          const len = msg[pos];
          if (len > 63 || pos + 1 + len > msg.length) return;
          labels.push(msg.slice(pos + 1, pos + 1 + len).toString('utf8').toLowerCase());
          pos += 1 + len;
        }
        const qname = labels.join('.');
        if (qname !== this.hostname && qname !== 'androprint') return;

        const ip = this._getPrimaryIpv4();
        const ipBytes = ip.split('.').map((n) => parseInt(n, 10) & 0xff);
        if (ipBytes.length !== 4) return;

        const nameBuf = this._encodeDnsName(this.hostname);
        const resp = Buffer.alloc(12 + nameBuf.length + 10 + 4);
        resp.writeUInt16BE(0, 0); // ID 0 for mDNS
        resp.writeUInt16BE(0x8400, 2); // Standard response, authoritative
        resp.writeUInt16BE(0, 4); // QDCOUNT
        resp.writeUInt16BE(1, 6); // ANCOUNT
        resp.writeUInt16BE(0, 8);
        resp.writeUInt16BE(0, 10);

        nameBuf.copy(resp, 12);
        let p = 12 + nameBuf.length;
        resp.writeUInt16BE(1, p); // TYPE A
        resp.writeUInt16BE(0x8001, p + 2); // CLASS IN + cache-flush
        resp.writeUInt32BE(120, p + 4); // TTL 120s
        resp.writeUInt16BE(4, p + 8); // RDLENGTH
        Buffer.from(ipBytes).copy(resp, p + 10);

        sock.send(resp, 0, resp.length, 5353, '224.0.0.251');
      });

      sock.bind(5353, () => {
        try {
          sock.addMembership('224.0.0.251');
          this.running = true;
          if (this.logger) this.logger.info('MDNS', `Broadcasting ${this.hostname} on LAN (224.0.0.251:5353)`);
        } catch (e) {
          if (this.logger) this.logger.warn('MDNS', `Multicast join skipped: ${e.message}`);
        }
      });
    } catch (e) {
      if (this.logger) this.logger.warn('MDNS', `mDNS start skipped: ${e.message}`);
    }
  }

  _encodeDnsName(name) {
    const parts = name.split('.').filter(Boolean);
    const bufs = [];
    for (const part of parts) {
      const b = Buffer.from(part, 'utf8');
      bufs.push(Buffer.from([b.length]), b);
    }
    bufs.push(Buffer.from([0]));
    return Buffer.concat(bufs);
  }

  stop() {
    this.running = false;
    if (this.socket) {
      try { this.socket.close(); } catch {}
      this.socket = null;
    }
  }
}

module.exports = { CloudSocketRelay, MdnsResponder };
