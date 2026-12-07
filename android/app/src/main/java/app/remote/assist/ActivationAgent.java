package app.remote.assist;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import java.io.*;

/** Owner-activated shell helper. Local Unix socket only, exact installed-app UID.
 * No remote shell, no TCP listener, no command strings supplied by remote clients.
 */
public final class ActivationAgent {
    public static final String SOCKET="remote_assist_activation_v1";
    public static void main(String[] args) throws Exception {
        if(Process.myUid()!=2000 || args.length!=1)throw new SecurityException("shell activation required");
        final int allowedUid=Integer.parseInt(args[0]);
        if(allowedUid<10000)throw new SecurityException("application UID required");
        LocalServerSocket server=new LocalServerSocket(SOCKET);
        System.out.println("RemoteAssist activation ready");
        while(true){
            LocalSocket client=server.accept();
            if(client.getPeerCredentials().getUid()!=allowedUid){client.close();continue;}
            // Serial ownership: one screen capture at a time, and no arbitrary execution.
            try{serve(client);}catch(Exception e){System.out.println("capture ended: "+e.getClass().getSimpleName());}
            finally{client.close();}
        }
    }
    private static void copy(InputStream in,OutputStream out)throws IOException{byte[] b=new byte[65536];int n;while((n=in.read(b))>=0)out.write(b,0,n);}
    private static void serve(LocalSocket client)throws Exception{
        DataInputStream request=new DataInputStream(client.getInputStream());
        int op=request.readInt();
        if(op==0){new DataOutputStream(client.getOutputStream()).writeInt(0x52415331);return;}
        if(op!=1)throw new SecurityException("unsupported operation");
        int size=request.readInt(),fps=request.readInt(),bitrate=request.readInt();
        if(size<480||size>1920||fps<1||fps>60||bitrate<200000||bitrate>8000000)throw new IllegalArgumentException("capture limits");
        String scid=String.format("%08x",new java.security.SecureRandom().nextInt()&0x7fffffff);
        ProcessBuilder builder=new ProcessBuilder("/system/bin/app_process","/","com.genymobile.scrcpy.Server","3.3.4",
                "scid="+scid,"tunnel_forward=true","audio=false","control=false","cleanup=false",
                "send_device_meta=false","send_dummy_byte=false","send_frame_meta=true","send_codec_meta=true",
                "max_size="+size,"max_fps="+fps,"video_bit_rate="+bitrate);
        builder.environment().put("CLASSPATH","/data/local/tmp/remote-assist-scrcpy.jar");
        java.lang.Process capture=builder.start();
        Thread errorDrain=new Thread(()->{try{copy(capture.getErrorStream(),System.out);}catch(IOException ignored){}},"capture-errors");errorDrain.setDaemon(true);errorDrain.start();
        Thread outDrain=new Thread(()->{try{copy(capture.getInputStream(),System.out);}catch(IOException ignored){}},"capture-log");outDrain.setDaemon(true);outDrain.start();
        LocalSocket video=null;
        try{
            long until=System.currentTimeMillis()+10000;
            while(System.currentTimeMillis()<until){
                LocalSocket attempt=new LocalSocket();
                try{attempt.connect(new LocalSocketAddress("scrcpy_"+scid,LocalSocketAddress.Namespace.ABSTRACT));video=attempt;break;}
                catch(IOException e){attempt.close();Thread.sleep(100);}
            }
            if(video==null)throw new IOException("capture startup failed");
            copy(video.getInputStream(),client.getOutputStream());
        }finally{if(video!=null)video.close();capture.destroy();}
    }
}
