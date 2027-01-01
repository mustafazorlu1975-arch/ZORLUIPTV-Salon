package com.zorlu.salon;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.graphics.Rect;
import android.graphics.RectF;
import android.widget.ImageView;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;

final class TvFocus {
    private TvFocus(){}

    // One ring above the focused control, including controls that draw their own backgrounds.
    static void watch(SalonActivity host){
        View root=host.getWindow().getDecorView();
        var prefs=host.getSharedPreferences("salon",0);
        Rect rect=new Rect();
        RectF imageBox=new RectF();
        int[] origin=new int[2];
        GradientDrawable glow=rounded(host,0,10),edge=rounded(host,0,9);
        LayerDrawable ring=new LayerDrawable(new Drawable[]{glow,edge});
        int pad=dp(host,2);
        ring.setLayerInset(1,pad,pad,pad,pad);
        root.getOverlay().add(ring);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((old,next)->{
            if(old!=null)old.animate().scaleX(1).scaleY(1).setDuration(110).start();
            if(next!=null&&next.getWidth()<root.getWidth()*.6f&&!(next instanceof android.widget.EditText))
                next.animate().scaleX(1.035f).scaleY(1.035f).setDuration(110).start();
            int stroke=dp(host,2+SalonOptions.option(prefs,"ringWidth",1,3));
            glow.setStroke(stroke+pad,0x9934e9ec);
            edge.setStroke(stroke,new int[]{0xffffd358,0xff41fff5,Color.WHITE}[SalonOptions.option(prefs,"ringColor",0,3)]);
        });
        root.getViewTreeObserver().addOnPreDrawListener(()->{
            View target=root.findFocus();
            if(target instanceof android.widget.AdapterView<?> grid&&grid.getSelectedView()!=null)target=grid.getSelectedView();
            if(target==null||target==root||host.videoFocus(target)||root.isInTouchMode()||!target.getGlobalVisibleRect(rect))rect.setEmpty();
            else if(android.os.Build.VERSION.SDK_INT>=29&&target instanceof ImageView image&&image.getDrawable()!=null){
                imageBox.set(image.getDrawable().getBounds());
                image.getImageMatrix().mapRect(imageBox);
                imageBox.offset(image.getPaddingLeft(),image.getPaddingTop());
                android.graphics.Matrix matrix=new android.graphics.Matrix();
                target.transformMatrixToGlobal(matrix);
                matrix.mapRect(imageBox);
                root.getLocationOnScreen(origin);
                imageBox.offset(-origin[0],-origin[1]);
                rect.intersect(Math.round(imageBox.left),Math.round(imageBox.top),Math.round(imageBox.right),Math.round(imageBox.bottom));
            }
            if(!rect.isEmpty())rect.inset(-pad,-pad);
            if(!ring.getBounds().equals(rect))ring.setBounds(rect);
            return true;
        });
    }

    static Drawable outline(Context context,int fill,int corner){
        return over(context,rounded(context,fill,corner),corner);
    }

    static Drawable over(Context context,Drawable fill,int corner){
        GradientDrawable outer=rounded(context,Color.TRANSPARENT,corner);
        outer.setStroke(dp(context,5),0xb520f5ee);
        GradientDrawable inner=rounded(context,Color.TRANSPARENT,Math.max(1,corner-2));
        inner.setStroke(dp(context,3),0xffffcd56);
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
