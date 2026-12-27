// SPDX-License-Identifier: MIT
import {run,connect,disconnect,connected,slots,installer,helperInfo} from './app.mjs';
const $=id=>document.getElementById(id);
const host=window.K10Installer;
const make=(tag,text,cls)=>{
  const el=document.createElement(tag);
  el.textContent=text;
  if(cls)el.className=cls;
  return el;
};
const action=(text,click)=>Object.assign(make('button',text),{onclick:click});
const repo='https://github.com/guanzi008/k10pro-nor-companion';
const home='https://k10.mm.md/';
const menu=make('section','','app-tools');
const title=make('h2','应用与资源');
const grid=make('div','','slot-list');
const before=$('connection');
before.insertBefore(grid,$('status'));
const help=make('div','','help-links');
help.append($('guide'),$('cps-link'),$('support'));
const upd=make('section','','updates');
upd.append(make('h2','K10 Pro 工作台'),make('p','已安装 v'+host.version()));
const release=make('p','从项目发布页检查 Android 更新。');
const check=action('检查更新',()=>{
  check.disabled=true;release.textContent='正在检查…';host.action('check');
});
window.updateStatus=text=>{release.textContent=text;check.disabled=false;};
const open=action('下载新版 APK',()=>host.external(repo+'/releases/latest'));
upd.append(release,check,open,make('hr',''),make('h3','固件与应用'),
  make('p','内置 8.01.53 与 8.01.49 固件及配套应用。升级工作台可更新内置资源，也可以从插件中心下载单个应用后导入。'),
  action('查看固件',()=>host.action('fw')),action('插件中心',()=>host.external(home)),
  action('奥维助手',()=>helperInfo()),
  make('hr',''),make('h3','使用与帮助'),help);
document.querySelector('main').insertBefore(upd,document.querySelector('footer'));
menu.append(title,make('p','正常开机后用 OTG 数据线连接，自动检查 NOR 资源。'));
before.prepend(menu);
$('first').querySelector('h1').textContent='安装主固件';
$('first').querySelector('p').textContent='选择适合手台的版本。首次使用请先备份。';
const steps=make('section','','mobile-steps');
steps.append(make('h3','USB 安装步骤'),make('p','1　手台关机，按住 PTT 开机进入升级模式。'),
  make('p','2　用 OTG 数据线连接手机，核对版本后写入。'),
  make('p','3　正常开机，切到槽位页连接并补装资源。'),
  action('操作视频',()=>$('guide-dialog').showModal()),action('前往槽位',()=>host.action('slots')));
$('first').append(steps);
const link=make('div','','slot-note');
before.append(link);
let prior='',busy=false;
window.setBusy=value=>{
  busy=value;
  host.busy(value);
};
function sync(){
  const active=connected();
  const labels=slots.map(x=>x?.name||'');
  const key=JSON.stringify([active,installer?.version,installer?.resourcesReady,installer?.workbenchConflict,installer?.inventory,labels,$('used').textContent]);
  if(prior===key)return;
  prior=key;
  grid.replaceChildren();
  if(active)for(let i=0;i<16;i++){
    const item=slots[i];
    const b=action(String(i+1).padStart(2,'0'),()=>{
      $('search').value=item?.name||'';
      $('filters').lastElementChild.click();
      $('catalog').scrollIntoView();
    });
    b.disabled=!item;
    b.setAttribute('aria-label','槽 '+(i+1)+(item?' · '+item.name:''));
    if(item){b.className='filled';b.title=item.name;}
    else if(!installer.available(i))b.className='reserved-slot';
    grid.append(b);
  }
  title.textContent=active?'手台应用槽 · '+labels.filter(Boolean).length+' / 16':'应用与资源';
  link.textContent=active?'点亮的槽位可查看已装应用。长按手台 8 键打开应用列表。':'';
  host.link(active,active && installer.version===15 && installer.resourcesReady && !installer.workbenchConflict);
}
new MutationObserver(sync).observe($('inventory'),{attributes:true,childList:true,subtree:true});
const messages=new MutationObserver(entries=>{
  for(const el of new Set(entries.map(e=>e.target))){
    const text=el.textContent.trim();
    if(text && !text.match(/正在核对.*\d+|已写入 \d+|^\d+ \/ /))host.log(text.slice(0,150));
  }
});
for(const id of ['status','fw-state','transfer-title','transfer-note'])messages.observe($(id),{childList:true});
window.showTab=tab=>{
  if(busy && tab!=='slots')return;
  for(const el of document.querySelectorAll('dialog[open]'))el.close();
  document.body.dataset.tab=tab;
  window.scrollTo(0,0);
  if(tab==='slots')sync();
};
window.connectForSlots=()=>{
  if(!busy && !document.querySelector('dialog[open]'))host.action('connectSlots');
};
window.slotConnection=on=>{
  if(busy || on===connected())return;
  run(on?connect:disconnect);
};
window.serialLost=id=>window.dispatchEvent(new CustomEvent('disconnect',{detail:id}));
window.installerBack=()=>{
  const dialog=document.querySelector('dialog[open]');
  if(dialog && (!busy || dialog.id==='modal'))dialog.close();
  else if(!busy) host.action('mirror');
};
const save=async a=>{
  try{
    const url=new URL(a.href);
    if(url.protocol!=='blob:' && url.origin!==location.origin)throw Error('文件来源无效');
    const result=await fetch(url);
    if(!result.ok)throw Error('文件读取失败');
    const bytes=new Uint8Array(await result.arrayBuffer());
    if(bytes.length>4*1024*1024)throw Error('文件太大');
    let raw='';
    for(let n=0;n<bytes.length;n+=8192)raw+=String.fromCharCode(...bytes.subarray(n,n+8192));
    host.save(a.download,btoa(raw));
  }catch(e){host.log(e.message);}
};
const click=HTMLAnchorElement.prototype.click;
HTMLAnchorElement.prototype.click=function(){
  if(this.download)return void save(this);
  click.call(this);
};
document.addEventListener('click',e=>{
  const a=e.target.closest('a[href]');
  if(!a)return;
  if(a.hasAttribute('download')){
    e.preventDefault();
    if(!a.download)a.download=a.href.split('/').pop();
    void save(a);
  }else if(!a.getAttribute('href').startsWith('#')){
    e.preventDefault();
    const url=new URL(a.href);
    if(url.origin===location.origin)host.external(home+url.pathname.slice(1));
    else host.external(a.href);
  }
},true);
// Keep the selected flash target independent of the connected radio's ABI.
window.showTab(new URLSearchParams(location.search).get('tab')||'slots');
sync();host.action('ready');
function sizeDialogs(){
  const h=Math.floor(visualViewport?.height||innerHeight);
  if(h>0) document.documentElement.style.setProperty('--dialog-height',Math.floor(h*.92)+'px');
}
window.addEventListener('resize',sizeDialogs);
window.visualViewport?.addEventListener('resize',sizeDialogs);
sizeDialogs();
