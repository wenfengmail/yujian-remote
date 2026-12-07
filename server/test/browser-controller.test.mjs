import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
const html=fs.readFileSync(new URL('../src/controller.html',import.meta.url),'utf8');
let script=html.match(/<script>([\s\S]*?)<\/script>/)[1];
// Run the exact page logic with only browser I/O adapters stubbed. Not DOM/real-device QA.
script=script.slice(0,script.lastIndexOf('(async()=>{try{if(!isSecureContext'));
const nodes=new Map(),store=new Map();let timer=0;
function element(id){if(!nodes.has(id))nodes.set(id,{id,value:'',checked:false,disabled:false,textContent:'',style:{},dataset:{},classList:{add(){},remove(){},toggle(){}},replaceChildren(){},append(){},setAttribute(){},addEventListener(){},close(){},showModal(){},getVideoPlaybackQuality(){return {totalVideoFrames:0}}});return nodes.get(id);}
const context=vm.createContext({crypto:webcrypto,TextEncoder,TextDecoder,Uint8Array,Uint8ClampedArray,Array,JSON,console,performance,URL,AbortSignal,Error,Promise,Map,Number,Math,Date,localStorage:{setItem(){},getItem(){return null}},sessionStorage:{setItem(){},getItem(){return null}},navigator:{},document:{hidden:false,getElementById:element,querySelectorAll(){return[]},createElement(){return element('new')},body:{classList:{add(){},remove(){}}},addEventListener(){}},window:{addEventListener(){}},indexedDB:{open(){return{}}},setTimeout(){return ++timer},clearTimeout(){},setInterval(){return ++timer},clearInterval(){},dbAdapter:async(op,key,value)=>{if(op==='get')return store.get(key);if(op==='put')store.set(key,structuredClone(value));if(op==='delete')store.delete(key);},isSecureContext:true});
vm.runInContext(script,context);
vm.runInContext('db=dbAdapter;',context);
await vm.runInContext(`(async()=>{
 const id='a'.repeat(32);devices=[{id,name:'test',auto:false,hasPin:false}];await seal('device:'+id,{credential:'test-only'});configuring=id;
 $('devicePin').value='2468';$('deviceName').value='测试设备';$('autoUnlock').checked=true;await saveSettings();
 const saved=await unseal('device:'+id);if(saved.pin!=='2468'||!devices[0].auto||!devices[0].hasPin)throw Error('configuration round-trip');
 $('devicePin').value='';await saveSettings();if((await unseal('device:'+id)).pin!=='2468')throw Error('blank should preserve');
 await clearPin();if((await unseal('device:'+id)).pin||devices[0].auto||devices[0].hasPin)throw Error('clear failed');
})()`,context);
assert.equal(store.get('key').extractable,false);assert.ok(store.get('device:'+ 'a'.repeat(32)).cipher instanceof ArrayBuffer);console.log('PASS encrypted config round-trip, blank preserve, clear, non-exportable key');
await vm.runInContext(`(async()=>{
 const r=new Remote({code:'12345678',controllerToken:'test',trusted:true,name:'test'});active=r;r.identity='session';r.control=true;r.lockKnown=true;r.locked=true;r.transportReady=()=>true;r.checkpoint=async()=>{};let sent=0;
 r.send=m=>{if(m.type==='prepare-unlock'){r.prepareResolve(true);r.prepareResolve=null;}if(m.type==='secure-pin')sent++;return true;};
 await r.submitPin('2468');if(sent!==1||!r.pendingSeq)throw Error('one submit');
 try{await r.submitPin('2468')}catch{}if(sent!==1)throw Error('duplicate submitted');
 const n=new Remote({code:r.code,controllerToken:'test',trusted:true,name:'test'});n.pendingSeq=r.pendingSeq;n.identity=r.identity;n.transportReady=()=>true;n.send=m=>{if(m.type==='secure-pin')sent++;return true;};n.queryResult();
 if(sent!==1||n.unlockIntent!==0)throw Error('reload replay');
 n.handleResult({seq:n.pendingSeq,result:-2});if(!n.pendingSeq)throw Error('unknown result must retain guard');
})()`,context);
console.log('PASS one PIN per user action, pending duplicate rejected, reload query only, unknown no replay');
assert.ok(!html.includes('<script src='));assert.ok(!html.includes('localStorage.setItem(\'password'));console.log('PASS no third-party scripts or plain password localStorage');
await vm.runInContext(`(async()=>{
 const id='a'.repeat(32);const r=new Remote({code:'22222222',controllerToken:'test',deviceId:id,trusted:true,name:'test'});active=r;r.revision=2;r.transportReady=()=>true;r.refresh=()=>{};r.lastFrame=performance.now();
 r.receiveScreenState({type:'screen-state',revision:2,stateSeq:5,on:false});
 if(r.screenOn!==false||r.frameReady()||$('screen').style.visibility!=='hidden'||$('waiting').hidden)throw Error('OFF must obscure stale frames');
 r.receiveScreenState({revision:2,stateSeq:4,on:true});if(r.screenOn!==false)throw Error('old state replay');
 r.receiveScreenState({revision:2,stateSeq:6,on:true});if(r.screenOn!==true||r.lastFrame!==0)throw Error('ON must await a new frame');
 r.close=()=>{r.closed=true;};let ends=0;api=async()=>{ends++;return{};};
 await disconnect();if(active!==null||connectBusy||disconnectBusy||ends!==2)throw Error('disconnect cleanup/latch');
 const next=new Remote({code:'33333333',controllerToken:'new',deviceId:id,name:'new'});active=next;
 r.closed=false;await r.receive({type:'ended',reason:'late old callback'});if(active!==next)throw Error('old callback cleared new session');
 await writeSession({code:'old'});await writeSession(null);if(await unseal('current-session'))throw Error('checkpoint resurrected ended room');
})()`,context);
console.log('PASS screen OFF hides stale video, ON waits new frame, state order, disconnect releases latch, late callback isolation');
await vm.runInContext(`(async()=>{
 const id='a'.repeat(32);active=null;connectBusy=false;disconnectBusy=false;ownTab=async()=>{};
 let opens=0;const original=Remote.prototype.open;Remote.prototype.open=async function(){opens++;};
 api=async()=>({code:'44444444',controllerToken:'test',expires:Date.now()+300000});
 await connectDevice(id,false);if(!active||opens!==1||connectBusy)throw Error('connect after disconnect did not start');
 await disconnect();await connectDevice(id,false);if(opens!==2||connectBusy||disconnectBusy)throw Error('second connect stuck');
 Remote.prototype.open=original;active.close();active=null;
})()`,context);
console.log('PASS repeated disconnect/one-click starts exactly one fresh connection each time');
await vm.runInContext(`(async()=>{
 const id='b'.repeat(32);devices=[];const r=new Remote({code:'55555555',controllerToken:'test',name:'test'});active=r;
 await r.receive({type:'bound-device',deviceId:id,credential:'c'.repeat(64)});if(devices.length||await unseal('device:'+id))throw Error('saved before permissions/media ready');
 r.identity='session';r.control=true;r.transportReady=()=>true;r.lastFrame=performance.now();
 await r.receive({type:'bound-device',deviceId:id,credential:'c'.repeat(64)});if(devices.length!==1||!devices[0].id||!(await unseal('device:'+id)))throw Error('ready binding missing');
 await r.receive({type:'bound-device',deviceId:id,credential:'c'.repeat(64)});if(devices.length!==1)throw Error('duplicate card');
 r.close();active=null;
})()`,context);
console.log('PASS rejected early binding, successful media-ready binding, no duplicate card');
