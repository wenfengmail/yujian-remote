package app.remote.assist;

import android.content.Context;
import android.net.*;
import android.os.*;
import android.util.Log;
import org.json.*;
import okhttp3.*;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

public final class Session {
    public interface Listener {
        void status(String text); void pair(String code); void request(String label);
        void active(boolean control); void ended(String reason);
    }
    private static Session instance;
    public static synchronized Session get(Context c) { if(instance==null) instance=new Session(c.getApplicationContext()); return instance; }
    final Context context;
    final Handler main=new Handler(Looper.getMainLooper());
    final OkHttpClient http=new OkHttpClient.Builder().dns(new ServiceDns()).connectTimeout(20,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS).pingInterval(0,TimeUnit.SECONDS).build();
    volatile Listener listener;
    volatile boolean host,allowControl,running,authorized,signalOnline,peerOnline,trustRequested;
    volatile String code="",auth="",server="",lastStatus="尚未连接",lastDiagnostics="",sessionId="";
    volatile boolean trustedSession;
    volatile int revision;
    volatile RtcEngine rtc;
    volatile long pairingDeadline;
    volatile boolean pairingPending;
    long pairingRemaining(){return Math.max(0,pairingDeadline-SystemClock.elapsedRealtime());}
    boolean validPairing(){return host&&running&&!authorized&&signalOnline&&pairingRemaining()>0&&code.matches("[0-9]{8}");}
    private WebSocket ws;
    private volatile int generation;
    private int socketGeneration,retries,openingRetries;
    private final OkHttpClient signalingHttp=http.newBuilder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).build();
    private boolean iceRequested;
    private int iceRetries;
    private long deadline,recoveryStart,lastPong;
    private Runnable retry;
    private final ConnectivityManager network;
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Listener empty=new Listener(){public void status(String s){} public void pair(String s){} public void request(String s){} public void active(boolean c){} public void ended(String s){}};
    private Session(Context c){context=c;network=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);StallWatchdog.start();}
    private Listener ui(){return listener==null?empty:listener;}
    void status(String s){lastStatus=s;Log.i("RemoteAssist",s);main.post(()->ui().status(s));}
    void clearListener(Listener owner){if(listener==owner)listener=null;}
    public void setListener(Listener l){listener=l;if(l!=null)main.post(()->{if(listener==l)l.status(lastStatus);});}
    boolean canOperate(){return running&&authorized&&signalOnline&&peerOnline&&recoveryStart==0;}
    void diagnostics(String s){if(canOperate()){lastDiagnostics=s;status(s);}}
    interface Result{void success(JSONObject o);void error(String e);}
    private void post(String path,JSONObject body,boolean authenticated,Result result){
        final int epoch=generation;
        Request.Builder b=new Request.Builder().url(server+path).post(RequestBody.create(body.toString(),MediaType.get("application/json")));
        if(authenticated)b.header("Authorization","Bearer "+auth);
        http.newCall(b.build()).enqueue(new Callback(){
            public void onFailure(Call c,IOException e){main.post(()->{if(epoch!=generation)return;if(path.endsWith("/ice")&&running&&iceRetries++<2){status("正在重试本次中继配置…");post(path,body,authenticated,result);}else result.error("网络连接失败："+e.getMessage());});}
            public void onResponse(Call c,Response r)throws IOException{
                try(r){String raw=r.body()==null?"{}":r.body().string();JSONObject o=new JSONObject(raw);boolean ok=r.isSuccessful();int rc=r.code();main.post(()->{if(epoch!=generation)return;if(ok)result.success(o);else result.error(o.optString("error","服务错误 "+rc));});}
                catch(Exception e){main.post(()->{if(epoch==generation)result.error("响应格式错误");});}
            }
        });
    }
    public void begin(String endpoint,boolean isHost,String pairing){
        stop("重新连接",true);generation++;trustedSession=false;code="";pairingDeadline=0;pairingPending=false;
        server=endpoint.replaceAll("/+$","");host=isHost;allowControl=false;running=true;authorized=false;iceRequested=false;iceRetries=0;
        signalOnline=false;peerOnline=false;revision=0;sessionId="";auth="";deadline=0;recoveryStart=0;retries=0;
        registerNetwork();status(isHost?"正在生成配对码…":"正在申请连接…");if(isHost)ui().pair("");
        Result created=new Result(){public void success(JSONObject o){code=host?o.optString("code"):pairing;auth=o.optString(host?"hostToken":"controllerToken");if(host)pairingDeadline=SystemClock.elapsedRealtime()+Math.max(0,o.optLong("expires")-System.currentTimeMillis());openSocket();if(host)ui().pair(code);}public void error(String e){stop(e,false);}};
        post(isHost?"/rooms":"/rooms/"+pairing+"/join",isHost?new JSONObject():object("label",android.os.Build.MODEL),false,created);
    }
    private android.content.SharedPreferences controllerState(){return context.getSharedPreferences("controller-session",Context.MODE_PRIVATE);}
    boolean hasSavedController(){return !controllerState().getString("code","").isEmpty()&&controllerState().getLong("expires",0)>System.currentTimeMillis();}
    private void saveController(long expires){
        if(host||!trustedSession||auth.isEmpty())return;
        controllerState().edit().putString("server",server).putString("code",code).putString("token",auth).putLong("expires",expires).commit();
    }
    boolean restoreController(){
        if(running||!hasSavedController())return false;
        android.content.SharedPreferences p=controllerState();
        beginTrusted(p.getString("server",BuildConfig.DEFAULT_SERVER),false,object("code",p.getString("code",""),"controllerToken",p.getString("token",""),"expires",p.getLong("expires",0),"resume",true));
        status("正在恢复上次控制会话…");ControllerService.start(context);return true;
    }
    void resumeController(){
        if(!running||host)return;
        ControllerService.start(context);
        if(!signalOnline&&ws==null){status("正在恢复原控制会话…");scheduleRetry(0);}
        else if(authorized&&!canOperate()&&rtc!=null)rtc.requestRecovery();
    }
    public void beginTrusted(String endpoint,boolean isHost,JSONObject data){
        if(running&&host==isHost&&code.equals(data.optString("code"))){if(!host)resumeController();return;}
        stop("建立可信设备会话",true);generation++;trustedSession=true;openingRetries=data.optBoolean("resume")?1:0;
        server=endpoint;host=isHost;running=true;authorized=false;allowControl=false;iceRequested=false;iceRetries=0;
        signalOnline=false;peerOnline=false;revision=0;sessionId="";deadline=0;recoveryStart=0;retries=0;trustRequested=false;
        code=data.optString("code");auth=data.optString(isHost?"hostToken":"controllerToken");
        registerNetwork();saveController(data.optLong("expires",System.currentTimeMillis()+300000));openSocket();
    }
    private void prepareTrusted(JSONObject m,int attempt,int epoch){
        if(epoch!=generation||!running)return;
        if(!host||!TrustedDevices.desired(context)||!TrustedDevices.isEnabled()){stop("未开启可信远控待命",true);return;}
        if(ActivatedCapturer.available()){accept(m.optBoolean("control"));return;}
        if(attempt>=10){stop("Shizuku未就绪，请重新激活",true);return;}
        ShizukuBridge.bind();main.postDelayed(()->prepareTrusted(m,attempt+1,epoch),500);
    }
    private void registerNetwork(){
        int epoch=generation;networkCallback=new ConnectivityManager.NetworkCallback(){
            private Network active;
            public void onAvailable(Network n){main.post(()->{if(epoch!=generation)return;boolean changed=active!=null&&!active.equals(n);active=n;if(!running||!authorized||(!changed&&recoveryStart==0))return;status("网络已可用，正在恢复原会话…");if(signalOnline){if(rtc!=null)rtc.requestRecovery();}else scheduleRetry(0);});}
            public void onLost(Network n){main.post(()->{if(epoch==generation&&running&&authorized&&n.equals(active)){active=null;recover("网络断开，暂停操作并等待恢复…");}});}
        };
        network.registerDefaultNetworkCallback(networkCallback);
    }
    private void openSocket(){
        if(!running||auth.isEmpty())return;
        if(retry!=null)main.removeCallbacks(retry);
        final int epoch=generation,serial=++socketGeneration;
        WebSocket old=ws;ws=null;if(old!=null)old.cancel();
        Request.Builder b=new Request.Builder().url(server.replaceFirst("^https","wss")+"/rooms/"+code+"/ws").header("Authorization","Bearer "+auth);
        if(authorized||(trustedSession&&openingRetries>0))b.header("X-Remote-Resume","1");
        ws=signalingHttp.newWebSocket(b.build(),new WebSocketListener(){
            private boolean current(){return epoch==generation&&serial==socketGeneration&&running;}
            public void onOpen(WebSocket w,Response r){main.post(()->{if(!current()){w.close(1000,"stale");return;}signalOnline=true;lastPong=SystemClock.elapsedRealtime();status(authorized?"信令已恢复，正在恢复视频…":host?"等待控制端 · 配对码 "+code:"等待被控设备确认…");heartbeat(epoch,serial);});}
            public void onMessage(WebSocket w,String text){main.post(()->{if(current())receive(text);});}
            public void onFailure(WebSocket w,Throwable t,Response r){Log.w("RemoteAssist","socket failure="+t.getClass().getSimpleName()+" http="+(r==null?0:r.code()));int rc=r==null?0:r.code();main.post(()->{if(!current())return;if(rc==401||rc==410){stop(trustedSession?"本次连接已结束，请再次一键连接":"本次配对已结束，请重新输入配对码",false);return;}socketFailed();});}
            public void onClosed(WebSocket w,int c,String reason){main.post(()->{if(current())socketFailed();});}
        });
    }
    private void socketFailed(){signalOnline=false;ws=null;if(!authorized){if(trustedSession&&openingRetries++<2){status("正在重试本次可信连接…");scheduleRetry(1000);return;}stop("可信连接建立失败，请再次一键连接",true);return;}recover("信令中断，正在重连原会话…");scheduleRetry(Math.min(8000,1000L<<Math.min(retries++,3)));}
    private void scheduleRetry(long delay){
        if(!running||(!authorized&&!trustedSession))return;if(retry!=null)main.removeCallbacks(retry);
        int epoch=generation;retry=()->{if(epoch==generation&&running&&!signalOnline)openSocket();};main.postDelayed(retry,delay);
    }
    private void heartbeat(int epoch,int serial){
        main.postDelayed(()->{
            if(epoch!=generation||serial!=socketGeneration||!running||!signalOnline)return;
            if(SystemClock.elapsedRealtime()-lastPong>30000){socketGeneration++;if(ws!=null)ws.cancel();socketFailed();return;}
            send(object("type","ping"));heartbeat(epoch,serial);
        },10000);
    }
    void recover(String reason){
        if(!running||!authorized)return;
        if(recoveryStart==0){recoveryStart=SystemClock.elapsedRealtime();long started=recoveryStart;int epoch=generation;main.postDelayed(()->{if(epoch==generation&&running&&recoveryStart==started)stop(trustedSession?"恢复超时，请再次一键连接":"恢复超时，请重新配对",true);},90000);}
        pending.clear();if(rtc!=null)rtc.pauseInput();status(reason);
    }
    void mediaConnected(){
        if(!running||!authorized||!signalOnline||!peerOnline)return;
        recoveryStart=0;retries=0;if(rtc!=null)rtc.resumeInput();status("控制通道已连接 · 等待实际画面（锁屏可安全输入）");
    }
    private void snapshot(JSONObject m){
        int next=m.optInt("revision",revision);if(next!=revision){revision=next;pending.clear();if(rtc!=null)rtc.pauseInput();}
        peerOnline=m.optBoolean("peersOnline",peerOnline);
    }
    private void receive(String raw){
        try{
            JSONObject m=new JSONObject(raw);String t=m.optString("type");if(!t.equals("pong")&&!t.equals("candidate"))Log.i("RemoteAssist","signal="+t);
            if(t.equals("pong")){lastPong=SystemClock.elapsedRealtime();snapshot(m);if(!peerOnline&&authorized)recover("对端离线，等待原会话恢复…");return;}
            if(t.equals("bound-device")){TrustedDevices.save(this,m);trustedSession=true;if(!host)saveController(System.currentTimeMillis()+Math.max(0,deadline-SystemClock.elapsedRealtime()));return;}
            if(t.equals("trusted-request")){
                prepareTrusted(m,0,generation);return;
            }
            if(t.equals("request")){pairingPending=true;ui().request(m.optString("label"));return;}
            if(t.equals("accepted")){
                String id=m.optString("sessionId");if(id.isEmpty()){stop("服务器版本不兼容",true);return;}
                if(authorized&&!sessionId.equals(id)){stop("会话身份变化，必须重新授权",true);return;}
                snapshot(m);allowControl=m.optBoolean("control");
                if(authorized){if(rtc!=null){if(peerOnline)rtc.requestRecovery();else recover("等待对端恢复…");}return;}
                authorized=true;sessionId=id;
                deadline=SystemClock.elapsedRealtime()+Math.max(0,m.optLong("expires")-m.optLong("serverTime",System.currentTimeMillis()));
                int epoch=generation;main.postDelayed(()->{if(epoch==generation&&running)stop(trustedSession?"本次会话已结束，可再次一键连接":"本次会话已结束，请重新配对",true);},Math.max(1,deadline-SystemClock.elapsedRealtime()));
                saveController(m.optLong("expires"));
                ui().active(allowControl);status("已授权，正在建立视频连接…");
                if(!iceRequested){iceRequested=true;post("/rooms/"+code+"/ice",new JSONObject(),true,new Result(){
                    public void success(JSONObject data){
                        if(!running)return;
                        rtc=new RtcEngine(Session.this,data.optJSONArray("iceServers"));
                        if(host){if(CaptureService.projectionData==null && !ActivatedCapturer.available()){stop("采集服务未激活",true);return;}if(CaptureService.projectionData==null)try{ShizukuBridge.agent.wake();}catch(Exception ignored){}rtc.startCapture(CaptureService.projectionData);}else rtc.controllerReady();
                    }
                    public void error(String e){stop(e,true);}
                });}return;
            }
            if(t.equals("hello")){snapshot(m);return;}
            if(t.equals("peer-paused")){snapshot(m);peerOnline=false;recover("对端网络中断，操作已暂停…");return;}
            if(t.equals("peer-resumed")){snapshot(m);if(rtc!=null&&authorized){recover("正在恢复原授权会话…");rtc.requestRecovery();}return;}
            if(t.equals("ended")){stop(m.optString("reason","会话已结束"),false);return;}
            if(t.equals("error")){status(m.optString("error"));return;}
            if(t.equals("offer")||t.equals("answer")||t.equals("candidate")||t.equals("ready")||t.equals("restart")){
                if(m.optInt("revision",-1)!=revision)return;
                if(rtc!=null)rtc.signal(m);else if(pending.size()<128){if(t.equals("offer")||t.equals("answer"))pending.removeIf(p -> p.optString("type").equals(t));pending.add(m);}
            }
        }catch(Exception e){Log.e("RemoteAssist","signal parse",e);status("信令解析失败");}
    }
    final java.util.List<JSONObject> pending=new java.util.ArrayList<>();
    void flushSignals(){RtcEngine target=rtc;if(target==null)return;for(JSONObject m:new java.util.ArrayList<>(pending)){if(!running||rtc!=target)break;target.signal(m);}pending.clear();}
    public void accept(boolean control){allowControl=control;send(object("type","accept","control",control,"trust",trustRequested));}
    public void reject(){send(object("type","reject"));stop("已拒绝连接",true);}
    void send(JSONObject m){
        if(authorized){try{m.put("revision",revision);}catch(JSONException ignored){}}
        WebSocket s=ws;if(s!=null&&running&&signalOnline)s.send(m.toString());
    }
    public void stop(String reason,boolean notify){
        if(Looper.myLooper()!=Looper.getMainLooper()){main.post(()->stop(reason,notify));return;}
        Log.i("RemoteAssist","stop="+reason);TrustedDevices.cancelConnect();
        if(!host){controllerState().edit().clear().commit();TrustedDevices.clearControllerRequest(context);}
        if(notify&&running&&!auth.isEmpty()){
            if(ws!=null)ws.send(object("type","end").toString());
            Request end=new Request.Builder().url(server+"/rooms/"+code+"/end").header("Authorization","Bearer "+auth).post(RequestBody.create("{}",MediaType.get("application/json"))).build();
            http.newCall(end).enqueue(new Callback(){public void onFailure(Call c,IOException e){}public void onResponse(Call c,Response r){r.close();}});
        }
        running=false;pairingPending=false;lastDiagnostics="";allowControl=false;authorized=false;signalOnline=false;peerOnline=false;generation++;socketGeneration++;
        if(retry!=null)main.removeCallbacks(retry);
        if(networkCallback!=null){try{network.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}networkCallback=null;}
        WebSocket old=ws;ws=null;if(old!=null)old.close(1000,"ended");
        RtcEngine oldRtc=rtc;rtc=null;CaptureService oldService=CaptureService.current;
        pending.clear();if(oldRtc!=null)oldRtc.close();if(oldService!=null)oldService.stopSelf();
        // Session teardown never owns the independent, user-enabled standby service.
        if(!running){status(reason);ui().ended(reason);}
    }
    static JSONObject object(Object...pairs){JSONObject o=new JSONObject();try{for(int i=0;i<pairs.length;i+=2)o.put(pairs[i].toString(),pairs[i+1]);}catch(JSONException e){throw new IllegalArgumentException(e);}return o;}
}
