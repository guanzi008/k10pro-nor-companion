// SPDX-License-Identifier: MIT
// Drive the embedded installer as shipped. Only the Android USB bridge is
// emulated here. App operations run through the installed ARM EP02/EP81.
import {armBle} from './arm-ble.mjs';
import {readFile} from 'node:fs/promises';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {createServer} from 'node:http';
import {resolve} from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {release,profiles} from '../android/app/src/main/assets/installer/release.mjs';
import {decodeFrame,encodeFrame,encodeMessage} from '../android/app/src/main/assets/installer/protocol/frame.mjs';
import {readModule} from '../android/app/src/main/assets/installer/client.mjs';
import {identify} from '../android/app/src/main/assets/installer/boot.mjs';

const root=fileURLToPath(new URL('../android/app/src/main/assets/installer/',import.meta.url));
const [python, archive]=process.argv.slice(2);
const {chromium}=process.env.K10_PLAYWRIGHT ? await import(pathToFileURL(process.env.K10_PLAYWRIGHT)) : await import('playwright');
const local=path=>readFile(resolve(root,path));
const sha=data=>createHash('sha256').update(data).digest('hex');
for(const [kind,profile] of Object.entries(profiles)){
  for(const res of [profile,profile.control,profile.aprsText,profile.flight,profile.detail,profile.routes,...profile.previousControls||[]]){
    if(res?.asset)assert.equal(sha(await local('resources/'+res.asset+'.bin')),res.asset);
  }
  if(!['main','main49'].includes(kind))continue;
  const {default:catalog}=await import(pathToFileURL(resolve(root,profile.prefix+'catalog.mjs')));
  for(const app of catalog) {
    const data=await local(profile.prefix+'examples/'+app.id+'.k10app');
    assert.equal(sha(data),app.sha);
    assert.equal(readModule(data).abi,profile.abi);
  }
  console.log(kind,catalog.length,'bundled apps verified');
}
const images=new Map();
for(const [key,info] of Object.entries(release)){
  if(key.startsWith('main')){
    const image=await identify(await local('firmware/'+info.cps+'.bin'));
    assert.equal(image.kind,key);
    images.set(key,image.raw);
  }
}
const server=createServer(async(req,res)=>{
  const path=resolve(root,'.'+new URL(req.url,'http://localhost').pathname);
  try {
    if(!path.startsWith(root))throw Error();
    const data=await local(path);
    res.writeHead(200,{'content-type':({'mjs':'application/javascript','html':'text/html','css':'text/css',
      'svg':'image/svg+xml','png':'image/png'})[path.split('.').pop()]||'application/octet-stream'});
    res.end(data);
  } catch {res.writeHead(404);res.end();}
});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
const fixture=armBle(python,archive,'main',{panel:true,serial:true,legacy:true,mtu:64});
const browser=await chromium.launch({args:['--no-sandbox']});
try{
  const page=await browser.newPage({viewport:{width:360,height:620},isMobile:true});
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  let session=0,opened=0,kind,blocks=0,token,rx,boot=false,linked=false;
  const reply=(cmd,data)=>Buffer.from(encodeFrame(encodeMessage(cmd,data),{wireMode:'xor',direction:'response'}));
  await page.exposeFunction('link',(on)=>{linked=on;});
  await page.exposeFunction('io',async(op,id,encoded)=>{
    if(op==='open'||op==='boot'){
      assert.equal(opened,0);opened=++session;
      boot=op==='boot';
      if(boot){
        blocks=0;
        const ready=Buffer.alloc(32);
        ready.write('8.01.10',16);
        rx=reply(0x2c0,ready);
      }
      return String(opened);
    }
    assert.equal(id,opened);
    if(op==='close'){opened=0;return null;}
    if(op==='read'){
      if (!boot)return Buffer.from(await fixture.transport.read()).toString('base64');
      assert(rx);const frame=rx;rx=null;return frame.toString('base64');
    }
    const data=Buffer.from(encoded,'base64');
    if(!boot){assert(data.length<=64);await fixture.transport.write(data);return null;}
    const {command,payload}=decodeFrame(data,{wireMode:'xor'});
    if(command===0x2d8){assert.equal(payload.length,16);return null;}
    assert.equal(command,0x2c1);
    const msg=Buffer.from(payload);
    if(!blocks)token=msg.readUInt32LE();
    assert.equal(msg.readUInt32LE(),token);assert.equal(msg.readUInt16LE(4),blocks);
    assert.equal(msg.readUInt16LE(6),479);
    assert.deepEqual(msg.subarray(12),Buffer.from(images.get(kind).slice(blocks*256,(blocks+1)*256)));
    const ack=Buffer.alloc(8);msg.copy(ack,0,0,6);
    rx=reply(0x2c2,ack);blocks++;
    return null;
  });
  await page.addInitScript(()=>{
    window.K10Installer={
      version:()=> '0.7.0',link:on=>window.link(on),busy:()=>{},action:()=>{},log:()=>{},
      io:(request,op,id,data)=>window.io(op,id,data).then(value=>window.k10Reply(request,null,value),
        error=>window.k10Reply(request,error.message,null))
    };
  });
  page.setDefaultTimeout(30000);
  await page.goto('http://127.0.0.1:'+server.address().port+'/index.html?edition=workbench&tab=slots&theme=light');
  await page.waitForFunction(()=>!!window.showTab);
  assert.equal(await page.evaluate(()=>getComputedStyle(document.documentElement).colorScheme),'light');
  const tab=section=>page.evaluate(s=>window.showTab(s),section);
  for(const width of [320,360,412,768]){
    await page.setViewportSize({width,height:600});
    for(const section of ['slots','fw','updates']){
      await tab(section);
      if(section==='slots'){
        await page.waitForSelector('#connection .app-tools');
        assert.match(await page.innerText('#connection .app-tools'),/应用与资源/);
        assert(await page.isVisible('#catalog'));
      }
      assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),section+' '+width);
    }
  }
  await tab('fw');
  for(kind of images.keys()){
    await page.selectOption('#fw-version',kind);
    await page.click('#fw-main');
    await page.waitForFunction(()=>document.querySelector('#fw-state').textContent.includes('校验通过'));
    assert(await page.locator('#flasher').evaluate(e=>e.clientHeight>100 && e.scrollWidth<=e.clientWidth+1));
    await page.check('#fw-confirm');
    await page.click('#fw-write');
    await page.waitForFunction(()=>document.querySelector('#fw-write').hidden);
    assert.equal(blocks,479);
    await page.click('#fw-close');
    console.log(kind,blocks,'verified upgrade blocks');
  }
  await tab('slots');
  await page.evaluate(()=>window.slotConnection(!document.querySelector('.slot-list button')));
  // Protocols 20 and 21 add a 128-page resource. On an empty ARM
  // fixture every nonblank page also needs a write and a readback.
  // Bound the entire run while keeping the per-page stall check below.
  const deadline=Date.now()+420000;
  let lastStatus='',lastChange=Date.now();
  for(;;){
    assert(Date.now()<deadline,'Provisioning timed out: '+lastStatus);
    if(await page.locator('.slot-list button').count())break;
    if(await page.locator('#modal[open]').count())throw Error(await page.innerText('#details'));
    const status=await page.innerText('#status');
    if(lastStatus!==status){
      lastChange=Date.now();
      if(lastStatus.split(' · ')[0]!==status.split(' · ')[0])console.log(status);
      lastStatus=status;
    }
    assert(Date.now()-lastChange<20000,'Installer stalled: '+status);
    await page.waitForTimeout(1000);
  }
  assert.equal(await page.locator('.slot-list button').count(),16);
  assert(linked);
  assert.match(await page.innerText('#status'),/资源已就绪/);
  await page.fill('#search','acars');
  await page.click('#cards button.more');
  for(const theme of ['dark','light']){
    await page.evaluate(t=>document.documentElement.dataset.theme=t,theme);
    assert.equal(await page.evaluate(()=>getComputedStyle(document.documentElement).colorScheme),theme);
    await page.locator('.acars-tools').getByText('起降',{exact:true}).click();
    assert.match(await page.innerText('.acars-tools'),/上海浦东/);
    await page.locator('.acars-tools').getByText('航班位置报',{exact:true}).click();
    const flight=await page.innerText('.acars-tools');
    for(const value of ['越捷航空','VJ5018','北京大兴','30.80111°','113.96194°','次日 00:51'])
      assert(flight.includes(value),value);
    assert.equal(await page.locator('.bp-tabs button').count(),41);
    for(const title of ['东航位置','高度与风向','开始','等待','航班与航线','经纬度与高度','马赫数与预达','机号与日号']){
      await page.locator('.bp-tabs').getByText(title,{exact:true}).click();
      await page.waitForFunction(()=>document.querySelector('#details img')?.naturalWidth===128);
    }
    assert(await page.locator('#modal').evaluate(m=>m.scrollWidth<=m.clientWidth+1));
    assert.equal(await page.locator('.slot-list button').count(),16);
    assert(linked);
  }
  await page.click('#buttons button');
  for(const id of ['acars','gnsstest']){
    await page.fill('#search',id);
    await page.click('#cards button.more');
    assert.equal(await page.locator('.bp-tabs button').count(),id==='acars'?41:9);
    await page.click('#buttons button');
    await page.getByRole('button',{name:'安装',exact:true}).click();
    await page.click('#buttons .primary');
    await page.waitForSelector('#transfer-close:visible');
    assert.equal(await page.innerText('#transfer-count'),'100%');
    await page.click('#transfer-close');
    await page.click('.slot-list .filled');
    await page.click('#cards .overwrite');
    await page.waitForSelector('#transfer-close:visible');
    assert.equal(await page.innerText('#transfer-count'),'100%');
    await page.click('#transfer-close');
    await page.click('#cards .danger');
    await page.click('#buttons .danger');
    await page.waitForFunction(()=>document.getElementById('status').textContent.includes('已删除'));
    assert.equal(await page.locator('.slot-list .filled').count(),0);
    assert.equal(await page.inputValue('#search'),'');
    assert.equal(await page.innerText('#filters .active'),'全部');
    assert(await page.locator('#cards button.more').count()>1);
    console.log(id,'installed, overwritten and deleted');
  }
  await page.evaluate(()=>window.slotConnection(!document.querySelector('.slot-list button')));
  await page.waitForFunction(()=>document.querySelector('#status').textContent.includes('已断开'));
  assert.equal(opened,0);
  assert.deepEqual(errors,[]);
  console.log('ARM CDC resource provisioning, 16 slots, preview, install, overwrite, delete, disconnect OK');
}finally{
  await fixture.close();
  await browser.close();
  server.close();
}
