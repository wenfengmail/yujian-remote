import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
const html=fs.readFileSync(new URL('../src/controller.html',import.meta.url),'utf8');
let script=html.match(/<script>([\s\S]*?)<\/script>/)[1];
// Run the exact page logic with only browser I/O adapters stubbed. Not DOM/real-device QA.
script=script.slice(0,script.lastIndexOf('(async()=>{try{if(!isSecureContext'));
const nodes=new Map(),store=new Map();let timer=0;
function element(id){if(!nodes.has(id))nodes.set(id,{id,value:'',checked:false,disabled:false,textContent:'',style:{},dataset:{},classList:{add(){},remove(){},toggle(){},contains(){return false}},replaceChildren(){},append(){},setAttribute(){},addEventListener(){},close(){},showModal(){},getVideoPlaybackQuality(){return {totalVideoFrames:0}},getBoundingClientRect(){return {left:0,top:0,width:1000,height:800}}});return nodes.get(id);}
const context=vm.createContext({crypto:webcrypto,TextEncoder,TextDecoder,Uint8Array,Uint8ClampedArray,Array,JSON,console,performance,URL,AbortSignal,Error,Promise,Map,Number,Math,Date,localStorage:{setItem(){},getItem(){return null}},sessionStorage:{setItem(){},getItem(){return null}},navigator:{},document:{hidden:false,getElementById:element,querySelectorAll(){return[]},querySelector(){return null},createElement(){return element('new')},body:{classList:{add(){},remove(){},contains(){return false}}},addEventListener(){}},window:{addEventListener(){}},indexedDB:{open(){return{}}},setTimeout(){return ++timer},clearTimeout(){},setInterval(){return ++timer},clearInterval(){},dbAdapter:async(op,key,value)=>{if(op==='get')return store.get(key);if(op==='put')store.set(key,structuredClone(value));if(op==='delete')store.delete(key);},isSecureContext:true});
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
 const id='a'.repeat(32);const r=new Remote({code:'22222222',controllerToken:'test',deviceId:id,trusted:true,name:'test'});active=r;r.revision=2;r.transportReady=()=>true;r.refresh=()=>{};r.lastFrame=performance.now();r.geometry='portrait';r.frameGeometry=r.geometry;r.frameGeneration=r.generation;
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
 r.identity='session';r.control=true;r.transportReady=()=>true;r.lastFrame=performance.now();r.geometry='portrait';r.frameGeometry=r.geometry;r.frameGeneration=r.generation;
 await r.receive({type:'bound-device',deviceId:id,credential:'c'.repeat(64)});if(devices.length!==1||!devices[0].id||!(await unseal('device:'+id)))throw Error('ready binding missing');
 await r.receive({type:'bound-device',deviceId:id,credential:'c'.repeat(64)});if(devices.length!==1)throw Error('duplicate card');
 r.close();active=null;
})()`,context);
console.log('PASS rejected early binding, successful media-ready binding, no duplicate card');
await vm.runInContext(`(async()=>{
 const id='d'.repeat(32);devices=[];const r=new Remote({code:'66666666',controllerToken:'test',name:'test',pairingAttested:true});active=r;r.identity='session';r.control=true;r.frameReady=()=>false;let ack=0;r.signal=m=>{if(m.type==='binding-ack')ack++;};
 await r.receive({type:'bound-device',deviceId:id,credential:'e'.repeat(64),sessionId:'wrong'});if(devices.length)throw Error('wrong session accepted');
 await r.receive({type:'bound-device',deviceId:id,credential:'e'.repeat(64),sessionId:'session'});if(devices.length!==1||ack!==1)throw Error('attested binding lost during frame gap');
 const s=await unseal('device:'+id);s.pin='2468';await seal('device:'+id,s);
 await r.receive({type:'bound-device',deviceId:id,credential:'e'.repeat(64),sessionId:'session'});if(ack!==2||(await unseal('device:'+id)).pin!=='2468'||devices.length!==1)throw Error('replay lost PIN or duplicate');r.close();active=null;
})()`,context);
console.log('PASS binding replay after frame gap, session mismatch rejected, ack after persistence, preserves PIN');
await vm.runInContext(`(()=>{
 const r=new Remote({code:'77777777',controllerToken:'test',name:'test'});active=r;r.identity='session';r.peers=true;r.control=true;r.pc={connectionState:'connected'};r.ws={readyState:1,send(){}};r.checkpoint=async()=>{};
 const old={id:1,readyState:'open',close(){}},next={id:2,readyState:'open',close(){}};r.attachData(old);const lateClose=old.onclose,lateMessage=old.onmessage;r.attachData(next);r.paused=false;r.unlockIntent=42;lateClose();lateMessage({data:JSON.stringify({type:'geometry',width:1,height:1,geometry:'stale'})});if(r.paused||r.unlockIntent!==42||r.geometry==='stale')throw Error('old channel mutated new connection');
 r.geometry='portrait';r.width=1080;r.height=2358;r.lastFrame=performance.now();r.frameGeometry=r.geometry;r.frameGeneration=r.generation;r.lease='old';r.leaseAt=performance.now();
 next.onmessage({data:JSON.stringify({type:'geometry',width:2358,height:1080,geometry:'landscape',revision:0})});next.onmessage({data:JSON.stringify({type:'lease',lease:'new',geometry:'landscape',revision:0})});if(r.lastFrame||r.frameReady())throw Error('old frame enabled new geometry');r.frameAfter=0;r.noteFrame(1080,2358,1);if(r.frameReady())throw Error('wrong orientation accepted');r.noteFrame(1179,540,2);if(!r.frameReady())throw Error('scaled same-aspect frame rejected');r.close();active=null;
})()`,context);
console.log('PASS stale channel callbacks ignored, geometry waits correct new frame, encoded downscale supported');
// Fallback video counters: frames seen while OFF are baseline, not post-wake evidence.
const polls=[];context.setInterval=fn=>{polls.push(fn);return polls.length;};let counter=100,time=9000,media=1;
context.performance={now:()=>time};const video=element('screen');video.getVideoPlaybackQuality=()=>({totalVideoFrames:counter});video.videoWidth=1080;video.videoHeight=2358;video.currentTime=media;
vm.runInContext(`r=new Remote({code:'88888888',controllerToken:'test',name:'test'});active=r;r.identity='session';r.control=true;r.peers=true;r.paused=false;r.ws={readyState:1,send(){}};r.pc={connectionState:'connected'};r.dc={readyState:'open',send(){},close(){}};r.geometry='portrait';r.width=1080;r.height=2358;r.lease='lease';r.leaseAt=performance.now();r.screenOn=false;r.watchFrame();`,context);
counter=110;polls.at(-1)();vm.runInContext(`r.receiveScreenState({revision:0,stateSeq:1,on:true});`,context);time+=500;polls.at(-1)();assert.equal(vm.runInContext('!!r.lastFrame',context),false);
counter++;video.currentTime=++media;polls.at(-1)();assert.equal(vm.runInContext('!!r.frameReady()',context),true);
vm.runInContext(`r.dc.close=()=>{};r.attachData({id:3,readyState:'open',send(){},close(){}});r.paused=false;r.dc.onmessage({data:JSON.stringify({type:'capture-state',state:'restarting',session:r.identity,revision:0})});if(r.lastFrame||r.lease||!r.paused)throw Error('capture fault retained usable old frame');r.close();active=null;`,context);
console.log('PASS OFF counters cannot revive old frame after wake, real advance enables frame, capture restart blocks input');
await vm.runInContext(`(()=>{
 const r=new Remote({code:'99999999',controllerToken:'test',name:'UI test'});active=r;r.identity='session';r.revision=1;r.geometry='portrait';r.width=800;r.height=500;r.frameReady=()=>true;r.update=()=>{};
 let sent=[];r.input=(...args)=>{sent.push(args);return true;};$('stage').focus=()=>{};$('stage').setPointerCapture=()=>{};$('waiting').hidden=true;
 const ev=(id,x,y)=>({pointerId:id,clientX:x,clientY:y,button:0,pointerType:'touch',preventDefault(){}});
 clearGestures();viewing={zoom:1,panX:0,panY:0};pointerDown(ev(1,400,400));pointerDown(ev(2,600,400));pointerMove(ev(2,700,400));pointerUp(ev(1,400,400));pointerUp(ev(2,700,400));if(sent.length||viewing.zoom<=1)throw Error('local pinch leaked remote input');
 pointerDown(ev(3,500,400));pointerUp(ev(3,500,400));if(sent.length!==1||sent[0][0]!=='tap'||Math.abs(sent[0][1]-.5)>.11)throw Error('single input after pinch/inverse map');
 const before=JSON.stringify(viewing);fitView();if(viewing.zoom!==1||viewing.panX||viewing.panY||sent.length!==1)throw Error('fit must be local');
 pointerDown(ev(4,400,400));r.frameEpoch++;cancelGestures();pointerUp(ev(4,400,400));if(sent.length!==1)throw Error('rotation leaked pending gesture');
 toggleTools();if(!toolsOpen||$('toolShield').hidden||$('floating-tools').hidden)throw Error('tool expansion');closeTools();if(toolsOpen||!$('floating-tools').hidden)throw Error('tool collapse');r.close();active=null;
})()`,context);
assert.ok(html.includes('edge-handle')&&html.includes('tool-shield'));assert.ok(!html.includes('data-platform=')&&!html.includes('multi-start')&&!html.includes('模拟新画面到达'));console.log('PASS V4.1 local pinch/inverse coordinates, all-up guard, local fit, rotation cancel, tools collapse; no demo control/multitouch protocol');
