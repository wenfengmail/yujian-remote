package app.remote.assist;
import android.content.*;
import android.net.*;
import android.os.*;
import okhttp3.*;
import org.json.*;

/** Standby lifecycle is independent of a remote session; transitions run on main. */
final class TrustedDevices {
    private static WebSocket standby;
    private static Context appContext;
    private static int epoch,socketEpoch,retries,connectEpoch;
    private static boolean enabled,connecting,standbyOnline,disconnecting;
    private static long lastPong;
    private static Runnable retry,beat;
    private static Call connectCall;
    private static ConnectivityManager.NetworkCallback networkCallback;
    private static final Handler main=new Handler(Looper.getMainLooper());
    static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences("trusted-devices",Context.MODE_PRIVATE);}
    static boolean bound(Context c,boolean host){return !prefs(c).getString((host?"host":"controller")+"Id","").isEmpty();}
    static boolean desired(Context c){return bound(c,true)&&prefs(c).getBoolean("standbyEnabled",false);}
    static void save(Session s,JSONObject m){String prefix=s.host?"host":"controller";prefs(s.context).edit().putString(prefix+"Id",m.optString("deviceId")).putString(prefix+"Key",m.optString("credential")).putString("server",s.server).apply();s.status(s.host?"可信设备已绑定":"设备已绑定，可一键连接");if(s.host)startStandby(s.context);}
    static void startStandby(Context c){prefs(c).edit().putBoolean("standbyEnabled",true).apply();c.startForegroundService(new Intent(c,ActivatedService.class).setAction("standby"));}
    static boolean hasControllerRequest(Context c){return bound(c,false)&&!prefs(c).getString("controllerRequestId","").isEmpty();}
    static void clearControllerRequest(Context c){prefs(c).edit().remove("controllerRequestId").apply();}
    static void connect(Context c){
        Session s=Session.get(c);
        if(disconnecting){s.status("正在结束上次会话，请稍候");return;}
        if(s.running&&!s.host){s.resumeController();return;}
        if(s.running&&s.host){s.status("这台设备正在被控制，请先结束当前会话");return;}
        if(connecting){s.status("本次连接仍在进行，请勿重复点击");return;}
        String request=prefs(c).getString("controllerRequestId","");
        if(request.isEmpty()){request=java.util.UUID.randomUUID().toString();if(!prefs(c).edit().putString("controllerRequestId",request).commit()){s.status("无法保存本次连接状态，请重试");return;}}
        connecting=true;ControllerService.start(c);connect(c,request,0,++connectEpoch);
    }
    static void disconnectController(Context c,Runnable callback){
        if(disconnecting)return;
        Session s=Session.get(c);String expected=s.running&&!s.host?s.code:"";
        s.stop("正在断开本次会话…",true);
        if(!bound(c,false)){callback.run();return;}
        disconnecting=true;android.content.SharedPreferences p=prefs(c);
        Request r=new Request.Builder().url(p.getString("server",BuildConfig.DEFAULT_SERVER)+"/devices/"+p.getString("controllerId","")+"/disconnect").header("Authorization","Bearer "+p.getString("controllerKey","")).post(RequestBody.create(Session.object("code",expected).toString(),MediaType.get("application/json"))).build();
        s.http.newCall(r).enqueue(new Callback(){
            public void onFailure(Call call,java.io.IOException e){main.post(()->{disconnecting=false;s.status("本机已断开，云端清理未确认；再次连接时恢复原会话");callback.run();});}
            public void onResponse(Call call,Response response){boolean ok=response.isSuccessful();response.close();main.post(()->{disconnecting=false;s.status(ok?"已断开本次会话":"本机已断开，云端清理未确认");callback.run();});}
        });
    }
    static void cancelConnect(){connectEpoch++;connecting=false;if(connectCall!=null)connectCall.cancel();connectCall=null;}
    private static void connect(Context c,String requestId,int attempt,int generation){
        if(generation!=connectEpoch)return;Session s=Session.get(c);android.content.SharedPreferences p=prefs(c);String server=p.getString("server",BuildConfig.DEFAULT_SERVER);
        s.status("正在联系已绑定设备…");Request r=new Request.Builder().url(server+"/devices/"+p.getString("controllerId","")+"/connect").header("Authorization","Bearer "+p.getString("controllerKey","")).post(RequestBody.create(Session.object("requestId",requestId,"resume",true).toString(),MediaType.get("application/json"))).build();
        connectCall=s.http.newCall(r);connectCall.enqueue(new Callback(){
            public void onFailure(Call call,java.io.IOException e){main.post(()->{if(generation!=connectEpoch)return;if(attempt<2)connect(c,requestId,attempt+1,generation);else{connecting=false;connectCall=null;s.status("设备连接失败，请重试");}});}
            public void onResponse(Call call,Response response)throws java.io.IOException{try(response){JSONObject data=new JSONObject(response.body().string());boolean ok=response.isSuccessful();main.post(()->{if(generation!=connectEpoch){if(ok&&!data.optBoolean("resume"))endAbandoned(s,server,data);return;}connecting=false;connectCall=null;if(ok)s.beginTrusted(server,false,data);else {if(response.code()==401||response.code()==410)clearControllerRequest(c);s.status(data.optString("error","设备连接失败"));}});}catch(Exception e){main.post(()->{if(generation==connectEpoch){connecting=false;connectCall=null;s.status("设备响应错误");}});}}
        });
    }
    private static void endAbandoned(Session s,String server,JSONObject data){Request r=new Request.Builder().url(server+"/rooms/"+data.optString("code")+"/end").header("Authorization","Bearer "+data.optString("controllerToken")).post(RequestBody.create("{}",MediaType.get("application/json"))).build();s.http.newCall(r).enqueue(new Callback(){public void onFailure(Call c,java.io.IOException e){}public void onResponse(Call c,Response r){r.close();}});}
    static void enable(Context context){
        Context c=context.getApplicationContext();if(!desired(c)||enabled)return;appContext=c;enabled=true;epoch++;retries=0;
        ConnectivityManager cm=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
        networkCallback=new ConnectivityManager.NetworkCallback(){
            private Network active;
            public void onAvailable(Network n){main.post(()->{boolean changed=active!=null&&!active.equals(n);active=n;if(enabled&&changed){retries=0;schedule(c,0);}});}
            public void onLost(Network n){main.post(()->{if(enabled&&n.equals(active)){active=null;Session.get(c).status("待命网络离线，等待恢复");schedule(c,1000);}});}
        };cm.registerDefaultNetworkCallback(networkCallback);open(c,epoch);
    }
    private static void schedule(Context c,long delay){if(!enabled)return;if(retry!=null)main.removeCallbacks(retry);int generation=epoch;retry=()->{retry=null;if(enabled&&epoch==generation)open(c,generation);};main.postDelayed(retry,delay);}
    private static void open(Context c,int generation){
        if(!enabled||generation!=epoch)return;if(retry!=null){main.removeCallbacks(retry);retry=null;}if(beat!=null)main.removeCallbacks(beat);
        standbyOnline=false;lastPong=SystemClock.elapsedRealtime();
        int serial=++socketEpoch;WebSocket old=standby;standby=null;if(old!=null)old.cancel();Session s=Session.get(c);android.content.SharedPreferences p=prefs(c);
        Request r=new Request.Builder().url(p.getString("server",BuildConfig.DEFAULT_SERVER).replaceFirst("^https","wss")+"/devices/"+p.getString("hostId","")+"/ws").header("Authorization","Bearer "+p.getString("hostKey","")).build();
        standby=s.http.newWebSocket(r,new WebSocketListener(){
            private boolean current(WebSocket w){return enabled&&generation==epoch&&serial==socketEpoch&&w==standby;}
            public void onOpen(WebSocket w,Response r){main.post(()->{if(!current(w)){w.cancel();return;}retries=0;standbyOnline=true;lastPong=SystemClock.elapsedRealtime();heartbeat(c,w,generation,serial);s.status("无人值守待命已在线 · 仅已绑定设备可连接");});}
            public void onMessage(WebSocket w,String raw){main.post(()->{if(!current(w))return;try{JSONObject m=new JSONObject(raw);String type=m.optString("type");if(type.equals("pong"))lastPong=SystemClock.elapsedRealtime();if(type.equals("trusted-session")){if(s.running&&s.code.equals(m.optString("code")))return;s.beginTrusted(p.getString("server",BuildConfig.DEFAULT_SERVER),true,m);}if(type.equals("revoked")){prefs(c).edit().putBoolean("standbyEnabled",false).apply();disable();s.stop("绑定已撤销",true);if(ActivatedService.current!=null)ActivatedService.current.stopSelf();}}catch(Exception ignored){}});}
            private void failed(WebSocket w,int status){main.post(()->{if(!current(w))return;standbyOnline=false;standby=null;if(status==401||status==410){prefs(c).edit().putBoolean("standbyEnabled",false).apply();disable();s.stop("设备信任已失效",false);if(ActivatedService.current!=null)ActivatedService.current.stopSelf();return;}s.status("待命连接中断，正在恢复…");schedule(c,Math.min(15000,1000L<<Math.min(retries++,4)));});}
            public void onFailure(WebSocket w,Throwable t,Response r){failed(w,r==null?0:r.code());}
            public void onClosed(WebSocket w,int code,String reason){failed(w,0);}
        });
    }
    private static void heartbeat(Context c,WebSocket w,int generation,int serial){beat=()->{if(!enabled||epoch!=generation||socketEpoch!=serial||standby!=w)return;if(SystemClock.elapsedRealtime()-lastPong>35000||!w.send("{\"type\":\"ping\"}")){standbyOnline=false;socketEpoch++;standby=null;w.cancel();schedule(c,1000);return;}heartbeat(c,w,generation,serial);};main.postDelayed(beat,10000);}
    static void checkHealth(Context c){
        if(!desired(c))return;
        if(!enabled){enable(c);return;}
        if(retry==null&&(standby==null||SystemClock.elapsedRealtime()-lastPong>35000)){android.util.Log.i("RemoteAssist","standby health recovery");schedule(c,0);}
    }
    static boolean isConnecting(){return connecting;}
    static boolean isOnline(){return enabled&&standbyOnline&&SystemClock.elapsedRealtime()-lastPong<35000;}
    static boolean isEnabled(){return enabled;}
    static void disable(){enabled=false;standbyOnline=false;epoch++;socketEpoch++;if(retry!=null)main.removeCallbacks(retry);if(beat!=null)main.removeCallbacks(beat);retry=null;beat=null;if(standby!=null){standby.close(1000,"standby disabled");standby=null;}if(networkCallback!=null){try{((ConnectivityManager)appContext.getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}networkCallback=null;}}
    static void revoke(Context c){Session s=Session.get(c);android.content.SharedPreferences p=prefs(c);String server=p.getString("server",BuildConfig.DEFAULT_SERVER);p.edit().putBoolean("standbyEnabled",false).apply();disable();s.stop("已关闭远程访问",true);Request r=new Request.Builder().url(server+"/devices/"+p.getString("hostId","")+"/revoke").header("Authorization","Bearer "+p.getString("hostKey","")).post(RequestBody.create("{}",MediaType.get("application/json"))).build();s.http.newCall(r).enqueue(new Callback(){public void onFailure(Call call,java.io.IOException e){s.status("本机已停止，云端撤销失败请重试");}public void onResponse(Call call,Response r){boolean ok=r.isSuccessful();r.close();if(ok){p.edit().remove("hostId").remove("hostKey").apply();s.status("可信手机绑定已撤销");}}});if(ActivatedService.current!=null)ActivatedService.current.stopSelf();}
}
