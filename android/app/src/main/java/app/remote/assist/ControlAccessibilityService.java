package app.remote.assist;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Point;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import org.json.JSONObject;

public class ControlAccessibilityService extends AccessibilityService {
    static volatile ControlAccessibilityService current;
    interface Done { void result(boolean ok); }
    private boolean busy;
    @Override protected void onServiceConnected() { current = this; android.util.Log.i("RemoteAssist", "操作服务已绑定"); }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {
        Session s=Session.get(this);
        if(s.running&&s.host&&s.allowControl&&!HostReadiness.operation(this))s.stop("操作授权已关闭",true);
    }
    @Override public void onDestroy() {
        if(current==this)current=null;
        Session s=Session.get(this);
        if(s.running&&s.host&&s.allowControl) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            // Controller sessions never depend on this device's input service.
            // A transient system unbind is not owner revocation; input stays
            // unavailable until rebound, but don't tear down the video session.
            if(current==null&&s.running&&s.host&&s.allowControl&&!HostReadiness.operation(this))s.stop("操作授权已关闭",true);
        },1500);
        super.onDestroy();
    }
    void execute(JSONObject m, int videoWidth, int videoHeight, Done done) {
        Session s = Session.get(this);
        if (!s.running || !s.host || !s.allowControl || busy) { done.result(false); return; }
        String action = m.optString("action");
        int global = action.equals("back") ? GLOBAL_ACTION_BACK : action.equals("home") ? GLOBAL_ACTION_HOME : action.equals("recents") ? GLOBAL_ACTION_RECENTS : 0;
        if (global != 0) { done.result(performGlobalAction(global)); return; }
        if (!action.equals("tap") && !action.equals("long") && !action.equals("swipe")) { done.result(false); return; }
        Point size = new Point(); ((WindowManager)getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealSize(size);
        if ((size.x > size.y) != (videoWidth > videoHeight)) { done.result(false); return; }
        double x = m.optDouble("x", -1), y = m.optDouble("y", -1), ex = m.optDouble("endX", -1), ey = m.optDouble("endY", -1);
        if (!valid(x) || !valid(y) || !valid(ex) || !valid(ey)) { done.result(false); return; }
        Path path = new Path(); path.moveTo((float)(x*(size.x-1)), (float)(y*(size.y-1)));
        if (action.equals("swipe")) path.lineTo((float)(ex*(size.x-1)), (float)(ey*(size.y-1)));
        long duration = action.equals("tap") ? 60 : Math.max(100, Math.min(2000, m.optLong("duration", 500)));
        busy = true;
        boolean sent = dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { busy = false; done.result(true); }
            @Override public void onCancelled(GestureDescription g) { busy = false; done.result(false); }
        }, null);
        if (!sent) { busy = false; done.result(false); }
    }
    private boolean valid(double v) { return !Double.isNaN(v) && v >= 0 && v <= 1; }
}
