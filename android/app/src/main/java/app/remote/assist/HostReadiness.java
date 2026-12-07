package app.remote.assist;

import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import org.webrtc.*;

/** Owner-triggered capture check: consumes a temporary local stream, saves no image. */
final class HostReadiness {
    static volatile boolean tested,testing;
    static volatile String result="尚未检测";
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static long generation;
    static boolean notifications(Context c){return Build.VERSION.SDK_INT<33||c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED;}
    static boolean operation(Context c){
        // Read the owner's system permission setting; UiAutomator temporarily suppresses
        // bound accessibility services and must not make the setup wizard regress.
        String enabled=android.provider.Settings.Secure.getString(c.getContentResolver(),android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        ComponentName expected=new ComponentName(c,ControlAccessibilityService.class);
        if(enabled!=null)for(String value:enabled.split(":")){ComponentName actual=ComponentName.unflattenFromString(value);if(expected.equals(actual))return true;}
        return false;
    }
    static void test(Context c,Runnable callback){
        if(testing)return;
        if(!ShizukuBridge.available()){result="请先完成屏幕权限";callback.run();return;}
        Session s=Session.get(c);if(s.running){result="请先结束当前会话再检测";callback.run();return;}
        testing=true;tested=false;result="正在检测画面";long id=++generation;
        EglBase egl=EglBase.create();SurfaceTextureHelper helper=SurfaceTextureHelper.create("OwnerSetupCheck",egl.getEglBaseContext());ActivatedCapturer capture=new ActivatedCapturer(s);
        java.util.concurrent.atomic.AtomicBoolean ended=new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Consumer<Boolean> finish=ok->main.post(()->{
            if(id!=generation||!ended.compareAndSet(false,true))return;
            new Thread(()->{try{capture.stopCapture();}catch(Exception ignored){}capture.dispose();helper.dispose();egl.release();main.post(()->{testing=false;tested=ok;result=ok?"已收到真实画面":"未收到画面，请重试";callback.run();});},"OwnerCheckCleanup").start();
        });
        capture.initialize(helper,c,new CapturerObserver(){public void onCapturerStarted(boolean ok){if(!ok)finish.accept(false);}public void onCapturerStopped(){}public void onFrameCaptured(VideoFrame frame){finish.accept(true);}});
        try{capture.startCapture(720,1152,15);}catch(Exception e){finish.accept(false);}main.postDelayed(()->finish.accept(false),12000);
    }
}
