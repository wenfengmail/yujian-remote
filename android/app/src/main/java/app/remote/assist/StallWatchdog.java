package app.remote.assist;
import android.os.*;
import android.util.Log;

/** Development-only own-process stack watchdog. Never logs UI, messages or arguments. */
final class StallWatchdog {
    private static boolean started;
    private static volatile long lastBeat;
    static synchronized void start(){
        if(started||!BuildConfig.DEBUG)return;started=true;lastBeat=SystemClock.elapsedRealtime();
        Handler main=new Handler(Looper.getMainLooper());
        Runnable beat=new Runnable(){public void run(){lastBeat=SystemClock.elapsedRealtime();main.postDelayed(this,500);}};main.post(beat);
        Thread watch=new Thread(()->{long reported=0;while(true){
            try{Thread.sleep(1000);}catch(InterruptedException e){return;}
            long now=SystemClock.elapsedRealtime();if(now-lastBeat<4000||now-reported<15000)continue;reported=now;
            Log.w("RemoteAssist","MAIN_STALL durationMs="+(now-lastBeat));
            for(java.util.Map.Entry<Thread,StackTraceElement[]> entry:Thread.getAllStackTraces().entrySet()){
                Thread t=entry.getKey();String name=t.getName();
                if(t!=Looper.getMainLooper().getThread()&&!name.contains("RemoteCapture")&&!name.contains("Activated")&&!name.contains("CaptureDecoder")&&!name.contains("pool-")&&!name.contains("signaling"))continue;
                Log.w("RemoteAssist","OWN_THREAD "+name+" state="+t.getState());
                for(StackTraceElement frame:entry.getValue())Log.w("RemoteAssist","    at "+frame);
            }
        }},"OwnMainWatchdog");watch.setDaemon(true);watch.start();
    }
}
