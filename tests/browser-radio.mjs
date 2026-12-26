// SPDX-License-Identifier: MIT
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { armBle } from './arm-ble.mjs';

const [python, archive, variant = 'main', ...flags] = process.argv.slice(2);
const publicUrl = flags.find(value => value.startsWith('https://'));
const withoutResponse = flags.includes('--without-response');
if (!python || !archive) throw Error('node tests/browser-radio.mjs <python-with-unicorn> <archive>');
const { chromium } = process.env.K10_PLAYWRIGHT
  ? await import(pathToFileURL(process.env.K10_PLAYWRIGHT))
  : await import('playwright');
const serial = flags.includes('--serial');
const impaired = !serial && flags.includes('--impaired');
const root = resolve(process.env.K10_SITE ?? 'web');
const server = createServer(async (req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname;
  const path = resolve(root, '.' + (pathname === '/' ? '/index.html' : pathname));
  try {
    if (!path.startsWith(root + '/')) throw Error();
    const type = { '.mjs': 'text/javascript', '.css': 'text/css', '.html': 'text/html' }[path.slice(path.lastIndexOf('.'))];
    let body = await readFile(path);
    if (flags.includes('--cached-entry') && pathname === '/') {
      body = body.toString().replaceAll((await readFile(resolve(root, 'version.txt'), 'utf8')).trim(),
        '0000000000000000');
    }
    if (flags.includes('--slow-start') && pathname.endsWith('/app.mjs'))
      await new Promise(resolve => setTimeout(resolve, 900));
    res.writeHead(200, type ? { 'Content-Type': type } : {});
    res.end(body);
  } catch {
    if (!res.headersSent) res.writeHead(404);
    res.end();
  }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));

const browser = await chromium.launch({
  executablePath: process.env.K10_CHROMIUM,
  args: ['--no-sandbox'],
});
const page = await browser.newPage(serial && variant === 'main'
  ? {viewport: {width:1366, height:768}}
  : {viewport: {width:390, height:844}, isMobile:true, hasTouch:true});
const fixture = armBle(python, archive, variant, { install: flags.includes('--install'), panel: true, serial });
const faults = [];
let writes = 0, retired = false, dropWrite = 0;
let dropHello = !serial, dropPage = !serial;
let dropDirectories = impaired ? 2 : 0, fragments = 0, clock;
let dropTail = false;
let dropPTT = false, presses = 0;
page.on('pageerror', error => faults.push(error.message));

const play = (async () => {
  try {
    for (;;) {
      const chunk = await fixture.transport.read();
      if (!chunk || retired) return;
      if (dropHello && chunk[0] === 0xab && chunk[4] === 0xbd) {
        dropHello = false;
        continue;
      }
      if (chunk[0] === 0xab && chunk[1] === 0xcd) {
        dropTail = false;
        // The ARM model skips busy waits. Model the UART turnaround on
        // the browser side, including a lost write acknowledgement.
        if (!serial && chunk[4] === 0xd9) await new Promise(resolve => setTimeout(resolve, 30));
        if (dropPTT && chunk[4] === 0xd9 && chunk[11] === 2) {
          dropPTT = false;
          dropTail = true;
        }
        if (chunk[4] === 0xd9 && chunk[9] === 8 && dropDirectories) {
          --dropDirectories;
          dropTail = true;
        }
        if (chunk[4] === 0xd9 && chunk[11] === 3) fragments++;
        if (impaired && chunk[4] === 0xd9 && chunk[2] === 136) {
          dropPage = false;
          dropTail = true;
          await page.evaluate(bytes => globalThis.queueRadio(bytes), [...chunk]);
        }
      }
      if (dropTail) continue;
      if (dropPage && chunk[0] === 0xab && chunk[4] === 0xd9 && chunk[9] === 0) {
        dropPage = false;
        continue;
      }
      await page.evaluate(bytes => globalThis.queueRadio(bytes), [...chunk]);
    }
  } catch (error) { if (!retired) faults.push(error.message); }
})();
await page.exposeFunction('writeRadio', async data => {
  assert.ok(data.length <= (serial ? 64 : 20));
  writes++;
  if (!serial && data.length === 20 && data[4] === 0xd8 && data[14] === 21 && data[15] === 0x51)
    presses++;
  if (dropWrite && --dropWrite === 0) {
    await fixture.send('disconnect');
    throw Error('GATT link lost during a partial request');
  }
  await fixture.send(Buffer.from(data).toString('hex'));
});
await page.addInitScript(({withoutResponse, serial}) => {
  if (serial) {
    let controller;
    globalThis.serialTest = {choosers:0, opens:0, closes:0, failures:2};
    const port = {
      async open() {
        serialTest.opens++;
        if (serialTest.failures-- > 0)
          throw new DOMException("Failed to execute 'open' on 'SerialPort': Failed to open serial port.", 'NetworkError');
        this.readable = new ReadableStream({start(c) { controller = c; }, cancel() { controller = null; }});
        this.writable = new WritableStream({write(bytes) { return globalThis.writeRadio([...bytes]); }});
      },
      async setSignals() { throw new DOMException('No control lines', 'NetworkError'); },
      async close() {
        await new Promise(resolve => setTimeout(resolve, 300));
        serialTest.closes++;
        controller = null;
      },
    };
    globalThis.queueRadio = data => controller?.enqueue(Uint8Array.from(data));
    Object.defineProperty(navigator, 'serial', {value: {requestPort: async () => { serialTest.choosers++; return port; }}});
    return;
  }
  const rx = new EventTarget(), tx = {};
  rx.properties = { notify:true };
  tx.properties = withoutResponse ? { writeWithoutResponse:true } : { write:true };
  rx.startNotifications = async () => {};
  rx.stopNotifications = async () => {};
  const method = withoutResponse ? 'writeValueWithoutResponse' : 'writeValueWithResponse';
  tx[method] = data => globalThis.writeRadio([...new Uint8Array(data)]);
  globalThis.queueRadio = value => {
    rx.value = new DataView(Uint8Array.from(value).buffer);
    rx.dispatchEvent(new Event('characteristicvaluechanged'));
  };
  const device = new EventTarget();
  device.gatt = {
    connected:false,
    async connect() { this.connected = true; return this; },
    disconnect() { this.connected = false; device.dispatchEvent(new Event('gattserverdisconnected')); },
    async getPrimaryService() { return { getCharacteristic: async uuid => uuid.startsWith('0000fff2') ? tx : rx }; },
  };
  Object.defineProperty(navigator, 'bluetooth', { value: { requestDevice: async () => device } });
}, {withoutResponse, serial});

try {
  await fixture.ready;
  if (impaired) await fixture.send('disconnect');
  await page.goto(publicUrl ?? `http://127.0.0.1:${server.address().port}/`);
  const image = () => page.locator('#lcd').evaluate(canvas => canvas.toDataURL());
  const waitForImage = previous => page.waitForFunction(old => {
    return document.getElementById('lcd').toDataURL() !== old;
  }, previous, {timeout:8000});
  const key = bit => page.locator('[data-key="' + bit + '"]');
  const button = serial ? '#usb' : '#ble';
  const connected = () => page.waitForFunction(() => document.getElementById('sim-status').textContent.startsWith('已连接'));
  if (flags.includes('--slow-start')) {
    assert.ok(await page.locator(button).isDisabled(), 'cannot click until the handlers have loaded');
  } else if (!publicUrl) {
    await page.waitForFunction(() => document.getElementById('sim-status').textContent.includes('仿真运行中'));
    assert.ok(await key(18).isEnabled());
    const first = await image();
    await key(6).click({delay:180});
    await waitForImage(first);
  }
  await page.click(button);
  if (flags.includes('--cached-entry')) {
    assert.equal(await page.locator('html').getAttribute('data-build'),
      (await readFile(resolve(root, 'version.txt'), 'utf8')).trim());
  }
  await connected();
  assert.match(await page.innerText('#sim-status'), /PTT 就绪/);
  assert.match(await page.innerText('#help'), /按住左侧 PTT/);
  assert.equal(await key(18).locator('.ptt-action').innerText(), '按住');
  assert.equal(dropDirectories, 0);
  if (impaired) {
    assert.ok(fragments >= 32, 'received 8 LCD pages in quarters');
    await fixture.send('reconnect');
  }
  if (serial) {
    const state = await page.evaluate(() => serialTest);
    assert.deepEqual([state.choosers, state.opens, state.closes], [1, 3, 0]);
  }
  assert.equal(dropHello, false);
  assert.equal(dropPage, false);
  assert.ok(await key(18).isEnabled());
  assert.ok(await page.locator('#sim-power').isDisabled());
  assert.equal(await page.locator('#vfo-a, #radio, #channel-form').count(), 0);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  const hasHeader = () => page.locator('#lcd').evaluate(canvas => {
    const ctx = canvas.getContext('2d');
    return [[0,96],[110,18]].every(([x,w]) => ctx.getImageData(x,0,w,8).data.some((v,i)=>i%4===0 && v<40));
  });
  assert.ok(await hasHeader(), 'title and battery visible on the first live frame');
  const capture = async label => {
    const folder = process.env.K10_SCREENSHOTS;
    if (folder) await page.screenshot({path:resolve(folder,variant+'-'+label+'.png'),fullPage:true});
  };
  await capture('home');
  const ptt = key(18);
  const box = await ptt.boundingBox();
  // Tick during the entire hold, independent of the test assertions.
  // Each serial/UART request also advances one tick in the board fixture.
  clock = setInterval(() => void fixture.send('ticks 2'), 24);
  const touch = flags.includes('--touch') ? await page.context().newCDPSession(page) : null;
  const touchPTT = type => touch.send('Input.dispatchTouchEvent', {type,
    touchPoints: type === 'touchStart' ? [{x: box.x + box.width / 2, y: box.y + box.height / 2}] : []});
  const hold = async (finger = false) => {
    await page.mouse.move(box.x + box.width/2, box.y + box.height/2);
    if (finger) await touchPTT('touchStart');
    else await page.mouse.down();
    await page.waitForFunction(() => document.querySelector('#sim-status').textContent.includes('PTT 已按下'));
    await page.waitForFunction(() => document.querySelector('#handset').dataset.transmitting === 'true',
      null, {timeout:3500});
    assert.match(await page.innerText('#sim-status'), /发射中/);
    assert.equal(await ptt.locator('.ptt-action').innerText(), '发射');
    assert.equal(await ptt.getAttribute('aria-pressed'), 'true');
    await page.waitForTimeout(impaired ? 2500 : 850);
    await fixture.send('ptt-started');
    assert.equal(await page.locator('#handset').getAttribute('data-transmitting'), 'true');
  };
  const beforeTransmit = await image();
  await fixture.send('rx-open');
  await hold(Boolean(touch));
  assert.notEqual(await image(), beforeTransmit, 'PTT refreshes must not starve screen updates');
  await capture('ptt');
  if (touch) await touchPTT('touchEnd');
  else await page.mouse.up();
  await connected();
  assert.equal(await ptt.getAttribute('aria-pressed'), 'false');
  assert.equal(await ptt.locator('.ptt-action').innerText(), '按住');
  await fixture.send('ptt-released');
  await page.waitForTimeout(300);
  await fixture.send('wake');
  await hold();
  await page.evaluate(() => window.dispatchEvent(new Event('blur')));
  await connected();
  await page.mouse.up();
  await fixture.send('ptt-released');
  await page.waitForTimeout(300);
  assert.equal(await page.locator('#handset').getAttribute('data-transmitting'), 'false');
  if (impaired) {
    const before = presses;
    dropPTT = true;
    await page.mouse.down();
    await page.waitForFunction(() => document.querySelector('#sim-status').textContent.includes('PTT 回执超时'));
    await page.waitForTimeout(700);
    await page.mouse.up();
    assert.equal(presses, before + 1);
    await fixture.send('ptt-released');
  }
  if (serial) {
    await fixture.send('battery-low');
    await page.mouse.down();
    await page.waitForFunction(() => document.querySelector('#sim-status').textContent.includes('原厂未进入发射'),
      null, {timeout:3500});
    await page.mouse.up();
    await fixture.send('ptt-released');
    await fixture.send('battery-normal');
    await page.waitForTimeout(300);
  }
  clearInterval(clock);
  const home = await image();
  await fixture.send('local-menu');
  await waitForImage(home);
  assert.ok(await hasHeader(), 'menu redraw keeps title and battery');
  await capture('menu');
  const menu = await image();
  await key(10).click();
  await page.waitForTimeout(250);
  await fixture.send('wait-key');
  await waitForImage(menu);
  const next = await image();
  await page.keyboard.press('Escape');
  await page.waitForTimeout(300);
  await fixture.send('wait-key');
  await waitForImage(next);
  await page.waitForTimeout(230);
  assert.ok(await hasHeader(), 'return to home keeps title and battery');
  await capture('return');
  const returned = await image();
  await key(9).click({delay:1050});
  await page.waitForTimeout(220);
  await fixture.send('wait-long');
  await waitForImage(returned);
  await page.waitForTimeout(350);
  await page.click('#disconnect');
  if (serial) {
    assert.ok(await page.locator('#usb').isDisabled());
    await page.waitForFunction(() => serialTest.closes === 1);
  }
  await page.waitForFunction(() => document.getElementById('sim-status').textContent === '已断开');
  assert.ok(await key(2).isDisabled());
  if (serial) {
    const before = writes;
    await page.evaluate(() => { serialTest.failures = 3; });
    await page.click(button);
    await page.waitForFunction(() => document.querySelector('#sim-status').textContent.includes('无法打开 USB 串口'));
    assert.ok((await page.innerText('#sim-status')).includes('插件中心'));
    assert.equal(await page.evaluate(() => serialTest.closes), 1);
    assert.equal(writes,before);
  } else {
    await fixture.send('disconnect');
    await fixture.send('reconnect');
    dropWrite = 2;
    await page.click(button);
    await page.waitForFunction(() => document.getElementById('sim-status').textContent.includes('GATT link lost'));
    await fixture.send('reconnect');
  }
  await page.click(button);
  await connected();
  // The radio is still in the plugin list after the client reconnects.
  // Verify a rejected PTT, then explicitly return to the main screen.
  await ptt.focus();
  await page.keyboard.down('Space');
  await page.waitForFunction(() => document.querySelector('#sim-status').textContent.includes('PTT 未执行'));
  await page.keyboard.up('Space');
  await fixture.send('ptt-released');
  const list = await image();
  await page.waitForTimeout(200);
  await key(14).click();
  await page.waitForTimeout(250);
  await fixture.send('wait-key');
  await waitForImage(list);
  await page.waitForTimeout(300);
  clock = setInterval(() => void fixture.send('ticks 2'), 24);
  await hold();
  await page.evaluate(() => document.querySelector('#tab-sim').click());
  await fixture.send('ptt-expired');
  await page.mouse.up();
  await page.waitForFunction(() => document.getElementById('sim-status').textContent.includes('仿真运行中'));
  assert.ok(await key(18).isEnabled());
  assert.ok(writes > 15);
  assert.deepEqual(faults, []);
  console.log(variant, serial ? 'USB, TX inhibit' : impaired ? 'BLE delayed link, two lost probes, short pages, lost PTT ACK' : 'BLE',
    'ARM simulator, RX and wake to TX, release, blur, loss, live LCD, menu, long 8 and reconnect OK');
} catch (error) {
  console.error(await page.locator('#sim-status').innerText(), faults);
  throw error;
} finally {
  clearInterval(clock);
  retired = true;
  await fixture.close();
  await play;
  await browser.close();
  await new Promise(resolve => server.close(resolve));
}
