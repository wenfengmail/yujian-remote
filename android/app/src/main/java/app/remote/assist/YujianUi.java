package app.remote.assist;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

/** Native rendering of the supplied Yujian V2.2 design tokens. */
final class YujianUi {
    static final int PURPLE=Color.rgb(117,97,233), INK=Color.rgb(41,38,56), MUTED=Color.rgb(137,134,145), BG=Color.rgb(250,249,252), PEACH=Color.rgb(248,220,194), DARK=Color.rgb(18,16,23), PANEL=Color.rgb(33,27,44);
    static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}
    static GradientDrawable rounded(int color,int radius,Context c){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,radius));return d;}
    static GradientDrawable gradient(int a,int b,int radius,Context c){GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});d.setCornerRadius(dp(c,radius));return d;}
    static TextView label(Context c,String s,int size,int color){TextView t=new TextView(c);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setIncludeFontPadding(false);return t;}
    static Button button(Context c,String s,int color,int bg,View.OnClickListener action){Button b=new Button(c);b.setText(s);b.setTextSize(14);b.setAllCaps(false);b.setTextColor(color);b.setMinHeight(0);b.setMinimumHeight(0);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(c,12),0,dp(c,12),0);b.setBackground(rounded(bg,15,c));b.setOnClickListener(action);b.setContentDescription(s);return b;}
    static LinearLayout column(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.VERTICAL);return l;}
    static LinearLayout row(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    static class Mountains extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Mountains(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        protected void onDraw(Canvas canvas){super.onDraw(canvas);canvas.save();float sx=getWidth()/600f,sy=getHeight()/900f;canvas.scale(sx,sy);
            p.setShader(new LinearGradient(0,0,0,900,new int[]{0xffe7d7e6,0xfff9e0c7,0xffc3c6df},new float[]{0,.48f,1},Shader.TileMode.CLAMP));canvas.drawRect(0,0,600,900,p);p.setShader(null);p.setColor(0xffffedce);canvas.drawCircle(454,273,33,p);
            mountain(canvas,0xffd1c6d7,new float[]{-70,451,127,309,283,419,430,327,675,449});
            mountain(canvas,0xffadb0ce,new float[]{-30,493,145,390,286,464,384,425,650,540});
            mountain(canvas,0xff8e9fbe,new float[]{-20,510,99,456,227,538,344,475,629,598});
            mountain(canvas,0xff7685a3,new float[]{-20,594,110,524,325,652,479,550,640,612});
            mountain(canvas,0xff617696,new float[]{-30,705,140,573,313,718,423,674,668,794});
            mountain(canvas,0xff41465b,new float[]{-30,830,121,731,237,780,460,887,650,839});canvas.restore();
        }
        void mountain(Canvas c,int color,float[] v){Path path=new Path();path.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)path.lineTo(v[i],v[i+1]);path.lineTo(650,900);path.lineTo(-70,900);path.close();p.setColor(color);c.drawPath(path,p);}
    }
}
