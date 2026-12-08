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
    private static boolean enabled,standbyOnline;
    private static long lastPong;
    private static Runnable retry,beat;
    private static Call connectCall;
    private static ConnectivityManager.NetworkCallback networkCallback;
    private static final Handler main=new Handler(Looper.getMainLooper());
    static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences("trusted-devices",Context.MODE_PRIVATE);}
    static boolean bound(Context c,boolean host){return !prefs(c).getString((host?"host":"controller")+"Id","").isEmpty();}
    static boolean desired(Context c){return bound(c,true)&&prefs(c).getBoolean("standbyEnabled",false);}
    static boolean save(Session s,JSONObject m){
        String id=m.optString("deviceId"),key=m.optString("credential"),identity=m.optString("sessionId");
        if(!s.host||!s.running||!s.authorized||!id.matches("[a-f0-9]{32}")||!key.matches("[a-f0-9]{64}")||(!identity.isEmpty()&&!s.sessionId.equals(identity)))return false;
        android.content.SharedPreferences p=prefs(s.context);
        boolean changed=!id.equals(p.getString("hostId",""))||!key.equals(p.getString("hostKey",""))||!s.server.equals(p.getString("server",""));
        // Confirm persistence before acknowledging; duplicate delivery must not restart standby.
        if(!p.edit().putString("hostId",id).putString("hostKey",key).putString("server",s.server).commit())return false;
        if(changed&&enabled)disable();
        s.status("可信浏览器已绑定");startStandby(s.context);return true;
    }
    static void startStandby(Context c){prefs(c).edit().putBoolean("standbyEnabled",true).apply();c.startForegroundService(new Intent(c,ActivatedService.class).setAction("standby"));}
    static void enable(Context context){
        Context c=context.getApplicationContext();if(!desired(c)||enabled)return;appContext=c;enabled=true;epoch++;retries=0;
        ConnectivityManager cm=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
        final int generation=epoch;
        networkCallback=new ConnectivityManager.NetworkCallback(){
            private Network active;
            public void onAvailable(Network n){main.post(()->{if(generation!=epoch)return;boolean changed=active!=null&&!active.equals(n);active=n;if(enabled&&changed){retries=0;schedule(c,0);}});}
            public void onLost(Network n){main.post(()->{if(generation==epoch&&enabled&&n.equals(active)){active=null;Session.get(c).status("待命网络离线，等待恢复");schedule(c,1000);}});}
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
    static boolean isOnline(){return enabled&&standbyOnline&&SystemClock.elapsedRealtime()-lastPong<35000;}
    static boolean isEnabled(){return enabled;}
    static void disable(){enabled=false;standbyOnline=false;epoch++;socketEpoch++;if(retry!=null)main.removeCallbacks(retry);if(beat!=null)main.removeCallbacks(beat);retry=null;beat=null;if(standby!=null){standby.close(1000,"standby disabled");standby=null;}if(networkCallback!=null){try{((ConnectivityManager)appContext.getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}networkCallback=null;}}
    static void revoke(Context c){Session s=Session.get(c);android.content.SharedPreferences p=prefs(c);String server=p.getString("server",BuildConfig.DEFAULT_SERVER);p.edit().putBoolean("standbyEnabled",false).apply();disable();s.stop("已关闭远程访问",true);Request r=new Request.Builder().url(server+"/devices/"+p.getString("hostId","")+"/revoke").header("Authorization","Bearer "+p.getString("hostKey","")).post(RequestBody.create("{}",MediaType.get("application/json"))).build();s.http.newCall(r).enqueue(new Callback(){public void onFailure(Call call,java.io.IOException e){s.status("本机已停止，云端撤销失败请重试");}public void onResponse(Call call,Response r){boolean ok=r.isSuccessful();r.close();if(ok){p.edit().remove("hostId").remove("hostKey").apply();s.status("可信手机绑定已撤销");}}});if(ActivatedService.current!=null)ActivatedService.current.stopSelf();}
}
