// SPDX-License-Identifier: MIT
// Maintain one in-flight request per direction. The Kotlin side owns the
// actual Android USB host connection. No Web Serial implementation is needed.
let sequence=0;
const waiting=new Map();
window.k10Reply=(id,error,value)=>{
  const entry=waiting.get(id);
  if(!entry)return;
  waiting.delete(id);
  if(error)entry.reject(new Error(error));
  else entry.resolve(value);
};
function call(command,session=0,data=''){
  return new Promise((resolve,reject)=>{
    const id=++sequence;
    waiting.set(id,{resolve,reject});
    try{window.K10Installer.io(id,command,session,data);}
    catch(e){waiting.delete(id);reject(e);}
  });
}
export class WebSerialTransport {
  static async request({boot=false}={}){
    const link=new WebSerialTransport();
    link.kind='serial';
    link.id=Number(await call(boot?'boot':'open'));
    link.opened=true;
    return link;
  }
  async read(){
    const encoded=await call('read',this.id);
    return encoded===null ? null : Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));
  }
  async write(data){
    await call('write',this.id,btoa(String.fromCharCode(...data)));
  }
  async close(){
    if(!this.opened)return true;
    this.opened=false;
    await call('close',this.id);
    return true;
  }
}
