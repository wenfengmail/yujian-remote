package app.remote.assist;

import android.content.Intent;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.*;
import org.webrtc.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class RtcEngine {
    final Session session;
    final EglBase egl = EglBase.create();
    final PeerConnectionFactory factory;
    final PeerConnection pc;
    DataChannel channel;
    VideoSource source;
    VideoTrack localTrack, remoteTrack;
    VideoCapturer capturer;
    SurfaceTextureHelper helper;
    private volatile boolean closed, connected;
    private boolean offered, remoteDescription, negotiating;
    private long lastRestart;
    private boolean settingRemote;
    private String lastRemoteSdp="";
    private int recoveryAttempt;
    private boolean recoveryScheduled;
    private void scheduleRecovery(){
        if(recoveryScheduled||closed)return;recoveryScheduled=true;
        handler.postDelayed(()->{recoveryScheduled=false;if(!closed&&!connected)requestRecovery();},4000);
    }
    private RtpSender videoSender;
    private int quality = 1;
    private volatile String pathLabel = "路径待统计";
    private double rttMs = -1;
    private long lastStatsAt, lastBytes;
    private long frameCount, lastFrames;
    private final Map<String,Long> byteCounters = new HashMap<>();
    private String lastDimensions="";
    private double lastLoss=-1;
    private volatile String geometry = "";
    private final List<IceCandidate> candidates = new ArrayList<>();
    private long sequence;
    private volatile long inputEpoch;
    private volatile boolean inputPaused;
    private long lastLease;
    private String lease = "";
    private long leaseIssued;
    private final Map<String,Long> validLeases = new HashMap<>();
    private final Map<Long, Long> inputSent = new HashMap<>();
    private double ackMs = -1;
    private boolean remoteLocked,remoteLockKnown,remoteSecure=true,remoteSecureKnown,noPasswordAttempted;
    boolean uiSecureLock(){return !remoteSecureKnown||remoteSecure;}
    boolean uiLocked(){return remoteLocked;}
    boolean uiLockKnown(){return remoteLockKnown;}
    boolean uiFrameReady(){return !closed&&connected&&session.canOperate()&&receivedFrames>0&&(!waitingRecoveryFrame||receivedFrames>recoveryFrameBaseline)&&(!awaitingUnlockFrame||receivedFrames>unlockFrameBaseline);}
    boolean uiUnlockPending(){return unlocking;}
    void uiQueryUnlock(){queryUnlock();}
    String uiPath(){return pathLabel;}
    private boolean unlocking;
    private boolean hostPinBusy;
    private long unlockSequence;
    private long lastUnlockRequest;
    private long prepareUntil;
    private long prepareSerial;
    private java.util.function.Consumer<Boolean> prepareCallback;
    private final Map<Long,Integer> unlockResults=new LinkedHashMap<>();
    private CapturerObserver captureObserver;
    private volatile long receivedFrames;
    private long lastRefresh, connectedAt, unlockFrameBaseline, recoveryFrameBaseline;
    private boolean waitingRecoveryFrame;
    private int refreshAttempts;
    private boolean awaitingUnlockFrame;
    private final VideoSink frameMonitor=frame -> {receivedFrames++;};
    private volatile boolean cancelUnlock;
    private final java.util.concurrent.ExecutorService secureInputWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    volatile int remoteWidth, remoteHeight;
    private volatile int captureWidth, captureHeight;
    private VideoSink renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static double number(Object v) { return v instanceof Number ? ((Number)v).doubleValue() : 0; }
    private final Runnable stats = new Runnable() {
        public void run() {
            if (closed) return;
            pc.getStats(report -> handler.post(() -> {
                if(closed||session.rtc!=RtcEngine.this)return;
                long bytes = 0; double fps = -1, lost = -1; String dimensions = "";
                String selected = "";
                for (RTCStats s : report.getStatsMap().values()) if (s.getType().equals("transport")) selected = String.valueOf(s.getMembers().getOrDefault("selectedCandidatePairId", ""));
                for (RTCStats s : report.getStatsMap().values()) {
                    Map<String,Object> m = s.getMembers();
                    if (s.getType().equals("candidate-pair") && (s.getId().equals(selected) || Boolean.TRUE.equals(m.get("nominated"))) && "succeeded".equals(m.get("state"))) {
                        RTCStats local = report.getStatsMap().get(m.get("localCandidateId"));
                        RTCStats remote = report.getStatsMap().get(m.get("remoteCandidateId"));
                        boolean relay = local != null && "relay".equals(local.getMembers().get("candidateType")) || remote != null && "relay".equals(remote.getMembers().get("candidateType"));
                        pathLabel = relay ? "Cloudflare 中继" : "点对点直连";
                        if (m.get("currentRoundTripTime") instanceof Number) rttMs=number(m.get("currentRoundTripTime"))*1000;
                        // RTP counters are stable across occasional missing candidate-pair stats.
                    }
                    if (s.getType().equals(session.host?"outbound-rtp":"inbound-rtp") && "video".equals(m.get("kind"))) {
                        long count=(long)number(m.get(session.host?"bytesSent":"bytesReceived"));
                        byteCounters.put(s.getId(),Math.max(count,byteCounters.getOrDefault(s.getId(),0L)));
                        frameCount=Math.max(frameCount,(long)number(m.get(session.host?"framesEncoded":"framesDecoded")));
                        if (m.get("framesPerSecond") instanceof Number) fps=number(m.get("framesPerSecond"));
                        if(number(m.get("frameWidth"))>0 && number(m.get("frameHeight"))>0)lastDimensions=(int)number(m.get("frameWidth"))+"×"+(int)number(m.get("frameHeight"));
                        if (m.get("packetsLost") instanceof Number) { double l=number(m.get("packetsLost")), p=number(m.get("packetsReceived")); lastLoss=100*Math.max(0,l)/Math.max(1,p+Math.max(0,l)); }
                    }
                    if(session.host && s.getType().equals("remote-inbound-rtp") && "video".equals(m.get("kind")) && m.get("fractionLost") instanceof Number)lost=number(m.get("fractionLost"))*100;
                }
                for(long value:byteCounters.values())bytes+=value;
                long now=android.os.SystemClock.elapsedRealtime(); double rate=lastStatsAt==0?0:Math.max(0,bytes-lastBytes)*8.0/Math.max(1,now-lastStatsAt);
                if(fps<0 && lastStatsAt!=0)fps=Math.max(0,frameCount-lastFrames)*1000.0/Math.max(1,now-lastStatsAt);
                dimensions=lastDimensions;lost=lost<0?lastLoss:lost;
                lastStatsAt=now;lastBytes=bytes;lastFrames=frameCount;
                String line=readiness()+"\n"+pathLabel+" · RTT "+(rttMs<0?"待统计":(int)rttMs+" ms")+" · "+(session.allowControl?"可操作":"仅查看")+"\n"+
                    qualityName(quality)+" · "+dimensions+" · "+(fps<0?"帧率待统计":(int)fps+" fps")+" · "+(int)rate+" kbps · 丢包 "+(lost<0?"待统计":String.format(Locale.US,"%.1f%%",lost))+"\n"+
                    String.format(Locale.US,"本次媒体链路约 %.1f MB",bytes/1000000.0)+(ackMs<0?"":" · 操作回执 "+(int)ackMs+" ms（非画面响应）");
                session.diagnostics(line);
                if(!session.host&&connected&&connectedAt>0&&now-connectedAt>6000&&receivedFrames==0)mediaRefresh();
            }));
            handler.postDelayed(this, 3000);
        }
    };
    private long screenStateSeq;
    private Boolean previousScreenOn;
    void publishScreenState(){
        if(closed||!session.host||!session.running||!session.authorized)return;
        boolean on=session.context.getSystemService(android.os.PowerManager.class).isInteractive();
        JSONObject state=Session.object("type","screen-state","on",on,"stateSeq",++screenStateSeq,"revision",session.revision);
        sendData(state);session.send(state);
        if(capturer instanceof ActivatedCapturer)((ActivatedCapturer)capturer).screenState(on);
        boolean resumed=Boolean.FALSE.equals(previousScreenOn)&&on;previousScreenOn=on;
        if(resumed){refreshAttempts=0;handler.postDelayed(()->{if(!closed&&session.canOperate()&&session.context.getSystemService(android.os.PowerManager.class).isInteractive()&&capturer instanceof ActivatedCapturer&&!((ActivatedCapturer)capturer).hasTexture())refreshCapture();},700);}
    }
    private final Runnable leases = new Runnable() {
        public void run() {
            if(closed)return;
            if(session.host)publishScreenState();
            if(session.host && connected && session.canOperate() && !inputPaused){
                // Host monotonic lease prevents delayed buffered inputs after a network stall.
                lease=UUID.randomUUID().toString();leaseIssued=android.os.SystemClock.elapsedRealtime();
                validLeases.entrySet().removeIf(e -> leaseIssued-e.getValue()>2500);
                validLeases.put(lease,leaseIssued);
                sendData(Session.object("type","lease","lease",lease,"geometry",geometry,"revision",session.revision));
                try{if(ShizukuBridge.agent!=null){
                    boolean locked=ShizukuBridge.agent.isLocked(),secure=ShizukuBridge.agent.isSecureLock();
                    sendData(Session.object("type","lock-state","locked",locked,"secure",secure));
                    if(!noPasswordAttempted){noPasswordAttempted=true;if(locked&&!secure&&session.context.getSystemService(android.os.PowerManager.class).isInteractive()&&session.trustedSession&&TrustedDevices.isEnabled()&&session.allowControl)dismissNoPassword();}
                }}catch(Exception ignored){}
            }
            handler.postDelayed(this,1000);
        }
    };
    RtcEngine(Session s, JSONArray servers) {
        session = s;
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(s.context).createInitializationOptions());
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
            .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext())).createPeerConnectionFactory();
        List<PeerConnection.IceServer> ice = new ArrayList<>();
        if (servers != null) for (int i = 0; i < servers.length(); i++) {
            JSONObject o = servers.optJSONObject(i); if (o == null) continue;
            List<String> urls = new ArrayList<>(); JSONArray u = o.optJSONArray("urls");
            if (u != null) for (int j = 0; j < u.length(); j++) urls.add(u.optString(j)); else urls.add(o.optString("urls"));
            ice.add(PeerConnection.IceServer.builder(urls).setUsername(o.optString("username")).setPassword(o.optString("credential")).createIceServer());
        }
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(ice);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        boolean force = s.context.getSharedPreferences("remote", 0).getBoolean("relay", false);
        config.iceTransportsType = force ? PeerConnection.IceTransportsType.RELAY : PeerConnection.IceTransportsType.ALL;
        pc = factory.createPeerConnection(config, new PeerConnection.Observer() {
            public void onSignalingChange(PeerConnection.SignalingState state) {}
            public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                handler.post(() -> {
                    if(closed)return;
                    connected = state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED;
                    Log.i("RemoteAssist", "ICE=" + state);
                    if(connected){connectedAt=android.os.SystemClock.elapsedRealtime();long baseline=receivedFrames;recoveryFrameBaseline=baseline;waitingRecoveryFrame=true;
                        if(!session.host)handler.postDelayed(()->{if(!closed&&connected&&receivedFrames==baseline){session.status("重连后尚无新帧，正在刷新采集…");mediaRefresh();}},5000);
                        handler.removeCallbacks(stats);handler.post(stats);session.mediaConnected();if(unlocking)queryUnlock();}
                    if(state==PeerConnection.IceConnectionState.DISCONNECTED || state==PeerConnection.IceConnectionState.FAILED){
                        session.recover("视频网络中断，正在恢复原会话…");handler.postDelayed(() -> {if(!closed&&!connected)requestRecovery();},2000);
                    }
                });
            }
            public void onIceConnectionReceivingChange(boolean b) {}
            public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}
            public void onIceCandidate(IceCandidate c) { session.send(Session.object("type", "candidate", "sdpMid", c.sdpMid, "sdpMLineIndex", c.sdpMLineIndex, "candidate", c.sdp)); }
            public void onIceCandidatesRemoved(IceCandidate[] c) {}
            public void onAddStream(MediaStream m) {}
            public void onRemoveStream(MediaStream m) {}
            public void onDataChannel(DataChannel c) { attachChannel(c); }
            public void onRenegotiationNeeded() {}
            public void onAddTrack(RtpReceiver r, MediaStream[] streams) {
                if (r.track() instanceof VideoTrack) { remoteTrack = (VideoTrack)r.track();remoteTrack.addSink(frameMonitor); if (renderer != null) remoteTrack.addSink(renderer); }
            }
        });
        if (pc == null) throw new IllegalStateException("WebRTC init failed");
        quality = s.context.getSharedPreferences("remote",0).getInt("quality",1);
        handler.post(leases);
    }
    void mediaRefresh(){
        if(session.host){refreshCapture();return;}
        sendData(Session.object("type","capture-refresh","session",session.sessionId,"revision",session.revision));
    }
    private void refreshCapture(){
        if(closed||!session.host||!session.canOperate()||!(capturer instanceof ActivatedCapturer)||hostPinBusy)return;
        long now=android.os.SystemClock.elapsedRealtime();if(now-lastRefresh<4000||refreshAttempts>=2)return;
        lastRefresh=now;refreshAttempts++;Log.i("RemoteAssist","refresh local capture attempt="+refreshAttempts);
        try{capturer.stopCapture();}catch(InterruptedException e){Thread.currentThread().interrupt();return;}capturer.dispose();capturer=new ActivatedCapturer(session);
        capturer.initialize(helper,session.context,captureObserver);
        try{capturer.startCapture(captureWidth,captureHeight,30);}catch(Exception ignored){}
    }
    private String readiness(){
        if(session.host)return capturer instanceof ActivatedCapturer&&!((ActivatedCapturer)capturer).hasTexture()?"等待采集首帧":"采集运行";
        if(waitingRecoveryFrame){if(receivedFrames<=recoveryFrameBaseline)return "控制已连接 · 等待本次新帧";waitingRecoveryFrame=false;}
        if(awaitingUnlockFrame&&receivedFrames>unlockFrameBaseline){awaitingUnlockFrame=false;return "已解锁 · 已收到后续画面（不保证是桌面）";}
        return awaitingUnlockFrame?"已解锁 · 等待后续画面":receivedFrames==0?"控制已连接 · 等待视频首帧":"已收到视频 · "+(remoteLocked?"设备锁定":"设备未锁定");
    }
    static String qualityName(int q){return q==0?"省流":q==2?"高清":"均衡";}
    void setQuality(int q){
        if(q<0||q>2)return;quality=q;
        session.context.getSharedPreferences("remote",0).edit().putInt("quality",q).apply();
        if(session.host)applyQuality();else sendData(Session.object("type","quality","value",q));
    }
    private void applyQuality(){
        if(videoSender==null)return;
        RtpParameters p=videoSender.getParameters();int bitrate=quality==0?700000:quality==2?4000000:2000000;
        int fps=quality==0?15:30,shortSide=quality==0?480:quality==2?1080:720;
        int size=Math.max(1,Math.min(captureWidth,captureHeight));
        for(RtpParameters.Encoding e:p.encodings){e.maxBitrateBps=bitrate;e.maxFramerate=fps;e.scaleResolutionDownBy=Math.max(1.0,size/(double)shortSide);}
        boolean ok=videoSender.setParameters(p);Log.i("RemoteAssist","quality="+qualityName(quality)+" applied="+ok);
        sendData(Session.object("type","quality-applied","value",quality,"ok",ok));
    }
    void pauseInput(){cancelUnlock=true;if(session.host)try{if(ShizukuBridge.agent!=null)ShizukuBridge.agent.cancelSecureInput();}catch(Exception ignored){}inputPaused=true;inputEpoch++;lease="";lastLease=0;inputSent.clear();validLeases.clear();}
    void resumeInput(){inputPaused=false;}
    void requestRecovery(){
        if(closed||!session.signalOnline||!session.peerOnline)return;
        if(!session.host){long now=android.os.SystemClock.elapsedRealtime();if(now-lastRestart<4000)return;lastRestart=now;session.send(Session.object("type","restart"));return;}
        if(localTrack==null||!remoteDescription)return; // initial offer waits for controller-ready, never roll it back before first answer
        // A reloaded browser closes the old SCTP stream. Recreate DCEP instead
        // of treating an ICE restart as sufficient to restore input.
        if(channel==null||channel.state()==DataChannel.State.CLOSED){
            if(channel!=null){channel.unregisterObserver();channel.dispose();channel=null;}
            DataChannel.Init init=new DataChannel.Init();init.ordered=true;attachChannel(pc.createDataChannel("control",init));
        }
        long now=android.os.SystemClock.elapsedRealtime();
        if(pc.signalingState()==PeerConnection.SignalingState.HAVE_LOCAL_OFFER && now-lastRestart>20000){
            negotiating=false;
            pc.setLocalDescription(new SdpAdapter(){public void onSetSuccess(){handler.post(() -> {lastRestart=0;requestRecovery();});}},new SessionDescription(SessionDescription.Type.ROLLBACK,""));
            return;
        }
        if(negotiating || now-lastRestart<3000 || pc.signalingState()!=PeerConnection.SignalingState.STABLE){scheduleRecovery();return;}
        lastRestart=now;int attempt=++recoveryAttempt;session.recover("信令已恢复，正在重建视频路径…");negotiating=true;offered=true;
        pc.restartIce();MediaConstraints constraints=new MediaConstraints();constraints.mandatory.add(new MediaConstraints.KeyValuePair("IceRestart","true"));
        pc.createOffer(new SdpAdapter(){public void onCreateSuccess(SessionDescription d){setLocal(d);}},constraints);
        handler.postDelayed(()->{if(!closed&&attempt==recoveryAttempt&&!connected&&session.signalOnline&&session.peerOnline)scheduleRecovery();},21000);
    }
    void controllerReady() {
        if(closed)return;session.send(Session.object("type", "ready"));session.flushSignals();
        if(!remoteDescription)handler.postDelayed(this::controllerReady,2000);
    }
    void startCapture(Intent data) {
        source = factory.createVideoSource(true);
        helper = SurfaceTextureHelper.create("RemoteCapture", egl.getEglBaseContext());
        capturer = data==null ? new ActivatedCapturer(session) : new ScreenCapturerAndroid(data, new MediaProjection.Callback() {
            public void onStop() { if (!closed) session.stop("系统已停止屏幕共享", true); }
            @Override public void onCapturedContentResize(int width, int height) {
                handler.post(() -> resizeCapture(width,height));
            }
        });
        CapturerObserver delegate = source.getCapturerObserver();
        captureObserver=new CapturerObserver() {
            public void onCapturerStarted(boolean ok) { delegate.onCapturerStarted(ok); }
            public void onCapturerStopped() { delegate.onCapturerStopped(); }
            public void onFrameCaptured(VideoFrame frame) {
                int w = frame.getRotatedWidth(), h = frame.getRotatedHeight();
                if (w != captureWidth || h != captureHeight || geometry.isEmpty()) {
                    captureWidth = w; captureHeight = h; geometry = UUID.randomUUID().toString();
                    handler.post(() -> {sendGeometry();applyQuality();});
                }
                delegate.onFrameCaptured(frame);
            }
        };
        capturer.initialize(helper,session.context,captureObserver);
        android.graphics.Point size = new android.graphics.Point();
        ((android.view.WindowManager)session.context.getSystemService(android.content.Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(size);
        try { capturer.startCapture(size.x, size.y, 30); } catch (Exception e) { session.stop("屏幕采集启动失败：" + e.getMessage(), true); return; }
        localTrack = factory.createVideoTrack("screen", source);
        videoSender = pc.addTrack(localTrack, Collections.singletonList("remote-screen"));
        captureWidth=size.x;captureHeight=size.y;applyQuality();
        DataChannel.Init init = new DataChannel.Init(); init.ordered = true;
        attachChannel(pc.createDataChannel("control", init));
        session.flushSignals();
        handler.postDelayed(() -> { if (!closed) session.status("等待另一端就绪…"); }, 1000);
    }
    void resizeCapture(int width, int height) {
        if (!closed && capturer != null && width > 0 && height > 0 && (captureWidth!=width || captureHeight!=height)) {
            geometry = ""; pauseInput(); capturer.changeCaptureFormat(width, height, 30); resumeInput();
            Log.i("RemoteAssist", "capture resized="+width+"x"+height);
        }
    }
    void detachRenderer(VideoSink sink){if(renderer==sink)render(null);}
    void render(VideoSink sink) { if (renderer == sink) return; if (remoteTrack != null && renderer != null) remoteTrack.removeSink(renderer); renderer = sink; if (remoteTrack != null && renderer != null) remoteTrack.addSink(renderer); }
    private void sendGeometry() {
        sendData(Session.object("type", "geometry", "width", captureWidth, "height", captureHeight, "geometry", geometry));
    }
    private void attachChannel(DataChannel c) {
        channel = c; c.registerObserver(new DataChannel.Observer() {
            public void onBufferedAmountChange(long n) {}
            public void onStateChange() { handler.post(() -> {if(c.state()==DataChannel.State.OPEN){if(session.host)sendGeometry();else setQuality(quality);}}); }
            public void onMessage(DataChannel.Buffer b) {
                if(b.binary || b.data.remaining()>8192)return;
                byte[] bytes = new byte[b.data.remaining()]; b.data.get(bytes);
                handler.post(() -> {
                try {
                    JSONObject m = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    if (!session.host && m.optString("type").equals("geometry")) {
                        remoteWidth = m.optInt("width"); remoteHeight = m.optInt("height"); geometry = m.optString("geometry");
                        Log.i("RemoteAssist", "geometry=" + remoteWidth + "x" + remoteHeight);
                    } else if(!session.host && m.optString("type").equals("lock-state")){
                        remoteLocked=m.optBoolean("locked");remoteLockKnown=true;remoteSecureKnown=m.has("secure");remoteSecure=m.optBoolean("secure",true);
                    } else if(!session.host && m.optString("type").equals("prepare-result")){
                        if(m.optLong("seq",-1)!=prepareSerial)return;prepareUntil=m.optBoolean("ready")?android.os.SystemClock.elapsedRealtime()+25000:0;
                        if(prepareCallback!=null){java.util.function.Consumer<Boolean> cb=prepareCallback;prepareCallback=null;cb.accept(prepareUntil>0);}
                    } else if(session.host && m.optString("type").equals("prepare-unlock")){
                        if(!secureAllowed(m)||hostPinBusy)return;long seq=m.optLong("seq");
                        secureInputWorker.execute(()->{boolean ready=false;try{if(!closed&&session.canOperate()&&ShizukuBridge.agent!=null)ready=ShizukuBridge.agent.prepareUnlock();}catch(Exception ignored){}boolean ok=ready;handler.post(()->sendData(Session.object("type","prepare-result","ready",ok,"seq",seq)));});
                    } else if(session.host && m.optString("type").equals("unlock-query")){
                        if(!secureAllowed(m))return;long seq=m.optLong("seq");Integer result=unlockResults.get(seq);
                        sendData(Session.object("type","unlock-result","result",result==null?-2:result,"seq",seq));
                    } else if(session.host && m.optString("type").equals("capture-refresh")){
                        if(session.canOperate()&&session.sessionId.equals(m.optString("session"))&&m.optInt("revision",-1)==session.revision)refreshCapture();
                    } else if(!session.host && m.optString("type").equals("unlock-result")){
                        if(!unlocking||m.optLong("seq",-1)!=unlockSequence)return;
                        int result=m.optInt("result",2);if(result==-1){session.status("设备正在验证，不重发密码");return;}
                        unlocking=false;if(result==0){awaitingUnlockFrame=true;unlockFrameBaseline=receivedFrames;handler.postDelayed(()->{if(!closed&&awaitingUnlockFrame&&receivedFrames==unlockFrameBaseline)mediaRefresh();},4000);}
                        session.status(result==0?"设备已解锁，等待后续画面…":result==1?"设备仍锁定，请检查密码；不会自动重试":result==3?"操作过于频繁，请稍后重试":result==-2?"设备未记录本次执行结果，请核对状态；未重发密码":"安全输入失败或连接中断；不会自动重试");
                    } else if(session.host && m.optString("type").equals("secure-pin")) {
                        receivePin(m,bytes);
                    } else if(!session.host && m.optString("type").equals("lease")) {
                        if(m.optInt("revision",-1)==session.revision && geometry.equals(m.optString("geometry"))){lease=m.optString("lease");lastLease=android.os.SystemClock.elapsedRealtime();}
                    } else if(session.host && m.optString("type").equals("quality") && session.canOperate()) {
                        setQuality(m.optInt("value",1));
                    } else if(!session.host && m.optString("type").equals("quality-applied")) {
                        quality=m.optInt("value",quality);Log.i("RemoteAssist","remote quality="+qualityName(quality)+" ok="+m.optBoolean("ok"));
                    } else if(!session.host && m.optString("type").equals("result")) {
                        Long start=inputSent.remove(m.optLong("seq"));if(start!=null)ackMs=android.os.SystemClock.elapsedRealtime()-start;
                        Log.i("RemoteAssist","operation ack="+m.optBoolean("ok"));
                    } else if (session.host && m.optString("type").equals("input")) {
                        if (closed || !connected || inputPaused || !session.canOperate() || !session.allowControl || !geometry.equals(m.optString("geometry")) || m.optInt("revision",-1)!=session.revision) return;
                        Long issued=validLeases.get(m.optString("lease"));
                        if(issued==null || android.os.SystemClock.elapsedRealtime()-issued>2500)return;
                        long seq = m.optLong("seq"); if (seq <= sequence) return; sequence = seq;
                        long epoch=inputEpoch;
                        handler.post(() -> {
                            if (epoch!=inputEpoch || closed || !connected || inputPaused || !session.canOperate() || !session.allowControl) return;
                            if(hostPinBusy)return;
                            if(m.optString("action").equals("dismiss-no-password")){dismissNoPassword();return;}
                            if(m.optString("action").equals("wake")){
                                boolean ok=false;try{if(ShizukuBridge.agent!=null)ok=ShizukuBridge.agent.wake();}catch(Exception ignored){}
                                Log.i("RemoteAssist","input result=wake:"+ok);sendData(Session.object("type","result","seq",seq,"ok",ok));return;
                            }
                            if(ShizukuBridge.agent!=null){
                                String action=m.optString("action");
                                if(action.equals("home")||action.equals("back")||action.equals("recents")){
                                    try{boolean ok=ShizukuBridge.agent.navigate(action.equals("home")?3:action.equals("back")?4:187);Log.i("RemoteAssist","input result="+action+":"+ok);sendData(Session.object("type","result","seq",seq,"ok",ok));}catch(Exception ignored){}return;
                                }
                                if(action.equals("tap")||action.equals("swipe")||action.equals("long")){
                                    android.graphics.Point size=new android.graphics.Point();((android.view.WindowManager)session.context.getSystemService(android.content.Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(size);
                                    double x=m.optDouble("x",-1),y=m.optDouble("y",-1),ex=m.optDouble("endX",-1),ey=m.optDouble("endY",-1);if(x<0||x>1||y<0||y>1||ex<0||ex>1||ey<0||ey>1)return;
                                    int sx=(int)(x*(size.x-1)),sy=(int)(y*(size.y-1)),tx=action.equals("long")?sx:(int)(ex*(size.x-1)),ty=action.equals("long")?sy:(int)(ey*(size.y-1));
                                    int duration=action.equals("tap")?0:(int)Math.max(action.equals("long")?600:100,Math.min(1500,m.optLong("duration",300)));
                                    secureInputWorker.execute(()->{boolean ok=false;try{if(epoch==inputEpoch&&!closed&&android.os.SystemClock.elapsedRealtime()-issued<=2500&&session.canOperate())ok=ShizukuBridge.agent.gesture(sx,sy,tx,ty,duration);}catch(Exception ignored){}boolean success=ok;handler.post(()->{Log.i("RemoteAssist","input result="+action+":"+success);sendData(Session.object("type","result","seq",seq,"ok",success));});});return;
                                }
                            }
                            ControlAccessibilityService svc = ControlAccessibilityService.current;
                            if (svc == null) { sendData(Session.object("type", "result", "seq", seq, "ok", false)); return; }
                            svc.execute(m, captureWidth, captureHeight, ok -> {
                                Log.i("RemoteAssist", "input result="+m.optString("action")+":"+ok);
                                sendData(Session.object("type", "result", "seq", seq, "ok", ok));
                            });
                        });
                    }
                } catch (Exception e) { Log.w("RemoteAssist", "Invalid data channel message"); }
                finally{Arrays.fill(bytes,(byte)0);}
                });
            }
        });
    }
    private void dismissNoPassword(){
        if(closed||hostPinBusy||!session.host||!session.trustedSession||!TrustedDevices.isEnabled()||!session.allowControl||!session.canOperate())return;
        long epoch=inputEpoch;hostPinBusy=true;
        secureInputWorker.execute(()->{
            boolean ok=false;
            try{if(!closed&&epoch==inputEpoch&&session.canOperate()&&ShizukuBridge.agent!=null)ok=ShizukuBridge.agent.dismissNoPasswordLock();}catch(Exception ignored){}
            boolean result=ok;handler.post(()->{hostPinBusy=false;if(!closed&&epoch==inputEpoch){Log.i("RemoteAssist","no-password dismissal="+result);if(result)refreshCapture();}});
        });
    }
    private boolean secureAllowed(JSONObject m){
        if(closed||!connected||inputPaused||!session.canOperate()||!session.allowControl||!session.trustedSession||!TrustedDevices.isEnabled())return false;
        if(!session.sessionId.equals(m.optString("session"))||m.optInt("revision",-1)!=session.revision)return false;
        Long issued=validLeases.get(m.optString("lease"));return issued!=null&&android.os.SystemClock.elapsedRealtime()-issued<=2500;
    }
    void prepareUnlock(java.util.function.Consumer<Boolean> callback){
        if(closed||!session.canOperate()||!remoteLocked||unlocking){callback.accept(false);return;}
        prepareCallback=callback;prepareSerial=++sequence;long serial=prepareSerial;
        if(!sendData(Session.object("type","prepare-unlock","session",session.sessionId,"revision",session.revision,"lease",lease,"seq",serial))){prepareCallback=null;callback.accept(false);return;}
        handler.postDelayed(()->{if(prepareCallback!=null&&serial==prepareSerial){java.util.function.Consumer<Boolean> cb=prepareCallback;prepareCallback=null;cb.accept(false);}},5000);
    }
    private void queryUnlock(){if(!closed&&unlocking)sendData(Session.object("type","unlock-query","seq",unlockSequence,"session",session.sessionId,"revision",session.revision,"lease",lease));}
    private void receivePin(JSONObject m,byte[] packet){
        byte[] digits=null;
        try{
            if(closed||!connected||inputPaused||!session.canOperate()||!session.allowControl||!session.trustedSession||!TrustedDevices.isEnabled())return;
            if(!session.sessionId.equals(m.optString("session"))||m.optInt("revision",-1)!=session.revision)return;
            Long issued=validLeases.get(m.optString("lease"));if(issued==null||android.os.SystemClock.elapsedRealtime()-issued>2500)return;
            long seq=m.optLong("seq");if(unlockResults.containsKey(seq)){sendData(Session.object("type","unlock-result","result",unlockResults.get(seq),"seq",seq));return;}if(seq<=sequence)return;sequence=seq;
            if(hostPinBusy){unlockResults.put(seq,3);sendData(Session.object("type","unlock-result","result",3,"seq",seq));return;}
            JSONArray pin=m.optJSONArray("digits");if(pin==null||pin.length()<4||pin.length()>16)return;
            digits=new byte[pin.length()];for(int i=0;i<pin.length();i++){int d=pin.optInt(i,-1);if(d<0||d>9)return;digits[i]=(byte)d;}
            if(unlockResults.size()>=32){sendData(Session.object("type","unlock-result","result",3,"seq",seq));return;}
            byte[] secret=digits;digits=null;long epoch=inputEpoch;cancelUnlock=false;hostPinBusy=true;unlockResults.put(seq,-1);
            secureInputWorker.execute(()->{
                int result=2;
                try{if(!closed&&!cancelUnlock&&epoch==inputEpoch&&android.os.SystemClock.elapsedRealtime()-issued<=2500&&session.canOperate()&&ShizukuBridge.agent!=null)result=ShizukuBridge.agent.submitPin(secret);}
                catch(Exception ignored){}finally{Arrays.fill(secret,(byte)0);}
                int value=result;handler.post(()->{hostPinBusy=false;unlockResults.put(seq,value);if(!closed&&epoch==inputEpoch){Log.i("RemoteAssist","secure unlock result="+value);sendData(Session.object("type","unlock-result","result",value,"seq",seq));}});
            });
        }finally{m.remove("digits");Arrays.fill(packet,(byte)0);if(digits!=null)Arrays.fill(digits,(byte)0);}
    }
    boolean submitPin(char[] pin){
        try{
            if(closed||!connected||inputPaused||!session.canOperate()||session.host||!session.allowControl||!session.trustedSession||!remoteLocked||unlocking||lease.isEmpty()||android.os.SystemClock.elapsedRealtime()-lastLease>2000)return false;
            if(android.os.SystemClock.elapsedRealtime()>prepareUntil){prepareUnlock(ok->session.status(ok?"解锁准备已更新，请重新输入密码":"解锁准备失败，密码未发送"));return false;}
            if(pin.length<4||pin.length>16)return false;
            JSONArray digits=new JSONArray();for(char c:pin){if(c<'0'||c>'9')return false;digits.put(c-'0');}
            unlockSequence=++sequence;JSONObject message=Session.object("type","secure-pin","digits",digits,"seq",unlockSequence,"session",session.sessionId,"revision",session.revision,"lease",lease);
            boolean sent=sendData(message);message.remove("digits");
            if(sent){prepareUntil=0;unlocking=true;lastUnlockRequest=android.os.SystemClock.elapsedRealtime();long attempt=lastUnlockRequest;
                for(int delay:new int[]{4000,7000,11000})handler.postDelayed(()->{if(unlocking&&lastUnlockRequest==attempt)queryUnlock();},delay);
                handler.postDelayed(()->{if(unlocking&&lastUnlockRequest==attempt){unlocking=false;session.status("解锁结果仍未知，请核对状态；没有重发密码");}},15000);
            }
            return sent;
        }finally{Arrays.fill(pin,'\0');}
    }
    void input(String action, float x, float y, float endX, float endY, long duration) {
        if (closed || !connected || inputPaused || !session.canOperate() || session.host || !session.allowControl || geometry.isEmpty() || lease.isEmpty() || android.os.SystemClock.elapsedRealtime()-lastLease>2000) return;
        long seq=++sequence;
        boolean sent=sendData(Session.object("type", "input", "action", action, "x", x, "y", y, "endX", endX, "endY", endY, "duration", duration, "geometry", geometry, "seq", seq, "lease",lease,"revision",session.revision));
        if(sent){if(inputSent.size()>64)inputSent.clear();inputSent.put(seq,android.os.SystemClock.elapsedRealtime());}
    }
    private boolean sendData(JSONObject m) {
        DataChannel c = channel; if (closed || c == null || c.state() != DataChannel.State.OPEN || c.bufferedAmount() > 16384) return false;
        byte[] packet=m.toString().getBytes(StandardCharsets.UTF_8);
        try{return c.send(new DataChannel.Buffer(ByteBuffer.wrap(packet), false));}finally{Arrays.fill(packet,(byte)0);}
    }
    void signal(JSONObject m) {
        if (closed) return;
        String t = m.optString("type");
        if(t.equals("restart")){requestRecovery();return;}
        if (!closed && !session.host && (t.equals("offer")) && pc.signalingState()==PeerConnection.SignalingState.HAVE_REMOTE_OFFER)return;
        if (t.equals("ready") && session.host && !offered) {
            offered = true; negotiating=true;
            pc.createOffer(new SdpAdapter() { public void onCreateSuccess(SessionDescription d) { setLocal(d); } }, new MediaConstraints());
        } else if (t.equals("offer") || t.equals("answer")) {
            String sdp=m.optString("sdp");if(settingRemote||sdp.equals(lastRemoteSdp))return;
            if(t.equals("answer")&&pc.signalingState()!=PeerConnection.SignalingState.HAVE_LOCAL_OFFER)return;
            if(t.equals("offer")&&pc.signalingState()!=PeerConnection.SignalingState.STABLE)return;
            settingRemote=true;lastRemoteSdp=sdp;
            SessionDescription d = new SessionDescription(t.equals("offer") ? SessionDescription.Type.OFFER : SessionDescription.Type.ANSWER, sdp);
            pc.setRemoteDescription(new SdpAdapter() {
                public void onSetSuccess() {
                    handler.post(()->{if(closed)return;settingRemote=false;remoteDescription=true;for(IceCandidate c:candidates)pc.addIceCandidate(c);candidates.clear();
                        if(t.equals("offer"))pc.createAnswer(new SdpAdapter(){public void onCreateSuccess(SessionDescription answer){setLocal(answer);}},new MediaConstraints());
                        else {negotiating=false;recoveryAttempt++;if(connected)session.mediaConnected();}
                    });
                }
                public void onSetFailure(String error){handler.post(()->{settingRemote=false;super.onSetFailure(error);});}
            }, d);
        } else if (t.equals("candidate")) {
            IceCandidate c = new IceCandidate(m.optString("sdpMid"), m.optInt("sdpMLineIndex"), m.optString("candidate"));
            if (remoteDescription) pc.addIceCandidate(c); else candidates.add(c);
        }
    }
    private void setLocal(SessionDescription d) {
        final int revision=session.revision;
        pc.setLocalDescription(new SdpAdapter() { public void onSetSuccess() {
            handler.post(() -> {if(closed || revision!=session.revision)return;session.send(Session.object("type", d.type.canonicalForm(), "sdp", d.description));if(d.type==SessionDescription.Type.ANSWER){negotiating=false;if(connected)session.mediaConnected();}});
        } }, d);
    }
    private class SdpAdapter implements SdpObserver {
        public void onCreateSuccess(SessionDescription d) {} public void onSetSuccess() {}
        public void onCreateFailure(String error) { session.stop("视频协商失败", true); }
        public void onSetFailure(String error) { Log.e("RemoteAssist", error); session.stop("视频参数设置失败", true); }
    }
    void close() {
        if (closed) return;pauseInput(); closed = true;cancelUnlock=true;secureInputWorker.shutdownNow(); handler.removeCallbacksAndMessages(null);
        if (capturer != null) { try { capturer.stopCapture(); capturer.dispose(); } catch (Exception ignored) {} }
        if (channel != null) { channel.unregisterObserver(); channel.close(); channel.dispose(); }
        if (remoteTrack != null){remoteTrack.removeSink(frameMonitor);if(renderer!=null)remoteTrack.removeSink(renderer);}
        pc.close(); pc.dispose();
        if (localTrack != null) localTrack.dispose(); if (source != null) source.dispose(); if (helper != null) helper.dispose();
        factory.dispose(); egl.release();
    }
}
