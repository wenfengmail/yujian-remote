package app.remote.assist;

import android.net.*;
import android.os.*;
import java.io.*;

/** Shizuku-authorized UserService: fixed capture-only API, no command execution API. */
public final class ShizukuCaptureAgent extends ICaptureAgent.Stub {
    private volatile Run current;
    private static final String COMPONENT_HASH="8588238c9a5a00aa542906b6ec7e6d5541d9ffb9b5d0f6e1bc0e365e2303079e";
    private volatile File componentFile;
    public boolean prepareComponent(ParcelFileDescriptor descriptor){
        if(!ready())return false;
        File temp=null;
        try(InputStream input=new ParcelFileDescriptor.AutoCloseInputStream(descriptor)){
            File dir=new File("/data/local/tmp");temp=File.createTempFile("yujian-capture-",".jar",dir);
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");int total=0,n;byte[] buffer=new byte[8192];
            try(OutputStream output=new FileOutputStream(temp)){while((n=input.read(buffer))!=-1){total+=n;if(total>200000)throw new IOException("component size");digest.update(buffer,0,n);output.write(buffer,0,n);}}
            StringBuilder hex=new StringBuilder();for(byte b:digest.digest())hex.append(String.format(java.util.Locale.US,"%02x",b&255));
            if(!COMPONENT_HASH.equals(hex.toString()))throw new SecurityException("component signature mismatch");
            if(!temp.setWritable(false,false))throw new IOException("component readonly");
            File old=componentFile;componentFile=temp;if(old!=null)old.delete();return true;
        }catch(Exception e){if(temp!=null)temp.delete();return false;}
    }
    private static final class Run {
        final String owner;final ParcelFileDescriptor output;
        volatile boolean stopped;volatile java.lang.Process process;volatile LocalSocket video;Thread thread;
        Run(String owner,ParcelFileDescriptor output){this.owner=owner;this.output=output;}
        void close(){stopped=true;try{if(video!=null)video.close();}catch(IOException ignored){}if(process!=null)process.destroy();try{output.close();}catch(IOException ignored){}}
    }
    public boolean ready(){return android.os.Process.myUid()==2000;}
    public void start(ParcelFileDescriptor fd,int size,int fps,int bitrate){startOwned(fd,size,fps,bitrate,"legacy");}
    public synchronized void startOwned(ParcelFileDescriptor fd,int size,int fps,int bitrate,String owner){
        if(!ready())throw new SecurityException("ADB-activated service required");
        if(owner==null||owner.length()>128||size<480||size>1920||fps<1||fps>60||bitrate<200000||bitrate>8000000)throw new IllegalArgumentException("capture limits");
        Run old=current;if(old!=null)old.close();Run run=new Run(owner,fd);current=run;
        run.thread=new Thread(()->stream(run,size,fps,bitrate),"ShizukuCapture");run.thread.start();
    }
    private void stream(Run run,int size,int fps,int bitrate){
        String scid=String.format("%08x",new java.security.SecureRandom().nextInt()&0x7fffffff);
        try(OutputStream stream=new ParcelFileDescriptor.AutoCloseOutputStream(run.output)){
            ProcessBuilder builder=new ProcessBuilder("/system/bin/app_process","/","com.genymobile.scrcpy.Server","3.3.4",
                "scid="+scid,"tunnel_forward=true","audio=false","control=false","cleanup=false",
                "send_device_meta=false","send_dummy_byte=false","send_frame_meta=true","send_codec_meta=true",
                "max_size="+size,"max_fps="+fps,"video_bit_rate="+bitrate);
            File component=componentFile;if(component==null||!component.isFile())throw new IOException("component not prepared");
            builder.environment().put("CLASSPATH",component.getAbsolutePath());
            java.lang.Process process=builder.start();run.process=process;if(run.stopped){process.destroy();return;}
            for(InputStream log:new InputStream[]{process.getInputStream(),process.getErrorStream()}){
                Thread drain=new Thread(()->{try{byte[] b=new byte[4096];while(log.read(b)>=0){}}catch(IOException ignored){}},"CaptureLog");drain.setDaemon(true);drain.start();
            }
            long until=SystemClock.elapsedRealtime()+10000;
            while(!run.stopped&&SystemClock.elapsedRealtime()<until){LocalSocket attempt=new LocalSocket();try{attempt.connect(new LocalSocketAddress("scrcpy_"+scid,LocalSocketAddress.Namespace.ABSTRACT));run.video=attempt;break;}catch(IOException e){attempt.close();Thread.sleep(100);}}
            LocalSocket video=run.video;if(video==null)throw new IOException("capture not started");byte[] b=new byte[65536];int length;
            while(!run.stopped&&(length=video.getInputStream().read(b))>=0)stream.write(b,0,length);
        }catch(Exception e){if(!run.stopped)android.util.Log.w("RemoteAssist","capture stream ended: "+e.getClass().getSimpleName());}
        finally{run.close();synchronized(this){if(current==run)current=null;}}
    }
    public synchronized void stopOwned(String owner){Run run=current;if(run!=null&&run.owner.equals(owner)){current=null;run.close();}}
    public void stop(){cancelPin=true;Run run; synchronized(this){run=current;current=null;}if(run!=null)run.close();}
    private long lastPinAttempt;
    private volatile boolean cancelPin;
    private Object inputManager;
    private java.lang.reflect.Method inject;
    private synchronized void ensureInput() throws Exception {
        if(inputManager==null){Class<?> c=Class.forName(android.os.Build.VERSION.SDK_INT>=34?"android.hardware.input.InputManagerGlobal":"android.hardware.input.InputManager");inputManager=c.getMethod("getInstance").invoke(null);inject=c.getMethod("injectInputEvent",android.view.InputEvent.class,int.class);}
    }
    private boolean key(int code)throws Exception{
        ensureInput();
        long now=SystemClock.uptimeMillis();
        for(int action:new int[]{android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP}){
            android.view.KeyEvent event=new android.view.KeyEvent(now,now,action,code,0,0,android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,android.view.InputDevice.SOURCE_KEYBOARD);
            if(!Boolean.TRUE.equals(inject.invoke(inputManager,event,2)))return false;
        }return true;
    }
    public boolean isLocked(){
        try{Class<?> c=Class.forName("android.view.WindowManagerGlobal");Object wm=c.getMethod("getWindowManagerService").invoke(null);java.lang.reflect.Method m=Class.forName("android.view.IWindowManager").getMethod("isKeyguardLocked");return Boolean.TRUE.equals(m.invoke(wm));}catch(Exception e){throw new IllegalStateException("lock status unavailable");}
    }
    public boolean isSecureLock(){
        try{
            Class<?> wmClass=Class.forName("android.view.WindowManagerGlobal");Object wm=wmClass.getMethod("getWindowManagerService").invoke(null);
            int user=(Integer)Class.forName("android.app.ActivityManager").getMethod("getCurrentUser").invoke(null);
            return Boolean.TRUE.equals(Class.forName("android.view.IWindowManager").getMethod("isKeyguardSecure",int.class).invoke(wm,user));
        }catch(Exception e){throw new IllegalStateException("secure lock status unavailable");}
    }
    public synchronized boolean dismissNoPasswordLock(){
        try{
            if(!ready()||isSecureLock())return false; // Unknown status fails closed; never dismiss credential locks.
            if(!isLocked())return true;
            if(!key(android.view.KeyEvent.KEYCODE_WAKEUP))return false;
            Thread.sleep(350);if(isSecureLock())return false;
            key(android.view.KeyEvent.KEYCODE_MENU);Thread.sleep(450);
            if(isLocked()){
                if(isSecureLock())return false;
                android.graphics.Point size=new android.graphics.Point();
                Object wm=Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
                Class.forName("android.view.IWindowManager").getMethod("getBaseDisplaySize",int.class,android.graphics.Point.class).invoke(wm,0,size);
                if(size.x<=0||size.y<=0)return false;
                gesture(size.x/2,size.y*4/5,size.x/2,size.y/5,450);
            }
            for(int i=0;i<12;i++){if(!isLocked()){key(android.view.KeyEvent.KEYCODE_HOME);return true;}Thread.sleep(100);}
            return false;
        }catch(Exception e){return false;}
    }
    private long preparedUntil;
    public synchronized boolean prepareUnlock(){
        try{if(!isLocked())return false;if(!key(android.view.KeyEvent.KEYCODE_WAKEUP)||!key(android.view.KeyEvent.KEYCODE_MENU))return false;
            // Injection waits for dispatch, but OEM bouncer animation still needs a bounded compatibility delay.
            Thread.sleep(600);if(!isLocked())return false;preparedUntil=SystemClock.elapsedRealtime()+30000;return true;
        }catch(Exception e){preparedUntil=0;return false;}
    }
    // 0=unlocked, 1=still locked, 2=input unavailable, 3=rate limited; never retries a PIN.
    public synchronized int submitPin(byte[] digits){
        cancelPin=false;
        try{
            if(digits==null||digits.length<4||digits.length>16)return 2;
            for(byte d:digits)if(d<0||d>9)return 2;
            if(!isLocked())return 0;
            long now=SystemClock.elapsedRealtime();if(lastPinAttempt!=0&&now-lastPinAttempt<10000)return 3;lastPinAttempt=now;
            if(SystemClock.elapsedRealtime()>preparedUntil)return 2;preparedUntil=0;
            // Clear existing UI input; inject digits directly, never via process arguments.
            for(int i=0;i<16;i++)if(!key(android.view.KeyEvent.KEYCODE_DEL))return 2;
            for(byte d:digits){if(cancelPin)return 2;if(!key(android.view.KeyEvent.KEYCODE_0+d))return 2;Thread.sleep(80);}
            if(cancelPin)return 2;
            key(android.view.KeyEvent.KEYCODE_ENTER);
            for(int i=0;i<20&&!cancelPin;i++){if(!isLocked())return 0;Thread.sleep(100);}
            return 1;
        }catch(Exception e){return 2;}
        finally{if(digits!=null)java.util.Arrays.fill(digits,(byte)0);}
    }
    public boolean navigate(int code){if(code!=3&&code!=4&&code!=187)return false;try{return key(code);}catch(Exception e){return false;}}
    public boolean gesture(int x,int y,int endX,int endY,int duration){
        if(x<0||y<0||endX<0||endY<0||x>8192||y>8192||endX>8192||endY>8192||duration<0||duration>1500)return false;
        try{
            ensureInput();long down=SystemClock.uptimeMillis();
            if(!motion(down,down,android.view.MotionEvent.ACTION_DOWN,x,y))return false;
            try{int steps=Math.max(1,duration/16);for(int i=1;duration>0&&i<=steps;i++){long target=down+(long)duration*i/steps;long wait=target-SystemClock.uptimeMillis();if(wait>0)Thread.sleep(wait);float t=(float)i/steps;if(!motion(down,SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_MOVE,x+(endX-x)*t,y+(endY-y)*t))return false;}}
            finally{motion(down,SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_UP,endX,endY);}return true;
        }catch(Exception e){return false;}
    }
    private boolean motion(long down,long time,int action,float x,float y)throws Exception{
        android.view.MotionEvent event=android.view.MotionEvent.obtain(down,time,action,x,y,0);event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try{return Boolean.TRUE.equals(inject.invoke(inputManager,event,2));}finally{event.recycle();}
    }
    public void cancelSecureInput(){cancelPin=true;preparedUntil=0;}
    public boolean wake(){
        try{return key(android.view.KeyEvent.KEYCODE_WAKEUP);}catch(Exception e){return false;}
    }
    public void destroy(){stop();System.exit(0);}
}
