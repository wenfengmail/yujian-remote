package app.remote.assist;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import rikka.shizuku.Shizuku;

final class ShizukuBridge {
    static volatile ICaptureAgent agent;
    static volatile boolean componentReady;
    static volatile String preparation="尚未检查";
    private static Context app;
    private static final java.util.concurrent.ExecutorService io=java.util.concurrent.Executors.newSingleThreadExecutor();
    static void init(Context c){app=c.getApplicationContext();}
    private static void prepare(ICaptureAgent target){
        if(app==null)return;preparation="正在准备采集组件";
        io.execute(()->{try{
            java.io.File file=new java.io.File(app.getFilesDir(),"capture-component.jar");
            try(java.io.InputStream in=app.getAssets().open("scrcpy-server-3.3.4.jar");java.io.OutputStream out=new java.io.FileOutputStream(file)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
            try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)){
                boolean ok=target.prepareComponent(fd);main.post(()->{if(agent==target){componentReady=ok;preparation=ok?"组件已就绪":"组件准备失败，请重试";}});
            }
        }catch(Exception e){main.post(()->{if(agent==target){componentReady=false;preparation="组件准备失败，请重试";}});}});
    }
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static boolean binding;
    private static final Shizuku.UserServiceArgs args=new Shizuku.UserServiceArgs(new ComponentName("app.remote.assist",ShizukuCaptureAgent.class.getName())).daemon(false).processNameSuffix("capture").debuggable(false).version(8);
    private static final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName n,IBinder binder){agent=ICaptureAgent.Stub.asInterface(binder);binding=false;componentReady=false;prepare(agent);android.util.Log.i("RemoteAssist","Shizuku capture bound");}
        public void onServiceDisconnected(ComponentName n){agent=null;componentReady=false;binding=false;if(TrustedDevices.isEnabled())main.postDelayed(ShizukuBridge::bind,1000);}
    };
    static void bind(){
        if(binding||agent!=null)return;
        try{if(Shizuku.pingBinder()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){binding=true;Shizuku.bindUserService(args,connection);main.postDelayed(()->{if(agent==null)binding=false;},5000);}}catch(Exception e){binding=false;}
    }
    static boolean available(){try{return componentReady&&agent!=null&&agent.ready();}catch(Exception e){agent=null;return false;}}
    static void request(){
        if(!Shizuku.pingBinder())throw new IllegalStateException("请先启动Shizuku");
        if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){if(agent!=null)prepare(agent);else bind();return;}
        if(Shizuku.shouldShowRequestPermissionRationale())throw new IllegalStateException("授权已拒绝，请在Shizuku中手动允许");
        Shizuku.requestPermission(77);
    }
    static void stop(){try{if(agent!=null)agent.stop();}catch(Exception ignored){}}
}
