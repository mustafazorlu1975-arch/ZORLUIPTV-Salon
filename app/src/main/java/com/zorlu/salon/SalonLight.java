package com.zorlu.salon;
import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.os.*;
import android.provider.MediaStore;
import android.widget.Toast;

final class SalonLight {
    private final Activity host;
    private final View video;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private boolean enabled,cinema,closed,busy;
    private int tint=0xffb78c49;
    SalonLight(Activity a,View v){host=a;video=v;}
    void mode(boolean glow,boolean movie){
        enabled=glow;cinema=movie;
        ui.removeCallbacks(loop);
        draw();
        if(glow)ui.post(loop);
    }
    void close(){closed=true;ui.removeCallbacks(loop);}
    private void draw(){
        if(!enabled&&!cinema){video.setForeground(null);return;}
        GradientDrawable border=new GradientDrawable();
        int unit=Math.max(1,Math.round(video.getResources().getDisplayMetrics().density));
        border.setStroke(unit*(cinema?5:3),cinema?0xffba904f:tint);
        video.setForeground(border);
    }
    private final Runnable loop=new Runnable(){public void run(){
        if(closed||!enabled)return;
        if(video.isShown()&&host.hasWindowFocus()&&!busy)copy(false);
        ui.postDelayed(this,1600);
    }};
    private SurfaceView surface(View v){
        if(v instanceof SurfaceView s&&s.isShown()&&s.getHolder().getSurface().isValid())return s;
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++){
            SurfaceView s=surface(g.getChildAt(i));if(s!=null)return s;
        }
        return null;
    }
    private void note(String msg){if(!closed)Toast.makeText(host,msg,Toast.LENGTH_SHORT).show();}
    void copy(boolean save){
        SurfaceView s=surface(video);
        if(closed||busy||Build.VERSION.SDK_INT<24||save&&Build.VERSION.SDK_INT<29||s==null||
           (host.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0){
            if(save)note("Kare alınamadı · Android 10+ ve izinli yayın gerekir");return;
        }
        Rect r=s.getHolder().getSurfaceFrame();
        double scale=Math.min(1,1920d/Math.max(1,Math.max(r.width(),r.height())));
        Bitmap b=Bitmap.createBitmap(save?Math.max(1,(int)(r.width()*scale)):8,save?Math.max(1,(int)(r.height()*scale)):8,Bitmap.Config.ARGB_8888);
        busy=true;
        try{PixelCopy.request(s,b,result->{
            busy=false;
            if(closed||result!=PixelCopy.SUCCESS){b.recycle();if(save)note("Görüntü alınamadı");return;}
            if(save){new Thread(()->write(b),"SalonFrame").start();return;}
            int red=0,green=0,blue=0;
            for(int i=0;i<64;i++){int p=b.getPixel(i%8,i/8);red+=Color.red(p);green+=Color.green(p);blue+=Color.blue(p);}
            tint=Color.rgb(40+red/80,40+green/80,40+blue/80);b.recycle();draw();
        },ui);}catch(RuntimeException e){busy=false;b.recycle();if(save)note("Görüntü alınamadı");}
    }
    private void write(Bitmap image){
        var resolver=host.getContentResolver();
        android.net.Uri uri=null;
        try{
            var values=new android.content.ContentValues();
            values.put("_display_name","Salon-"+System.currentTimeMillis()+".jpg");
            values.put("mime_type","image/jpeg");values.put("is_pending",1);
            uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
            if(uri==null)throw new java.io.IOException();
            try(var out=resolver.openOutputStream(uri)){if(out==null||!image.compress(Bitmap.CompressFormat.JPEG,95,out))throw new java.io.IOException();}
            values.clear();values.put("is_pending",0);
            if(resolver.update(uri,values,null,null)!=1)throw new java.io.IOException();
            ui.post(()->note("Kare galeriye kaydedildi"));
        }catch(Exception e){
            if(uri!=null)try{resolver.delete(uri,null,null);}catch(Exception ignored){}
            ui.post(()->note("Kayıt başarısız"));
        }finally{image.recycle();}
    }
}