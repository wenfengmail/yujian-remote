package app.remote.assist;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

/** Android is the explicitly configured host only; all control lives in the browser. */
public class MainActivity extends Activity implements Session.Listener {
    private Session session;
    private LinearLayout root,outer;
    private TextView status,pairing,pairExpiry,hostState,captureState,standbyState,trustState,setupState;
    private EditText endpoint;
    private CheckBox relay;
    private Button pairRefresh,setupNext;
    private AlertDialog requestDialog,pairingQr;
    private String page="access";
    private int setupStep=-1;
    private long lastPairRefresh;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable uiTick=new Runnable(){public void run(){updateUi();handler.postDelayed(this,1000);}};

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        session=Session.get(this);ShizukuBridge.init(this);session.setListener(this);
        getSharedPreferences("setup",0).edit().putString("role","host").apply();
        // Do not clear valid host credentials, browser configuration, or system permissions.
        session.retireNativeController();
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(()->ShizukuBridge.bind());
        rikka.shizuku.Shizuku.addRequestPermissionResultListener((request,grant)->{if(request==77&&grant==PackageManager.PERMISSION_GRANTED)ShizukuBridge.bind();});
        if(!getSharedPreferences("setup",0).getBoolean("done",false))setupPage();else accessPage();
        if(TrustedDevices.desired(this))TrustedDevices.startStandby(this);
    }
    @Override protected void onResume(){super.onResume();session.setListener(this);handler.removeCallbacks(uiTick);handler.post(uiTick);if(getIntent().getBooleanExtra("confirmStop",false)){getIntent().removeExtra("confirmStop");confirmStop();}}
    @Override protected void onStop(){handler.removeCallbacks(uiTick);session.clearListener(this);super.onStop();}
    @Override protected void onDestroy(){handler.removeCallbacks(uiTick);if(requestDialog!=null)requestDialog.dismiss();if(pairingQr!=null)pairingQr.dismiss();session.clearListener(this);super.onDestroy();}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);}
    @Override public void onBackPressed(){if(!page.equals("access"))accessPage();else super.onBackPressed();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size){return YujianUi.label(this,s,size,YujianUi.INK);}
    private Button button(String name,View.OnClickListener listener){Button b=YujianUi.button(this,name,Color.WHITE,YujianUi.PURPLE,listener);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(52));p.topMargin=dp(12);root.addView(b,p);return b;}
    private void base(String title){
        status=null;pairing=null;pairExpiry=null;pairRefresh=null;setupState=null;setupNext=null;hostState=null;captureState=null;standbyState=null;trustState=null;
        outer=YujianUi.column(this);outer.setBackgroundColor(YujianUi.BG);setContentView(outer);
        outer.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(0,i.getSystemWindowInsetTop(),0,i.getSystemWindowInsetBottom());return i;});
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));root=YujianUi.column(this);root.setPadding(dp(24),dp(25),dp(24),dp(20));scroll.addView(root);
        TextView h=text(title,27);h.setTypeface(null,android.graphics.Typeface.BOLD);root.addView(h);
    }
    private void navigation(String selected){LinearLayout nav=YujianUi.row(this);nav.setPadding(dp(18),dp(10),dp(18),dp(6));for(String[] item:new String[][]{{"access","本机访问"},{"settings","设置"}}){TextView t=YujianUi.label(this,item[1],14,item[0].equals(selected)?YujianUi.PURPLE:YujianUi.MUTED);t.setGravity(Gravity.CENTER);t.setContentDescription(item[1]);t.setOnClickListener(v->{if(item[0].equals("access"))accessPage();else settingsPage();});nav.addView(t,new LinearLayout.LayoutParams(0,dp(52),1));}outer.addView(nav);}
    private TextView accessRow(String title){LinearLayout r=YujianUi.row(this);r.setPadding(dp(16),0,dp(16),0);r.setBackground(YujianUi.rounded(Color.WHITE,15,this));r.addView(text(title,14),new LinearLayout.LayoutParams(0,-2,1));TextView value=YujianUi.label(this,"",12,YujianUi.PURPLE);r.addView(value);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(60));p.topMargin=dp(10);root.addView(r,p);return value;}
    private boolean ready(){return ActivatedCapturer.available()&&HostReadiness.operation(this)&&HostReadiness.notifications(this);}
    private void accessPage(){
        page="access";base("本机远程访问");TextView note=YujianUi.label(this,"这台安卓设备作为被控端。控制设备只需打开浏览器。",14,YujianUi.MUTED);note.setPadding(0,dp(18),0,dp(18));root.addView(note);
        hostState=text("",22);hostState.setPadding(dp(23),dp(24),dp(23),dp(24));hostState.setBackground(YujianUi.rounded(0xffedf7f2,20,this));root.addView(hostState);
        captureState=accessRow("屏幕采集");trustState=accessRow("可信浏览器");standbyState=accessRow("远程待命");
        status=YujianUi.label(this,session.lastStatus.split("\n")[0],13,YujianUi.MUTED);root.addView(status);
        button(ready()?"生成配对码 / 绑定浏览器":"完成权限设置",v->beginPairing());
        button("检查被控端设置",v->setupPage());
        if(TrustedDevices.bound(this,true)){
            button(TrustedDevices.desired(this)?"关闭远程访问":"开启远程待命",v->{if(TrustedDevices.desired(this))confirmStop();else if(ready()){TrustedDevices.startStandby(this);accessPage();}else setupPage();});
            button("撤销可信浏览器",v->new AlertDialog.Builder(this).setTitle("撤销可信绑定？").setMessage("撤销后，原浏览器不能再连接，需重新配对。不会删除浏览器已保存的其他设备。").setPositiveButton("撤销",(d,w)->{TrustedDevices.revoke(this);accessPage();}).setNegativeButton("取消",null).show());
        }
        if(session.running&&session.authorized)button("断开本次会话",v->{session.stop("已断开本次会话",true);accessPage();});
        button("在浏览器打开控制页",v->startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER)+"/control"))));navigation("access");updateUi();
    }
    private void beginPairing(){if(session.running&&session.authorized){Toast.makeText(this,"请先断开正在使用的会话",Toast.LENGTH_LONG).show();return;}if(!ready()){Toast.makeText(this,"先完成屏幕、操作和通知权限，不会提前生成绑定",Toast.LENGTH_LONG).show();setupPage();return;}hostPage();session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),true,"");}
    private void confirmStop(){new AlertDialog.Builder(this).setTitle("关闭远程访问？").setMessage("关闭后浏览器不能连接。已有可信绑定保留。").setPositiveButton("关闭",(d,w)->{startService(new Intent(this,ActivatedService.class).setAction("stop"));accessPage();}).setNegativeButton("继续待命",null).show();}
    private void setupPage(){page="setup";base("设置被控设备");setupStep=-1;setupState=YujianUi.label(this,"",15,YujianUi.MUTED);setupState.setPadding(0,dp(30),0,dp(20));root.addView(setupState);setupNext=button("继续",v->advanceSetup());button("稍后设置",v->accessPage());updateSetup();}
    private void updateSetup(){if(!page.equals("setup")||setupState==null)return;int step=!ShizukuBridge.available()?0:!HostReadiness.operation(this)?1:!HostReadiness.notifications(this)?2:!HostReadiness.tested?3:4;setupStep=step;String[] titles={"1 / 4  允许查看屏幕","2 / 4  允许远程操作","3 / 4  显示远控通知","4 / 4  检测设备能力","准备完成"};String[] hints={"首次需安装并启动 Shizuku，重启后需再次激活。","打开系统设置中的“遇见·操作授权”。可随时关闭。","显示远程访问通知，便于随时停止。",HostReadiness.result,"首次实际连接成功后，浏览器才保存设备。"};setupState.setText(titles[step]+"\n\n"+hints[step]+(step==0?"\n\n"+ShizukuBridge.preparation:""));setupNext.setText(step==0?"配置屏幕权限":step==1?"打开操作权限":step==2?"允许通知":step==3?HostReadiness.testing?"正在检测…":"检测画面":"完成并生成配对码");setupNext.setContentDescription(setupNext.getText());setupNext.setEnabled(!HostReadiness.testing);}
    private void advanceSetup(){updateSetup();if(setupStep==0){try{ShizukuBridge.request();}catch(Exception e){new AlertDialog.Builder(this).setTitle("配置屏幕权限").setMessage("首次及重启后需启动官方 Shizuku。支持官方无线调试或电脑激活，不会自动批准系统权限。").setPositiveButton("打开 Shizuku",(d,w)->{Intent launch=getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");startActivity(launch!=null?launch:new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://shizuku.rikka.app/download/")));}).setNeutralButton("查看引导",(d,w)->startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://shizuku.rikka.app/guide/setup/")))).setNegativeButton("稍后",null).show();}}else if(setupStep==1)disclose();else if(setupStep==2&&Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},9);else if(setupStep==3)HostReadiness.test(this,this::updateSetup);else if(setupStep==4){getSharedPreferences("setup",0).edit().putBoolean("done",true).apply();beginPairing();}}
    private void disclose(){new AlertDialog.Builder(this).setTitle("操作授权说明").setMessage("遇见使用无障碍执行你批准的远程点击、滑动和导航，不读取窗口文字。可随时关闭此权限。").setPositiveButton("我理解，打开设置",(d,w)->startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))).setNegativeButton("取消",null).show();}
    private void settingsPage(){page="settings";base("设置");button("设备名称",v->{EditText name=new EditText(this);name.setSingleLine(true);name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});name.setText(getSharedPreferences("setup",0).getString("peerName","我的设备"));new AlertDialog.Builder(this).setTitle("本机名称").setView(name).setPositiveButton("保存",(d,w)->{String value=name.getText().toString().trim();if(!value.isEmpty())getSharedPreferences("setup",0).edit().putString("peerName",value).apply();}).setNegativeButton("取消",null).show();});button("后台运行与休眠",v->backgroundAccess());button("高级连接设置",v->connectionSettings());button("帮助与说明",v->new AlertDialog.Builder(this).setTitle("遇见 · 安卓被控端").setMessage("控制端使用浏览器，本App只提供本机采集、操作授权和待命。首次及重启后需激活Shizuku；第一次实际连接成功后才保存可信设备。关闭访问会停止接入，撤销绑定需重新配对。密码在控制浏览器配置，本机不保存。开发会话最长30分钟。").setPositiveButton("知道了",null).show());root.addView(text(BuildConfig.VERSION_NAME,13));navigation("settings");}
    private void connectionSettings(){LinearLayout box=YujianUi.column(this);endpoint=new EditText(this);endpoint.setSingleLine(true);endpoint.setText(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER));box.addView(endpoint);relay=new CheckBox(this);relay.setText("强制公网中继");relay.setChecked(getSharedPreferences("remote",0).getBoolean("relay",false));box.addView(relay);new AlertDialog.Builder(this).setTitle("连接设置").setView(box).setPositiveButton("保存",(d,w)->{String s=endpoint.getText().toString().trim().replaceAll("/+$","");if(!s.startsWith("https://")||s.contains(" ")){Toast.makeText(this,"请输入有效HTTPS地址",Toast.LENGTH_LONG).show();return;}getPreferences(0).edit().putString("server",s).apply();getSharedPreferences("remote",0).edit().putBoolean("relay",relay.isChecked()).apply();}).setNegativeButton("取消",null).show();}
    private void backgroundAccess(){LinearLayout box=YujianUi.column(this);box.setPadding(dp(18),0,dp(18),0);CheckBox visible=new CheckBox(this);visible.setText("显示可见状态悬浮条（点按可停止）");visible.setChecked(TrustedDevices.prefs(this).getBoolean("statusOverlayEnabled",false));box.addView(visible);CheckBox keep=new CheckBox(this);keep.setText("会话期间保持已唤醒屏幕开启（耗电增加）");keep.setChecked(TrustedDevices.prefs(this).getBoolean("keepScreenDuringSession",false));box.addView(keep);PowerManager pm=getSystemService(PowerManager.class);box.addView(text(pm.isIgnoringBatteryOptimizations(getPackageName())?"系统省电豁免：已允许":"系统省电豁免：未允许",13));Button exempt=new Button(this);exempt.setText("允许熄屏联网 · 系统省电豁免");box.addView(exempt);exempt.setOnClickListener(v->{if(pm.isIgnoringBatteryOptimizations(getPackageName()))return;try{startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,android.net.Uri.parse("package:"+getPackageName())));}catch(ActivityNotFoundException e){startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}});new AlertDialog.Builder(this).setTitle("后台运行与休眠").setMessage("待命允许正常息屏。屏幕保持仅适用于已唤醒的授权会话，不抵抗电源键锁屏、不循环解锁。厂商后台限制仍需单独配置。").setView(box).setPositiveButton("保存",(d,w)->{TrustedDevices.prefs(this).edit().putBoolean("statusOverlayEnabled",visible.isChecked()).putBoolean("keepScreenDuringSession",keep.isChecked()).apply();if(visible.isChecked()&&!Settings.canDrawOverlays(this))startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,android.net.Uri.parse("package:"+getPackageName())));else if(ActivatedService.current!=null)startService(new Intent(this,ActivatedService.class).setAction("overlay"));}).setNeutralButton("系统应用设置",(d,w)->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())))).setNegativeButton("取消",null).show();}
    private void hostPage(){page="host-pair";base("绑定控制浏览器");root.addView(text("在浏览器打开控制页，输入下方8位配对码。",14));pairing=text("正在生成…",32);pairing.setGravity(Gravity.CENTER);pairing.setTextIsSelectable(true);pairing.setPadding(0,dp(35),0,dp(35));root.addView(pairing);pairExpiry=text("",13);root.addView(pairExpiry);pairRefresh=button("刷新配对码",v->refreshPairCode());status=text("等待浏览器",13);root.addView(status);button("分享配对码",v->{if(!session.validPairing()){Toast.makeText(this,"请先刷新有效配对码",Toast.LENGTH_LONG).show();return;}Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"遇见配对码："+session.code+"（5分钟内有效，首次需被控端确认）");startActivity(Intent.createChooser(share,"分享配对码"));});button("显示二维码",v->{if(!session.validPairing())return;try{com.google.zxing.common.BitMatrix matrix=new com.google.zxing.MultiFormatWriter().encode("yujian-pair:v1:"+session.code,com.google.zxing.BarcodeFormat.QR_CODE,480,480);android.graphics.Bitmap qr=android.graphics.Bitmap.createBitmap(480,480,android.graphics.Bitmap.Config.ARGB_8888);int[] pixels=new int[480*480];for(int y=0;y<480;y++)for(int x=0;x<480;x++)pixels[y*480+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;qr.setPixels(pixels,0,480,0,0,480,480);ImageView image=new ImageView(this);image.setImageBitmap(qr);pairingQr=new AlertDialog.Builder(this).setTitle("配对码").setView(image).setPositiveButton("关闭",null).show();}catch(Exception e){Toast.makeText(this,"二维码生成失败，可输入配对码",Toast.LENGTH_LONG).show();}});button("取消配对",v->{session.stop("已取消配对",true);accessPage();});}
    private void refreshPairCode(){if(session.running&&(session.authorized||session.pairingPending))return;if(!ready()){setupPage();return;}long now=SystemClock.elapsedRealtime();if(now-lastPairRefresh<3000)return;lastPairRefresh=now;if(pairingQr!=null)pairingQr.dismiss();if(pairing!=null)pairing.setText("正在生成…");session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),true,"");}
    private void updateUi(){updateSetup();if(page.equals("host-pair")&&pairExpiry!=null){if(session.running&&!session.authorized&&session.pairingDeadline==0){pairExpiry.setText("正在生成配对码…");return;}long remaining=session.pairingRemaining();pairRefresh.setEnabled(!session.authorized&&!session.pairingPending);if(session.running&&session.authorized)pairExpiry.setText("正在建立真实连接 · 成功后保存绑定");else if(remaining>0&&session.running)pairExpiry.setText("剩余 "+((remaining+999)/1000)+" 秒 · 到期自动刷新");else{pairExpiry.setText("配对码已失效 · 可手动刷新");pairing.setText("已过期");if(pairingQr!=null)pairingQr.dismiss();if(session.pairingDeadline>0&&remaining==0&&!session.pairingPending&&SystemClock.elapsedRealtime()-lastPairRefresh>15000)refreshPairCode();}}if(hostState!=null){hostState.setText(!ready()?"权限未完成":session.running&&session.authorized?"正在共享":TrustedDevices.desired(this)?TrustedDevices.isOnline()?"在线待命":"待命连接中":"访问已关闭");captureState.setText(ActivatedCapturer.available()?"已激活":"未激活");trustState.setText(TrustedDevices.bound(this,true)?"已绑定":"未绑定");standbyState.setText(TrustedDevices.desired(this)?"已开启":"已关闭");}}
    @Override public void status(String value){if(status!=null)status.setText(value.split("\n")[0]);}
    @Override public void pair(String value){if(pairing!=null)pairing.setText(value.isEmpty()?"正在生成…":value);}
    @Override public void request(String label){if(isFinishing()||!session.running)return;final String requestedCode=session.code;if(requestDialog!=null)requestDialog.dismiss();CheckBox trust=new CheckBox(this);trust.setText("信任此浏览器，允许以后无人值守连接（可随时撤销）");requestDialog=new AlertDialog.Builder(this).setTitle("收到浏览器控制请求").setMessage(label+" 请求查看并操作本机屏幕。首次实际画面和通道就绪后才建立可信绑定。").setView(trust).setPositiveButton("允许操作",(d,w)->{if(!session.running||!requestedCode.equals(session.code))return;if(!ready()){session.reject();Toast.makeText(this,"权限未完成，未保存设备。请完成设置后重新配对。",Toast.LENGTH_LONG).show();setupPage();return;}session.trustRequested=trust.isChecked();startForegroundService(new Intent(this,ActivatedService.class).putExtra("control",true));}).setNegativeButton("拒绝",(d,w)->{if(requestedCode.equals(session.code))session.reject();}).setOnCancelListener(d->{if(requestedCode.equals(session.code))session.reject();}).show();}
    @Override public void active(boolean control){status("已授权，正在建立画面和操作通道…");}
    @Override public void ended(String reason){if(requestDialog!=null)requestDialog.dismiss();status(reason);updateUi();}
}
