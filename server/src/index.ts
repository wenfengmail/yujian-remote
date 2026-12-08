import { DurableObject, WorkerEntrypoint } from "cloudflare:workers";
import controllerHtml from "./controller.html?raw";

type Role = "host" | "controller";
type RoomState = {
  hostToken: string; controllerToken?: string; label?: string;
  phase: "waiting" | "pending" | "active" | "ended";
  expires: number; control: boolean; issued: number; issuedTo: Partial<Record<Role, boolean>>;
  sessionId?: string; revision?: number; trustDevice?: string; trustedControl?: boolean;
  iceCache?: Partial<Record<Role,{iceServers:unknown[];expires:number}>>;
  sockets?: Partial<Record<Role, string>>; disconnected?: Partial<Record<Role, number>>;
  webTickets?: Record<string,{role:Role;resume:boolean;expires:number}>;
  pendingTrust?: boolean; pairingReady?: Partial<Record<Role,boolean>>;
  binding?: {deviceId:string;sessionId:string;hostKey:string;controllerKey:string;acked:Partial<Record<Role,boolean>>};
};
type Attachment = { role: Role; socketId: string; window: number; count: number };
const RECOVERY_MS = 90000;
const json = (body: unknown, status = 200) => Response.json(body, { status, headers: { "Cache-Control": "no-store" } });
const token = () => Array.from(crypto.getRandomValues(new Uint8Array(32)), x => x.toString(16).padStart(2, "0")).join("");
const equal = (a: string, b?: string) => {
  if (!b || a.length !== b.length) return false;
  let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i); return d === 0;
};
const bearer = (r: Request) => r.headers.get("Authorization")?.replace(/^Bearer /, "") || "";
const codePattern = /^[0-9]{8}$/;

export class RequestGate extends DurableObject<Env> {
  async allow(kind: string, limit: number, period: number): Promise<boolean> {
    const key = `${kind}:${Math.floor(Date.now() / period)}`;
    const count = (await this.ctx.storage.get<number>(key)) || 0;
    if (count >= limit) return false;
    await this.ctx.storage.put(key, count + 1);
    await this.ctx.storage.setAlarm(Date.now() + period * 2);
    return true;
  }
  async alarm() { await this.ctx.storage.deleteAll(); }
}

export class RemoteRoom extends DurableObject<Env> {
  async trustedCreate(control: boolean): Promise<{code:string;hostToken:string;controllerToken:string;expires:number}|null> {
    const created=await this.create();if(!created)return null;
    const s=(await this.ctx.storage.get<RoomState>("state"))!;
    s.controllerToken=token();s.phase="pending";s.label="已绑定手机";s.trustedControl=control;
    await this.ctx.storage.put("state",s);
    return {code:"",hostToken:s.hostToken,controllerToken:s.controllerToken,expires:s.expires};
  }
  async controllerResume(auth: string): Promise<{expires:number;active:boolean}|null> {
    const s=await this.ctx.storage.get<RoomState>("state");
    if(!s||s.phase==="ended"||s.expires<=Date.now()||!equal(auth,s.controllerToken))return null;
    if(Object.values(s.disconnected||{}).some(t=>typeof t==="number"&&t+RECOVERY_MS<=Date.now())){
      await this.finish("恢复窗口已过期");return null;
    }
    return {expires:s.expires,active:s.phase==="active"};
  }
  async create(): Promise<{ hostToken: string; expires: number } | null> {
    if (await this.ctx.storage.get("state")) return null;
    const s: RoomState = { hostToken: token(), phase: "waiting", expires: Date.now() + 300000, control: false, issued: 0, issuedTo: {} };
    await this.ctx.storage.put("state", s);
    await this.ctx.storage.setAlarm(s.expires);
    return { hostToken: s.hostToken, expires: s.expires };
  }
  async role(auth: string): Promise<Role | null> {
    const s = await this.ctx.storage.get<RoomState>("state");
    if (!s || s.expires < Date.now() || s.phase === "ended") return null;
    if (equal(auth, s.hostToken)) return "host";
    if (equal(auth, s.controllerToken)) return "controller";
    return null;
  }
  private send(role: Role, body: unknown) {
    for (const ws of this.ctx.getWebSockets(role)) { try { ws.send(JSON.stringify(body)); } catch {} }
  }
  private replayBinding(s:RoomState,role:Role) {
    const b=s.binding;if(!b||b.acked[role]||s.phase!=="active"||b.sessionId!==s.sessionId)return;
    this.send(role,{type:"bound-device",deviceId:b.deviceId,sessionId:b.sessionId,credential:role==="host"?b.hostKey:b.controllerKey});
  }
  private snapshot(s: RoomState, type: string) {
    return { type, phase: s.phase, control: s.control, expires: s.expires,
      sessionId: s.sessionId, revision: s.revision || 0, serverTime: Date.now(),
      peersOnline: Boolean(s.sockets?.host && s.sockets?.controller) };
  }
  private async schedule(s: RoomState) {
    const deadlines = Object.values(s.disconnected || {}).filter((v): v is number => typeof v === "number").map(t => t + RECOVERY_MS);
    await this.ctx.storage.setAlarm(Math.min(s.expires, ...deadlines));
  }
  private async disconnected(ws: WebSocket) {
    const a = ws.deserializeAttachment() as Attachment;
    const s = await this.ctx.storage.get<RoomState>("state");
    if (!s || s.phase === "ended" || s.sockets?.[a.role] !== a.socketId) return;
    s.sockets[a.role] = undefined;
    if (s.phase !== "active") { await this.finish("待授权连接已断开，请重新配对"); return; }
    s.disconnected ||= {}; s.disconnected[a.role] = Date.now();
    await this.ctx.storage.put("state", s); await this.schedule(s);
    this.send(a.role === "host" ? "controller" : "host", this.snapshot(s,"peer-paused"));
  }
  private async finish(reason: string) {
    const s = await this.ctx.storage.get<RoomState>("state");
    if (s) { s.phase = "ended"; s.hostToken = ""; s.controllerToken = undefined; delete s.binding; await this.ctx.storage.put("state", s); }
    for (const ws of this.ctx.getWebSockets()) {
      try { ws.send(JSON.stringify({ type: "ended", reason })); ws.close(1000, "session ended"); } catch {}
    }
    await this.ctx.storage.setAlarm(Date.now() + 60000);
  }
  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    let s = await this.ctx.storage.get<RoomState>("state");
    if (!s || s.expires < Date.now() || s.phase === "ended") return json({ error: "配对码已过期或会话已结束" }, 410);
    if (Object.values(s.disconnected || {}).some(t => typeof t === "number" && t + RECOVERY_MS < Date.now())) {
      await this.finish("恢复窗口已过期"); return json({ error: "恢复窗口已过期，请重新配对" }, 410);
    }
    if (path.endsWith("/join") && request.method === "POST") {
      if (s.phase !== "waiting" || this.ctx.getWebSockets("host").length !== 1) return json({ error: "设备不在线或已有控制请求" }, 409);
      const input = await request.json() as { label?: string };
      s.controllerToken = token(); s.phase = "pending";
      s.label = String(input.label || "安卓控制端").slice(0, 48);
      await this.ctx.storage.put("state", s);
      this.send("host", { type: "request", label: s.label });
      return json({ controllerToken: s.controllerToken, expires: s.expires });
    }
    const protocols=(request.headers.get("Sec-WebSocket-Protocol")||"").split(",").map(x=>x.trim());
    const browserTicket=protocols.find(x=>/^yujian-ticket\.[a-f0-9]{64}$/.test(x))?.slice(14);
    let browserResume=false;
    let role:Role|null;
    if(browserTicket&&path.endsWith("/ws")){
      if(!protocols.includes("yujian-v1")||request.headers.get("Origin")!==new URL(request.url).origin)return json({error:"网页来源或协议无效"},403);
      const grant=s.webTickets?.[browserTicket];
      if(!grant||grant.expires<=Date.now())return json({error:"网页连接凭证已失效"},401);
      delete s.webTickets![browserTicket];await this.ctx.storage.put("state",s);role=grant.role;browserResume=grant.resume;
    }else role=await this.role(bearer(request));
    if (!role) return json({ error: "无效会话凭证" }, 401);
    if(path.endsWith("/web-ticket")&&request.method==="POST"){
      if(role!=="controller")return json({error:"仅控制端可申请网页连接"},403);
      const input=await request.json() as {resume?:boolean};
      s.webTickets ||= {};for(const [key,value] of Object.entries(s.webTickets))if(value.expires<=Date.now())delete s.webTickets[key];
      if(Object.keys(s.webTickets).length>=6)return json({error:"网页连接请求过多"},429);
      const ticket=token();s.webTickets[ticket]={role,resume:input.resume===true,expires:Date.now()+30000};await this.ctx.storage.put("state",s);
      return json({ticket,expires:Date.now()+30000});
    }
    if (path.endsWith("/end") && request.method === "POST") {
      await this.finish("用户结束会话"); return json({ ok: true });
    }
    if (path.endsWith("/ice") && request.method === "POST") {
      if (s.phase !== "active") return json({ error: "被控端尚未授权" }, 403);
      if(s.iceCache?.[role])return json(s.iceCache[role]);
      if (s.issuedTo[role]) return json({ error: "本端凭证正在签发或此前失败，请重试" }, 429);
      if (!this.env.TURN_KEY_ID || !this.env.TURN_KEY_API_TOKEN) return json({ error: "TURN 服务未配置" }, 503);
      // Development safety cap: at most 40 credential pairs per UTC day; not a billing guarantee.
      if (!await this.ctx.exports.RequestGate.getByName("turn-budget").allow("credentials", 80, 86400000)) return json({ error: "今日中继测试额度已达到上限" }, 429);
      s.issuedTo[role] = true; s.issued++; await this.ctx.storage.put("state", s);
      try {
        const result = await fetch(`https://rtc.live.cloudflare.com/v1/turn/keys/${this.env.TURN_KEY_ID}/credentials/generate-ice-servers`, {
          method: "POST", headers: { Authorization: `Bearer ${this.env.TURN_KEY_API_TOKEN}`, "Content-Type": "application/json" },
          body: JSON.stringify({ ttl: 2100 }), signal: AbortSignal.timeout(15000),
        });
        if (!result.ok) return json({ error: "中继凭证签发失败" }, 502);
        const data = await result.json() as { iceServers: unknown[] };
        const current=await this.ctx.storage.get<RoomState>("state");
        if(!current||current.phase!=="active")return json({error:"会话已结束"},410);
        current.iceCache ||= {};current.iceCache[role]={iceServers:data.iceServers,expires:current.expires};
        await this.ctx.storage.put("state",current);
        return json(current.iceCache[role]);
      } catch { return json({ error: "中继服务暂不可达，请重新配对" }, 502); }
    }
    if (path.endsWith("/ws")) {
      if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") return json({ error: "WebSocket required" }, 426);
      const previous = this.ctx.getWebSockets(role);
      const resuming = browserResume || request.headers.get("X-Remote-Resume") === "1";
      if (previous.length && (!resuming || s.phase !== "active")) return json({ error: "该端已连接" }, 409);
      const socketId = token(); s.sockets ||= {}; s.disconnected ||= {};
      s.sockets[role] = socketId; delete s.disconnected[role];
      if (resuming && s.phase === "active") {s.revision = (s.revision || 0) + 1; s.pairingReady={};}
      await this.ctx.storage.put("state", s); await this.schedule(s);
      for (const old of previous) { try { old.close(1000,"replaced"); } catch {} }
      const pair = new WebSocketPair(); const client = pair[0], server = pair[1];
      this.ctx.acceptWebSocket(server, [role]);
      server.serializeAttachment({ role, socketId, window: Date.now(), count: 0 } satisfies Attachment);
      server.send(JSON.stringify(this.snapshot(s,"hello")));
      if (role === "host" && s.phase === "pending") this.send("host", { type: s.trustedControl!==undefined?"trusted-request":"request", label: s.label, control:s.trustedControl });
      if (s.phase === "active") {
        this.send(role, this.snapshot(s,"accepted"));
        this.replayBinding(s,role);
        if (s.sockets.host && s.sockets.controller) {
          this.send("host", this.snapshot(s,"peer-resumed")); this.send("controller",this.snapshot(s,"peer-resumed"));
        }
      }
      return new Response(null, { status: 101, webSocket: client,headers:browserTicket?{"Sec-WebSocket-Protocol":"yujian-v1"}:{} });
    }
    return json({ error: "Not found" }, 404);
  }
  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    if (typeof message !== "string" || message.length > 65536) { ws.close(1009, "invalid payload"); return; }
    const a = ws.deserializeAttachment() as Attachment;
    if (Date.now() - a.window > 10000) { a.window = Date.now(); a.count = 0; }
    if (++a.count > 250) { await this.finish("信令发送过快"); return; }
    ws.serializeAttachment(a);
    let m: { type?: string; deviceId?:string; sessionId?:string; on?:boolean; stateSeq?:number; revision?: number; trust?: boolean; control?: boolean; sdp?: string; sdpMid?: string; sdpMLineIndex?: number; candidate?: string };
    try { m = JSON.parse(message); } catch { ws.send(JSON.stringify({ type: "error", error: "消息格式错误" })); return; }
    const s = await this.ctx.storage.get<RoomState>("state");
    if (!s || s.phase === "ended" || s.expires < Date.now()) { await this.finish("会话已过期"); return; }
    if (s.sockets?.[a.role] !== a.socketId) return;
    if (m.type === "ping") { ws.send(JSON.stringify(this.snapshot(s,"pong"))); this.replayBinding(s,a.role); return; }
    if (m.type === "end") { await this.finish("用户结束会话"); return; }
    if (m.type === "reject" && a.role === "host") { await this.finish("被控端拒绝连接"); return; }
    if (m.type === "accept" && a.role === "host" && s.phase === "pending") {
      s.phase = "active"; s.control = m.control === true && s.trustedControl!==false; s.expires = Date.now() + 1800000;
      s.sessionId = token(); s.revision = 0;
      s.pendingTrust = m.trust === true && !s.trustDevice && s.trustedControl === undefined;
      s.pairingReady = {};
      await this.ctx.storage.put("state", s); await this.schedule(s);
      this.send("host", this.snapshot(s,"accepted"));
      this.send("controller", this.snapshot(s,"accepted"));
      return;
    }
    if (s.phase !== "active") { ws.send(JSON.stringify({ type: "error", error: "会话未授权" })); return; }
    if(m.type === "binding-ack"){
      const b=s.binding;if(!b||m.deviceId!==b.deviceId||m.sessionId!==b.sessionId)return;
      b.acked[a.role]=true;if(b.acked.host&&b.acked.controller)delete s.binding;
      await this.ctx.storage.put("state",s);return;
    }
    if(m.type === "pairing-ready"){
      if(s.binding){this.replayBinding(s,a.role);return;}
      if(!s.pendingTrust || m.revision !== (s.revision || 0) || !s.sockets?.host || !s.sockets?.controller)return;
      s.pairingReady ||= {};s.pairingReady[a.role]=true;
      await this.ctx.storage.put("state",s);
      if(!s.pairingReady.host || !s.pairingReady.controller)return;
      // Mint persistent trust only after both endpoints attest usable media/control.
      // Re-read after cross-object I/O so a concurrent end cannot resurrect trust.
      const id=token().slice(0,32);
      const binding=await this.ctx.exports.TrustedDevice.getByName(id).create(s.control);
      const current=await this.ctx.storage.get<RoomState>("state");
      if(!current || current.phase!=="active" || current.sessionId!==s.sessionId || current.revision!==s.revision || current.sockets?.host!==s.sockets?.host || current.sockets?.controller!==s.sockets?.controller || current.trustDevice || !current.pendingTrust){
        await this.ctx.exports.TrustedDevice.getByName(id).fetch(new Request("https://internal/devices/"+id+"/revoke",{method:"POST",headers:{Authorization:"Bearer "+binding.hostKey}}));return;
      }
      current.trustDevice=id;current.pendingTrust=false;
      current.binding={deviceId:id,sessionId:current.sessionId!,hostKey:binding.hostKey,controllerKey:binding.controllerKey,acked:{}};
      await this.ctx.storage.put("state",current);
      this.replayBinding(current,"host");this.replayBinding(current,"controller");
      return;
    }
    const peer: Role = a.role === "host" ? "controller" : "host";
    if (!s.sockets?.[peer]) { ws.send(JSON.stringify(this.snapshot(s,"peer-paused"))); return; }
    if (m.revision !== (s.revision || 0)) return;
    if(m.type==="screen-state"&&a.role==="host"&&typeof m.on==="boolean"&&Number.isSafeInteger(m.stateSeq)){
      this.send("controller",{type:"screen-state",on:m.on,stateSeq:m.stateSeq,revision:s.revision||0});return;
    }
    if (m.type === "restart") { this.send(peer, { type: "restart", revision: s.revision || 0 }); return; }
    if ((m.type === "offer" && a.role === "host") || (m.type === "answer" && a.role === "controller")) {
      if (typeof m.sdp !== "string" || m.sdp.length > 60000) return;
      this.send(peer, { type: m.type, sdp: m.sdp, revision: s.revision || 0 });
    } else if (m.type === "candidate") {
      if (typeof m.candidate !== "string" || m.candidate.length > 4000) return;
      this.send(peer, { type: "candidate", sdpMid: m.sdpMid, sdpMLineIndex: m.sdpMLineIndex, candidate: m.candidate, revision: s.revision || 0 });
    } else if (m.type === "ready") { this.send(peer, { type: "ready", revision: s.revision || 0 }); }
  }
  async webSocketClose(ws: WebSocket, code: number) {
    try { ws.close(code >= 1000 && code < 5000 && ![1004,1005,1006,1015].includes(code) ? code : 1000); } catch {}
    await this.disconnected(ws);
  }
  async webSocketError(ws: WebSocket) { await this.disconnected(ws); }
  async alarm() {
    const s = await this.ctx.storage.get<RoomState>("state");
    if (!s || s.phase === "ended") { await this.ctx.storage.deleteAll(); return; }
    if (s.expires <= Date.now()) { await this.finish("配对或会话已超时"); return; }
    if (Object.values(s.disconnected || {}).some(t => typeof t === "number" && t + RECOVERY_MS <= Date.now())) {
      await this.finish("断线超过90秒，请重新配对"); return;
    }
    await this.schedule(s);
  }
}

type DeviceState = {hostKey:string;controllerKey:string;control:boolean;revoked:boolean;lastSeen:number; socketId?:string; room?:{code:string;hostToken:string;controllerToken:string;expires:number;requestId:string}};
export class TrustedDevice extends DurableObject<Env> {
  async create(control:boolean) {
    const s:DeviceState={hostKey:token(),controllerKey:token(),control,revoked:false,lastSeen:0};
    await this.ctx.storage.put("device",s);return {hostKey:s.hostKey,controllerKey:s.controllerKey};
  }
  async fetch(request:Request):Promise<Response> {
    const s=await this.ctx.storage.get<DeviceState>("device");
    if(!s||s.revoked)return json({error:"绑定已撤销"},410);
    const auth=bearer(request),host=equal(auth,s.hostKey),controller=equal(auth,s.controllerKey);
    if(!host&&!controller)return json({error:"无效设备凭证"},401);
    const path=new URL(request.url).pathname;
    if(path.endsWith("/revoke")&&request.method==="POST") {
      if(!host)return json({error:"仅被控端可撤销"},403);
      s.revoked=true;s.hostKey="";s.controllerKey="";await this.ctx.storage.put("device",s);
      if(s.room)await this.ctx.exports.RemoteRoom.getByName(s.room.code).fetch(new Request(`https://internal/rooms/${s.room.code}/end`,{method:"POST",headers:{Authorization:`Bearer ${s.room.hostToken}`}}));
      for(const w of this.ctx.getWebSockets()){try{w.send(JSON.stringify({type:"revoked"}));w.close(1000,"revoked");}catch{}}
      return json({ok:true});
    }
    if(path.endsWith("/disconnect")&&request.method==="POST"){
      if(!controller)return json({error:"仅控制端可断开控制会话"},403);
      const input=await request.json() as {code?:string};const saved=s.room;
      if(!saved)return json({ok:true});
      if(input.code&&input.code!==saved.code)return json({error:"会话已经变化，不终止新会话"},409);
      await this.ctx.exports.RemoteRoom.getByName(saved.code).fetch(new Request(`https://internal/rooms/${saved.code}/end`,{method:"POST",headers:{Authorization:`Bearer ${saved.controllerToken}`}}));
      const current=await this.ctx.storage.get<DeviceState>("device");
      if(current&&!current.revoked&&current.room?.code===saved.code){delete current.room;await this.ctx.storage.put("device",current);}
      return json({ok:true});
    }
    if(path.endsWith("/status"))return json({online:Boolean(s.socketId&&Date.now()-s.lastSeen<35000),control:s.control});
    if(path.endsWith("/connect")&&request.method==="POST") {
      if(!controller)return json({error:"控制端凭证 required"},403);
      if(!s.socketId||Date.now()-s.lastSeen>35000)return json({error:"被控设备未在线待命，请先启动并激活"},409);
      if(!await this.ctx.exports.RequestGate.getByName(`device:${this.ctx.id.toString()}`).allow("connect",6,60000))return json({error:"连接过于频繁"},429);
      const input=await request.json() as {requestId?:string;resume?:boolean};const requestId=String(input.requestId||"");
      if(!/^[a-f0-9-]{36}$/.test(requestId))return json({error:"连接请求标识 required"},400);
      if(s.room){
        const saved=s.room;
        const alive=await this.ctx.exports.RemoteRoom.getByName(saved.code).controllerResume(saved.controllerToken);
        // Re-read after cross-object I/O: revocation or a newer room wins.
        const current=await this.ctx.storage.get<DeviceState>("device");
        if(!current||current.revoked||!equal(auth,current.controllerKey))return json({error:"绑定已撤销"},410);
        if(current.room?.code!==saved.code)return json({error:"会话状态变化，请重试"},409);
        if(alive&&(saved.requestId===requestId||input.resume===true))return json({code:saved.code,controllerToken:saved.controllerToken,expires:alive.expires,resume:alive.active});
        if(alive)return json({error:"设备已有会话，请先断开"},409);
      }
      const code=String(crypto.getRandomValues(new Uint32Array(1))[0]%100000000).padStart(8,"0");
      const room=await this.ctx.exports.RemoteRoom.getByName(code).trustedCreate(s.control);
      if(!room)return json({error:"连接忙，请重试"},503);
      const latest=await this.ctx.storage.get<DeviceState>("device");
      if(!latest||latest.revoked||!equal(auth,latest.controllerKey)||latest.room?.code!==s.room?.code){
        await this.ctx.exports.RemoteRoom.getByName(code).fetch(new Request(`https://internal/rooms/${code}/end`,{method:"POST",headers:{Authorization:`Bearer ${room.hostToken}`}}));
        return json({error:"绑定或会话状态已变化，请重试"},409);
      }
      latest.room={code,hostToken:room.hostToken,controllerToken:room.controllerToken,expires:room.expires,requestId};await this.ctx.storage.put("device",latest);
      for(const w of this.ctx.getWebSockets())try{w.send(JSON.stringify({type:"trusted-session",code,hostToken:room.hostToken,expires:room.expires,control:s.control}));}catch{}
      return json({code,controllerToken:room.controllerToken,expires:room.expires});
    }
    if(path.endsWith("/ws")) {
      if(!host)return json({error:"仅被控端可待命"},403);
      if(request.headers.get("Upgrade")?.toLowerCase()!=="websocket")return json({error:"WebSocket required"},426);
      const socketId=token();s.socketId=socketId;s.lastSeen=Date.now();await this.ctx.storage.put("device",s);
      for(const w of this.ctx.getWebSockets())try{w.close(1000,"replaced");}catch{}
      const pair=new WebSocketPair();this.ctx.acceptWebSocket(pair[1]);pair[1].serializeAttachment({socketId});
      pair[1].send(JSON.stringify({type:"standby",control:s.control}));
      return new Response(null,{status:101,webSocket:pair[0]});
    }
    return json({error:"Not found"},404);
  }
  async webSocketMessage(ws:WebSocket,raw:string|ArrayBuffer){
    const s=await this.ctx.storage.get<DeviceState>("device");
    if(!s||s.revoked||(ws.deserializeAttachment() as {socketId:string}).socketId!==s.socketId)return;
    if(typeof raw!=="string"||raw.length>256){ws.close(1009);return;}
    try{const m=JSON.parse(raw);if(m.type==="ping"){s.lastSeen=Date.now();await this.ctx.storage.put("device",s);ws.send(JSON.stringify({type:"pong"}));}}catch{}
  }
  async webSocketClose(ws:WebSocket,code:number){
    try{ws.close(code===1006?1000:code);}catch{}
    const s=await this.ctx.storage.get<DeviceState>("device");
    if(s&&(ws.deserializeAttachment() as {socketId:string}).socketId===s.socketId){s.socketId=undefined;s.lastSeen=0;await this.ctx.storage.put("device",s);}
  }
  async webSocketError(ws:WebSocket){await this.webSocketClose(ws,1000);}
}

export default class RemoteWorker extends WorkerEntrypoint<Env> {
  async fetch(request: Request): Promise<Response> {
    console.log(JSON.stringify({ event: "request", path: new URL(request.url).pathname }));
    const url = new URL(request.url);
    if(request.headers.has("Origin")&&request.headers.get("Origin")!==url.origin)return json({error:"请从本站打开控制页"},403);
    if((url.pathname==="/"||url.pathname==="/control")&&request.method==="GET"){
      const script=controllerHtml.match(/<script>([\s\S]*?)<\/script>/)?.[1]||"";
      const hash=Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(script))),b=>String.fromCharCode(b)).join("");
      return new Response(controllerHtml,{headers:{"Content-Type":"text/html; charset=utf-8","Cache-Control":"no-store","Referrer-Policy":"no-referrer","X-Content-Type-Options":"nosniff","Content-Security-Policy":`default-src 'none'; script-src 'sha256-${btoa(hash)}'; style-src 'unsafe-inline'; img-src 'self' data:; media-src blob:; connect-src 'self' wss://${url.host}; base-uri 'none'; frame-ancestors 'none'; form-action 'none'`,"Permissions-Policy":"camera=(), microphone=(), geolocation=()"}});
    }
    if (url.pathname === "/health") return new Response('{"ok":true,"version":"0.2.0"}', { headers: { "Content-Type": "application/json" } });
    const env = this.env;
    const ctx = this.ctx;
    if (request.method !== "GET" && request.method !== "POST") return json({ error: "Method not allowed" }, 405);
    if (Number(request.headers.get("Content-Length") || 0) > 4096) return json({ error: "Request too large" }, 413);
    try {
      if (request.method === "POST" && (url.pathname === "/rooms" || url.pathname.endsWith("/join"))) {
        const ip = request.headers.get("CF-Connecting-IP") || "local";
        if (!await ctx.exports.RequestGate.getByName(`ip:${ip}`).allow("entry", 20, 60000)) return json({ error: "请求过于频繁，请稍后重试" }, 429);
      }
      if (url.pathname === "/rooms" && request.method === "POST") {
        for (let i = 0; i < 5; i++) {
          const code = String(crypto.getRandomValues(new Uint32Array(1))[0] % 100000000).padStart(8, "0");
          const result = await ctx.exports.RemoteRoom.getByName(code).create();
          if (result) return json({ code, ...result }, 201);
        }
        return json({ error: "暂时无法创建配对" }, 503);
      }
      const parts = url.pathname.split("/");
      if(parts.length===4&&parts[1]==="devices"&&/^[a-f0-9]{32}$/.test(parts[2])&&["ws","status","connect","disconnect","revoke"].includes(parts[3]))return ctx.exports.TrustedDevice.getByName(parts[2]).fetch(request);
      if (parts.length === 4 && parts[1] === "rooms" && codePattern.test(parts[2]) && ["join", "ice", "ws", "web-ticket", "end"].includes(parts[3])) {
        return ctx.exports.RemoteRoom.getByName(parts[2]).fetch(request);
      }
      return json({ error: "Not found" }, 404);
    } catch { return json({ error: "请求失败，请重试" }, 400); }
  }
}
