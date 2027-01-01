package com.zorlu.salon;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

final class SalonTicker extends View {
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float speed,gap;
    private String value="Yükleniyor";
    private float textWidth;
    private long start;

    SalonTicker(Context context,int color,int dpPerSecond){
        super(context);
        float density=getResources().getDisplayMetrics().density;
        var prefs=context.getSharedPreferences("salon",0);
        boolean score=dpPerSecond==30;
        speed=density*(score?15+15*SalonOptions.option(prefs,"scoreSpeed",1,3):dpPerSecond);
        gap=density*28;
        ink.setColor(color);
        ink.setTextSize((score?9+2*SalonOptions.option(prefs,"scoreFont",1,3):11)*getResources().getDisplayMetrics().scaledDensity);
        ink.setTypeface(Typeface.DEFAULT_BOLD);
        setValue(value);
    }

    void setValue(String value){
        if(value.equals(this.value)&&textWidth>0)return;
        this.value=value;
        textWidth=ink.measureText(value);
        start=SystemClock.uptimeMillis();
        setContentDescription(value);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        float baseline=(getHeight()-ink.ascent()-ink.descent())/2;
        if(textWidth<=getWidth()||!android.animation.ValueAnimator.areAnimatorsEnabled()){
            canvas.drawText(value,0,baseline,ink);
            return;
        }
        float cycle=textWidth+gap;
        float offset=((SystemClock.uptimeMillis()-start)*speed/1000)%cycle;
        canvas.drawText(value,-offset,baseline,ink);
        canvas.drawText(value,cycle-offset,baseline,ink);
        if(isShown()&&getWindowVisibility()==VISIBLE)postInvalidateOnAnimation();
    }

    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(visibility==VISIBLE)invalidate();
    }
}