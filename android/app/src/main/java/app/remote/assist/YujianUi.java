package app.remote.assist;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

/** Native rendering of the supplied Yujian V4.1 design tokens. */
final class YujianUi {
    static final int PURPLE=Color.rgb(117,97,233), INK=Color.rgb(41,38,56), MUTED=Color.rgb(147,140,156), BG=Color.rgb(250,249,252), PEACH=Color.rgb(248,220,194), DARK=Color.rgb(18,16,23), PANEL=Color.rgb(33,27,44);
    static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}
    static GradientDrawable rounded(int color,int radius,Context c){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,radius));return d;}
    static GradientDrawable gradient(int a,int b,int radius,Context c){GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});d.setCornerRadius(dp(c,radius));return d;}
    static TextView label(Context c,String s,int size,int color){TextView t=new TextView(c);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setIncludeFontPadding(false);return t;}
    static Button button(Context c,String s,int color,int bg,View.OnClickListener action){Button b=new Button(c);b.setText(s);b.setTextSize(14);b.setAllCaps(false);b.setTextColor(color);b.setMinHeight(0);b.setMinimumHeight(0);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(c,12),0,dp(c,12),0);b.setBackground(rounded(bg,15,c));b.setOnClickListener(action);b.setContentDescription(s);return b;}
    static LinearLayout column(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.VERTICAL);return l;}
    static LinearLayout row(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    static View icon(Context c,String name,int color){return new View(c){final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);protected void onDraw(Canvas canvas){super.onDraw(canvas);canvas.save();canvas.scale(getWidth()/24f,getHeight()/24f);pen.setColor(color);pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(1.6f);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);Path path=new Path();if(name.equals("shield")){path.moveTo(12,2);path.lineTo(20,5);path.lineTo(20,12);path.cubicTo(20,17,12,22,12,22);path.cubicTo(12,22,4,17,4,12);path.lineTo(4,5);path.close();canvas.drawPath(path,pen);path.reset();path.moveTo(8,12);path.lineTo(11,15);path.lineTo(16,9);}else if(name.equals("check")){path.moveTo(5,12);path.lineTo(9,16);path.lineTo(19,6);}else if(name.equals("settings")){float[] v={12,3,14,6,18,5.7f,18.3f,9.7f,21,12,18.3f,14.3f,18,18.3f,14,18,12,21,10,18,6,18.3f,5.7f,14.3f,3,12,5.7f,9.7f,6,5.7f,10,6};path.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)path.lineTo(v[i],v[i+1]);path.close();canvas.drawCircle(12,12,3,pen);}else{canvas.drawRoundRect(3,5,21,19,2,2,pen);path.moveTo(18,11);path.lineTo(18,13);}canvas.drawPath(path,pen);canvas.restore();}};}
    static class Mountains extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Mountains(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        protected void onDraw(Canvas canvas){super.onDraw(canvas);canvas.save();float scale=Math.max(getWidth()/800f,getHeight()/500f);canvas.translate((getWidth()-800*scale)/2,(getHeight()-500*scale)/2);canvas.scale(scale,scale);
            p.setShader(new LinearGradient(0,0,0,500,new int[]{0xffe0cfdf,0xfff8dec8,0xffc0b6d5},new float[]{0,.5f,1},Shader.TileMode.CLAMP));canvas.drawRect(0,0,800,500,p);p.setShader(null);p.setColor(0xfffff0d1);canvas.drawCircle(660,127,31,p);
            mountain(canvas,0xffc7bed6,new float[]{-20,299,181,152,345,268,498,190,820,321});
            mountain(canvas,0xff9da6c6,new float[]{-20,342,130,240,304,335,471,268,664,313,840,256});
            mountain(canvas,0xff7888aa,new float[]{-20,405,192,296,402,414,560,323,820,410});
            mountain(canvas,0xff4d5a79,new float[]{-20,470,155,380,387,487,571,411,820,492});canvas.restore();
        }
        void mountain(Canvas c,int color,float[] v){Path path=new Path();path.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)path.lineTo(v[i],v[i+1]);path.lineTo(840,500);path.lineTo(-20,500);path.close();p.setColor(color);c.drawPath(path,p);}
    }
}
