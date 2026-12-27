// SPDX-License-Identifier: MIT
import assert from 'node:assert/strict';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { readFile } from 'node:fs/promises';
import { armBle } from './arm-ble.mjs';
import { FrameStreamParser,encodeFrame,encodeMessage } from '../web/protocol/frame.mjs';

const [python,archive]=process.argv.slice(2);
const pw=process.env.K10_PLAYWRIGHT?await import(pathToFileURL(process.env.K10_PLAYWRIGHT)):await import('playwright');
const browser=await pw.chromium.launch();
const entry=pathToFileURL(resolve(process.env.K10_SITE??'ios/Site','index.html')).href;
const options={direction:'response',responseChecksum:'crc16-x25'};
const long=encodeFrame(encodeMessage(0x07e6,new Uint8Array(229)),options);
for(const [cmd,size] of [[0x07b1,96],[0x07e1,12],[0x07e6,165]]){
  const next=encodeFrame(encodeMessage(cmd,new Uint8Array(size)),options);
  for(let i=1;i<long.length;i++){
    const parser=new FrameStreamParser(options);
    const output=[...parser.push(long.slice(0,i)),...parser.push(next.slice(0,13)),...parser.push(next.slice(13))];
    assert.deepEqual(output.map(x=>x.command),[cmd]);
  }
}
try{
  for (const impaired of [false,true]) {
    const board=armBle(python,archive,'main',{panel:true});
    const page=await browser.newPage({viewport:{width:375,height:667},isMobile:true,hasTouch:true});
    page.setDefaultTimeout(14000);
    let token, cut=false, sent=false, short=false, dropped=0, ack=false, saved=[], pack;
    const errors=[];
    const notify=detail=>page.evaluate(detail=>dispatchEvent(new CustomEvent('k10-ble',{detail})),{session:token,...detail});
    page.on('pageerror',e=>errors.push(e.message));
    await page.exposeFunction('swift',async m=>{
      if(m.action==='connect'){token=m.session;return notify({id:m.id,payloadSize:244})}
      if(m.action==='file-begin')pack={...m,data:[]};
      if(m.action==='file-chunk')pack.data.push(Buffer.from(m.data,'base64'));
      if(m.action==='file-end'){
        const data=Buffer.concat(pack.data);
        assert.equal(pack.length,data.length);saved.push({...pack,data});
        await page.evaluate(fileId=>dispatchEvent(new CustomEvent('k10-media',{detail:{fileId}})),m.fileId);
      }
      if(m.action!=='write')return;
      const bytes=Buffer.from(m.data,'base64');
      if(bytes.readUInt16LE(4)===0x7e0 && bytes[8]===1){
        if(!sent){assert.equal(bytes[9],192);sent=true;}
        else {assert.equal(bytes[9],128);short=true;}
      }
      await board.transport.write(bytes); await notify({id:m.id});
    });
    await page.addInitScript(()=>{
      Object.defineProperty(window,'webkit',{value:{messageHandlers:{k10Ble:{postMessage:m=>void swift(m)}}}});
    });
    const pump=(async()=>{
      let pending=Buffer.alloc(0);
      for(;;){
        const packet=await board.transport.read();
        if(!packet)return;
        pending=Buffer.concat([pending,packet]);
        while(pending.length>=4 && pending.length>=pending.readUInt16LE(2)+8){
          const n=pending.readUInt16LE(2)+8, frame=pending.subarray(0,n);
          pending=pending.subarray(n);
          const cmd=frame.readUInt16LE(4);
          if(impaired && cmd===0x07e1 && !ack){ack=true;continue;}
          if(impaired && cmd===0x07e6 && n===241){
            dropped++;
            if(dropped%3===1)await notify({data:frame.subarray(0,32).toString('base64')});
            continue;
          }
          await notify({data:frame.toString('base64')});
          if(cmd===0x07e1 && short && frame[9]===1)cut=true;
        }
      }
    })();
    try{
      await page.goto(entry);await page.click('#ble');
      await page.waitForSelector('#audio-power');
      await page.uncheck('#audio-play');
      await page.check('#audio-sstv');
      await page.click('#audio-power');
      await page.waitForFunction(()=>document.querySelector('#audio-power').textContent.includes('关闭') && !document.querySelector('#audio-power').disabled);
      assert.ok(sent);
      await board.send('audio-open');
      if(impaired){
        for(let n=0;n<8;n++)await board.send('audio-next');
        for(let i=0;i<150 && !cut;i++)await page.waitForTimeout(100);
        assert.equal(dropped,8);assert.ok(cut,'automatic downgrade');
      }
      await page.click('[data-page=media]');
      const mode=impaired?'classic':'ble', size=impaired?177:241;
      const pass=await readFile('android/app/build/robot36-main-'+mode+'.bin');
      for(let j=0;j<pass.length;j+=size*5) {
        await notify({data:pass.subarray(j,j+size*5).toString('base64')});
        if(j===size*150)await page.waitForFunction(()=>document.querySelector('#sstv-note').textContent.includes('/ 240'));
      }
      await board.send('audio-close');
      await page.waitForFunction(()=>document.querySelector('#sstv-note').textContent.includes('有效 240 行'));
      await page.waitForFunction(()=>document.querySelector('#recording-location').textContent.includes('已存入'));
      for(let i=0;i<80 && saved.length<2;i++)await page.waitForTimeout(50);
      assert.equal(saved.find(x=>x.operation==='archive-png').data.readUInt32BE(0),0x89504e47);
      const wav=saved.find(x=>x.operation==='archive-wav').data;
      assert.equal(wav.length,44+(impaired?930*320:532*560)*2);
      assert.deepEqual(errors,[]);
      console.log(mode,'live SSTV without speaker, 240/240, PNG, WAV',wav.length,'dropped during probe',dropped);
      await page.click('[data-page=radio]');await page.click('#disconnect');await page.waitForSelector('#ble');
    }catch(e){console.error(errors,await page.innerText('body'));throw e;}
    finally{await board.close();await pump;await page.close();}
  }
}finally{await browser.close();}
