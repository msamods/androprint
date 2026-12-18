/**
 * ANDROPRINT v3.0 - NLM (Network & Link Monitoring) + ANI Discovery Engine
 * =========================================================================
 * - Layered connection diagnostics:
 *   1. Local Network Interface check
 *   2. Gateway reachability
 *   3. Target IP reachability
 *   4. TCP Port check (9100 / 631 / 515)
 *   5. Protocol / Printer readiness
 * - Returns exact blocker, evidence, confidence, and recommended fix
 * - Multi-subnet printer discovery (TCP 9100, IPP 631, LPR 515)
 * - Background printer health monitor (configurable interval)
 */

const os = require('os');
const net = require('net');
const { exec } = require('child_process');

class NLMDiagnosticsEngine {
  constructor(db, logger = null, broadcastFn = null) {
    this.db = db;
    this.logger = logger;
    this.broadcast = broadcastFn || (() => {});
    this._healthTimer = null;
  }

  getLocalSubnets() {
    const interfaces = os.networkInterfaces();
    const subnets = [];
    for (const [name, list] of Object.entries(interfaces)) {
      for (const info of list || []) {
        if (info.family === 'IPv4' && !info.internal) {
          const parts = info.address.split('.');
          if (parts.length === 4) {
            subnets.push({
              iface: name,
              ip: info.address,
              netmask: info.netmask,
              prefix: `${parts[0]}.${parts[1]}.${parts[2]}`,
              gatewayGuess: `${parts[0]}.${parts[1]}.${parts[2]}.1`
            });
          }
        }
      }
    }
    return subnets;
  }

  tcpProbe(host, port, timeoutMs = 1800) {
    return new Promise((resolve) => {
      if (!host) {
        return resolve({ ok: false, code: 'NO_HOST', latencyMs: 0, message: 'No host/IP configured' });
      }
      const start = Date.now();
      const socket = new net.Socket();
      let settled = false;

      const finish = (ok, code = null, message = null) => {
        if (settled) return;
        settled = true;
        try { socket.destroy(); } catch {}
        resolve({ ok, code, message, latencyMs: Date.now() - start });
      };

      socket.setTimeout(timeoutMs);
      socket.connect(Number(port) || 9100, host, () => {
        finish(true, 'OK', `TCP ${host}:${port} connected`);
      });
      socket.on('error', (err) => {
        finish(false, err.code || 'ERR_SOCKET', err.message);
      });
      socket.on('timeout', () => {
        finish(false, 'ETIMEDOUT', `Connection timed out after ${timeoutMs}ms`);
      });
    });
  }

  pingHost(host, timeoutMs = 1500) {
    return new Promise((resolve) => {
      if (!host) return resolve({ ok: false, message: 'No host' });
      const isWin = process.platform === 'win32';
      const cmd = isWin
        ? `ping -n 1 -w ${timeoutMs} ${host}`
        : `ping -c 1 -W ${Math.max(1, Math.ceil(timeoutMs / 1000))} ${host}`;
      exec(cmd, { timeout: timeoutMs + 1000 }, (err, stdout) => {
        if (!err && /ttl=/i.test(stdout || '')) {
          return resolve({ ok: true, message: `ICMP reply from ${host}` });
        }
        return resolve({ ok: false, message: err ? err.message : 'No ICMP reply' });
      });
    });
  }

  /**
   * Layered NLM Diagnosis for a printer or target host:port
   */
  async diagnoseTarget({ host, port = 9100, connectionType = 'network', name = 'Printer' }) {
    const steps = [];
    const subnets = this.getLocalSubnets();

    // Layer 1: Local Network
    if (subnets.length === 0) {
      steps.push({ layer: 'local_network', label: 'Network detected', status: 'FAILED', evidence: 'No active IPv4 interface found' });
      return {
        status: 'BLOCKED',
        blockedLayer: 'local_network',
        target: `${host}:${port}`,
        name,
        steps,
        diagnosis: {
          title: 'No Active Network Connection',
          evidence: 'Device has no non-loopback IPv4 address.',
          confidence: 'high',
          possibleCause: 'Wi-Fi or Ethernet is disconnected on the AndroPrint Hub.',
          recommendedAction: 'Connect the Hub device to the shop Wi-Fi/LAN router and retry.'
        }
      };
    }
    steps.push({
      layer: 'local_network',
      label: 'Network detected',
      status: 'PASSED',
      evidence: subnets.map((s) => `${s.iface}: ${s.ip}`).join(', ')
    });

    if (connectionType === 'usb' || connectionType === 'bluetooth' || connectionType === 'virtual') {
      steps.push({
        layer: 'transport',
        label: `${connectionType.toUpperCase()} transport`,
        status: 'PASSED',
        evidence: `Non-TCP transport (${connectionType})`
      });
      return {
        status: 'HEALTHY',
        blockedLayer: null,
        target: `${connectionType}://${name}`,
        name,
        steps,
        diagnosis: {
          title: 'Local Hardware/Virtual Transport Configured',
          evidence: `Printer uses ${connectionType} transport.`,
          confidence: 'medium',
          possibleCause: null,
          recommendedAction: 'Run a test print to confirm physical device response.'
        }
      };
    }

    // Layer 2: Gateway Reachability
    const primarySubnet = subnets[0];
    const gwPing = await this.pingHost(primarySubnet.gatewayGuess, 1200);
    steps.push({
      layer: 'gateway',
      label: 'Gateway reachable',
      status: gwPing.ok ? 'PASSED' : 'WARNING',
      evidence: gwPing.ok
        ? `Gateway ${primarySubnet.gatewayGuess} responded`
        : `Gateway ${primarySubnet.gatewayGuess} did not reply to ICMP (ICMP may be disabled on router)`
    });

    // Layer 3: Target IP Reachability
    const targetPing = await this.pingHost(host, 1500);
    steps.push({
      layer: 'target_ip',
      label: 'Printer IP reachable',
      status: targetPing.ok ? 'PASSED' : 'WARNING',
      evidence: targetPing.ok ? targetPing.message : `No ICMP reply from ${host}`
    });

    // Layer 4: TCP Port Probe
    const tcp = await this.tcpProbe(host, port, 2200);
    if (tcp.ok) {
      steps.push({
        layer: 'tcp_port',
        label: `TCP port ${port}`,
        status: 'PASSED',
        evidence: `Connected in ${tcp.latencyMs}ms`
      });
      steps.push({
        layer: 'protocol',
        label: 'Printer protocol',
        status: 'PASSED',
        evidence: port === 631 ? 'IPP port open' : 'RAW ESC/POS socket open'
      });

      return {
        status: 'HEALTHY',
        blockedLayer: null,
        target: `${host}:${port}`,
        name,
        steps,
        diagnosis: {
          title: 'Printer Reachable',
          evidence: `TCP ${host}:${port} accepted connection in ${tcp.latencyMs}ms.`,
          confidence: 'high',
          possibleCause: null,
          recommendedAction: 'Connection is healthy. If paper still does not print, check paper roll, cover latch, or printer queue.'
        }
      };
    }

    // Failure Diagnosis
    steps.push({
      layer: 'tcp_port',
      label: `TCP port ${port}`,
      status: 'FAILED',
      evidence: `${tcp.code}: ${tcp.message}`
    });
    steps.push({
      layer: 'protocol',
      label: 'Printer protocol',
      status: 'NOT_TESTED',
      evidence: 'Skipped because TCP connection failed'
    });

    const hostSameSubnet = subnets.some((s) => host && host.startsWith(s.prefix + '.'));
    let title = 'TCP Connection Failed';
    let possibleCause = `Connection to ${host}:${port} failed (${tcp.code}).`;
    let recommendedAction = 'Verify printer power, network cable/Wi-Fi, and IP address.';
    let confidence = 'high';

    if (tcp.code === 'ECONNREFUSED') {
      title = 'TCP Connection Refused';
      possibleCause = targetPing.ok
        ? `Host ${host} is online, but nothing is listening on port ${port} (or raw printing is disabled).`
        : `Device at ${host} actively refused port ${port}.`;
      recommendedAction = `Check printer network settings: verify raw/ESC-POS port is ${port} (or try 9100 / 631 / 515) and ensure no other client holds an exclusive socket lock.`;
    } else if (tcp.code === 'ETIMEDOUT') {
      title = hostSameSubnet ? 'Printer Offline or Port Filtered' : 'Cross-Subnet / Router Blocked';
      possibleCause = hostSameSubnet
        ? `Printer at ${host} is powered off, asleep, changed IP via DHCP, or a firewall/AP isolation is dropping packets.`
        : `Hub (${primarySubnet.ip}) and Printer (${host}) are on different subnets; router NAT/firewall or client isolation may be blocking traffic.`;
      recommendedAction = hostSameSubnet
        ? '1) Check printer power & Wi-Fi LED. 2) Re-run Printer Discovery to check if its IP changed. 3) Set a DHCP reservation on the router.'
        : 'Ensure both devices are on the same bridged LAN/VLAN, disable Wi-Fi AP/Client Isolation, or configure static routing between subnets.';
    } else if (tcp.code === 'EHOSTUNREACH' || tcp.code === 'ENETUNREACH') {
      title = 'Network Route Unreachable';
      possibleCause = `No route from ${primarySubnet.ip} to ${host}.`;
      recommendedAction = 'Check router/switch link and ensure the printer is connected to the same network.';
    }

    return {
      status: 'BLOCKED',
      blockedLayer: 'tcp_port',
      target: `${host}:${port}`,
      name,
      steps,
      diagnosis: {
        title,
        evidence: `${tcp.code} on ${host}:${port}`,
        confidence,
        possibleCause,
        recommendedAction
      }
    };
  }

  /**
   * ANI Multi-Subnet Discovery (probes 9100 ESC/POS, 631 IPP, 515 LPR)
   */
  async discoverPrinters({ subnets = null, ports = [9100, 631, 515], timeoutMs = 450 } = {}) {
    const localSubnets = this.getLocalSubnets();
    const prefixes = Array.isArray(subnets) && subnets.length
      ? subnets
      : [...new Set(localSubnets.map((s) => s.prefix))];

    const found = [];
    const batchSize = 32;

    for (const prefix of prefixes) {
      const ips = [];
      for (let i = 1; i <= 254; i++) {
        ips.push(`${prefix}.${i}`);
      }

      for (let idx = 0; idx < ips.length; idx += batchSize) {
        const chunk = ips.slice(idx, idx + batchSize);
        await Promise.all(
          chunk.map(async (ip) => {
            for (const port of ports) {
              const probe = await this.tcpProbe(ip, port, timeoutMs);
              if (probe.ok) {
                found.push({
                  ip,
                  port,
                  protocol: port === 631 ? 'IPP' : port === 515 ? 'LPR' : 'ESC/POS',
                  latencyMs: probe.latencyMs,
                  subnet: prefix
                });
                break; // One responding print port per IP is enough for discovery list
              }
            }
          })
        );
      }
    }

    return {
      scannedSubnets: prefixes,
      ports,
      printers: found
    };
  }

  /**
   * Background Printer Health Monitor (15-30s interval, TCP only)
   */
  startHealthMonitor(intervalMs = 25000) {
    if (this._healthTimer) clearInterval(this._healthTimer);
    this._healthTimer = setInterval(async () => {
      if (!this.db || !this.db.ready) return;
      const printers = this.db.listPrinters({ includeVirtual: false });
      for (const p of printers) {
        if (!p.enabled || p.connection_type !== 'network' || !p.host) continue;
        const probe = await this.tcpProbe(p.host, p.port || 9100, 1200);
        if (probe.ok !== p.online) {
          this.db.updatePrinterHealth(p.id, probe.ok);
          this.broadcast({
            type: 'printer_health',
            printerId: p.id,
            online: probe.ok,
            latencyMs: probe.latencyMs,
            timestamp: new Date().toISOString()
          });
        } else if (probe.ok) {
          this.db.updatePrinterHealth(p.id, true);
        }
      }
    }, intervalMs);
  }

  stopHealthMonitor() {
    if (this._healthTimer) {
      clearInterval(this._healthTimer);
      this._healthTimer = null;
    }
  }
}

module.exports = NLMDiagnosticsEngine;
