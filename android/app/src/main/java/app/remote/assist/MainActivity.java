package app.remote.assist;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import org.webrtc.*;

public class MainActivity extends Activity implements Session.Listener {
    private Session session;
    private LinearLayout root;
    private TextView status, pairing;
    private EditText endpoint, code;
    private CheckBox relay;
    private SurfaceViewRenderer renderer;
    private AlertDialog secureDialog,requestDialog;
    private FrameLayout videoArea;
    private int fitWidth, fitHeight;
    private EglBase renderEgl;
    private boolean pendingControl, displayingRemote, fullscreen;
    private String page="home";
    private LinearLayout outer, controlChrome, controlTools, secureActions;
    private Button fullButton,pairRefresh;
    private TextView pairExpiry;
    private AlertDialog pairingQr;
    private long lastPairRefresh;
    private TextView deviceState, hostState, lockState, frameState, captureState, standbyState, trustState;
    private Button[] navActions;
    private Button unlockAction,setupNext;
    private TextView setupState;
    private int setupStep=-1;
    private final Runnable uiTick=new Runnable(){public void run(){updateUi();handler.postDelayed(this,1000);}};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable attachRenderer = new Runnable() {
        public void run() {
            if (!displayingRemote || isFinishing()) return;
            if (session.rtc != null && renderer != null) {
                session.rtc.render(renderer);
                RtcEngine r=session.rtc;
                if(videoArea!=null && r.remoteWidth>0 && r.remoteHeight>0){
                    float scale=Math.min((float)videoArea.getWidth()/r.remoteWidth,(float)videoArea.getHeight()/r.remoteHeight);
                    int w=Math.round(r.remoteWidth*scale),h=Math.round(r.remoteHeight*scale);
                    if(w>0&&h>0&&(w!=fitWidth||h!=fitHeight)){
                        fitWidth=w;fitHeight=h;FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(w,h,Gravity.CENTER);renderer.setLayoutParams(p);
                    }
                }
            }
            handler.postDelayed(this, 500);
        }
    };
    @Override public void onCreate(Bundle b) {
        super.onCreate(b); PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(getApplicationContext()).createInitializationOptions()); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String previousServer=getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER);
        if(previousServer.contains("android-remote-assist")&&previousServer.endsWith("workers.dev"))getPreferences(0).edit().putString("server",BuildConfig.DEFAULT_SERVER).apply();
        session = Session.get(this);ShizukuBridge.init(this); session.setListener(this);
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(() -> ShizukuBridge.bind());
        rikka.shizuku.Shizuku.addRequestPermissionResultListener((request,grant) -> {if(request==77&&grant==PackageManager.PERMISSION_GRANTED)ShizukuBridge.bind();});
        session.restoreController();restorePage();
        if(TrustedDevices.desired(this))TrustedDevices.startStandby(this);
    }
    private void restorePage(){
        if(session.running&&!session.host)controllerPage();else if(getSharedPreferences("setup",0).getString("role","").isEmpty())rolePage();else if(getSharedPreferences("setup",0).getString("role","").equals("host")&&!getSharedPreferences("setup",0).getBoolean("done",false))setupPage();else home();
    }
    private void rolePage(){page="role";base("欢迎使用遇见");row("选择这台设备的用途","",null);button("控制另一台设备",v->{getSharedPreferences("setup",0).edit().putString("role","controller").putBoolean("done",true).apply();home();});button("让这台设备被控制",v->{getSharedPreferences("setup",0).edit().putString("role","host").putBoolean("done",false).apply();setupPage();});}
    private void setupPage(){page="setup";base("设置被控设备");setupStep=-1;setupState=YujianUi.label(this,"",15,YujianUi.MUTED);setupState.setPadding(0,dp(30),0,dp(20));root.addView(setupState);setupNext=button("继续",v->advanceSetup());button("稍后设置",v->home()).setTextColor(Color.WHITE);updateSetup();}
    private void updateSetup(){
        if(!page.equals("setup")||setupState==null)return;
        int step=!ShizukuBridge.available()?0:!HostReadiness.operation(this)?1:!HostReadiness.notifications(this)?2:!HostReadiness.tested?3:4;
        if(step!=setupStep)android.util.Log.i("RemoteAssist","setup step="+step+" operation="+HostReadiness.operation(this));setupStep=step;String[] titles={"1 / 4  允许查看屏幕","2 / 4  允许远程操作","3 / 4  显示远控通知","4 / 4  检测设备能力","准备完成"};
        String[] hints={"首次需安装并启动 Shizuku。Android 11以上可无线激活；重启后需再次启动。", "打开系统设置中的“遇见·操作授权”。只执行你允许的远程操作。", "显示正在访问的通知，便于随时停止。",HostReadiness.result,"首次绑定后即可一键连接。熄屏联网设置可在绑定后检查。"};
        setupState.setText(titles[step]+"\n\n"+hints[step]+(step==0?"\n\n"+ShizukuBridge.preparation:""));setupNext.setText(step==0?"配置屏幕权限":step==1?"打开操作权限":step==2?"允许通知":step==3?HostReadiness.testing?"正在检测…":"检测画面": "完成并生成配对码");setupNext.setContentDescription(setupNext.getText());setupNext.setEnabled(!HostReadiness.testing);
    }
    private void advanceSetup(){
        updateSetup();if(setupStep==0){try{ShizukuBridge.request();}catch(Exception e){new AlertDialog.Builder(this).setTitle("配置屏幕权限").setMessage("首次需启动 Shizuku。Android 11以上可在本机通过无线调试激活，或连接电脑激活；重启后需重新启动。不会自动批准系统权限。").setPositiveButton("打开 Shizuku",(d,w)->{Intent launch=getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");if(launch!=null)startActivity(launch);else startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://shizuku.rikka.app/download/")));}).setNeutralButton("查看引导",(d,w)->startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://shizuku.rikka.app/guide/setup/")))).setNegativeButton("稍后",null).show();}}
        else if(setupStep==1)disclose();else if(setupStep==2&&Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},9);
        else if(setupStep==3)HostReadiness.test(this,this::updateSetup);
        else if(setupStep==4){getSharedPreferences("setup",0).edit().putBoolean("done",true).apply();hostPage();session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),true,"");}
    }
    private void renameDevice(){EditText name=new EditText(this);name.setSingleLine(true);name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});name.setText(getSharedPreferences("setup",0).getString("peerName","我的设备"));new AlertDialog.Builder(this).setTitle("设备名称").setView(name).setPositiveButton("保存",(d,w)->{String value=name.getText().toString().trim();if(!value.isEmpty())getSharedPreferences("setup",0).edit().putString("peerName",value).apply();home();}).setNegativeButton("取消",null).show();}
    private String peerName(){return getSharedPreferences("setup",0).getString("peerName","我的设备");}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);android.util.Log.i("RemoteAssist","controller UI reused; session active="+session.running);if(session.running&&!session.host&&!displayingRemote)controllerPage();}
    @Override protected void onResume(){super.onResume();session.setListener(this);if(session.running&&!session.host)session.resumeController();updateSetup();handler.removeCallbacks(uiTick);handler.post(uiTick);if(getIntent().getBooleanExtra("confirmStop",false)){getIntent().removeExtra("confirmStop");new AlertDialog.Builder(this).setTitle("关闭远程访问？").setMessage("关闭后，其他设备将无法远程连接。").setPositiveButton("关闭访问",(d,w)->startService(new Intent(this,ActivatedService.class).setAction("stop"))).setNegativeButton("继续待命",null).show();}android.util.Log.i("RemoteAssist","UI resumed; session active="+session.running);}
    @Override protected void onStop(){if(secureDialog!=null)secureDialog.dismiss();handler.removeCallbacks(uiTick);session.clearListener(this);super.onStop();}
    private int dp(int n) { return (int)(n*getResources().getDisplayMetrics().density); }
    private TextView text(String s,int size){return YujianUi.label(this,s,size,YujianUi.INK);}
    private Button button(String label,View.OnClickListener click){Button b=YujianUi.button(this,label,Color.WHITE,YujianUi.PURPLE,click);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(52));p.topMargin=dp(12);root.addView(b,p);return b;}
    private void base(String title){
        if(secureDialog!=null)secureDialog.dismiss();getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);releaseRenderer();fullscreen=false;getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        status=null;pairing=null;pairExpiry=null;pairRefresh=null;setupState=null;setupNext=null;deviceState=null;hostState=null;lockState=null;frameState=null;captureState=null;standbyState=null;trustState=null;
        outer=YujianUi.column(this);outer.setBackgroundColor(YujianUi.BG);setContentView(outer);
        outer.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(0,i.getSystemWindowInsetTop(),0,i.getSystemWindowInsetBottom());return i;});
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));root=YujianUi.column(this);root.setPadding(dp(24),dp(25),dp(24),dp(20));scroll.addView(root);
        if(!title.isEmpty()){TextView heading=text(title,27);heading.setTypeface(null,android.graphics.Typeface.BOLD);root.addView(heading);}
    }
    private void bottomNav(String selected){LinearLayout nav=YujianUi.row(this);nav.setPadding(dp(18),dp(10),dp(18),dp(6));nav.setBackgroundColor(YujianUi.BG);
        for(String[] item:new String[][]{{"home","▣\n设备"},{"access","▤\n访问"},{"settings","⚙\n设置"}}){TextView t=YujianUi.label(this,item[1],12,item[0].equals(selected)?YujianUi.PURPLE:YujianUi.MUTED);t.setGravity(Gravity.CENTER);t.setContentDescription(item[0].equals("home")?"设备":item[0].equals("access")?"访问":"设置");t.setOnClickListener(v->{if(item[0].equals("home"))home();else if(item[0].equals("access"))accessPage();else settingsPage();});nav.addView(t,new LinearLayout.LayoutParams(0,dp(52),1));}outer.addView(nav);}
    private void row(String title,String value,Runnable click){LinearLayout r=YujianUi.row(this);r.setPadding(dp(18),0,dp(18),0);r.setBackground(YujianUi.rounded(Color.WHITE,15,this));r.addView(text(title,14),new LinearLayout.LayoutParams(0,-2,1));TextView right=YujianUi.label(this,value,12,YujianUi.MUTED);r.addView(right);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(58));p.topMargin=dp(8);root.addView(r,p);if(click!=null){r.setContentDescription(title);r.setOnClickListener(v->click.run());}}
    private void chooseQuality(){String[] names={"省流","均衡","高清"};new AlertDialog.Builder(this).setTitle("画质档位").setSingleChoiceItems(names,getSharedPreferences("remote",0).getInt("quality",1),(d,q)->{getSharedPreferences("remote",0).edit().putInt("quality",q).apply();if(session.rtc!=null)session.rtc.setQuality(q);d.dismiss();}).setNegativeButton("取消",null).show();}
    private void home(){
        page="home";base("");FrameLayout hero=new FrameLayout(this);hero.addView(new YujianUi.Mountains(this),new FrameLayout.LayoutParams(-1,-1));LinearLayout cards=YujianUi.column(this);cards.setPadding(dp(18),dp(24),dp(18),dp(30));hero.addView(cards);TextView title=text("设备",28);title.setTypeface(null,android.graphics.Typeface.BOLD);cards.addView(title);
        Space gap=new Space(this);cards.addView(gap,new LinearLayout.LayoutParams(1,dp(82)));
        LinearLayout card=YujianUi.column(this);card.setPadding(dp(23),dp(23),dp(23),dp(20));card.setBackground(YujianUi.gradient(0xff9887ef,0xff7561d9,23,this));
        TextView tablet=YujianUi.label(this,TrustedDevices.bound(this,false)?"▣  "+peerName():"▣  连接设备",22,Color.WHITE);tablet.setTypeface(null,android.graphics.Typeface.BOLD);card.addView(tablet);deviceState=YujianUi.label(this,"",12,0xffeee9ff);LinearLayout.LayoutParams ds=new LinearLayout.LayoutParams(-1,-2);ds.topMargin=dp(9);card.addView(deviceState,ds);
        Button connect=YujianUi.button(this,session.running&&!session.host?"返回会话":TrustedDevices.bound(this,false)?"一键连接":"绑定设备",Color.WHITE,0x36705cd1,v->{if(session.running&&!session.host)controllerPage();else if(TrustedDevices.bound(this,false)){controllerPage();TrustedDevices.connect(this);}else pairPage();});LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(48));cp.topMargin=dp(23);card.addView(connect,cp);cards.addView(card);
        Button add=YujianUi.button(this,"添加设备    ›",0xff694c3e,YujianUi.PEACH,v->pairPage());LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,dp(83));ap.topMargin=dp(15);cards.addView(add,ap);root.addView(hero,new LinearLayout.LayoutParams(-1,dp(440)));bottomNav("home");updateUi();
    }
    private void pairPage(){page="pair";base("添加设备");TextView hint=YujianUi.label(this,"输入被控端的 8 位配对码",13,YujianUi.MUTED);LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=dp(32);root.addView(hint,hp);
        code=new EditText(this);code.setSingleLine(true);code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});code.setHint("00000000");code.setTextSize(27);code.setGravity(Gravity.CENTER);code.setContentDescription("八位配对码");code.setBackground(YujianUi.rounded(Color.WHITE,17,this));LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(-1,dp(76));ip.topMargin=dp(25);root.addView(code,ip);
        button("扫码添加设备",v->new com.google.zxing.integration.android.IntentIntegrator(this).setDesiredBarcodeFormats(java.util.Collections.singletonList("QR_CODE")).setPrompt("扫描被控设备的遇见配对码").setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false).initiateScan());
        status=YujianUi.label(this,"仅首次绑定需要确认",12,YujianUi.MUTED);root.addView(status);button("绑定设备",v->{String c=code.getText().toString().trim();if(!c.matches("[0-9]{8}")){status.setText("请输入完整的 8 位数字");return;}controllerPage();session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),false,c);});Button back=button("返回设备",v->home());back.setTextColor(YujianUi.PURPLE);back.setBackground(YujianUi.rounded(0xffeee9f8,15,this));bottomNav("home");}
    private void accessPage(){page="access";base("远程访问");hostState=text("",22);hostState.setPadding(dp(23),dp(24),dp(23),dp(24));hostState.setBackground(YujianUi.rounded(0xffedf7f2,20,this));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(25);root.addView(hostState,p);
        captureState=accessRow("采集服务");trustState=accessRow("可信手机");standbyState=accessRow("远程待命");
        if(!TrustedDevices.bound(this,true))button("首次绑定 · 生成配对码",v->{hostPage();session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),true,"");});
        button("设置为被控设备",v->{getSharedPreferences("setup",0).edit().putString("role","host").putBoolean("done",false).apply();setupPage();});
        button("授权采集服务",v->{try{ShizukuBridge.request();}catch(Exception e){Toast.makeText(this,"请先启动Shizuku",Toast.LENGTH_LONG).show();}});
        button("操作权限",v->disclose());
        if(TrustedDevices.bound(this,true)){button(TrustedDevices.desired(this)?"关闭远程访问":"开启远程待命",v->{if(TrustedDevices.desired(this)){TrustedDevices.prefs(this).edit().putBoolean("standbyEnabled",false).apply();TrustedDevices.disable();session.stop("已关闭远程访问",true);if(ActivatedService.current!=null)ActivatedService.current.stopSelf();}else if(ActivatedCapturer.available())TrustedDevices.startStandby(this);else Toast.makeText(this,"请先激活Shizuku",Toast.LENGTH_LONG).show();accessPage();});button("移除可信绑定",v->new AlertDialog.Builder(this).setMessage("移除后，此手机将不能再连接。").setPositiveButton("移除",(d,w)->{TrustedDevices.revoke(this);accessPage();}).setNegativeButton("取消",null).show()).setBackground(YujianUi.rounded(0xfffce9e4,15,this));}
        if(session.running&&session.host)button("断开会话",v->{session.stop("已断开本次会话",true);accessPage();});bottomNav("access");updateUi();}
    private TextView accessRow(String name){LinearLayout r=YujianUi.row(this);r.setPadding(dp(16),0,dp(16),0);r.setBackground(YujianUi.rounded(Color.WHITE,15,this));r.addView(text(name,14),new LinearLayout.LayoutParams(0,-2,1));TextView value=YujianUi.label(this,"",12,YujianUi.PURPLE);r.addView(value);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(60));p.topMargin=dp(10);root.addView(r,p);return value;}
    private void settingsPage(){page="settings";base("设置");row("设备名称",peerName()+"  ›",this::renameDevice);row("使用方式","切换控制 / 被控  ›",this::rolePage);row("画质",RtcEngine.qualityName(getSharedPreferences("remote",0).getInt("quality",1))+"  ›",this::chooseQuality);row("远端画面","等比显示",null);row("密码","不保存",null);row("后台运行与休眠","›",this::backgroundAccess);row("高级连接设置","›",this::connectionSettings);row("帮助与说明","›",()->new AlertDialog.Builder(this).setTitle("遇见").setMessage("首次绑定需被控端确认。断开会话保留待命，关闭访问停止接入。首次及重启后需激活Shizuku。\n\n密码仅发送一次；结果未知只查询。后台豁免和会话亮屏可能增加耗电。开发版会话最长30分钟。").setPositiveButton("知道了",null).show());ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.yujian_logo);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(56),dp(56));lp.gravity=Gravity.CENTER;lp.topMargin=dp(34);root.addView(logo,lp);TextView brand=text("遇见",20);brand.setGravity(Gravity.CENTER);root.addView(brand);TextView version=YujianUi.label(this,BuildConfig.VERSION_NAME,11,YujianUi.MUTED);version.setGravity(Gravity.CENTER);root.addView(version);bottomNav("settings");}
    private void connectionSettings(){LinearLayout box=YujianUi.column(this);box.setPadding(dp(20),0,dp(20),0);endpoint=new EditText(this);endpoint.setSingleLine(true);endpoint.setText(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER));endpoint.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);box.addView(endpoint);relay=new CheckBox(this);relay.setText("强制公网中继");relay.setChecked(getSharedPreferences("remote",0).getBoolean("relay",true));box.addView(relay);new AlertDialog.Builder(this).setTitle("连接设置").setView(box).setPositiveButton("保存",(d,w)->save()).setNegativeButton("取消",null).show();}
    private void backgroundAccess(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(18),0,dp(18),0);
        CheckBox visible=new CheckBox(this);visible.setText("显示可见远控状态悬浮条（点按后可确认关闭远程访问）");visible.setChecked(TrustedDevices.prefs(this).getBoolean("statusOverlayEnabled",false));box.addView(visible);
        CheckBox keep=new CheckBox(this);keep.setText("远控会话期间保持被控屏幕开启（耗电增加，断开后恢复）");keep.setChecked(TrustedDevices.prefs(this).getBoolean("keepScreenDuringSession",false));box.addView(keep);
        PowerManager pm=getSystemService(PowerManager.class);TextView battery=text(pm.isIgnoringBatteryOptimizations(getPackageName())?"系统省电豁免：已允许":"系统省电豁免：未允许，长时间熄屏可能无法及时连接",13);box.addView(battery);
        Button exempt=new Button(this);exempt.setText("允许熄屏联网 · 系统省电豁免");box.addView(exempt);exempt.setOnClickListener(v->{
            if(pm.isIgnoringBatteryOptimizations(getPackageName())){Toast.makeText(this,"已允许；厂商后台限制仍需单独检查",Toast.LENGTH_LONG).show();return;}
            try{startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,android.net.Uri.parse("package:"+getPackageName())));}catch(ActivityNotFoundException e){startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}
        });
        new AlertDialog.Builder(this).setTitle("后台运行与休眠").setMessage("无人值守待命允许熄屏。系统省电豁免用于保持熄屏联网；可见状态条辅助厂商保活。会话亮屏选项仅在已授权、可操作且屏幕已唤醒时生效；不会自动解锁或抵抗电源键锁屏。可另在本App系统电池设置选择不限制后台，可能增加耗电。").setView(box)
            .setPositiveButton("保存",(d,w)->{TrustedDevices.prefs(this).edit().putBoolean("statusOverlayEnabled",visible.isChecked()).putBoolean("keepScreenDuringSession",keep.isChecked()).apply();if(visible.isChecked()&&!Settings.canDrawOverlays(this))startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,android.net.Uri.parse("package:"+getPackageName())));else if(ActivatedService.current!=null)startService(new Intent(this,ActivatedService.class).setAction("overlay"));})
            .setNeutralButton("系统应用设置",(d,w)->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())))).setNegativeButton("取消",null).show();
    }
    private boolean save() {
        String s=endpoint.getText().toString().trim().replaceAll("/+$","");
        if(!s.startsWith("https://")||s.contains(" ")){Toast.makeText(this,"请输入有效 HTTPS 服务地址",Toast.LENGTH_SHORT).show();return false;}
        getPreferences(0).edit().putString("server",s).apply(); getSharedPreferences("remote",0).edit().putBoolean("relay",relay.isChecked()).apply(); return true;
    }
    private void disclose() {
        new AlertDialog.Builder(this).setTitle("操作授权说明").setMessage("遇见使用无障碍执行你批准的远程点击、滑动和导航。不读取窗口文字。可随时关闭此权限。")
            .setPositiveButton("我理解，打开设置",(d,w)->startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))).setNegativeButton("取消",null).show();
    }
    private void hostPage(){page="host-pair";base("首次绑定");TextView info=YujianUi.label(this,"在控制设备输入或扫描配对码",13,YujianUi.MUTED);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(30);root.addView(info,p);pairing=text("正在生成…",32);pairing.setGravity(Gravity.CENTER);pairing.setTextIsSelectable(true);pairing.setPadding(0,dp(35),0,dp(35));root.addView(pairing);pairExpiry=text("",13);pairExpiry.setGravity(Gravity.CENTER);root.addView(pairExpiry);pairRefresh=button("刷新配对码",v->refreshPairCode());status=YujianUi.label(this,"等待控制端",13,YujianUi.MUTED);root.addView(status);button("分享配对码",v->{if(!session.validPairing()){Toast.makeText(this,"配对码已失效，请点刷新配对码",Toast.LENGTH_LONG).show();return;}Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"遇见配对码："+session.code+"（5分钟内有效，仅用于首次绑定，仍需被控端确认）");startActivity(Intent.createChooser(share,"分享配对码"));});button("显示二维码",v->{if(!session.validPairing()){Toast.makeText(this,"请先刷新有效配对码",Toast.LENGTH_LONG).show();return;}try{android.graphics.Bitmap qr=new com.journeyapps.barcodescanner.BarcodeEncoder().encodeBitmap("yujian-pair:v1:"+session.code,com.google.zxing.BarcodeFormat.QR_CODE,480,480);ImageView image=new ImageView(this);image.setImageBitmap(qr);pairingQr=new AlertDialog.Builder(this).setTitle("扫码绑定").setView(image).setPositiveButton("关闭",null).show();}catch(Exception e){Toast.makeText(this,"二维码生成失败，可输入配对码",Toast.LENGTH_LONG).show();}});button("取消配对",v->{session.stop("已取消配对",true);accessPage();});}
    private void controllerPage(){
        page="controller";base("");outer.removeAllViews();root=YujianUi.column(this);root.setBackgroundColor(YujianUi.DARK);root.setPadding(dp(12),dp(12),dp(12),dp(8));outer.setBackgroundColor(YujianUi.DARK);outer.addView(root,new LinearLayout.LayoutParams(-1,-1));getWindow().getDecorView().setSystemUiVisibility(0);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);displayingRemote=true;
        controlChrome=YujianUi.column(this);LinearLayout header=YujianUi.row(this);TextView name=YujianUi.label(this,peerName(),18,Color.WHITE);header.addView(name,new LinearLayout.LayoutParams(0,-2,1));Button end=YujianUi.button(this,"断开",0xffc5b6df,YujianUi.PANEL,v->confirmDisconnect());header.addView(end,new LinearLayout.LayoutParams(dp(64),dp(44)));controlChrome.addView(header);
        status=YujianUi.label(this,"正在连接",12,0xffb1a5c4);controlChrome.addView(status);Button help=YujianUi.button(this,"连接帮助",0xffc5b6df,YujianUi.PANEL,v->connectionHelp());controlChrome.addView(help,new LinearLayout.LayoutParams(-1,dp(36)));LinearLayout chips=YujianUi.row(this);frameState=YujianUi.label(this,"画面：等待",11,0xffb1a5c4);lockState=YujianUi.label(this,"设备：待确认",11,0xffb1a5c4);chips.addView(frameState,new LinearLayout.LayoutParams(0,dp(30),1));chips.addView(lockState,new LinearLayout.LayoutParams(0,dp(30),1));controlChrome.addView(chips);root.addView(controlChrome);
        renderer=new SurfaceViewRenderer(this);renderEgl=EglBase.create();renderer.init(renderEgl.getEglBaseContext(),null);renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);renderer.setEnableHardwareScaler(true);
        FrameLayout area=new FrameLayout(this);videoArea=area;fitWidth=0;fitHeight=0;area.setBackgroundColor(Color.BLACK);area.addView(renderer,new FrameLayout.LayoutParams(-1,-1));View touch=new View(this);touch.setContentDescription("远端触摸控制区域");area.addView(touch,new FrameLayout.LayoutParams(-1,-1));root.addView(area,new LinearLayout.LayoutParams(-1,0,1));
        touch.setOnTouchListener(new View.OnTouchListener(){
            float x,y;long started;boolean valid;
            private float[] map(View v,float px,float py){RtcEngine r=session.rtc;if(r==null||!r.uiFrameReady()||r.remoteWidth<=0||r.remoteHeight<=0)return null;float scale=Math.min((float)v.getWidth()/r.remoteWidth,(float)v.getHeight()/r.remoteHeight),w=r.remoteWidth*scale,h=r.remoteHeight*scale,left=(v.getWidth()-w)/2,top=(v.getHeight()-h)/2;if(px<left||px>left+w||py<top||py>top+h)return null;return new float[]{(px-left)/w,(py-top)/h};}
            public boolean onTouch(View v,MotionEvent e){if(e.getPointerCount()>1){valid=false;return true;}float[] p=map(v,e.getX(),e.getY());if(e.getActionMasked()==MotionEvent.ACTION_DOWN){valid=p!=null;if(valid){x=p[0];y=p[1];started=SystemClock.elapsedRealtime();}return true;}if(e.getActionMasked()==MotionEvent.ACTION_CANCEL){valid=false;return true;}if(e.getActionMasked()==MotionEvent.ACTION_UP&&valid&&p!=null){long elapsed=SystemClock.elapsedRealtime()-started;float distance=Math.abs(p[0]-x)+Math.abs(p[1]-y);String action=distance>0.025f?"swipe":elapsed>500?"long":"tap";if(session.rtc!=null)session.rtc.input(action,x,y,p[0],p[1],elapsed);valid=false;v.performClick();}return true;}
        });
        controlTools=YujianUi.column(this);LinearLayout secure=YujianUi.row(this);secureActions=secure;Button wake=YujianUi.button(this,"唤醒屏幕",0xffb8a4ed,YujianUi.PANEL,v->{if(session.rtc!=null)session.rtc.input("wake",0,0,0,0,0);});secure.addView(wake,new LinearLayout.LayoutParams(0,dp(44),1));unlockAction=YujianUi.button(this,"输入密码解锁",Color.WHITE,YujianUi.PURPLE,v->securePinDialog());LinearLayout.LayoutParams up=new LinearLayout.LayoutParams(0,dp(44),1);up.leftMargin=dp(8);secure.addView(unlockAction,up);controlTools.addView(secure);
        LinearLayout bar=YujianUi.row(this);bar.setPadding(0,dp(10),0,0);navActions=new Button[3];int j=0;for(String[] item:new String[][]{{"返回","back"},{"主页","home"},{"任务","recents"}}){Button b=YujianUi.button(this,item[0],0xffc6bdd3,YujianUi.PANEL,v->{if(session.rtc!=null)session.rtc.input(item[1],0,0,0,0,0);});navActions[j++]=b;bar.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));}Button rotation=YujianUi.button(this,"横屏查看",0xffc6bdd3,YujianUi.PANEL,v->{int o=getResources().getConfiguration().orientation;setRequestedOrientation(o==android.content.res.Configuration.ORIENTATION_LANDSCAPE?android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);});bar.addView(rotation,new LinearLayout.LayoutParams(0,dp(48),1));Button more=YujianUi.button(this,"更多",0xffc6bdd3,YujianUi.PANEL,v->morePanel());bar.addView(more,new LinearLayout.LayoutParams(0,dp(48),1));controlTools.addView(bar);root.addView(controlTools);
        fullButton=YujianUi.button(this,"全屏",0xffb9a4f8,YujianUi.DARK,v->{fullscreen=!fullscreen;applyControlChrome();});root.addView(fullButton,new LinearLayout.LayoutParams(-1,dp(40)));applyControlChrome();handler.post(attachRenderer);updateUi();
        ControllerService.start(this);
    }
    private void applyControlChrome(){if(!displayingRemote)return;boolean landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;controlChrome.setVisibility(fullscreen||landscape?View.GONE:View.VISIBLE);secureActions.setVisibility(landscape?View.GONE:View.VISIBLE);controlTools.setVisibility(fullscreen?View.GONE:View.VISIBLE);fullButton.setText(fullscreen?"退出全屏":"全屏");getWindow().getDecorView().setSystemUiVisibility(fullscreen?View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0);}
    @Override public void onConfigurationChanged(android.content.res.Configuration c){super.onConfigurationChanged(c);if(displayingRemote)applyControlChrome();}
    private void connectionHelp(){String current=session.lastStatus;String hint=current.contains("Shizuku")||current.contains("激活")?"请在被控设备打开遇见，完成屏幕权限引导。":current.contains("离线")||current.contains("未在线")?"请检查被控设备联网，并在访问页开启待命。":current.contains("信任")||current.contains("绑定")&&current.contains("失效")?"信任关系已失效，请重新扫码或输入配对码绑定。":current.contains("已有会话")?"另一会话仍在使用此设备。请先正常断开；断网会话需等待恢复窗口结束。":"正在联系设备或恢复画面。你可以取消本次请求后重试，不必清除绑定。";new AlertDialog.Builder(this).setTitle("连接帮助").setMessage(hint).setPositiveButton("取消并返回",(d,w)->{session.stop("已取消本次连接",true);home();}).setNegativeButton("继续等待",null).show();}
    private void confirmDisconnect(){new AlertDialog.Builder(this).setTitle("断开本次会话？").setMessage("被控端已开启的待命不会关闭。").setPositiveButton("断开",(d,w)->{TrustedDevices.disconnectController(this,this::home);}).setNegativeButton("继续",null).show();}
    private void morePanel(){new AlertDialog.Builder(this).setTitle("更多").setItems(new String[]{"画质档位","连接诊断","查询解锁结果","输入密码解锁","刷新画面","返回设备页"},(d,w)->{if(w==0)chooseQuality();else if(w==1)new AlertDialog.Builder(this).setTitle("连接诊断").setMessage(session.lastDiagnostics.isEmpty()?session.lastStatus:session.lastDiagnostics).setPositiveButton("关闭",null).show();else if(w==2){if(session.rtc!=null)session.rtc.uiQueryUnlock();}else if(w==3)securePinDialog();else if(w==4){if(session.rtc!=null)session.rtc.mediaRefresh();}else home();}).show();}
    private void refreshPairCode(){
        if(session.authorized&&session.running){Toast.makeText(this,"会话正在使用，不刷新配对码",Toast.LENGTH_LONG).show();return;}
        if(session.running&&session.pairingPending){Toast.makeText(this,"请先处理当前控制请求",Toast.LENGTH_LONG).show();return;}
        long now=SystemClock.elapsedRealtime();if(now-lastPairRefresh<3000)return;lastPairRefresh=now;
        if(pairingQr!=null)pairingQr.dismiss();if(pairing!=null)pairing.setText("正在生成…");
        session.begin(getPreferences(0).getString("server",BuildConfig.DEFAULT_SERVER),true,"");
    }
    private void updatePairing(){
        if(!page.equals("host-pair")||pairExpiry==null)return;
        if(session.running&&!session.authorized&&session.pairingDeadline==0){pairExpiry.setText("正在生成配对码…");return;}
        long remaining=session.pairingRemaining();
        if(session.running&&session.authorized){pairExpiry.setText("会话已建立 · 配对码不再使用");pairRefresh.setEnabled(false);return;}
        pairRefresh.setEnabled(!session.pairingPending&&(!session.running||session.pairingDeadline>0));
        if(remaining>0&&session.running){pairExpiry.setText("配对码剩余 "+((remaining+999)/1000)+" 秒 · 过期后自动更新");}
        else {pairExpiry.setText("配对码已失效 · 可手动刷新");if(pairing!=null)pairing.setText("已过期");if(pairingQr!=null)pairingQr.dismiss();
            if(session.pairingDeadline>0&&remaining==0&&!session.pairingPending&&SystemClock.elapsedRealtime()-lastPairRefresh>15000)refreshPairCode();}
    }
    private void updateUi(){
        updatePairing();updateSetup();if(session==null)return;
        if(deviceState!=null)deviceState.setText(session.running&&!session.host?"当前会话 · "+(session.canOperate()?"控制就绪":"连接中"):TrustedDevices.bound(this,false)?"已绑定 · 连接时检查状态":"尚未绑定");
        if(hostState!=null){hostState.setText(!ActivatedCapturer.available()?"采集未激活":session.running&&session.host&&session.authorized?"正在共享":TrustedDevices.desired(this)?TrustedDevices.isOnline()?"在线待命":"待命连接中":"访问已关闭");captureState.setText(ActivatedCapturer.available()?"已激活":"未激活");trustState.setText(TrustedDevices.bound(this,true)?"已绑定":"未绑定");standbyState.setText(TrustedDevices.desired(this)?"已开启":"已关闭");}
        if(standbyState!=null)standbyState.setContentDescription("远程待命："+standbyState.getText());
        if(displayingRemote&&status!=null){RtcEngine r=session.rtc;status.setText(!session.running?session.lastStatus:session.lastStatus.startsWith("解锁")||session.lastStatus.startsWith("密码")?session.lastStatus.split("\n")[0]:session.canOperate()?"控制通道就绪":"正在连接 / 恢复");frameState.setText("画面："+(r!=null&&r.uiFrameReady()?"已收到新帧":"等待新帧"));lockState.setText("设备："+(r==null||!r.uiLockKnown()?"待确认":r.uiLocked()?"已锁定":"未锁定"));boolean input=session.canOperate()&&session.allowControl&&r!=null&&r.uiFrameReady();if(navActions!=null)for(Button b:navActions)b.setEnabled(input);if(unlockAction!=null){unlockAction.setText(r!=null&&!r.uiSecureLock()?"进入桌面":"输入密码解锁");unlockAction.setContentDescription(unlockAction.getText());unlockAction.setVisibility(r!=null&&r.uiLockKnown()&&!r.uiLocked()?View.GONE:View.VISIBLE);unlockAction.setEnabled(session.canOperate()&&session.trustedSession&&r!=null&&r.uiLockKnown()&&r.uiLocked()&&!r.uiUnlockPending());}}
        if(navigatingError()&&status!=null)status.setText(session.lastStatus.split("\n")[0]);
    }
    private boolean navigatingError(){String s=session.lastStatus;return displayingRemote&&session.running&&!session.authorized&&(!session.signalOnline)&&!s.startsWith("已收到");}
    private void securePinDialog(){
        final RtcEngine target=session.rtc;final String identity=session.sessionId;
        if(target==null||!session.trustedSession||!session.canOperate()){Toast.makeText(this,"请先连接已绑定设备",Toast.LENGTH_LONG).show();return;}
        if(!target.uiSecureLock()){target.input("dismiss-no-password",0,0,0,0,0);return;}
        EditText pin=new EditText(this);pin.setHint("设备数字锁屏密码");pin.setContentDescription("设备锁屏密码输入");pin.setSingleLine(true);
        pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setSaveEnabled(false);pin.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        pin.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(16)});
        LinearLayout box=YujianUi.column(this);box.setPadding(dp(22),dp(22),dp(22),dp(22));box.setBackground(YujianUi.gradient(0xff8f7cf0,YujianUi.PURPLE,22,this));pin.setTextColor(Color.WHITE);pin.setHintTextColor(0xffddd4ff);pin.setBackground(YujianUi.rounded(0x336654ae,12,this));pin.setPadding(dp(16),dp(14),dp(16),dp(14));box.addView(pin,new LinearLayout.LayoutParams(-1,-2));TextView note=YujianUi.label(this,"不保存 · 不自动重试",12,Color.WHITE);note.setGravity(Gravity.CENTER);LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,-2);np.topMargin=dp(16);box.addView(note,np);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("解锁设备").setMessage("系统可能隐藏密码页。仅支持4–16位数字PIN，由设备正常验证。").setView(box)
            .setNegativeButton("取消",null).setPositiveButton("发送并解锁",null).create();
        secureDialog=dialog;dialog.setOnDismissListener(d -> {pin.getText().clear();secureDialog=null;});dialog.show();dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        Button send=dialog.getButton(AlertDialog.BUTTON_POSITIVE);send.setEnabled(false);send.setText("正在准备解锁…");
        target.prepareUnlock(ok->{if(dialog.isShowing()){send.setEnabled(ok);send.setText(ok?"发送并解锁":"未就绪，请重开");}});
        send.setOnClickListener(v -> {
            android.text.Editable value=pin.getText();char[] secret=new char[value.length()];android.text.TextUtils.getChars(value,0,value.length(),secret,0);value.clear();
            boolean sent=session.rtc==target&&identity.equals(session.sessionId)&&target.submitPin(secret);java.util.Arrays.fill(secret,'\0');
            if(sent){dialog.dismiss();status("密码已加密发送，等待设备验证；不会自动重试");}
            else Toast.makeText(this,"未发送：请确认已连接、设备锁定及输入为4–16位数字",Toast.LENGTH_LONG).show();
        });
    }
    @Override public void status(String s){if(displayingRemote)updateUi();else if(status!=null)status.setText(s.split("\n")[0]);}
    @Override public void pair(String c){if(pairing!=null)pairing.setText(c.isEmpty()?"正在生成…":c);}
    @Override public void request(String label){
        if(isFinishing()||!session.running)return;
        final String requestedCode=session.code;
        if(requestDialog!=null)requestDialog.dismiss();
        LinearLayout consent=new LinearLayout(this);consent.setOrientation(LinearLayout.VERTICAL);consent.setPadding(dp(20),0,dp(20),0);
        CheckBox trust=new CheckBox(this);trust.setText("绑定为可信设备，允许以后无人值守连接（含锁屏；可随时撤销）");consent.addView(trust);
        requestDialog=new AlertDialog.Builder(this).setTitle("收到远程协助请求").setMessage(label+" 请求查看你的整个屏幕。允许操作后可执行点击、滑动、导航；你可以随时停止。").setView(consent)
            .setPositiveButton("允许操作",(d,w)->{if(!session.running||!requestedCode.equals(session.code))return;if(ControlAccessibilityService.current==null){Toast.makeText(this,"请先启用操作权限，再重新配对",Toast.LENGTH_LONG).show();session.reject();return;}if(trust.isChecked()&&!ActivatedCapturer.available()){Toast.makeText(this,"无人值守需要先激活Shizuku",Toast.LENGTH_LONG).show();session.reject();return;}session.trustRequested=trust.isChecked();capture(true);})
            .setNeutralButton("仅查看",(d,w)->{if(!session.running||!requestedCode.equals(session.code))return;session.trustRequested=trust.isChecked()&&ActivatedCapturer.available();capture(false);}).setNegativeButton("拒绝",(d,w)->{if(session.running&&requestedCode.equals(session.code))session.reject();}).setOnCancelListener(d->{if(session.running&&requestedCode.equals(session.code))session.reject();}).show();
    }
    private void capture(boolean control){
        pendingControl=control;
        if(ActivatedCapturer.available()){
            startForegroundService(new Intent(this,ActivatedService.class).putExtra("control",control));return;
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},2); return;
        }
        startProjectionRequest();
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code,permissions,result);
        if(code==2 && session.running) startProjectionRequest();
    }
    private void startProjectionRequest(){
        android.util.Log.i("RemoteAssist", "request screen capture");
        MediaProjectionManager manager=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent i=Build.VERSION.SDK_INT>=34?manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()):manager.createScreenCaptureIntent();
        startActivityForResult(i,100);
    }
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);com.google.zxing.integration.android.IntentResult scanned=com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(req,result,data);if(scanned!=null){String value=scanned.getContents();if(value==null)return;String prefix="yujian-pair:v1:";if(value.startsWith(prefix)&&value.substring(prefix.length()).matches("[0-9]{8}")){pairPage();code.setText(value.substring(prefix.length()));}else Toast.makeText(this,"不是有效的遇见配对码",Toast.LENGTH_LONG).show();return;}if(req==100){if(result==RESULT_OK&&data!=null){Intent service=new Intent(this,CaptureService.class).putExtra("projection",data).putExtra("control",pendingControl);startForegroundService(service);}else session.reject();}}
    @Override public void active(boolean control){ status(control?"会话已授权 · 可操作":"会话已授权 · 仅查看"); }
    @Override public void ended(String reason){if(requestDialog!=null)requestDialog.dismiss();if(secureDialog!=null)secureDialog.dismiss();status(reason);updateUi();}
    private void releaseRenderer(){displayingRemote=false;handler.removeCallbacks(attachRenderer);if(renderer!=null){if(session.rtc!=null)session.rtc.detachRenderer(renderer);renderer.release();renderer=null;}if(renderEgl!=null){renderEgl.release();renderEgl=null;}}
    @Override protected void onDestroy(){handler.removeCallbacks(uiTick);if(secureDialog!=null)secureDialog.dismiss();releaseRenderer();session.clearListener(this);android.util.Log.i("RemoteAssist","UI destroyed; session preserved="+session.running);super.onDestroy();}
    @Override public void onBackPressed(){if(fullscreen){fullscreen=false;applyControlChrome();return;}if(displayingRemote)confirmDisconnect();else if(!page.equals("home"))home();else super.onBackPressed();}
}
