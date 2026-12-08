import { SELF, runInDurableObject } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { expect, it } from "vite-plus/test";

it("exposes health without secrets", async () => {
  const response = await SELF.fetch("https://example.com/health");
  expect(response.status).toBe(200);
  expect(await response.json()).toMatchObject({ ok: true, version: "0.2.0" });
});
it("rejects unknown routes and unsupported methods", async () => {
  expect((await SELF.fetch("https://example.com/missing")).status).toBe(404);
  expect((await SELF.fetch("https://example.com/rooms", { method: "DELETE" })).status).toBe(405);
});
it("creates independent short-lived rooms and rejects unauthenticated ICE", async () => {
  const first = await SELF.fetch("https://example.com/rooms", { method: "POST" });
  const second = await SELF.fetch("https://example.com/rooms", { method: "POST" });
  expect(first.status).toBe(201);
  const a = await first.json() as { code: string; hostToken: string; expires: number };
  const b = await second.json() as { code: string; hostToken: string };
  expect(a.code).toMatch(/^\d{8}$/); expect(a.hostToken).toHaveLength(64);
  expect(a.code).not.toBe(b.code); expect(a.hostToken).not.toBe(b.hostToken);
  const unauthorized = await SELF.fetch(`https://example.com/rooms/${a.code}/ice`, { method: "POST" });
  expect(unauthorized.status).toBe(401);
  const premature = await SELF.fetch(`https://example.com/rooms/${a.code}/ice`, { method: "POST", headers: { Authorization: `Bearer ${a.hostToken}` } });
  expect(premature.status).toBe(403);
  const offline = await SELF.fetch(`https://example.com/rooms/${a.code}/join`, { method: "POST", body: '{}' });
  expect(offline.status).toBe(409);
});
it("allows a request only after host socket is online and rejects another controller", async () => {
  const created = await SELF.fetch("https://example.com/rooms", { method: "POST" });
  const a = await created.json() as { code: string; hostToken: string };
  const connection = await SELF.fetch(`https://example.com/rooms/${a.code}/ws`, { headers: { Upgrade: "websocket", Authorization: `Bearer ${a.hostToken}` } });
  expect(connection.status).toBe(101);
  connection.webSocket!.accept();
  const joined = await SELF.fetch(`https://example.com/rooms/${a.code}/join`, { method: "POST", body: JSON.stringify({label:'test phone'}) });
  expect(joined.status).toBe(200);
  expect((await joined.json() as {controllerToken: string}).controllerToken).toHaveLength(64);
  expect((await SELF.fetch(`https://example.com/rooms/${a.code}/join`, { method: "POST", body:'{}' })).status).toBe(409);
  connection.webSocket!.close();
});

it("serves a CSP-protected controller page and rejects cross-site actions",async()=>{
  const page=await SELF.fetch("https://example.com/control");expect(page.status).toBe(200);
  expect(page.headers.get("Content-Security-Policy")).toContain("script-src 'sha256-");expect(page.headers.get("Content-Security-Policy")).toContain("frame-ancestors 'none'");
  const html=await page.text();expect(html).toContain("设备设置");expect(html).toContain("AES-GCM");expect(html).not.toContain("<script src=");
  expect((await SELF.fetch("https://example.com/rooms",{method:"POST",headers:{Origin:"https://untrusted.example"}})).status).toBe(403);
});
it("uses one-time same-origin browser socket tickets without credentials in URL",async()=>{
  const a=await activeRoom(true);
  const path=a.url+"/web-ticket";
  expect((await SELF.fetch(path,{method:"POST",body:"{}"})).status).toBe(401);
  expect((await SELF.fetch(path,{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`},body:"{}"})).status).toBe(403);
  const ticket=await SELF.fetch(path,{method:"POST",headers:{Authorization:`Bearer ${a.controllerToken}`},body:JSON.stringify({resume:true})});
  const data=await ticket.json() as {ticket:string};expect(data.ticket).toMatch(/^[a-f0-9]{64}$/);
  const headers={Upgrade:"websocket",Origin:"https://example.com","Sec-WebSocket-Protocol":`yujian-v1, yujian-ticket.${data.ticket}`};
  const restored=waitMessage(a.host,"peer-resumed");const ws=await SELF.fetch(a.url+"/ws",{headers});expect(ws.status).toBe(101);expect(ws.headers.get("Sec-WebSocket-Protocol")).toBe("yujian-v1");ws.webSocket!.accept();
  const state=await restored;expect(state.sessionId).toBe(a.snapshot.sessionId);expect(state.expires).toBe(a.snapshot.expires);
  expect((await SELF.fetch(a.url+"/ws",{headers})).status).toBe(401);
  await SELF.fetch(a.url+"/end",{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`}});a.host.close();a.controller.close();ws.webSocket!.close();
});
it("forwards screen power state only from the authorized host",async()=>{
  const a=await activeRoom(true);const received=waitMessage(a.controller,"screen-state");
  a.host.send(JSON.stringify({type:"screen-state",on:false,stateSeq:1,revision:0}));expect(await received).toMatchObject({on:false,stateSeq:1,revision:0});
  const messages:Record<string,unknown>[]=[];a.host.addEventListener("message",e=>{messages.push(JSON.parse(e.data as string));});
  a.controller.send(JSON.stringify({type:"screen-state",on:true,stateSeq:2,revision:0}));
  const pong=waitMessage(a.controller,"pong");a.controller.send(JSON.stringify({type:"ping"}));await pong;
  expect(messages.some(x=>x.type==="screen-state")).toBe(false);
  await SELF.fetch(a.url+"/end",{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`}});a.host.close();a.controller.close();
});
function waitMessage(ws: WebSocket, type: string): Promise<Record<string, unknown>> {
  return new Promise((resolve,reject) => {
    const timer=setTimeout(() => reject(new Error(`waiting ${type}`)),3000);
    const f=(event: MessageEvent) => {const m=JSON.parse(event.data as string);if(m.type===type){clearTimeout(timer);ws.removeEventListener("message",f);resolve(m);}};
    ws.addEventListener("message",f);
  });
}
async function activeRoom(control=false) {
  const response=await SELF.fetch("https://example.com/rooms",{method:"POST"});
  const room=await response.json() as {code:string;hostToken:string};
  const url=`https://example.com/rooms/${room.code}`;
  const hostResponse=await SELF.fetch(`${url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${room.hostToken}`}});
  const host=hostResponse.webSocket!;host.accept();
  const join=await SELF.fetch(`${url}/join`,{method:"POST",body:"{}"});
  const {controllerToken}=await join.json() as {controllerToken:string};
  const controllerResponse=await SELF.fetch(`${url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${controllerToken}`}});
  const controller=controllerResponse.webSocket!;controller.accept();
  const accepted=waitMessage(controller,"accepted");
  host.send(JSON.stringify({type:"accept",control}));
  const snapshot=await accepted;
  return {...room,url,host,controller,controllerToken,snapshot};
}
it("resumes the same granted session without extending expiry or changing scope",async()=>{
  const a=await activeRoom(false);
  const paused=waitMessage(a.host,"peer-paused");a.controller.close(1000,"network test");await paused;
  const resumed=waitMessage(a.host,"peer-resumed");
  const response=await SELF.fetch(`${a.url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${a.controllerToken}`,"X-Remote-Resume":"1"}});
  expect(response.status).toBe(101);response.webSocket!.accept();
  const m=await resumed;
  expect(m.sessionId).toBe(a.snapshot.sessionId);expect(m.expires).toBe(a.snapshot.expires);expect(m.control).toBe(false);expect(m.revision).toBe(1);
  expect((await SELF.fetch(`${a.url}/join`,{method:"POST",body:"{}"})).status).toBe(409);
  await SELF.fetch(`${a.url}/end`,{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`}});
  a.host.close();response.webSocket!.close();
});
it("invalidates tokens on explicit end and rejects an unauthenticated end",async()=>{
  const a=await activeRoom(true);
  expect((await SELF.fetch(`${a.url}/end`,{method:"POST",headers:{Authorization:"Bearer bad"}})).status).toBe(401);
  expect((await SELF.fetch(`${a.url}/end`,{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`}})).status).toBe(200);
  expect((await SELF.fetch(`${a.url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${a.controllerToken}`,"X-Remote-Resume":"1"}})).status).toBe(410);
  a.host.close();a.controller.close();
});
it("allows authenticated socket replacement but rejects ordinary duplicate sockets",async()=>{
  const a=await activeRoom(true);
  expect((await SELF.fetch(`${a.url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${a.controllerToken}`}})).status).toBe(409);
  const response=await SELF.fetch(`${a.url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${a.controllerToken}`,"X-Remote-Resume":"1"}});
  expect(response.status).toBe(101);response.webSocket!.accept();
  const pong=waitMessage(a.host,"pong");a.host.send(JSON.stringify({type:"ping"}));expect((await pong).peersOnline).toBe(true);
  await SELF.fetch(`${a.url}/end`,{method:"POST",headers:{Authorization:`Bearer ${a.hostToken}`}});a.host.close();a.controller.close();response.webSocket!.close();
});
it("does not mint persistent trust until both endpoints are ready",async()=>{
  const created=await SELF.fetch("https://example.com/rooms",{method:"POST",headers:{"CF-Connecting-IP":"pairing-readiness-test"}});const room=await created.json() as {code:string;hostToken:string};const url=`https://example.com/rooms/${room.code}`;
  const hr=await SELF.fetch(url+"/ws",{headers:{Upgrade:"websocket",Authorization:`Bearer ${room.hostToken}`}});const host=hr.webSocket!;host.accept();
  const joined=await SELF.fetch(url+"/join",{method:"POST",body:"{}",headers:{"CF-Connecting-IP":"pairing-readiness-test"}});const {controllerToken}=await joined.json() as {controllerToken:string};
  const cr=await SELF.fetch(url+"/ws",{headers:{Upgrade:"websocket",Authorization:`Bearer ${controllerToken}`}});const controller=cr.webSocket!;controller.accept();
  const accepted=waitMessage(controller,"accepted");host.send(JSON.stringify({type:"accept",control:true,trust:true}));await accepted;
  await runInDurableObject(env.ROOMS.getByName(room.code),async (_instance,state)=>{expect((await state.storage.get<{trustDevice?:string}>("state"))?.trustDevice).toBeUndefined();});
  const pong=waitMessage(host,"pong");host.send(JSON.stringify({type:"pairing-ready",revision:0}));host.send(JSON.stringify({type:"ping"}));await pong;
  await runInDurableObject(env.ROOMS.getByName(room.code),async (_instance,state)=>{expect((await state.storage.get<{trustDevice?:string}>("state"))?.trustDevice).toBeUndefined();});
  await SELF.fetch(url+"/end",{method:"POST",headers:{Authorization:`Bearer ${room.hostToken}`}});
  await runInDurableObject(env.ROOMS.getByName(room.code),async (_instance,state)=>{expect((await state.storage.get<{trustDevice?:string}>("state"))?.trustDevice).toBeUndefined();});host.close();controller.close();
});
it("replays persisted binding until role ACK, including socket replacement",async()=>{
  const response=await SELF.fetch('https://example.com/rooms',{method:'POST',headers:{'CF-Connecting-IP':'binding-ack-test'}});
  const room=await response.json() as {code:string;hostToken:string};const url=`https://example.com/rooms/${room.code}`;
  const hr=await SELF.fetch(url+'/ws',{headers:{Upgrade:'websocket',Authorization:`Bearer ${room.hostToken}`}});const host=hr.webSocket!;host.accept();
  const join=await SELF.fetch(url+'/join',{method:'POST',body:'{}',headers:{'CF-Connecting-IP':'binding-ack-test'}});const {controllerToken}=await join.json() as {controllerToken:string};
  const cr=await SELF.fetch(url+'/ws',{headers:{Upgrade:'websocket',Authorization:`Bearer ${controllerToken}`}});const controller=cr.webSocket!;controller.accept();
  const accept=waitMessage(controller,'accepted');host.send(JSON.stringify({type:'accept',control:true,trust:true}));const state=await accept;
  const hb=waitMessage(host,'bound-device'),cb=waitMessage(controller,'bound-device');host.send(JSON.stringify({type:'pairing-ready',revision:0}));controller.send(JSON.stringify({type:'pairing-ready',revision:0}));const [h,c]=await Promise.all([hb,cb]);
  expect(h.sessionId).toBe(state.sessionId);expect(c.sessionId).toBe(state.sessionId);
  const replay=waitMessage(controller,'bound-device');controller.send(JSON.stringify({type:'ping'}));expect(await replay).toEqual(c);
  const paused=waitMessage(host,'peer-paused');controller.close();await paused;
  const rr=await SELF.fetch(url+'/ws',{headers:{Upgrade:'websocket',Authorization:`Bearer ${controllerToken}`,'X-Remote-Resume':'1'}});const resumed=rr.webSocket!;
  const restored=waitMessage(resumed,'bound-device');resumed.accept();expect(await restored).toEqual(c);
  // Wrong identity ACK cannot suppress redelivery.
  const repeat=waitMessage(resumed,'bound-device');resumed.send(JSON.stringify({type:'binding-ack',deviceId:c.deviceId,sessionId:'wrong'}));resumed.send(JSON.stringify({type:'ping'}));expect(await repeat).toEqual(c);
  resumed.send(JSON.stringify({type:'binding-ack',deviceId:c.deviceId,sessionId:state.sessionId}));host.send(JSON.stringify({type:'binding-ack',deviceId:h.deviceId,sessionId:state.sessionId}));
  const pong=waitMessage(host,'pong');host.send(JSON.stringify({type:'ping'}));await pong;
  await runInDurableObject(env.ROOMS.getByName(room.code),async(_instance,state)=>{const s=await state.storage.get<{binding?:unknown;trustDevice?:string}>('state');expect(s?.binding).toBeUndefined();expect(s?.trustDevice).toBe(h.deviceId);});
  await SELF.fetch(url+'/end',{method:'POST',headers:{Authorization:`Bearer ${room.hostToken}`}});host.close();resumed.close();
});
it("binds trust explicitly, authorizes only the controller key, and revokes it",async()=>{
  const response=await SELF.fetch("https://example.com/rooms",{method:"POST"});
  const room=await response.json() as {code:string;hostToken:string};const url=`https://example.com/rooms/${room.code}`;
  const hr=await SELF.fetch(`${url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${room.hostToken}`}});const host=hr.webSocket!;host.accept();
  const join=await SELF.fetch(`${url}/join`,{method:"POST",body:"{}"});const {controllerToken}=await join.json() as {controllerToken:string};
  const cr=await SELF.fetch(`${url}/ws`,{headers:{Upgrade:"websocket",Authorization:`Bearer ${controllerToken}`}});const controller=cr.webSocket!;controller.accept();
  const hb=waitMessage(host,"bound-device"),cb=waitMessage(controller,"bound-device");
  const accepted=waitMessage(controller,"accepted");host.send(JSON.stringify({type:"accept",control:false,trust:true}));await accepted;
  host.send(JSON.stringify({type:"pairing-ready",revision:0}));controller.send(JSON.stringify({type:"pairing-ready",revision:0}));const [h,c]=await Promise.all([hb,cb]);
  expect(h.deviceId).toBe(c.deviceId);expect(h.credential).not.toBe(c.credential);
  const device=`https://example.com/devices/${h.deviceId}`;
  const auth=(key:unknown)=>({Authorization:`Bearer ${key}`});
  expect((await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth("bad")})).status).toBe(401);
  expect((await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID()})})).status).toBe(409);
  const online=await SELF.fetch(`${device}/ws`,{headers:{Upgrade:"websocket",...auth(h.credential)}});online.webSocket!.accept();
  const notice=waitMessage(online.webSocket!,"trusted-session");
  const connected=await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID()})});expect(connected.status).toBe(200);
  expect((await notice).control).toBe(false);
  const next=await connected.json() as {code:string;controllerToken:string};
  expect(next.controllerToken).not.toBe(controllerToken);
  expect((await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID()})})).status).toBe(409);
  const retry=await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID(),resume:true})});
  expect(retry.status).toBe(200);expect(await retry.json()).toMatchObject({code:next.code,controllerToken:next.controllerToken,resume:false});
  const nh=await SELF.fetch(`https://example.com/rooms/${next.code}/ws`,{headers:{Upgrade:"websocket",...auth((await notice).hostToken)}});nh.webSocket!.accept();
  const nc=await SELF.fetch(`https://example.com/rooms/${next.code}/ws`,{headers:{Upgrade:"websocket",...auth(next.controllerToken)}});nc.webSocket!.accept();
  const granted=waitMessage(nc.webSocket!,"accepted");nh.webSocket!.send(JSON.stringify({type:"accept",control:true}));const first=await granted;
  const paused=waitMessage(nh.webSocket!,"peer-paused");nc.webSocket!.close();await paused;
  const recovered=await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID(),resume:true})});
  expect(recovered.status).toBe(200);expect(await recovered.json()).toMatchObject({code:next.code,controllerToken:next.controllerToken,expires:first.expires,resume:true});
  const back=waitMessage(nh.webSocket!,"peer-resumed");
  const nr=await SELF.fetch(`https://example.com/rooms/${next.code}/ws`,{headers:{Upgrade:"websocket",...auth(next.controllerToken),"X-Remote-Resume":"1"}});nr.webSocket!.accept();
  const snapshot=await back;expect(snapshot.sessionId).toBe(first.sessionId);expect(snapshot.expires).toBe(first.expires);expect(snapshot.control).toBe(false);
  expect((await SELF.fetch(`${device}/disconnect`,{method:"POST",headers:auth(h.credential),body:"{}"})).status).toBe(403);
  expect((await SELF.fetch(`${device}/disconnect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({code:"00000000"})})).status).toBe(409);
  expect((await SELF.fetch(`${device}/disconnect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({code:next.code})})).status).toBe(200);
  expect((await SELF.fetch(`https://example.com/rooms/${next.code}/ws`,{headers:{Upgrade:"websocket",...auth(next.controllerToken),"X-Remote-Resume":"1"}})).status).toBe(410);
  nh.webSocket!.close();nr.webSocket!.close();
  const newNotice=waitMessage(online.webSocket!,"trusted-session");
  const fresh=await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID(),resume:true})});
  expect(fresh.status).toBe(200);const renewed=await fresh.json() as {code:string;controllerToken:string};
  const freshHost=await newNotice;expect(renewed.code).not.toBe(next.code);
  // Recovery deadline is enforced by lookup even if the alarm has not run yet.
  await runInDurableObject(env.ROOMS.getByName(renewed.code),async (_instance,state)=>{
    const saved=await state.storage.get<{disconnected?:Record<string,number>}>("state");
    saved!.disconnected={controller:Date.now()-90001};await state.storage.put("state",saved);
  });
  const expired=await SELF.fetch(`https://example.com/rooms/${renewed.code}/ws`,{headers:{Upgrade:"websocket",...auth(renewed.controllerToken),"X-Remote-Resume":"1"}});
  expect(expired.status).toBe(410);expect(freshHost.control).toBe(false);
  expect((await SELF.fetch(`${device}/revoke`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID()})})).status).toBe(403);
  expect((await SELF.fetch(`${device}/revoke`,{method:"POST",headers:auth(h.credential)})).status).toBe(200);
  expect((await SELF.fetch(`${device}/connect`,{method:"POST",headers:auth(c.credential),body:JSON.stringify({requestId:crypto.randomUUID()})})).status).toBe(410);
  expect((await SELF.fetch(`https://example.com/rooms/${next.code}/ws`,{headers:{Upgrade:"websocket",...auth(next.controllerToken)}})).status).toBe(410);
  await SELF.fetch(`${url}/end`,{method:"POST",headers:auth(room.hostToken)});host.close();controller.close();online.webSocket!.close();
});
