package app.remote.assist;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.os.*;

public class CaptureService extends Service {
    static volatile CaptureService current;
    static volatile Intent projectionData;
    @Override public void onCreate() { super.onCreate(); current = this; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        if ("stop".equals(intent.getAction())) { Session.get(this).stop("你已停止共享", true); stopSelf(); return START_NOT_STICKY; }
        projectionData = intent.getParcelableExtra("projection");
        if (projectionData == null) { stopSelf(); return START_NOT_STICKY; }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("remote-screen", "屏幕共享", NotificationManager.IMPORTANCE_LOW));
        Intent stop = new Intent(this, CaptureService.class).setAction("stop");
        PendingIntent stopIntent = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "remote-screen").setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("远控助手正在共享屏幕").setContentText("仅本次授权会话有效，点按停止可立即断开")
            .setContentIntent(open).addAction(new Notification.Action.Builder(null, "停止共享", stopIntent).build()).setOngoing(true).build();
        if(Build.VERSION.SDK_INT>=29)startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);else startForeground(1,n);
        Session.get(this).accept(intent.getBooleanExtra("control", false));
        return START_NOT_STICKY;
    }
    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        android.graphics.Point p = new android.graphics.Point(); ((android.view.WindowManager)getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealSize(p);
        RtcEngine r = Session.get(this).rtc; if (r != null) r.resizeCapture(p.x, p.y);
    }
    @Override public void onDestroy() { projectionData = null; current = null; stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy(); }
    @Override public IBinder onBind(Intent i) { return null; }
}
