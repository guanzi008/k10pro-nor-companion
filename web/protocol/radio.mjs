// SPDX-License-Identifier: MIT
import { COMMAND, FrameStreamParser, buildHello, buildRead, encodeFrame, encodeMessage, parseHelloReply, parseReadReply } from './frame.mjs';
import { visibleText } from '../core/encoding.mjs';
import { ReportStream, stockReport } from './report.mjs';

const CHANNEL_COUNT = 999, CHANNEL_BYTES = 64, ATTRIBUTES = 0x11000;
const APP_REQUEST = 0x4b80, APP_REPLY = 0x4b81, STOCK_APRS = 0x02e1;
const TIMEOUT = 4500;

export function decodeChannel(record, number) {
  const units = new DataView(record.buffer, record.byteOffset, CHANNEL_BYTES).getUint32(0, true);
  if (!units || units === 0xffffffff) return null;
  return { number, name: visibleText(record.subarray(24, 40)), frequency: units * 10,
    aprs: record[61] === 1 };
}

export class RadioSession {
  constructor(transport, { mode = 'stock', onReport = () => {}, onDisconnect = () => {} } = {}) {
    this.transport = transport;
    this.mode = mode;
    this.onReport = onReport;
    this.onDisconnect = onDisconnect;
    this.profile = transport.protocolProfile;
    this.parser = new FrameStreamParser({ ...this.profile, direction: 'response' });
    this.stream = new ReportStream(mode, onReport);
    this.sessionId = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
    this.pending = null;
    this.closed = false;
    this.busy = false;
    void this.receive();
  }

  async receive() {
    try {
      while (!this.closed) {
        const bytes = await this.transport.read();
        if (this.closed) return;
        if (!bytes) throw new Error('手台已断开');
        if (this.mode !== 'stock') this.stream.push(bytes);
        for (const frame of this.parser.push(bytes)) {
          if (frame.command === STOCK_APRS && this.mode === 'stock') {
            const report = stockReport(frame.payload);
            if (report) this.onReport(report);
          } else if (this.pending?.command === frame.command && this.pending.match(frame.payload)) {
            this.pending.resolve(frame);
            this.pending = null;
          }
        }
      }
    } catch (error) {
      if (!this.closed) {
        this.close(error);
        this.onDisconnect(error);
      }
    }
  }

  async request(body, command, match = () => true) {
    if (this.closed || this.busy) throw new Error(this.closed ? '手台已断开' : '手台正在处理请求');
    const frame = encodeFrame(body, this.profile);
    let timer;
    this.busy = true;
    try {
      const reply = new Promise((resolve, reject) => {
        this.pending = { command, match, resolve, reject };
        timer = setTimeout(() => reject(new Error('等待手台回复超时')), TIMEOUT);
      });
      const [, result] = await Promise.all([this.transport.write(frame), reply]);
      return result;
    } catch (error) {
      this.close(error);
      throw error;
    } finally {
      clearTimeout(timer);
      this.pending = null;
      this.busy = false;
    }
  }

  async identify() {
    const identity = parseHelloReply(await this.request(buildHello(this.sessionId, undefined, this.profile), COMMAND.HELLO_REPLY));
    if (!/(^|\D)8\.01\.53(\D|$)/.test(identity.firmware) || identity.paramsVersion !== 0) {
      throw new Error(`此工作台适配 8.01.53，手台报告 ${identity.firmware || '未知版本'}`);
    }
    if (this.transport.kind === 'serial') {
      const payload = Uint8Array.of(255, 0, 1, 0);
      const reply = await this.request(encodeMessage(APP_REQUEST, payload), APP_REPLY,
        reply => payload.every((byte, index) => reply[index] === byte));
      const version = reply.payload[5];
      const expectedSize = version === 15 ? 16 : 8;
      if (reply.payload.length !== expectedSize || reply.payload[4] || ![14, 15].includes(version) ||
          reply.payload[6] !== 16 || reply.payload[7]) {
        throw new Error('手台未报告配套的 8.01.53 NOR 应用协议');
      }
      this.installerVersion = version;
    }
    this.identity = identity.firmware;
    this.locked = identity.passwordValid !== 0;
    return this.identity;
  }

  async read(address, count) {
    const reply = await this.request(buildRead(address, count, this.sessionId), COMMAND.READ_REPLY,
      data => data.length >= 8 && new DataView(data.buffer, data.byteOffset, 4).getUint32(0, true) === address);
    return parseReadReply(reply, address, count);
  }

  async channels(first, count, onProgress = () => {}) {
    if (!this.identity) throw new Error('请先读取手台身份');
    if (this.locked) throw new Error('此手台需要密码，请在写频工具中授权后读取');
    if (!Number.isInteger(first) || !Number.isInteger(count) || first < 1 || count < 1 || count > 64 || first + count - 1 > CHANNEL_COUNT) {
      throw new Error('请输入 1 至 999 范围内的信道，每次最多读取 64 个');
    }
    const index = first - 1;
    const attributes = await this.read(ATTRIBUTES + index, count);
    const result = [];
    for (let i = 0; i < count; i += 2) {
      const even = attributes[i] !== 255, odd = i + 1 < count && attributes[i + 1] !== 255;
      if (even || odd) {
        const from = i + (even ? 0 : 1);
        const records = await this.read((index + from) * CHANNEL_BYTES, even && odd ? 128 : CHANNEL_BYTES);
        for (let offset = 0; offset < records.length; offset += CHANNEL_BYTES) {
          const channel = decodeChannel(records.subarray(offset, offset + CHANNEL_BYTES), first + from + offset / CHANNEL_BYTES);
          if (channel) result.push(channel);
        }
      }
      onProgress(Math.min(i + 2, count), count);
    }
    return result;
  }

  close(error = new Error('手台已断开')) {
    if (this.closed) return;
    this.closed = true;
    this.pending?.reject(error);
    this.pending = null;
    void Promise.resolve(this.transport.close()).catch(() => {});
  }
}
