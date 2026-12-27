// SPDX-License-Identifier: MIT
// Drive the exact phone bundle with the Swift message boundary emulated,
// and the workbench firmware executing on the ARM fixture.
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';
import { armBle } from './arm-ble.mjs';
import { parseArgs } from 'node:util';

const {positionals:[python,archive]} = parseArgs({ allowPositionals: true });
if (!archive) throw Error('node tests/ios-radio.mjs <unicorn python> <archive>');
const pw = process.env.K10_PLAYWRIGHT
  ? await import(pathToFileURL(process.env.K10_PLAYWRIGHT)) : await import('playwright');
const browser = await pw[process.env.K10_ENGINE ?? 'chromium'].launch();
const entry = pathToFileURL(resolve(process.env.K10_SITE ?? 'ios/Site', 'index.html')).href;
try {
  for (const serial of [false,true]) for (const [variant, width] of [['main',390],['mainDirect',320]]) {
    const page = await browser.newPage({viewport:{width,height:844}, isMobile:true, hasTouch:true});
    page.setDefaultTimeout(9500);
    const board = armBle(python, archive, variant, { serial, panel:serial, mtu:serial?64:20 });
    const errors = [], files = [], writes = [];
    let session, currentFile;
    page.on('pageerror', e => errors.push(e.message));
    const notify = detail => page.evaluate(detail =>
      dispatchEvent(new CustomEvent('k10-ble', { detail })), { session, ...detail });
    await page.exposeFunction('postToSwift', async message => {
      const { action, id, data, fileId } = message;
      try {
        if (action.startsWith('file-')) {
          if (action === 'file-begin') currentFile = { ...message, parts: [] };
          if (action === 'file-chunk') currentFile.parts.push(Buffer.from(data,'base64'));
          if (action === 'file-end') {
            const bytes = Buffer.concat(currentFile.parts);
            assert.equal(fileId, currentFile.fileId);
            assert.equal(bytes.length, currentFile.length);
            files.push({ operation: currentFile.operation, bytes });
            await page.evaluate(fileId => dispatchEvent(new CustomEvent('k10-media',{detail:{fileId}})),fileId);
          }
          return;
        }
        if (action === 'connect') {
          session = message.session;
          assert.equal(message.transport,serial?'serial':'ble');
        }
        assert.equal(message.session,session);
        if (action === 'write') {
          const b = Buffer.from(data,'base64');
          writes.push(b);
          await board.transport.write(b);
        }
        if (action !== 'disconnect') await notify({id});
      } catch (err) { errors.push(err.message); }
    });
    await page.addInitScript(() => {
      Object.defineProperty(window, 'webkit', {value:{messageHandlers:{k10Ble:{postMessage:m => void postToSwift(m)}}}});
    });
    const pump = (async () => {
      for (;;) {
        const bytes = await board.transport.read();
        if (!bytes) return;
        await notify({data:Buffer.from(bytes).toString('base64')});
      }
    })();
    try {
      await page.goto(entry);
      assert.deepEqual(errors,[]);
      if (variant === 'mainDirect') {
        await page.click('.connection summary');
        await page.selectOption('#report-mode','kiss');
      }
      await page.click(serial?'#usb':'#ble');
      await page.waitForSelector('#vfo-a strong');
      assert.match(await page.innerText('#vfo-a'), /435\.00000/);
      assert.match(await page.innerText('#vfo-b'), /145\.37500/);
      assert.match(await page.innerText('#live-meter'), /7\.60 V/);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),true);
      if (process.env.K10_SCREENSHOTS)
        await page.screenshot({path:resolve(process.env.K10_SCREENSHOTS,'ios-'+variant+'.png')});
      await page.selectOption('#tune-side','1');
      await page.fill('#tune-frequency','145.52500');
      await page.click('#tune-form [type=submit]');
      await page.waitForFunction(() => document.querySelector('#vfo-b').textContent.includes('145.52500'));
      await page.click('#restore-tune');
      await page.waitForFunction(() => document.querySelector('#vfo-b').textContent.includes('145.37500'));
      await page.click('#audio-power');
      await page.waitForFunction(() => document.querySelector('#audio-power').textContent.includes('关闭') &&
        !document.querySelector('#audio-power').disabled);
      if (!serial) assert.ok(writes.some(b => b.readUInt16LE(4)===0x7e0 && b[8]===1 && b[9]===128));
      await board.send('audio');
      await page.waitForSelector('#recordings audio');
      await page.waitForFunction(() => document.querySelector('#recording-location').textContent.includes('已存入'));
      assert.equal(files[0].operation,'archive-wav');
      const wav = files[0].bytes;
      assert.equal(wav.toString('ascii',0,4),'RIFF');
      assert.equal(wav.readUInt32LE(24),8000);
      assert.equal(wav.readUInt32LE(40),3*320*2);
      assert.ok(wav.subarray(44).some(byte=>byte));
      await page.click('#recordings button');
      await page.click('#audio-power');
      await page.waitForFunction(() => !document.querySelector('#audio-power').disabled);
      assert.equal(files[1].operation,'save-media');
      assert.deepEqual(files[1].bytes,wav);
      await page.fill('#count','1');
      await page.click('#read-channels');
      await page.waitForSelector('#channel-rows button');
      assert.match(await page.innerText('#channel-rows'),/本地中继/);
      await page.click('#disconnect');
      await page.waitForSelector('#ble');
      assert.deepEqual(errors,[]);
      console.log(variant, serial?'USB':'BLE', width, 'A/B, voltage, VFO retune/restore, 17 B replies, WAV archive + export, GB2312 OK');
    } catch (e) {
      console.error(errors,await page.locator('body').innerText(),writes.map(b => b.readUInt16LE(4).toString(16)));
      throw e;
    } finally {
      await board.close();
      await pump;
      await page.close();
    }
  }
} finally { await browser.close(); }
