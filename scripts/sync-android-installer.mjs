// SPDX-License-Identifier: MIT
// Snapshot this project's installer and only its referenced release payloads.
import {readFile,writeFile,mkdir,cp,rm,readdir} from 'node:fs/promises';
import {resolve,dirname} from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {createHash} from 'node:crypto';
const base=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const src=resolve(process.argv[2]||resolve(base,'../web/docs'));
const output=resolve(base,'android/app/src/main/assets/installer');
const {profiles,release}=await import(pathToFileURL(resolve(src,'release.mjs')));
const data=new Set(['index.html','style.css','firmware.css','mark.svg','app.mjs','boot.mjs','firmware.mjs',
    'client.mjs','migration.mjs','lbj.mjs','acars.mjs','airports.mjs','pager.mjs','protocol/frame.mjs','release.mjs','lbj-data.json',
    'lbj-routes.json','resources/support.png','downloads/K10-Ovital-1.1.0.apk','guide/k10pro-install.mp4',
    'guide/k10pro-install.webp']);
const digests=new Map([
    ['8.01.53/compat/acarsrx-v9.k10app','fd55d44b3acd2d21f97f5f0d043d1930bf79f267decbbaabc2ce11396817e2dc'],
    ['8.01.53/compat/acarsrx-v7.k10app','d6511696b4bf2e6c92c35767ce994de1e954ca113d80d8f7b31305016eb14ba8'],
    ['8.01.53/compat/acarsrx.k10app','a7bb4b61b520f8c2b94a14079f0dc8cd7fab82628c020980042d3006fc8fe0e7'],
    ['8.01.53/compat/acarsrx-v6.k10app','8dcd6e4e6b76350f8b9dd311057ad18b5158f0c04f35356b3f325fbc28e656f0']
]);
for(const [name,item] of Object.entries(release)) if(name.startsWith('main'))
    digests.set('firmware/'+item.cps+'.bin',item.cps);
for(const p of Object.values(profiles)){
    for(const item of [p,p.control,p.aprsText,p.flight,p.detail,p.routes,...(p.previousControls||[]).flatMap(c=>[c,c.system])]) if(item?.asset)
       digests.set('resources/'+item.asset+'.bin',item.asset);
}
for(const folder of ['','8.01.53/']){
    const name=folder+'catalog.mjs';
    const {default:catalog}=await import(pathToFileURL(resolve(src,name)));
    data.add(name);
    for(const app of catalog) digests.set(folder+'examples/'+app.id+'.k10app',app.sha);
    for(const f of await readdir(resolve(src,folder+'lcd'))) data.add(folder+'lcd/'+f);
}
for(const f of await readdir(resolve(src,'licenses'))) data.add('licenses/'+f);
for(const [file,sha] of digests){
    const bytes=await readFile(resolve(src,file));
    if(createHash('sha256').update(bytes).digest('hex')!==sha)throw Error('Bad snapshot '+file);
    data.add(file);
}
await rm(output,{recursive:true,force:true});
for(const file of [...data].sort()){
    const dest=resolve(output,file);
    await mkdir(dirname(dest),{recursive:true});
    await cp(resolve(src,file),dest,{recursive:true});
}
const patch=async(file,changes)=>{
    const dest=resolve(output,file);
    let text=await readFile(dest,'utf8');
    for(const [search,replace] of changes){
        const found=search instanceof RegExp ? text.search(search)>=0 : text.includes(search);
        if(!found)throw Error('Review Android hook '+file+' '+search);
        text=text.replaceAll(search,replace);
    }
    await writeFile(dest,text);
};
await patch('index.html',[
    ['<head>', '<head><script>if(new URLSearchParams(location.search).get("theme")==="light")document.documentElement.dataset.theme="light"</script>'],
    ['</head>', '<link rel="stylesheet" href="mobile.css"></head>'],
    ['<body>', '<body class="mobile" data-tab="slots">'],
    [/<script type="module" src="app\.mjs(?:\?v=[a-zA-Z0-9.-]+)?"><\/script>/g, '<script type="module" src="mobile.mjs"></script>'],
    ['用机身 USB-C 连接电脑','用 OTG 数据线连接手机'],
    ['用桌面版 Chrome 或 Edge 和 USB-C 数据线操作。','使用 OTG 数据线连接手台。'],
    ['选择串口并写入','连接 USB 并写入'],
    ['再选择升级串口','再允许访问 USB'],
    ['点「连接手台」并选串口','点「连接手台」并允许访问 USB'],
]);
for(const file of ['app.mjs','firmware.mjs'])await patch(file,[
    ['./protocol/transports.mjs?v=serial2','./device.mjs'],
    ['if(!navigator.serial)','if(!window.K10Installer)']
]);
await patch('firmware.mjs',[
    ['WebSerialTransport.request({baudRate:38400})','WebSerialTransport.request({boot:true})'],
    ['选择串口并写入','连接 USB 并写入'],['请选择升级串口…','正在打开升级接口…'],
    ['writing=true;', 'writing=true;window.setBusy(true);'],
    ['writing=false;render();','writing=false;window.setBusy(false);render();'],
    ['在线固件','内置固件'],['正在下载并校验','正在读取并校验']
]);
await patch('app.mjs',[
    ['busy=true;render();','busy=true;window.setBusy(true);render();'],
    ['finally{busy=false;render();}', 'finally{busy=false;window.setBusy(false);render();}'],
    ['请选择手台正常开机后的 USB 串口。','请允许工作台访问手台 USB 接口。'],
    ['navigator.serial?.addEventListener','window.addEventListener'],
    ['if(transport?.port===e.target)','if(transport && e.detail===transport.id)'],
    ["location.assign($('workbench-link').dataset.url);","window.K10Installer.action('mirror');"],
    ["const query=new URLSearchParams(location.search);", `export {run,connect,disconnect,connected,slots,installer,render,selectTarget,filter,helperInfo};
const query=new URLSearchParams(location.search);`]
]);
console.log(data.size+' files, '+digests.size+' verified packages and resources');
for(const file of ['mobile.css','mobile.mjs','device.mjs']){
    await cp(resolve(base,'android/installer',file),resolve(output,file));
}
const {prepare}=await import(pathToFileURL(resolve(src,'../installer/prepare.mjs')));
await prepare(output);
