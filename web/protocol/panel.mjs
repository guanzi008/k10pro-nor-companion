// SPDX-License-Identifier: MIT
import { crc16X25, encodeMessage } from './frame.mjs';

const PANEL = 0x07d8;
const DIRECTORY = 8;
const PAGE_SIZE = 128;
const NO_KEY = 255;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

// Farad GPIO bit index -> stock 8.01.53 scanner code. PTT stays on the radio.
const keys = [24, 23, 17, 1, 4, 7, 12, 2, 5, 8, 13, 3, 6, 9, 18, 14, 0, 15, null, 25, 10, 11, 16];

export class Handset {
  constructor(session, draw, status) {
    this.session = session;
    this.draw = draw;
    this.status = status;
    this.pixels = new Uint8Array(PAGE_SIZE * DIRECTORY);
    this.hashes = new Array(DIRECTORY);
    this.sequence = 0;
    this.queue = [];
    this.ready = false;
    this.closed = false;
  }

  press(bit, held) {
    const key = keys[bit];
    if (!this.ready || this.closed || key == null) return;
    if (this.queue.length >= 12) {
      this.status('按键较快，请等手台处理完再按。', true);
      return;
    }
    this.queue.push({key, held});
  }

  async read(page, stroke) {
    const sequence = this.sequence = (this.sequence + 1) & 255;
    const data = new Uint8Array(8);
    new DataView(data.buffer).setUint32(0, this.session.sessionId, true);
    data.set([sequence, page, stroke?.key ?? NO_KEY, Number(stroke?.held ?? false)], 4);
    const query = optional => this.session.request(encodeMessage(PANEL, data), PANEL + 1,
      bytes => bytes[0] === sequence && bytes[1] === page, {optional});
    // A missed page is safe to fetch again. Never send a second keystroke.
    let reply = await query(!stroke);
    if (!reply) {
      this.session.parser.reset();
      reply = await query(!this.ready && page === DIRECTORY);
    }
    if (!reply) throw Error('手台未返回屏幕信息，请核对 8.01.53 工作台固件和配套 NOR 资源。');
    const body = reply.payload;
    if (body[3] !== 1 || body[2] === 1) throw Error('手台会话已变更，请重新连接。');
    if (body.length !== 4 + (page === DIRECTORY ? 16 : PAGE_SIZE)) throw Error('手台屏幕数据长度错误');
    if (stroke) this.busy = body[2] === 2;
    if (stroke && this.busy) {
      this.queue.length = 0;
      this.status('手台忙，本次按键未执行。', true);
    } else if (body[2]) throw Error('手台拒绝了屏幕请求');
    return body.subarray(4);
  }

  async run() {
    if (this.session.locked) throw Error('手台启用了写频密码，请先在机身核对设置。');
    if (this.session.transport.kind === 'serial' && this.session.installerVersion !== 15)
      throw Error('请安装 8.01.53 工作台固件并补装配套资源。');
    const wireless = this.session.transport.kind === 'ble';
    let nextKey = 0;
    while (!this.closed) {
      if (document.hidden) {
        this.queue.length = 0;
        await sleep(200);
        continue;
      }
      const stroke = performance.now() >= nextKey ? this.queue.shift() : undefined;
      const table = await this.read(DIRECTORY, stroke);
      if (this.closed) return;
      if (stroke) nextKey = performance.now() + (stroke.held ? 1450 : 140);
      const checks = new DataView(table.buffer, table.byteOffset, table.byteLength);
      let changed = false;
      for (let page = 0; page < DIRECTORY; page++) {
        if (this.hashes[page] === checks.getUint16(2 * page, true)) continue;
        if (this.ready && this.queue.length && performance.now() >= nextKey) break;
        const bytes = await this.read(page);
        if (this.closed) return;
        this.pixels.set(bytes, PAGE_SIZE * page);
        this.hashes[page] = crc16X25(bytes);
        changed = true;
      }
      if (changed || (stroke && !this.queue.length && !this.busy)) this.draw(this.pixels);
      this.ready = true;
      await sleep(this.queue.length ? 15 : wireless ? 45 : 65);
    }
  }

  close() {
    this.closed = true;
    this.queue.length = 0;
    this.session.close();
  }
}
