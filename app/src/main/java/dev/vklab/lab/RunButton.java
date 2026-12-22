package dev.vklab.lab;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.widget.TextView;

/** The moving light marks activity. It stops repainting when the task pauses or ends. */
@android.annotation.SuppressLint("AppCompatCustomView")
final class RunButton extends TextView {
    private final Paint stroke=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix spin=new Matrix();
    private final float dp;
    private int glow;
    private boolean animate=true;

    RunButton(Context context){
        super(context);
        dp=getResources().getDisplayMetrics().density;
        setSingleLine(true);
        setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp*2.5f);
    }
    void setGlow(int color){
        if(glow==color)return;
        glow=color;
        updateStroke();
    }
    void animateGlow(boolean enabled){
        if(animate==enabled)return;
        animate=enabled;
        if(glow!=0)invalidate();
    }
    private void updateStroke(){
        int low=(glow&0xffffff)|0x42000000;
        stroke.setShader(glow==0?null:new SweepGradient(getWidth()/2f,getHeight()/2f,
            new int[]{low,low,glow,Color.WHITE,glow,low},new float[]{0,.54f,.89f,.95f,.98f,1}));
        invalidate();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        super.onSizeChanged(w,h,oldw,oldh);
        updateStroke();
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(glow==0)return;
        float phase=animate?(SystemClock.uptimeMillis()%1600L)*360f/1600:0;
        spin.setRotate(phase,getWidth()/2f,getHeight()/2f);
        stroke.getShader().setLocalMatrix(spin);
        float inset=1.6f*dp,radius=8.5f*dp;
        canvas.save();
        canvas.translate(getScrollX(),getScrollY());
        canvas.drawRoundRect(inset,inset,getWidth()-inset,getHeight()-inset,radius,radius,stroke);
        canvas.restore();
        if(animate&&isShown()&&getWindowVisibility()==VISIBLE)postInvalidateDelayed(50);
    }
}
