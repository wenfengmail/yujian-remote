package app.remote.assist;

import android.app.*;
import android.content.*;
import android.os.*;
import android.content.pm.ServiceInfo;

/** Explicitly enabled remote-access service, with a visible ongoing notification. */
public class ActivatedService extends Service {
    static volatile ActivatedService current;
    private PowerManager.WakeLock standbyLock, screenLock;
    private PowerManager power;
    private long lastLockRenewal,lastTick;
    private String lastPowerState="";
    private BroadcastReceiver powerReceiver;
    private RemoteStatusOverlay overlay;
    private final Handler overlayHandler=new Handler(Looper.getMainLooper());
    private final Runnable overlayTick=new Runnable(){public void run(){syncPower();if(overlay!=null)overlay.sync();overlayHandler.postDelayed(this,2000);}};
    @SuppressWarnings("deprecation")
    public void onCreate(){
        super.onCreate();ShizukuBridge.init(this);current=this;power=getSystemService(PowerManager.class);
        standbyLock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RemoteAssist:OwnerStandby");standbyLock.setReferenceCounted(false);
        // Cross-app screen lease, explicitly enabled by owner; no wakeup flag or keyguard dismissal.
        screenLock=power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK,"RemoteAssist:ActiveScreen");screenLock.setReferenceCounted(false);
        overlay=new RemoteStatusOverlay(this);overlayHandler.post(overlayTick);
        powerReceiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){syncPower();Session s=Session.get(c);if(s.rtc!=null)s.rtc.publishScreenState();if(!power.isDeviceIdleMode())TrustedDevices.checkHealth(c);}};
        IntentFilter f=new IntentFilter();f.addAction(Intent.ACTION_SCREEN_ON);f.addAction(Intent.ACTION_SCREEN_OFF);f.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(powerReceiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(powerReceiver,f);
    }
    private void syncPower(){
        long now=SystemClock.elapsedRealtime();Session s=Session.get(this);
        boolean owner=TrustedDevices.desired(this)||(s.running&&s.host&&s.authorized);
        boolean active=owner&&s.host&&s.canOperate()&&TrustedDevices.prefs(this).getBoolean("keepScreenDuringSession",false)&&power.isInteractive();
        boolean renew=now-lastLockRenewal>60000;
        if(owner&&(!standbyLock.isHeld()||renew)){standbyLock.acquire(180000);lastLockRenewal=now;}
        else if(!owner&&standbyLock.isHeld())standbyLock.release();
        if(active&&(!screenLock.isHeld()||renew))screenLock.acquire(120000);
        else if(!active&&screenLock.isHeld())screenLock.release();
        if(owner&&(lastTick==0||now-lastTick>45000)){TrustedDevices.checkHealth(this);lastTick=now;}
        String state="interactive="+power.isInteractive()+" idle="+power.isDeviceIdleMode()+" exempt="+power.isIgnoringBatteryOptimizations(getPackageName())+" screenLease="+active;
        if(!state.equals(lastPowerState)){lastPowerState=state;android.util.Log.i("RemoteAssist","power "+state);}
    }
    public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null&&!TrustedDevices.desired(this)){stopSelf();return START_NOT_STICKY;}
        if(intent!=null&&"stop".equals(intent.getAction())){TrustedDevices.prefs(this).edit().putBoolean("standbyEnabled",false).apply();TrustedDevices.disable();Session.get(this).stop("你已关闭远程访问",true);stopSelf();return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("remote-activated","已激活远控",NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,ActivatedService.class).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,MainActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,"remote-activated").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("遇见 · 远程访问已开启")
                .setContentText("可信设备远控测试；点按停止立即断开").setContentIntent(open).addAction(new Notification.Action.Builder(null,"停止共享",stop).build()).setOngoing(true).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(2,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(2,n);
        if(intent!=null&&"overlay".equals(intent.getAction())){if(overlay!=null)overlay.sync();}
        else if(intent==null||"standby".equals(intent.getAction())){ShizukuBridge.bind();TrustedDevices.enable(this);}
        else Session.get(this).accept(intent.getBooleanExtra("control",false));
        return TrustedDevices.desired(this)?START_STICKY:START_NOT_STICKY;
    }
    public void onDestroy(){overlayHandler.removeCallbacksAndMessages(null);if(powerReceiver!=null){try{unregisterReceiver(powerReceiver);}catch(Exception ignored){}}if(screenLock!=null&&screenLock.isHeld())screenLock.release();if(overlay!=null)overlay.close();android.util.Log.i("RemoteAssist","standby service destroyed; desired="+TrustedDevices.desired(this));if(standbyLock!=null&&standbyLock.isHeld())standbyLock.release();TrustedDevices.disable();current=null;stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();}
    public IBinder onBind(Intent i){return null;}
}
