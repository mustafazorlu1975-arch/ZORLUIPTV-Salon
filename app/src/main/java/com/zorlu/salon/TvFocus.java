package com.zorlu.salon;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;

final class TvFocus {
    private TvFocus(){}

    static Drawable outline(Context context,int fill,int corner){
        return over(context,rounded(context,fill,corner),corner);
    }

    static Drawable over(Context context,Drawable fill,int corner){
        GradientDrawable outer=rounded(context,Color.TRANSPARENT,corner);
        outer.setStroke(dp(context,4),Color.BLACK);
        GradientDrawable inner=rounded(context,Color.TRANSPARENT,Math.max(1,corner-2));
        inner.setStroke(dp(context,2),Color.WHITE);
        LayerDrawable layers=new LayerDrawable(new Drawable[]{fill,outer,inner});
        int inset=dp(context,1);
        layers.setLayerInset(2,inset,inset,inset,inset);
        layers.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
        return layers;
    }

    private static GradientDrawable rounded(Context context,int fill,int corner){
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(context,corner));
        return shape;
    }

    private static int dp(Context context,int value){
        return Math.round(value*context.getResources().getDisplayMetrics().density);
    }
}
