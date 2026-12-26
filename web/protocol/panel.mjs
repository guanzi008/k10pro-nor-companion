// SPDX-License-Identifier: MIT
import { crc16X25, encodeMessage } from './frame.mjs';

const PANEL = 0x07d8;
const DIRECTORY = 8;
const PAGE_SIZE = 128;
const NO_KEY = 255;
const PTT = 21, DOWN = 0x51, KEEP = 0x52, UP = 0x53, PROBE = 0xa5;

// Farad GPIO bit index -> stock 8.01.53 scanner code. PTT uses separate down, keep and up messages.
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
    this.canTalk = false;
    this.held = false;
    this.pendingUp = false;
    this.sentDown = false;
    this.talking = false;
    this.nextHold = 0;
    this.nextKey = 0;
    this.notice = '';
    this.wake = null;
  }

  ptt(down) {
    if (!this.ready || this.closed || !this.canTalk || down === this.held) return;
    if (down) {
      if (document.hidden || this.pendingUp || this.queue.length || performance.now() < this.nextKey) {
        this.status('请等待手台处理完上一次按键，再按住 PTT。', true);
        return;
      }
      this.notice = '';
      this.held = true;
      this.status('PTT 已按下，等待手台确认…');
    } else {
      this.held = false;
      this.pendingUp = this.sentDown;
      if (!this.sentDown) this.status('请按住 PTT 讲话。');
      else this.status('正在松开 PTT…');
    }
    this.wake?.();
  }

  get pttDue() {
    return this.pendingUp || (this.held && (!this.sentDown || performance.now() >= this.nextHold));
  }

  async pause(ms) {
    await new Promise(resolve => {
      const timer = setTimeout(resolve, ms);
      this.wake = () => { clearTimeout(timer); resolve(); };
    });
    this.wake = null;
  }

  press(bit, held) {
    const key = keys[bit];
    if (!this.ready || this.closed || this.held || this.pendingUp || key == null) return;
    if (this.queue.length >= 12) {
      this.status('按键较快，请等手台处理完再按。', true);
      return;
    }
    this.notice = '';
    this.queue.push({key, held});
  }

  async read(page, stroke) {
    const sequence = this.sequence = (this.sequence + 1) & 255;
    const data = new Uint8Array(8);
    new DataView(data.buffer).setUint32(0, this.session.sessionId, true);
    const probe = !this.ready && page === DIRECTORY;
    data.set([sequence, page, stroke?.key ?? NO_KEY, probe ? PROBE : Number(stroke?.held ?? false)], 4);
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
    if (probe) this.canTalk = body[3] === 2;
    const version = stroke?.key === PTT || (probe && this.canTalk) ? 2 : 1;
    if (body[3] !== version || body[2] === 1) throw Error('手台会话已变更，请重新连接。');
    if (body.length !== 4 + (page === DIRECTORY ? 16 : PAGE_SIZE)) throw Error('手台屏幕数据长度错误');
    if (stroke?.key === PTT) {
      if (stroke.held === UP) {
        this.pendingUp = this.sentDown = this.talking = false;
        this.nextKey = performance.now() + 100;
      } else if (body[2] === 2) {
        this.held = this.talking = false;
        this.pendingUp = this.sentDown;
        this.notice = 'PTT 未执行，请回到主屏，结束临时调频或接收音频后再试。';
      } else if (body[2] === 3) {
        this.talking = this.held;
      } else if (body[2] === 0) {
        this.talking = false;
        if (stroke.held === KEEP && performance.now() - this.downAt > 800) {
          this.held = false;
          this.pendingUp = true;
          this.notice = '手台未进入发射，请检查当前信道和发射条件。';
        }
      } else throw Error('手台未确认 PTT，请松开按键。');
      return body.subarray(4);
    }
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
    while (!this.closed) {
      if (document.hidden) {
        this.queue.length = 0;
        this.ptt(false);
        if (!this.pendingUp) { await this.pause(200); continue; }
      }
      let stroke;
      if (this.pttDue) {
        const op = this.pendingUp ? UP : this.sentDown ? KEEP : DOWN;
        stroke = {key:PTT, held:op};
        if (op === DOWN) {
          this.sentDown = true;
          this.downAt = performance.now();
        }
        this.nextHold = performance.now() + 150;
      } else if (!this.held && performance.now() >= this.nextKey) {
        stroke = this.queue.shift();
      }
      const table = await this.read(DIRECTORY, stroke);
      if (this.closed) return;
      if (stroke && stroke.key !== PTT) this.nextKey = performance.now() + (stroke.held ? 1450 : 140);
      const checks = new DataView(table.buffer, table.byteOffset, table.byteLength);
      let changed = false;
      for (let page = 0; page < DIRECTORY; page++) {
        if (this.hashes[page] === checks.getUint16(2 * page, true)) continue;
        if (this.pttDue || (this.ready && this.queue.length && performance.now() >= this.nextKey)) break;
        const bytes = await this.read(page);
        if (this.closed) return;
        this.pixels.set(bytes, PAGE_SIZE * page);
        this.hashes[page] = crc16X25(bytes);
        changed = true;
      }
      this.ready = true;
      if (changed || stroke?.key === PTT || (stroke && !this.queue.length && !this.busy)) this.draw(this.pixels);
      if (!this.pttDue) await this.pause(this.queue.length ? 15 : wireless ? 45 : 65);
    }
  }

  close() {
    this.closed = true;
    this.held = false;
    this.wake?.();
    this.queue.length = 0;
    this.session.close();
  }
}
