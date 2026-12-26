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
const root = resolve('web');
const server = createServer(async (req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname;
  const path = resolve(root, '.' + (pathname === '/' ? '/index.html' : pathname));
  try {
    if (!path.startsWith(root + '/')) throw Error();
    const type = { '.mjs': 'text/javascript', '.css': 'text/css', '.html': 'text/html' }[path.slice(path.lastIndexOf('.'))];
    const body = await readFile(path);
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
const page = await browser.newPage({ viewport: {width:390, height:844}, isMobile:true, hasTouch:true });
const fixture = armBle(python, archive, variant, { install: flags.includes('--install') });
const faults = [];
let writes = 0, retired = false, dropWrite = 0;
page.on('pageerror', error => faults.push(error.message));

const play = (async () => {
  try {
    for (;;) {
      const chunk = await fixture.transport.read();
      if (!chunk || retired) return;
      await page.evaluate(bytes => globalThis.queueRadio(bytes), [...chunk]);
    }
  } catch (error) { if (!retired) faults.push(error.message); }
})();
await page.exposeFunction('writeRadio', async data => {
  assert.ok(data.length <= 20, 'The modeled GATT adapter only accepts the default ATT payload');
  writes++;
  if (dropWrite && --dropWrite === 0) {
    await fixture.send('disconnect');
    throw Error('GATT link lost during a partial request');
  }
  await fixture.send(Buffer.from(data).toString('hex'));
});
await page.addInitScript(withoutResponse => {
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
}, withoutResponse);

try {
  await fixture.ready;
  await page.goto(publicUrl ?? `http://127.0.0.1:${server.address().port}/`);
  await page.click('#ble');
  await page.waitForFunction(() => document.querySelector('#vfo-a').innerText.includes('本地中继'), {timeout:70000});
  await page.fill('#tune-frequency', '145.52500');
  await page.selectOption('#tune-side', '1');
  await page.fill('#tune-frequency', '145.52500');
  await page.click('#tune-form [type=submit]');
  await page.waitForFunction(() => document.querySelector('#vfo-b').innerText.includes('145.52500'));
  await page.click('#restore-tune');
  await page.waitForFunction(() => document.querySelector('#vfo-b').innerText.includes('145.37500'));

  await page.fill('#count', '1');
  await page.click('#read-channels');
  await page.getByRole('button', { name:'编辑信道 1' }).click();
  await page.fill('#edit-name', '中文回放');
  await page.click('#edit-save');
  await page.waitForFunction(() => document.querySelector('#channel-rows').innerText.includes('中文回放'));
  await fixture.send('settle');

  await page.locator('#shortwave-panel summary').click();
  await page.waitForFunction(() => document.querySelector('#sw-note').innerText.includes('就绪'));
  await page.click('#sw-form [type=submit]');
  await page.waitForFunction(() => document.querySelector('#sw-note').innerText.includes('7.100000'));
  await page.click('#sw-close');
  await page.waitForFunction(() => document.querySelector('#sw-note').innerText.includes('就绪'));
  await page.locator('#audio-panel summary').click();
  await page.uncheck('#audio-play');
  await page.check('#audio-auto');
  await page.click('#audio-power');
  await page.waitForFunction(() => document.querySelector('#audio-counts').innerText.includes('等待静噪'));
  await fixture.send('audio');
  await page.waitForFunction(() => document.querySelector('#recordings audio') !== null);
  await page.click('#audio-power');
  await page.waitForFunction(() => document.querySelector('#audio-power').innerText === '开启接收音频');

  const download = page.waitForEvent('download');
  await page.getByRole('button', {name:'保存 WAV'}).click();
  assert.match((await download).suggestedFilename(), /\.wav$/);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));

  await page.click('#disconnect');
  await page.waitForFunction(() => document.querySelector('#radio-status').innerText === '已断开');
  await fixture.send('disconnect');
  await fixture.send('reconnect');
  dropWrite = 2;
  await page.click('#ble');
  await page.waitForFunction(() => document.querySelector('#radio-status').innerText.includes('GATT link lost'));
  await fixture.send('reconnect');
  await page.click('#ble');
  await page.waitForFunction(() => document.querySelector('#radio-status').innerText.includes('已连接 · 8.01.53'));
  await page.click('#read-channels');
  await page.waitForFunction(() => document.querySelector('#channel-rows').innerText.includes('中文回放'));
  await page.click('#disconnect');
  await page.waitForFunction(() => document.querySelector('#radio-status').innerText === '已断开');
  await page.check('#passive');
  await page.selectOption('#report-mode', 'nmea');
  const before = writes;
  await page.click('#ble');
  await page.waitForFunction(() => document.querySelector('#radio-status').innerText.includes('仅接收上报'));
  assert.equal(writes, before);
  await page.reload();
  await page.locator('#recordings audio').first().waitFor();
  assert.equal(await page.locator('#recordings audio').count(), 1);
  const orbit = JSON.stringify([{
    NORAD_CAT_ID: 25544, EPOCH: new Date().toISOString(), MEAN_MOTION: 15.49,
    ECCENTRICITY: .00052, INCLINATION: 51.64, RA_OF_ASC_NODE: 40, ARG_OF_PERICENTER: 14,
    MEAN_ANOMALY: 190, BSTAR: .0002, MEAN_MOTION_DOT: .000009, MEAN_MOTION_DDOT: 0,
  }]);
  await page.locator('#satellite-title + form + p + details summary').click();
  await page.locator('#sat-orbit-file').setInputFiles({ name:'iss.json', mimeType:'application/json', buffer:Buffer.from(orbit) });
  await page.fill('#sat-lat', '31.2');
  await page.fill('#sat-lon', '121.5');
  await page.click('#sat-form [type=submit]');
  await page.locator('#sat-sky').waitFor();
  assert.match(await page.locator('#sat-now').innerText(), /仰角/);
  assert.deepEqual(faults, []);
  console.log('Mobile browser: ARM live tune, channel edit, Si4732, audio WAV, and passive connection OK');
} finally {
  retired = true;
  await fixture.close();
  await play;
  await browser.close();
  await new Promise(resolve => server.close(resolve));
}
