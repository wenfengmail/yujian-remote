package app.remote.assist;

import android.content.Context;
import android.media.*;
import android.net.*;
import android.view.Surface;
import org.webrtc.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Decodes locally captured H264 onto a WebRTC texture; network remains WebRTC. */
final class ActivatedCapturer implements VideoCapturer {
    private final Session session;
    private final String owner=java.util.UUID.randomUUID().toString();
    private ICaptureAgent agent;
    private volatile boolean hasTexture,screenOn=true;
    private SurfaceTextureHelper helper;
    private CapturerObserver observer;
    private volatile boolean stopped;
    private volatile android.os.ParcelFileDescriptor pipe;
    private Thread reader;
    private Thread outputReader;
    private volatile boolean draining;
    private final android.os.Handler frameHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable repeatFrame=new Runnable(){public void run(){if(!stopped&&helper!=null){if(hasTexture&&screenOn)helper.forceFrame();frameHandler.postDelayed(this,500);}}};
    private int maxSize=1152,fps=30,bitrate=2000000;
    private final java.util.function.Consumer<ActivatedCapturer> failureListener;
    private final java.util.concurrent.atomic.AtomicBoolean failed=new java.util.concurrent.atomic.AtomicBoolean();
    ActivatedCapturer(Session s){this(s,null);}
    ActivatedCapturer(Session s,java.util.function.Consumer<ActivatedCapturer> failure){session=s;failureListener=failure;setProfile(s.context.getSharedPreferences("remote",0).getInt("quality",1));}
    private void fail(){if(stopped||!failed.compareAndSet(false,true))return;stopped=true;hasTexture=false;draining=false;frameHandler.removeCallbacks(repeatFrame);try{if(pipe!=null)pipe.close();}catch(Exception ignored){}frameHandler.post(()->{if(failureListener!=null)failureListener.accept(this);else observer.onCapturerStarted(false);});}
    void requestStop(){stopped=true;hasTexture=false;draining=false;frameHandler.removeCallbacks(repeatFrame);try{if(pipe!=null)pipe.close();}catch(Exception ignored){}}
    void setProfile(int q){maxSize=q==0?720:q==2?1600:960;fps=q==0?20:30;bitrate=q==0?900000:q==2?4000000:1600000;}
    static boolean available(){return ShizukuBridge.available();}
    public void initialize(SurfaceTextureHelper h,Context c,CapturerObserver o){helper=h;observer=o;}
    public void startCapture(int width,int height,int framerate){
        stopped=false;hasTexture=false;agent=ShizukuBridge.agent;helper.startListening(frame -> {if(!stopped&&screenOn){hasTexture=true;observer.onFrameCaptured(frame);}});
        reader=new Thread(this::decode,"ActivatedCaptureDecoder");reader.start();
    }
    private void decode(){
        MediaCodec codec=null;Surface surface=null;
        try{
            if(stopped)return;
            android.os.ParcelFileDescriptor[] fds=android.os.ParcelFileDescriptor.createPipe();pipe=fds[0];
            if(stopped){fds[0].close();fds[1].close();return;}
            try{agent.startOwned(fds[1],maxSize,fps,bitrate,owner);}finally{fds[1].close();}
            DataInputStream in=new DataInputStream(new android.os.ParcelFileDescriptor.AutoCloseInputStream(fds[0]));
            int codecId=in.readInt(),width=in.readInt(),height=in.readInt();
            if(codecId!=0x68323634 || width<=0||height<=0||width>4096||height>4096)throw new IOException("invalid H264 metadata");
            helper.setTextureSize(width,height);surface=new Surface(helper.getSurfaceTexture());
            codec=MediaCodec.createDecoderByType("video/avc");
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",width,height);format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4000000);
            if(android.os.Build.VERSION.SDK_INT>=30&&codec.getCodecInfo().getCapabilitiesForType("video/avc").isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))format.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
            codec.configure(format,surface,null,0);codec.start();observer.onCapturerStarted(true);
            MediaCodec decoder=codec;draining=true;
            outputReader=new Thread(()->{
                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                try{while(draining&&!stopped){
                    int index=decoder.dequeueOutputBuffer(info,10000);
                    if(index>=0){
                        int next;
                        while((next=decoder.dequeueOutputBuffer(info,0))>=0){decoder.releaseOutputBuffer(index,false);index=next;}
                        if(next==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat f=decoder.getOutputFormat();helper.setTextureSize(f.getInteger(MediaFormat.KEY_WIDTH),f.getInteger(MediaFormat.KEY_HEIGHT));}
                        decoder.releaseOutputBuffer(index,true);
                    }
                    else if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat f=decoder.getOutputFormat();int w=f.getInteger(MediaFormat.KEY_WIDTH),h=f.getInteger(MediaFormat.KEY_HEIGHT);helper.setTextureSize(w,h);}
                }}catch(Exception e){if(!stopped){android.util.Log.w("RemoteAssist","decoder output failed: "+e.getClass().getSimpleName());fail();}}
            },"CaptureDecoderOutput");outputReader.start();frameHandler.post(repeatFrame);
            android.util.Log.i("RemoteAssist","activated capture="+width+"x"+height);
            while(!stopped){
                long meta=in.readLong();int size=in.readInt();if(size<=0||size>4000000)throw new IOException("invalid frame length");
                byte[] data=new byte[size];in.readFully(data);
                int input=-1;
                while(!stopped && (input=codec.dequeueInputBuffer(10000))<0){}
                if(stopped)break;
                ByteBuffer buffer=codec.getInputBuffer(input);if(buffer==null||buffer.capacity()<size)throw new IOException("decoder input capacity");
                buffer.put(data);
                int flags=(meta&Long.MIN_VALUE)!=0?MediaCodec.BUFFER_FLAG_CODEC_CONFIG:0;
                long pts=meta&0x3fffffffffffffffL;
                codec.queueInputBuffer(input,0,size,pts,flags);Arrays.fill(data,(byte)0);
            }
        }catch(Exception e){if(!stopped){android.util.Log.w("RemoteAssist","capture decoder ended: "+e.getClass().getSimpleName());fail();}}
        finally{
            draining=false;frameHandler.removeCallbacks(repeatFrame);if(outputReader!=null)try{outputReader.join();}catch(InterruptedException e){Thread.currentThread().interrupt();}
            try{if(pipe!=null)pipe.close();}catch(Exception ignored){}pipe=null;stopOwned();
            if(codec!=null){try{codec.stop();codec.release();}catch(Exception ignored){}}
            if(surface!=null)surface.release();observer.onCapturerStopped();
        }
    }
    private void drain(MediaCodec codec){
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();int result;
        while((result=codec.dequeueOutputBuffer(info,0))>=0){codec.releaseOutputBuffer(result,true);}
    }
    private void stopOwned(){try{if(agent!=null)agent.stopOwned(owner);}catch(Exception ignored){}}
    void screenState(boolean on){screenOn=on;if(!on)hasTexture=false;}
    boolean hasTexture(){return hasTexture;}
    public void stopCapture() throws InterruptedException{requestStop();stopOwned();if(reader!=null&&reader!=Thread.currentThread())reader.join();if(helper!=null)helper.stopListening();}
    public void changeCaptureFormat(int w,int h,int f){}
    public void dispose(){}
    public boolean isScreencast(){return true;}
}
