package com.zorlu.salon;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class SalonMultiScreen {
    enum Layout {
        SIDE_BY_SIDE("Yan Yana",new float[][]{{0,0,.5f,1},{.5f,0,1,1}}),
        STACKED("Alt Alta",new float[][]{{0,0,1,.5f},{0,.5f,1,1}}),
        BIG_TOP("Büyük Üstte",new float[][]{{0,0,1,.58f},{0,.58f,.5f,1},{.5f,.58f,1,1}}),
        BIG_BOTTOM("Büyük Altta",new float[][]{{0,0,.5f,.42f},{.5f,0,1,.42f},{0,.42f,1,1}}),
        FOUR("Dört Eşit",new float[][]{{0,0,.5f,.5f},{.5f,0,1,.5f},{0,.5f,.5f,1},{.5f,.5f,1,1}}),
        BIG_THREE("Bir Büyük, Üç Küçük",new float[][]{{0,0,1,.60f},{0,.60f,1f/3,1},{1f/3,.60f,2f/3,1},{2f/3,.60f,1,1}});

        final String label;
        final RectF[] slots;
        Layout(String label,float[][] bounds){
            this.label=label;slots=new RectF[bounds.length];
            for(int i=0;i<bounds.length;i++)slots[i]=new RectF(bounds[i][0],bounds[i][1],bounds[i][2],bounds[i][3]);
        }
    }

    private static final ExecutorService CLEANUP=Executors.newFixedThreadPool(2);
    private final Activity activity;
    private final String userAgent;
    private final FrameLayout grid;
    private final List<Tile> tiles=new ArrayList<>();
    private Tile audible;
    private boolean closed, suspended;

    SalonMultiScreen(Activity activity,Layout layout,Consumer<Consumer<Library.Item>> pickChannel,String userAgent){
        this.activity=activity;
        this.userAgent=userAgent;
        grid=new FrameLayout(activity);grid.setBackgroundColor(Color.BLACK);
        for(int i=0;i<layout.slots.length;i++){
            Tile tile=new Tile(i+1,layout.slots.length<=2);
            tiles.add(tile);
            grid.addView(tile.frame,new FrameLayout.LayoutParams(1,1));
            tile.frame.setOnFocusChangeListener((view,focused)->{if(focused&&!closed)selectAudio(tile);});
            tile.frame.setOnClickListener(v->pickChannel.accept(item->{if(!closed)tile.setChannel(item);}));
        }
        grid.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
            if(r-l==or-ol&&b-t==ob-ot)return;
            for(int i=0;i<tiles.size();i++){
                RectF slot=layout.slots[i];
                int x=Math.round((r-l)*slot.left), y=Math.round((b-t)*slot.top);
                FrameLayout.LayoutParams box=new FrameLayout.LayoutParams(
                    Math.max(1,Math.round((r-l)*slot.right)-x-dp(4)),
                    Math.max(1,Math.round((b-t)*slot.bottom)-y-dp(4)),Gravity.TOP|Gravity.LEFT);
                box.leftMargin=x+dp(2);box.topMargin=y+dp(2);
                tiles.get(i).frame.setLayoutParams(box);
            }
        });
    }
    View view(){return grid;}
    void focusFirst(){if(!tiles.isEmpty())tiles.get(0).frame.requestFocus();}
    private int dp(int value){return Math.round(activity.getResources().getDisplayMetrics().density*value);}
    private void selectAudio(Tile selected){
        audible=selected;
        for(Tile tile:tiles)tile.applyAudio();
    }
    void setSuspended(boolean value){
        suspended=value;
        for(Tile tile:tiles){
            if(value){
                if(tile.player!=null){if(tile.pending==null)tile.pending=tile.channel;tile.stop();}
            }else if(!tile.stopping&&tile.player==null)tile.startPending();
        }
    }
    void close(){
        if(closed)return;
        closed=true;
        for(Tile tile:tiles)tile.stop();
    }

    private GradientDrawable background(int stroke){
        GradientDrawable bg=new GradientDrawable();bg.setColor(0xff201c26);
        bg.setCornerRadius(dp(8));bg.setStroke(dp(2),stroke);return bg;
    }
    private final class Tile {
        final FrameLayout frame=new FrameLayout(activity);
        final TextView label=new TextView(activity), status=new TextView(activity);
        LibVLC lib;
        MediaPlayer player;
        TileSurface surface;
        Library.Item channel, pending;
        boolean stopping;
        final boolean hardwareDecoder;

        Tile(int number,boolean hardwareDecoder){
            this.hardwareDecoder=hardwareDecoder;
            StateListDrawable border=new StateListDrawable();
            border.addState(new int[]{android.R.attr.state_focused},background(0xffffbf3f));
            border.addState(new int[0],background(0xff48404e));
            frame.setBackground(border);frame.setFocusable(true);frame.setFocusableInTouchMode(true);
            label.setTextColor(Color.WHITE);label.setTextSize(14);label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setPadding(dp(8),dp(5),dp(8),dp(5));label.setBackgroundColor(0xc91b1720);
            status.setTextColor(Color.WHITE);status.setTextSize(17);status.setGravity(Gravity.CENTER);
            status.setText("＋ Kanal Seç");
            frame.addView(status,new FrameLayout.LayoutParams(-1,-1));
            frame.addView(label,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            label.setText("Ekran "+number);
        }
        void applyAudio(){
            boolean selected=audible==this;
            if(player!=null)player.setVolume(selected?100:0);
            if(channel!=null)label.setText(channel.title()+(selected?" · Ses açık":" · Sessiz"));
        }
        void setChannel(Library.Item item){
            pending=item;
            if(player!=null||lib!=null)stop();
            else if(!stopping)startPending();
        }
        void startPending(){
            if(closed||suspended||stopping||pending==null)return;
            channel=pending;pending=null;
            status.setVisibility(View.VISIBLE);status.setText("Yayın açılıyor…");
            applyAudio();
            try{
                lib=new LibVLC(activity,new ArrayList<>());
                MediaPlayer current=new MediaPlayer(lib);player=current;
                surface=new TileSurface(current);
                FrameLayout.LayoutParams viewArea=new FrameLayout.LayoutParams(-1,-1);
                viewArea.setMargins(dp(2),dp(2),dp(2),dp(2));
                frame.addView(surface,0,viewArea);

                current.setEventListener(event->{
                    int type=event.type;
                    boolean frameReady=type==MediaPlayer.Event.Vout&&event.getVoutCount()>0;
                    activity.runOnUiThread(()->{
                        if(closed||player!=current)return;
                        if(frameReady)status.setVisibility(View.GONE);
                        if(type==MediaPlayer.Event.Playing)applyAudio();
                        if(type==MediaPlayer.Event.EncounteredError||type==MediaPlayer.Event.EndReached){
                            status.setVisibility(View.VISIBLE);status.setText("Yayın açılamadı · OK ile kanal seç");
                        }
                    });
                });
                Media media=new Media(lib,Uri.parse(channel.url()));
                try{
                    media.setHWDecoderEnabled(hardwareDecoder,false);
                    if(!hardwareDecoder)media.addOption(":avcodec-threads=1");
                    media.addOption(":network-caching=1200");
                    media.addOption(":http-user-agent="+userAgent);
                    current.setMedia(media);
                }
                finally{media.release();}
                applyAudio();
                surface.begin();
            }catch(RuntimeException|LinkageError error){
                status.setVisibility(View.VISIBLE);status.setText("Oynatıcı açılamadı");
                stop();
            }
        }
        void stop(){
            MediaPlayer old=player;player=null;
            LibVLC core=lib;lib=null;
            TileSurface oldSurface=surface;surface=null;
            if(old==null&&core==null)return;
            stopping=true;
            if(old!=null)old.setEventListener(null);
            CLEANUP.execute(()->{
                try{if(old!=null)old.stop();}
                finally{
                    activity.runOnUiThread(()->{
                        try{
                            if(old!=null&&old.getVLCVout().areViewsAttached())old.getVLCVout().detachViews();
                            if(oldSurface!=null){frame.removeView(oldSurface);oldSurface.releaseTexture();}
                            if(old!=null)old.release();
                        }finally{
                            if(core!=null)core.release();
                            stopping=false;startPending();
                        }
                    });
                }
            });
        }
        private final class TileSurface extends TextureView implements TextureView.SurfaceTextureListener {
            private final MediaPlayer owner;
            private SurfaceTexture texture;
            private Surface output;
            private boolean requested, started;

            TileSurface(MediaPlayer owner){
                super(activity);
                this.owner=owner;
                setSurfaceTextureListener(this);
            }
            void begin(){
                requested=true;
                if(isAvailable())onSurfaceTextureAvailable(getSurfaceTexture(),getWidth(),getHeight());
            }
            @Override public void onSurfaceTextureAvailable(SurfaceTexture available,int width,int height){
                texture=available;
                if(!requested||started||closed||player!=owner)return;
                output=new Surface(available);
                var video=owner.getVLCVout();
                video.setVideoSurface(output,null);
                video.attachViews();
                video.setWindowSize(width,height);
                started=true;
                if(!suspended)owner.play();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture ignored,int width,int height){
                if(started&&!closed&&player==owner)owner.getVLCVout().setWindowSize(width,height);
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture removed){
                // Keep the texture valid while VLC finishes stopping off the UI thread.
                if(removed!=texture)return true;
                if(!closed&&player==owner&&surface==this)stop();
                return false;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture ignored){}
            void releaseTexture(){
                if(output!=null){output.release();output=null;}
                if(texture!=null){texture.release();texture=null;}
            }
        }
    }
}
