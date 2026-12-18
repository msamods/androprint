export type TransportMode = 'auto' | 'http' | 'mqtt' | 'mock';
export type BatchMode = 'parallel' | 'sequential';

export interface AndroPrintConfig {
  baseUrl?: string;
  clientId?: string;
  printKey?: string;
  pin?: string;
  token?: string;
  pairCode?: string;
  serverId?: string;
  deviceId?: string;
  broker?: string;
  topicPrefix?: string;
  mode?: TransportMode;
  timeout?: number;
  printerProfile?: string;
}

export interface PrintOptions {
  printerId?: string;
  role?: string;
  text?: string;
  data?: Record<string, unknown>;
  template?: string;
  idempotencyKey?: string;
  silent?: boolean;
  cut?: boolean;
  cutMode?: 'full' | 'partial';
  feedLines?: number;
  drawerKick?: boolean;
  buzzer?: boolean;
  qr?: string | { upi: { pa: string; pn?: string; am?: string } };
  barcode?: string | { data: string; type?: string };
}

export default class AndroPrint {
  constructor(config?: AndroPrintConfig);
  static parseUri(uri: string): { scheme: 'androprint'; action: string; params: Record<string, string> } | null;
  on(event: string, handler: (payload: any) => void): () => void;
  off(event: string, handler: (payload: any) => void): void;
  connect(): Promise<any>;
  disconnect(): void;
  pairWithCode(code: string, clientName?: string): Promise<any>;
  print(options: PrintOptions): Promise<any>;
  printToMany(options: {
    printers: Array<string | { id: string; template?: string }>;
    mode?: BatchMode;
    data?: Record<string, unknown>;
    text?: string;
    idempotencyKey?: string;
  }): Promise<any>;
  routeOrder(order: Record<string, unknown>): Promise<any>;
  printHtml(html: string, options?: PrintOptions): Promise<any>;
  printPdf(pdfBase64: string, options?: PrintOptions): Promise<any>;
  printTemplate(templateIdOrObject: string | Record<string, unknown>, variables?: Record<string, unknown>, options?: PrintOptions): Promise<any>;
  kickDrawer(printerId?: string | null): Promise<any>;
  soundBuzzer(printerId?: string | null, count?: number): Promise<any>;
  printUpi(printerId: string, upiDetails: { pa: string; pn?: string; am?: string }, options?: PrintOptions): Promise<any>;
  cut(printerId: string, mode?: 'full' | 'partial', feed?: number): Promise<any>;
  getPrinters(): Promise<any>;
  discoverPrinters(subnet?: string | null): Promise<any>;
  diagnosePrinter(printerId: string): Promise<any>;
  getStatus(): Promise<any>;
  getJobs(limit?: number): Promise<any>;
  getJobStatus(jobId: string): Promise<any>;
  cancelJob(jobId: string): Promise<any>;
}
