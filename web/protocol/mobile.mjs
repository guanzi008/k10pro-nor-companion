// SPDX-License-Identifier: MIT
import { ByteQueue, DEFAULT_K8_BLE_PROFILE } from './transports.mjs';

/** Local native WebView link. The packaged app and the browser share the UI and codecs. */
export class MobileBluetooth {
  static get available() {
    return Boolean(globalThis.k10Android || globalThis.webkit?.messageHandlers?.k10Ble);
  }

  static post(message) {
    if (globalThis.k10Android) globalThis.k10Android.postMessage(JSON.stringify(message));
    else globalThis.webkit.messageHandlers.k10Ble.postMessage(message);
  }

  static async request({ signal, timeoutMs = 12000 } = {}) {
    const connection = new MobileBluetooth();
    try {
      await connection.command('connect', {}, { signal, timeout: Math.max(timeoutMs, 60000) });
      return connection;
    } catch (error) {
      connection.close();
      throw error;
    }
  }

  constructor() {
    this.kind = 'ble';
    this.protocolProfile = DEFAULT_K8_BLE_PROFILE;
    this.queue = new ByteQueue();
    this.pending = new Map();
    this.id = 0;
    this.closed = false;
    this.session = Array.from(crypto.getRandomValues(new Uint32Array(4)), number => number.toString(16)).join('-');
    this.event = ({ detail }) => {
      if (detail.session !== this.session) return;
      if (detail.data) this.queue.push(Uint8Array.from(atob(detail.data), character => character.charCodeAt(0)));
      if (detail.disconnected) this.finish(new Error(detail.error || '蓝牙连接已断开'));
      if (detail.id) this.pending.get(detail.id)?.(detail.error ? new Error(detail.error) : null);
    };
    globalThis.addEventListener('k10-ble', this.event);
  }

  command(action, data = {}, { signal, timeout = 9000 } = {}) {
    if (this.closed || signal?.aborted) return Promise.reject(new Error('蓝牙连接已取消'));
    const id = ++this.id;
    return new Promise((resolve, reject) => {
      const finish = error => {
        clearTimeout(timer);
        this.pending.delete(id);
        signal?.removeEventListener('abort', cancel);
        if (error) reject(error); else resolve();
      };
      const cancel = () => finish(new Error('蓝牙连接已取消'));
      const timer = setTimeout(() => finish(new Error('等待蓝牙响应超时')), timeout);
      this.pending.set(id, finish);
      signal?.addEventListener('abort', cancel, { once: true });
      try { MobileBluetooth.post({ session: this.session, id, action, ...data }); }
      catch (error) { finish(error); }
    });
  }

  read() { return this.queue.read(); }
  write(bytes) { return this.command('write', { data: btoa(String.fromCharCode(...bytes)) }); }

  finish(error) {
    if (this.closed) return;
    this.closed = true;
    globalThis.removeEventListener('k10-ble', this.event);
    for (const finish of this.pending.values()) finish(error);
    this.queue.close(error);
  }

  close() {
    if (this.closed) return;
    try { MobileBluetooth.post({ session: this.session, action: 'disconnect' }); }
    finally { this.finish(new Error('蓝牙连接已断开')); }
  }
}
