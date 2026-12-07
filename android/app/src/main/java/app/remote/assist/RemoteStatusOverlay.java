package app.remote.assist;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

/** Visible, owner-enabled status/stop overlay; no capture, hidden window or auto-click. */
final class RemoteStatusOverlay {
    private final ActivatedService service;
    private final WindowManager manager;
    private TextView view;
    RemoteStatusOverlay(ActivatedService service){this.service=service;manager=service.getSystemService(WindowManager.class);}
    void sync(){
        boolean enabled=TrustedDevices.prefs(service).getBoolean("statusOverlayEnabled",false)&&Settings.canDrawOverlays(service);
        if(!enabled){close();return;}if(view!=null){view.setText(Session.get(service).running?"远控中\n点此停止":"待命中\n点此停止");return;}
        TextView label=new TextView(service);label.setText("待命中\n点此停止");label.setTextSize(12);label.setTextColor(Color.WHITE);label.setBackgroundColor(YujianUi.PURPLE);label.setGravity(Gravity.CENTER);label.setContentDescription("遇见状态悬浮条，点此关闭远程访问");
        int size=(int)(64*service.getResources().getDisplayMetrics().density);
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        p.gravity=Gravity.TOP|Gravity.END;p.x=0;p.y=(int)(100*service.getResources().getDisplayMetrics().density);
        // Fully visible, bounded and touchable; never hides security prompts or keeps screen on.
        label.setOnClickListener(v->{Intent stop=new Intent(service,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("confirmStop",true);service.startActivity(stop);});
        try{manager.addView(label,p);view=label;android.util.Log.i("RemoteAssist","visible status overlay attached");}catch(Exception e){android.util.Log.w("RemoteAssist","status overlay unavailable");}
    }
    void close(){if(view!=null){try{manager.removeView(view);}catch(Exception ignored){}view=null;}}
}
