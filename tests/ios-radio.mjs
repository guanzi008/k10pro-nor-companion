// SPDX-License-Identifier: MIT
// Drive the exact phone bundle with the Swift message boundary emulated,
// and the workbench firmware executing on the ARM fixture.
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { readFile } from 'node:fs/promises';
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
    if (process.env.K10_ONE && (serial || variant!=='main')) continue;
    const page = await browser.newPage({viewport:{width,height:844}, isMobile:true, hasTouch:true});
    page.setDefaultTimeout(9500);
    const board = armBle(python, archive, variant, { serial, panel:true, mtu:serial?64:20 });
    const errors = [], files = [], writes = [];
    let connections=0;
    let session, currentFile;
    const mic=[];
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
        if (action==='map') {
          assert.equal(message.stations.at(-1).lat,40);
          assert.equal(message.stations.at(-1).lon,116);
          return;
        }
        if (action==='phone-fix' || action==='pointing') {
          const d=action==='phone-fix'?{lat:31.2,lon:121.5,accuracy:5,alt:20}:{azimuth:172,elevation:60,trueNorth:true};
          await page.evaluate(detail => dispatchEvent(new CustomEvent('k10-sensors',{detail})),d);
          return;
        }
        if (action==='orbit-fetch') {
          const orbit=JSON.stringify([{NORAD_CAT_ID:25544,EPOCH:new Date().toISOString().slice(0,-1),MEAN_MOTION:15.49,
            ECCENTRICITY:.00052,INCLINATION:51.64,RA_OF_ASC_NODE:40,ARG_OF_PERICENTER:14,MEAN_ANOMALY:190,
            BSTAR:.0002,MEAN_MOTION_DOT:.000009,MEAN_MOTION_DDOT:0}]);
          await page.evaluate(detail=>dispatchEvent(new CustomEvent('k10-orbit',{detail})),{id,orbit});
          return;
        }
        if (action === 'connect') {
          if(connections++) {
            assert.ok(message.reconnect);
            await board.send('reconnect');
          }
          session = message.session;
          assert.equal(message.transport,serial?'serial':'ble');
        }
        assert.equal(message.session,session);
        if (action.startsWith('mic-')) mic.push(action);
        if (action==='mic-start') {
          // Keep polling LCD pages while the OS prepares the recording route.
          await new Promise(resolve=>setTimeout(resolve,420));
          assert.deepEqual(mic,['mic-authorize','mic-start']);
        }
        if (action === 'write') {
          const b = Buffer.from(data,'base64');
          writes.push(b);
          await board.transport.write(b);
          if (b.length===20 && [64,65].includes(b[15]^(serial?0x40:0)) && b[4]===(serial?(0xd8^0x16):0xd8) && b[5]===(serial?(7^108):7))
            await board.send('wait-side');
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
      await page.click('[data-page=mirror]');
      const talk=page.locator('#keypad [data-key="18"]');
      await page.waitForFunction(()=>!document.querySelector('#keypad [data-key="18"]').disabled);
      const hasHeader=()=>page.locator('#screen').evaluate(c=>[[0,96],[110,18]].every(([x,w])=>
        c.getContext('2d').getImageData(x,0,w,8).data.some((v,i)=>i%4===0 && v<40)));
      assert.ok(await hasHeader(),'status bar and battery');
      await page.check('#phone-audio');
      await page.waitForFunction(()=>document.querySelector('#mirror-audio-note').textContent.includes('等待信号'));
      await board.send('audio-open');
      await board.send('phone-muted');
      await board.send('audio-next');
      await page.waitForFunction(()=>document.querySelector('#mirror-audio-note').textContent.includes('正在收听'));
      await board.send('audio-close');
      await page.waitForFunction(()=>document.querySelector('#mirror-audio-note').textContent.includes('等待信号'));
      await page.uncheck('#phone-audio');
      await page.waitForFunction(()=>!document.querySelector('#phone-audio').disabled);
      await page.check('#wired-mic');
      await page.waitForFunction(()=>document.querySelector('#wired-note').textContent.includes('按住 PTT'));
      assert.equal(await page.isDisabled('#phone-audio'),true);
      await talk.scrollIntoViewIfNeeded();
      if(process.env.K10_SCREENSHOTS) await page.screenshot({path:resolve(process.env.K10_SCREENSHOTS,'ios-panel-'+width+'.png')});
      const box=await talk.boundingBox();
      const clock=setInterval(()=>void board.send('ticks 2'),26);
      try {
        await page.mouse.move(box.x+box.width/2,box.y+box.height/2);
        await page.mouse.down();
        await page.waitForFunction(()=>document.querySelector('#keypad').dataset.tx==='true');
        await page.waitForTimeout(400);
        await board.send('ptt-started');
        await page.mouse.up();
        await page.waitForTimeout(300);
      await board.send('ticks 30');
        await board.send('ptt-released');
        assert.deepEqual(mic,['mic-authorize','mic-start','mic-gate','mic-stop']);
        await page.waitForFunction(()=>document.querySelector('#keypad').dataset.tx==='false');
      } finally {clearInterval(clock);}
      await page.click('[data-page=radio]');
      await page.waitForTimeout(300);
      await board.send('ticks 30');
      for (const side of ['b','a']) {
        await page.click('#vfo-'+side);
        await page.waitForFunction(id=>document.getElementById(id).dataset.selected==='true','vfo-'+side);
      }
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
      await page.click('[data-page=media]');
      await page.waitForSelector('#recordings audio');
      await page.waitForFunction(() => document.querySelector('#recording-location').textContent.includes('已存入'));
      assert.equal(files[0].operation,'archive-wav');
      const wav = files[0].bytes;
      assert.equal(wav.toString('ascii',0,4),'RIFF');
      assert.equal(wav.readUInt32LE(24),8000);
      assert.equal(wav.readUInt32LE(40),3*320*2);
      assert.ok(wav.subarray(44).some(byte=>byte));
      await page.click('#recordings button');
      await page.click('[data-page=radio]');
      await page.click('#audio-power');
      await page.waitForFunction(() => !document.querySelector('#audio-power').disabled);
      assert.equal(files[1].operation,'save-media');
      assert.deepEqual(files[1].bytes,wav);
      await page.click('[data-page=channels]');
      await page.fill('#count','1');
      await page.click('#read-channels');
      await page.waitForSelector('#channel-rows button');
      assert.match(await page.innerText('#channel-rows'),/本地中继/);
      await page.click('#channel-rows button');
      await page.fill('#edit-name','八字中文频道测试');
      await page.fill('#edit-rxTone','88.5');
      await page.click('#edit-save');
      await page.waitForSelector('#channel-editor',{state:'hidden'});
      await page.click('#read-channels');
      await page.waitForFunction(()=>!document.getElementById('read-channels').disabled);
      assert.match(await page.innerText('#channel-rows'),/八字中文频道测试/);
      await page.click('[data-page=radio]');
      await page.click('#refresh-live');
      await page.waitForFunction(()=>document.querySelector('#vfo-a').textContent.includes('八字中文频道测试'));
      await page.click('[data-page=channels]');
      await page.click('#channel-rows button');
      assert.equal(await page.inputValue('#edit-rxTone'),'88.5');
      await page.click('#edit-cancel');
      await page.click('#channel-add');
      await page.waitForSelector('#channel-editor');
      await page.fill('#edit-name','新建联测');
      await page.fill('#edit-frequency','145.53750');
      await page.click('#edit-save');
      await page.waitForSelector('#channel-editor',{state:'hidden'});
      assert.match(await page.innerText('#channel-rows'),/新建联测/);
      await page.fill('#count','1');
      await page.click('#read-channels');
      await page.waitForFunction(()=>!document.getElementById('read-channels').disabled);
      await page.click('[data-page=settings]');
      await page.click('#settings-read');
      await page.waitForFunction(()=>!document.getElementById('settings-fields').disabled);
      await page.fill('#setting-first','中文开机');
      await page.click('#settings-write');
      await page.waitForFunction(()=>document.getElementById('settings-note').textContent.includes('已写入'));
      await page.click('[data-page=settings]');
      await page.click('#settings-read');
      await page.waitForFunction(()=>!document.getElementById('settings-fields').disabled);
      assert.equal(await page.inputValue('#setting-first'),'中文开机');
      await page.click('#calibration-backup');
      await page.waitForFunction(()=>document.getElementById('settings-note').textContent.includes('已打开分享'));
      assert.equal(files.at(-1).bytes.length,4096);
      await page.click('[data-page=satellite]');
      await page.click('#sat-phone');
      await page.waitForFunction(()=>document.getElementById('sat-lat').valueAsNumber===31.2);
      await page.click('#sat-form [type=submit]');
      await page.waitForSelector('#sat-aim');
      await page.click('#sat-aim');
      await page.waitForSelector('#sat-dot');
      assert.match(await page.innerText('#sat-guide'),/真北/);
      if (process.env.K10_SCREENSHOTS) await page.locator('#sat-results').screenshot({path:resolve(process.env.K10_SCREENSHOTS,'sat-'+variant+'.png')});
      await page.click('#sat-aim');
      await page.click('[data-page=reports]');
      await page.evaluate(()=>dispatchEvent(new CustomEvent('k10-aprs',{detail:{line:'N0CALL>APRS:!4000.00N/11600.00E>TEST/A=000800'}})));
      await page.waitForSelector('#reports li a');
      assert.match(await page.innerText('#reports'),/243.8 m/);
      await page.click('#station-map');
      if(process.env.K10_LAYOUT && !serial && variant==='main') await checkLayout(page);
      await page.click('[data-page=radio]');
      if (!serial) {
        await board.send('disconnect');
        await notify({disconnected:true,error:'模拟蓝牙断开'});
        await page.waitForFunction(()=>document.body.dataset.link==='off');
        await page.waitForFunction(()=>document.body.dataset.link==='on');
        await page.waitForSelector('#vfo-a strong');
        assert.equal(connections,2);
      }
      await page.click('#disconnect');
      await page.waitForSelector('#ble');
      assert.deepEqual(errors,[]);
      console.log(variant, serial?'USB':'BLE', width, 'side switch, VFO, 17 B replies, WAV, GB2312, general settings readback, calibration, phone GPS + pointing OK');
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

async function checkLayout(page) {
  const dimensions = [[320,568],[375,667],[390,844],[430,932],[568,320],[844,390],[768,1024],[1024,768]];
  const stats=[];
  for(const [w,h] of dimensions){
    await page.setViewportSize({width:w,height:h});
    for(const name of ['radio','mirror','channels','edit','reports','settings','satellite','media']){
      if(name==='edit') await page.click('#channel-rows button');
      else await page.click('[data-page='+name+']');
      if(name==='reports') await page.evaluate(()=>document.querySelector('#network-form').parentElement.open=true);
      if(name==='satellite') await page.click('#sat-aim');
      await page.evaluate(()=>scrollTo(0,0));
      const defects=await page.evaluate(()=>{
        const doc=document.documentElement, issues=[];
        if(doc.scrollWidth>innerWidth+1) issues.push(['page width',doc.scrollWidth]);
        const nav=document.querySelector('.radio-nav');
        const items=[...nav.children].map(x=>x.getBoundingClientRect());
        if(items.some(x=>x.y!==items[0].y)) issues.push('nav wrapping');
        const controls=[...document.querySelectorAll('button,select,input,a,summary, .hint,.lcd-status, .vfo-line strong,td,th,h1,h2')].filter(x=>x.getClientRects().length);
        for(const node of controls){
          const box=node.getBoundingClientRect();
          if(box.x<-1 || box.right>innerWidth+1 || node.clientWidth && node.scrollWidth>node.clientWidth+2 && !node.matches('input,select,summary')) issues.push([node.id||node.tagName,node.textContent.slice(0,22),box.x,box.right,node.scrollWidth,node.clientWidth]);
        }
        return issues;
      });
      if(defects.length)stats.push({name,w,h,defects});
      if(process.env.K10_SCREENSHOTS && [320,390,844,768].includes(w)) await page.screenshot({path:resolve(process.env.K10_SCREENSHOTS,'layout-'+w+'-'+name+'.png')});
      const scope=name==='edit'?'dialog[open]':'[data-view='+name+']';
      const buttons=page.locator(scope+' button:visible,'+scope+' input:visible,'+scope+' select:visible');
      for (let i=0;i<await buttons.count();i++){
        const hit=await buttons.nth(i).evaluate(node=>{
          node.scrollIntoView({block:'center'});
          const b=node.getBoundingClientRect(), top=document.elementFromPoint(b.x+b.width/2,b.y+b.height/2);
          return top && node.contains(top) ? null:[node.id||node.textContent,top?.id||top?.tagName];
        });
        if(hit)stats.push({name,w,h,hit});
      }
      if(name==='edit')await page.click('#edit-cancel');
      if(name==='satellite')await page.click('#sat-aim');
    }
    console.log('layout',w,h,'checked');
  }
  if(stats.length)console.log(JSON.stringify(stats));
  assert.equal(stats.length,0);
}
