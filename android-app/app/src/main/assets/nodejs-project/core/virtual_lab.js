/**
 * ANDROPRINT v3.0 - Virtual Printer Lab
 * =====================================
 * Allows developers to integrate and test the full AP/1 & SDK workflow
 * without physical thermal/A4 printers:
 * - Virtual 80mm / 58mm ESC/POS & A4 PDF targets
 * - Simulated hardware conditions:
 *   ONLINE, OFFLINE, PAPER_OUT, COVER_OPEN, SLOW, TIMEOUT, CUTTER_FAILURE, DUPLICATE_ERROR
 * - Captures rendered receipt previews & raw job payloads for inspection
 */

const crypto = require('crypto');

const SIMULATED_STATES = [
  'ONLINE',
  'OFFLINE',
  'PAPER_OUT',
  'COVER_OPEN',
  'SLOW',
  'TIMEOUT',
  'CUTTER_FAILURE',
  'DUPLICATE_ERROR'
];

class VirtualPrinterLab {
  constructor(db, broadcastFn = null) {
    this.db = db;
    this.broadcast = broadcastFn || (() => {});
    // Map<printerId, string>
    this.states = new Map();
    // Map<printerId, Array<preview>>
    this.previews = new Map();
    this.maxPreviewsPerPrinter = 30;
  }

  ensureDefaultVirtualPrinters() {
    if (!this.db || !this.db.ready) return;
    const defaults = [
      { id: 'DEV-CASHIER-01', name: 'Virtual Cashier 80mm', connection_type: 'virtual', role: 'CASHIER', paper_width: 80, model: 'Virtual ESC/POS 80mm', is_virtual: true, online: true },
      { id: 'DEV-KITCHEN-01', name: 'Virtual Kitchen 80mm', connection_type: 'virtual', role: 'KITCHEN', paper_width: 80, model: 'Virtual ESC/POS 80mm', is_virtual: true, online: true },
      { id: 'DEV-BAR-01', name: 'Virtual Bar 58mm', connection_type: 'virtual', role: 'BAR', paper_width: 58, model: 'Virtual ESC/POS 58mm', is_virtual: true, online: true },
      { id: 'DEV-OFFICE-01', name: 'Virtual Office A4', connection_type: 'virtual', role: 'INVOICE', paper_width: 210, model: 'Virtual A4 PDF/IPP', is_virtual: true, online: true }
    ];
    for (const vp of defaults) {
      if (!this.db.getPrinter(vp.id)) {
        this.db.upsertPrinter(vp);
      }
      if (!this.states.has(vp.id)) {
        this.states.set(vp.id, 'ONLINE');
      }
    }
  }

  listVirtualPrinters() {
    const all = this.db && this.db.ready ? this.db.listPrinters({ includeVirtual: true }) : [];
    return all
      .filter((p) => p.is_virtual || p.connection_type === 'virtual')
      .map((p) => ({
        ...p,
        simulatedState: this.getState(p.id),
        previewCount: (this.previews.get(p.id) || []).length
      }));
  }

  getState(printerId) {
    return this.states.get(printerId) || 'ONLINE';
  }

  setState(printerId, state) {
    const upper = String(state || 'ONLINE').toUpperCase();
    if (!SIMULATED_STATES.includes(upper)) {
      return { success: false, error: `Invalid simulated state. Allowed: ${SIMULATED_STATES.join(', ')}` };
    }
    this.states.set(printerId, upper);
    if (this.db && this.db.ready) {
      this.db.updatePrinterHealth(printerId, upper !== 'OFFLINE' && upper !== 'TIMEOUT');
    }
    this.broadcast({
      type: 'virtual_printer_state',
      printerId,
      simulatedState: upper,
      timestamp: new Date().toISOString()
    });
    return { success: true, printerId, simulatedState: upper };
  }

  getPreviews(printerId) {
    return this.previews.get(printerId) || [];
  }

  async simulatePrint(printer, jobPayload = {}) {
    const state = this.getState(printer.id);

    if (state === 'OFFLINE') {
      return { success: false, simulated: true, state, error: `Virtual Printer ${printer.id} is OFFLINE` };
    }
    if (state === 'PAPER_OUT') {
      return { success: false, simulated: true, state, error: `Virtual Printer ${printer.id}: Paper Out` };
    }
    if (state === 'COVER_OPEN') {
      return { success: false, simulated: true, state, error: `Virtual Printer ${printer.id}: Cover Open` };
    }
    if (state === 'TIMEOUT') {
      await new Promise((r) => setTimeout(r, 1500));
      return { success: false, unknown: true, simulated: true, state, error: `Virtual Printer ${printer.id}: Network Timeout (job status UNKNOWN)` };
    }
    if (state === 'SLOW') {
      await new Promise((r) => setTimeout(r, 2000));
    }
    if (state === 'CUTTER_FAILURE') {
      this._recordPreview(printer, jobPayload, 'CUTTER_FAILURE');
      return { success: false, simulated: true, state, error: `Virtual Printer ${printer.id}: Auto-cutter jam after print` };
    }

    const preview = this._recordPreview(printer, jobPayload, state);
    return {
      success: true,
      simulated: true,
      state,
      printerId: printer.id,
      previewId: preview.id,
      previewText: preview.renderedText
    };
  }

  _recordPreview(printer, payload, state) {
    const widthCols = (printer.paper_width || 80) <= 58 ? 32 : 48;
    const text = payload.text
      || (payload.document && payload.document.data && JSON.stringify(payload.document.data, null, 2))
      || JSON.stringify(payload, null, 2);

    const border = '='.repeat(Math.min(widthCols, 42));
    const renderedText = [
      border,
      `VIRTUAL PRINTER: ${printer.id} (${printer.paper_width || 80}mm)`,
      `STATE: ${state} | TIME: ${new Date().toISOString()}`,
      border,
      String(text),
      border,
      payload.cut === false ? '[NO CUT]' : '[AUTO-CUT]'
    ].join('\n');

    const entry = {
      id: 'vp_' + crypto.randomBytes(4).toString('hex'),
      printerId: printer.id,
      paperWidth: printer.paper_width || 80,
      state,
      renderedText,
      rawPayload: payload,
      timestamp: new Date().toISOString()
    };

    const list = this.previews.get(printer.id) || [];
    list.unshift(entry);
    if (list.length > this.maxPreviewsPerPrinter) list.length = this.maxPreviewsPerPrinter;
    this.previews.set(printer.id, list);

    this.broadcast({
      type: 'virtual_print_preview',
      printerId: printer.id,
      preview: entry
    });

    return entry;
  }
}

VirtualPrinterLab.STATES = SIMULATED_STATES;
module.exports = VirtualPrinterLab;
