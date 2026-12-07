package app.remote.assist;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** Visible service for a user-started controller session, never idle host access. */
public final class ControllerService extends Service {
    private final Handler main=new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock lock;
    private long started,renewed;
    private boolean observedSession;
    static void start(Context c){
        try{c.startForegroundService(new Intent(c,ControllerService.class));}
        catch(RuntimeException e){android.util.Log.w("RemoteAssist","controller foreground unavailable: "+e.getClass().getSimpleName());}
    }
    private final Runnable tick=new Runnable(){public void run(){
        Session s=Session.get(ControllerService.this);long now=SystemClock.elapsedRealtime();
        if(s.running)observedSession=true;
        if((s.host&&s.running)||(!s.running&&!TrustedDevices.isConnecting()&&(observedSession||now-started>45000))){stopSelf();return;}
        if(!lock.isHeld()||now-renewed>60000){lock.acquire(120000);renewed=now;}
        main.postDelayed(this,3000);
    }};
    public void onCreate(){super.onCreate();started=SystemClock.elapsedRealtime();lock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RemoteAssist:ControllerSession");lock.setReferenceCounted(false);}
    public int onStartCommand(Intent i,int flags,int id){
        if(i!=null&&"stop".equals(i.getAction())){TrustedDevices.disconnectController(this,this::stopSelf);return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel("remote-controller","远程控制会话",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,3,new Intent(this,MainActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,3,new Intent(this,ControllerService.class).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,"remote-controller").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("遇见 · 远程控制进行中").setContentText("返回控制页，或断开本次会话").setContentIntent(open).addAction(new Notification.Action.Builder(null,"断开会话",stop).build()).setOngoing(true).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(3,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(3,n);
        main.removeCallbacks(tick);main.post(tick);return START_NOT_STICKY;
    }
    public void onDestroy(){main.removeCallbacksAndMessages(null);if(lock!=null&&lock.isHeld())lock.release();stopForeground(STOP_FOREGROUND_REMOVE);android.util.Log.i("RemoteAssist","controller foreground stopped");super.onDestroy();}
    public IBinder onBind(Intent i){return null;}
}
