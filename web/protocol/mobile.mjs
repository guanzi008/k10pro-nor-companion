// SPDX-License-Identifier: MIT
import { ByteQueue, DEFAULT_K8_BLE_PROFILE } from './transports.mjs';

/** Local native WebView link. The packaged app and the browser share the UI and codecs. */
export class MobileBluetooth {
  static get platform() {
    if (globalThis.k10Android) return 'android';
    if (globalThis.webkit?.messageHandlers?.k10Ble) return 'ios';
    return null;
  }

  static get available() {
    return this.platform !== null;
  }

  static post(message) {
    if (globalThis.k10Android) globalThis.k10Android.postMessage(JSON.stringify(message));
    else globalThis.webkit.messageHandlers.k10Ble.postMessage(message);
  }

  static async request({ signal, timeoutMs = 12000, transport = 'ble', reconnect = false } = {}) {
    const connection = new MobileBluetooth(transport);
    try {
      await connection.command('connect', {transport,reconnect}, { signal, timeout: reconnect || transport==='serial' ? timeoutMs : Math.max(timeoutMs, 60000) });
      return connection;
    } catch (error) {
      connection.close();
      throw error;
    }
  }

  static base64(bytes) {
    let characters = '';
    for (let at = 0; at < bytes.length; at += 16384)
      characters += String.fromCharCode(...bytes.subarray(at, at + 16384));
    return btoa(characters);
  }

  static fileQueue=Promise.resolve();
  static withFile(action, blob, name) {
    // One native file assembler. Serialize auto-saves and user exports.
    const op=this.fileQueue.then(()=>this.transferFile(action,blob,name));
    this.fileQueue=op.catch(()=>{});
    return op;
  }
  static async transferFile(action, blob, name) {
    if (!blob.size || blob.size > 10_000_000) throw new Error('文件大小超出手机分享范围');
    const data = new Uint8Array(await blob.arrayBuffer());
    const id = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
    await new Promise((resolve, reject) => {
      const listener = ({ detail }) => {
        if (detail?.fileId !== id) return;
        finish(detail.error ? new Error(detail.error) : null);
      };
      function finish(error) {
        clearTimeout(timer);
        globalThis.removeEventListener('k10-media', listener);
        error ? reject(error) : resolve();
      }
      const timer = setTimeout(() => finish(new Error('手机没有返回文件操作结果')), 12000);
      globalThis.addEventListener('k10-media', listener);
      try {
        this.post({ action: 'file-begin', fileId: id, name, operation: action, length: data.length });
        for (let at = 0; at < data.length; at += 48 * 1024)
          this.post({ action: 'file-chunk', fileId: id, data: this.base64(data.subarray(at, at + 48 * 1024)) });
        this.post({ action: 'file-end', fileId: id });
      } catch (error) { finish(error); }
    });
  }

  static orbitSource(catalog, signal) {
    return new Promise((resolve, reject) => {
      if (signal.aborted) { reject(new Error('已取消轨道请求')); return; }
      const id = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
      const listener = ({ detail }) => {
        if (detail?.id !== id) return;
        finish(detail.error ? new Error(detail.error) : null, detail.orbit);
      };
      const cancel = () => finish(new Error('已取消轨道请求'));
      const timer = setTimeout(() => finish(new Error('等待轨道服务超时')), 10000);
      function finish(error, orbit) {
        clearTimeout(timer);
        signal.removeEventListener('abort', cancel);
        globalThis.removeEventListener('k10-orbit', listener);
        error ? reject(error) : resolve(orbit);
      }
      globalThis.addEventListener('k10-orbit', listener);
      signal.addEventListener('abort', cancel, { once: true });
      try { MobileBluetooth.post({ action: 'orbit-fetch', id, catalog }); }
      catch (error) { finish(error); }
    });
  }

  constructor(kind = 'ble') {
    this.kind = kind;
    this.protocolProfile = kind === 'serial' ? {wireMode:'xor',responseChecksum:'placeholder'} : DEFAULT_K8_BLE_PROFILE;
    this.queue = new ByteQueue();
    this.pending = new Map();
    this.id = 0;
    this.closed = false;
    this.session = Array.from(crypto.getRandomValues(new Uint32Array(4)), number => number.toString(16)).join('-');
    this.event = ({ detail }) => {
      if (detail.session !== this.session) return;
      if (detail.payloadSize) this.payloadSize=detail.payloadSize;
      if (detail.data) this.queue.push(Uint8Array.from(atob(detail.data), character => character.charCodeAt(0)));
      if (detail.disconnected) this.finish(new Error(detail.error || '蓝牙连接已断开'));
      if (detail.id) this.pending.get(detail.id)?.(detail.error ? new Error(detail.error) : null);
    };
    globalThis.addEventListener('k10-ble', this.event);
  }

  command(action, data = {}, { signal, timeout = 9000 } = {}) {
    if (this.closed || signal?.aborted) return Promise.reject(new Error('连接已取消'));
    const id = ++this.id;
    return new Promise((resolve, reject) => {
      const finish = error => {
        clearTimeout(timer);
        this.pending.delete(id);
        signal?.removeEventListener('abort', cancel);
        if (error) reject(error); else resolve();
      };
      const cancel = () => finish(new Error('连接已取消'));
      const timer = setTimeout(() => finish(new Error('等待连接响应超时')), timeout);
      this.pending.set(id, finish);
      signal?.addEventListener('abort', cancel, { once: true });
      try { MobileBluetooth.post({ session: this.session, id, action, ...data }); }
      catch (error) { finish(error); }
    });
  }

  read() { return this.queue.read(); }
  write(bytes) { return this.command('write', { data: MobileBluetooth.base64(bytes) }); }

  notify(action, data = {}) {
    if (!this.closed && MobileBluetooth.platform === 'android') {
      try { MobileBluetooth.post({ session: this.session, action, ...data }); } catch { /* The native view is closing. */ }
    }
  }

  async audioPriority(high) {
    this.notify('audio-priority', { high });
  }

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
    finally { this.finish(new Error('手台已断开')); }
  }
}
