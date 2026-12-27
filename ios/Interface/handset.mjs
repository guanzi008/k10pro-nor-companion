// SPDX-License-Identifier: MIT
import {Handset} from './protocol/panel.mjs';

export function bindHandset(el, status, live) {
  const box=el('handset'), display=el('screen'), note=el('screen-note'), keys=el('keypad');
  const ctx=display.getContext('2d'), image=ctx.createImageData(128,64);
  let session, panel, pressed, leaving;
  const say=(text,error)=>status(note,text,error);
  const controls=[
    [20,'A/B'],[21,'V/M'],[22,'BAND'],[19,'侧键 3'],
    [2,'MENU'],[6,'◀'],[10,'▶'],[14,'EXIT'],
    [3,'1'],[7,'2'],[11,'3'],[15,'＊'],
    [4,'4'],[8,'5'],[12,'6'],[16,'0'],
    [5,'7'],[9,'8'],[13,'9'],[17,'#'],
    [0,'侧键 1'],[1,'侧键 2'],[18,'PTT · 按住讲话']
  ];
  const render=bytes=>{
    for(let y=0;y<64;y++)for(let x=0;x<128;x++) {
      const ink=bytes[(y>>3)*128+x]&(1<<(y&7));
      image.data.set(ink?[23,42,35,255]:[211,226,194,255],4*(y*128+x));
    }
    ctx.putImageData(image,0,0);
    for(const key of keys.children)key.disabled=!panel?.ready || (key.dataset.key==='18' && !panel.canTalk);
    if(panel){
      keys.dataset.tx=String(panel.held && panel.talking);
      say(panel.notice || (panel.held ? panel.talking?'正在发射，请对手台麦克风讲话':'等待手台确认…':'按住 PTT 讲话，松开结束。'),Boolean(panel.notice));
    }
  };
  function release(event,cancelled=true) {
    if (!pressed || (event && event.pointerId!==pressed.id))return;
    const {bit,start,button}=pressed;
    pressed=null;
    button.classList.remove('pressed');
    if(bit===18) {panel?.ptt(false);keys.dataset.tx='false';}
    else if(!cancelled)panel?.press(bit,performance.now()-start>=900);
  }
  for(const [bit,name] of controls) {
    const btn=document.createElement('button');
    btn.type='button';btn.disabled=true;btn.textContent=name;btn.dataset.key=bit;
    btn.oncontextmenu=e=>e.preventDefault();
    btn.onpointerdown=e=>{
      if(!panel?.ready || e.button!==0 || pressed || leaving)return;
      btn.setPointerCapture(e.pointerId);
      pressed={id:e.pointerId,start:performance.now(),bit,button:btn};
      btn.classList.add('pressed');
      if(bit===18)panel.ptt(true);
    };
    btn.onpointerup=e=>release(e,false);
    btn.onpointercancel=btn.onlostpointercapture=e=>release(e);
    btn.onclick=e=>{if(e.detail===0 && bit!==18 && !pressed)panel?.press(bit,false)};
    keys.append(btn);
  }
  function stop() {
    if(leaving)return leaving;
    if(!panel)return;
    const old=panel;
    release();
    old.ptt(false);old.queue.length=0;
    const owner=session;
    leaving=(async()=>{
      // Keep the session open while a pending PTT release is acknowledged.
      for(let n=0;n<20 && !owner.closed && old.pendingUp;n++)await new Promise(r=>setTimeout(r,40));
      old.stopPanel();
      if(panel===old)panel=null;
      owner.panelActive=false;
      for(const key of keys.children)key.disabled=true;
      if(owner===session && !owner.closed)void live.refresh();
    })().finally(()=>{leaving=null});
    return leaving;
  }
  box.ontoggle=async()=>{
    if(!box.open){await stop();return;}
    if(leaving)await leaving;
    if(!box.open || panel)return;
    if(!session?.live || !live.safeToEdit() || session.configBusy) {
      say('请先退出收音、短波、调频或设置读写，重新展开面板。',true);return;
    }
    session.panelActive=true;
    const current=panel=new Handset(session,render,say);
    say('正在读取屏幕…');
    try{await current.run();}
    catch(error){if(current===panel){say(error.message,true);await stop();}}
  };
  function hide(){release();box.open=false;return stop()}
  addEventListener('k10-page',e=>{if(e.detail!=='radio')void hide()});
  addEventListener('blur',()=>release());
  addEventListener('k10-background',()=>void hide());
  document.addEventListener('visibilitychange',()=>{if(document.hidden)void hide()});
  return {
    bind(next){ if(session!==next){void hide();session=next;ctx.clearRect(0,0,128,64);} },
    shutdown:hide
  };
}
