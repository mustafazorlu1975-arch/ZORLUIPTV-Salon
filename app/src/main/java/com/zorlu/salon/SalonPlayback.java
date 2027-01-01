package com.zorlu.salon;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;
import java.util.List;

final class SalonPlayback {
    private record Attempt(String uri, boolean vlc) {}
    private final Activity activity;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final FrameLayout frame;
    private final TextView status;
    private final List<Attempt> attempts=new ArrayList<>();
    private final boolean live;
    private final String audioKey;
    private SalonLight light;
    private final long began=android.os.SystemClock.elapsedRealtime();
    private long startup=-1;
    private int stalls;
    private boolean commercial,cinema;
    private List<Library.Program> guideData;
    private final Runnable adCheck=new Runnable(){
        public void run(){
            if(closed||!live)return;
            boolean ad=false;
            if(preferences.getBoolean("adQuiet",false)){
                long now=System.currentTimeMillis();
                for(var p:guideData)if(p.start()<=now&&p.end()>now&&SalonRules.commercial(p.title())){ad=true;break;}
            }
            if(commercial!=ad){commercial=ad;applyAudioProfile();}
            timer.postDelayed(this,4000);
        }
    };
    void refreshLight(){
        if(isTvLivePlayback()){light.mode(false,false);return;}
        light.mode(preferences.getBoolean("glow",false)&&!cinema,cinema);
    }
    void cinema(){
        cinema=!cinema;refreshLight();
        if(cinema)setControlsVisible(false);else showControls();
    }
    void snapshot(){if(connected)light.copy(true);else message("Kare","Yayın hazır değil");}
    String health(){
        String size="Ölçülmedi";
        if(exo!=null&&exo.getVideoSize().height>0)size=exo.getVideoSize().width+" × "+exo.getVideoSize().height;
        else if(vlc!=null&&vlc.getCurrentVideoTrack()!=null){
            var track=vlc.getCurrentVideoTrack();size=track.width+" × "+track.height;
        }
        return title+"\n"+(connected?"Bağlı":"Bağlı değil")+" · "+(exo!=null?"ExoPlayer":vlc!=null?"VLC":"—")
            +"\nGörüntü  "+size+"\nİlk bağlantı  "+(startup<0?"—":startup+" ms")
            +"\nDeneme  "+(index+1)+(exo!=null?"\nTamponlama  "+stalls:"")+(commercial?"\nReklam sesi kısıldı":"");
    }
    private void saveLanguage(androidx.media3.common.TrackSelectionOverride t,boolean audio){
        if(!live||t.trackIndices.isEmpty())return;
        String lang=t.mediaTrackGroup.getFormat(t.trackIndices.get(0)).language;
        var edit=preferences.edit();
        if(!audio)edit.putBoolean("off:"+audioKey,false);
        edit.putString((audio?"audio:":"sub:")+audioKey,lang).apply();
    }
    private void restoreTracks(){
        if(!live)return;
        if(exo!=null){
            var params=exo.getTrackSelectionParameters().buildUpon();
            String a=preferences.getString("audio:"+audioKey,null),s=preferences.getString("sub:"+audioKey,null);
            if(a!=null)params.setPreferredAudioLanguage(a);
            if(s!=null)params.setPreferredTextLanguage(s);
            if(preferences.contains("off:"+audioKey))params.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,preferences.getBoolean("off:"+audioKey,false));
            exo.setTrackSelectionParameters(params.build());
        }
        if(vlc!=null){
            if(preferences.contains("va:"+audioKey))vlc.setAudioTrack(preferences.getInt("va:"+audioKey,-1));
            if(preferences.contains("vs:"+audioKey))vlc.setSpuTrack(preferences.getInt("vs:"+audioKey,-1));
        }
    }
    private void applyAudioProfile(){
        int level=live?Math.max(0,Math.min(100,preferences.getInt(audioKey,100))):100;
        if(commercial)level/=5;
        if(exo!=null)exo.setVolume(level/100f);
        if(vlc!=null){
            vlc.setVolume(level);
            vlc.setAudioDelay(preferences.getInt("delay:"+audioKey,0)*1000L);
        }
    }
    private void audioProfile(boolean delay){
        if(delay&&vlc==null){message("Ses senkronu","Bu ayar VLC oynatıcıda kullanılabilir.");return;}
        int[] values=delay?new int[]{-500,-300,-200,-100,-50,0,50,100,200,300,500}:new int[]{0,10,20,30,40,50,60,70,80,90,100};
        String key=delay?"delay:"+audioKey:audioKey;
        String[] labels=new String[values.length];int current=-1;
        for(int i=0;i<values.length;i++){
            labels[i]=delay?values[i]+" ms":"%"+values[i];
            if(values[i]==preferences.getInt(key,delay?0:100))current=i;
        }
        new android.app.AlertDialog.Builder(activity).setTitle(delay?"Ses gecikmesi • VLC":"Kanal ses düzeyi")
            .setSingleChoiceItems(labels,current,(d,i)->{
                preferences.edit().putInt(key,values[i]).apply();applyAudioProfile();d.dismiss();
            }).show();
    }
    private final boolean phoneMode;
    private final Library.Source source;
    private final android.content.SharedPreferences preferences;
    private final String title;
    private int index=-1;
    private long resumeAt;
    Runnable episodeEnd=()->{};
    private long sampleBytes=-1,sampleTime;
    private void updateRate(){
        long now=android.os.SystemClock.elapsedRealtime();
        long bytes=android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid());
        int h=exo==null?0:exo.getVideoSize().height;
        String rate=sampleBytes>=0&&bytes>=sampleBytes&&now>sampleTime?
            String.format(java.util.Locale.getDefault(),"Uygulama  %.1f Mbps",0.008*(bytes-sampleBytes)/(now-sampleTime)):"";
        String buffer="";
        if(live&&exo!=null){
            if(exo.getPlaybackState()==Player.STATE_BUFFERING)buffer=" • Tamponlanıyor";
            else if(exo.getPlaybackState()==Player.STATE_READY)buffer=" • Tampon "+exo.getTotalBufferedDuration()/1000+" sn";
        }
        engine.setText((h>0?h+"p   ":"")+rate+buffer);
        sampleTime=now;sampleBytes=bytes;
    }
    private ExoPlayer exo;
    private PlayerView exoView;
    private LibVLC lib;
    private MediaPlayer vlc;
    private VLCVideoLayout vlcView;
    private Runnable deadline;
    private boolean closed, paused;
    private int serial;
    private final TextView engine;
    private final LinearLayout header, dock, channelBanner;
    private final Runnable hideControls=this::autoHideControls;
    private void autoHideControls(){
        if(phoneMode&&live&&channelPanel!=null&&channelPanel.isShown()&&frame.getHeight()>frame.getWidth()
                &&!activity.isInPictureInPictureMode()&&!controlsLocked&&controlsVisible()){
            if(!playbackFailed&&!paused)pauseButton.setVisibility(View.INVISIBLE);
            return;
        }
        setControlsVisible(false);
    }
    private final Runnable hidePopup=()->{if(this.trackMenu!=null)this.trackMenu.dismiss();};
    private final PlaybackAttempts retries=new PlaybackAttempts();
    private Runnable pendingRetry;
    private int automaticVlcTrack=-1;
    private int decoderMode;
    private final int bufferLevel, seekSeconds, panelMillis, windowScale;
    private final int clockMode;
    private final android.widget.TextClock clock;
    private final float textFactor;
    private final boolean hideInitialSubtitles;
    private int scaleMode, manualQuality, preferredQuality;
    private final FrameLayout video;
    private final LinearLayout playbackButtonRow;
    private final View timeline;
    private final TextView controlHint;
    private View hintOwner;
    private boolean playbackFailed, sourceMissing;
    private final TextView qualityButton;
    private final TextView pauseButton;
    private android.widget.ListView channelPanel;
    private int channelPanelPosition;
    private android.widget.PopupWindow trackMenu;
    private TextView unlockButton;
    private boolean controlsLocked;
    private int channelPanelOpeningKey=KeyEvent.KEYCODE_UNKNOWN;
    private final float initialBrightness;
    private long lastPosition=-1, lastAdvance;
    private void checkLiveProgress(){
        if(!isTvLivePlayback()||!connected||paused||waitingForForegroundPlayback||deadline!=null){
            lastPosition=-1;
            return;
        }
        long now=android.os.SystemClock.elapsedRealtime(), current=position();
        if(lastPosition!=current){
            lastPosition=current;
            lastAdvance=now;
        }else if(now-lastAdvance>=15000){
            android.util.Log.w("SalonPlayback","Live position stalled for 15s");
            failed(serial);
        }
    }
    private boolean connected;
    private boolean waitingForForegroundPlayback;

    SalonPlayback(Activity activity,Library.Item item,Library.Source source,long resume,List<Library.Program> schedule,
                  int mode,boolean phoneMode,View brand,java.util.function.Function<Boolean,View> navigation,
                  Runnable rotate,Runnable back,List<Library.Item> channels,java.util.function.Consumer<Library.Item> openChannel,java.util.function.IntConsumer changeItem,Runnable guide,
                  Runnable channelList,Runnable episodes,java.util.function.BiConsumer<android.widget.ImageView,String> loadLogo,
                  java.util.function.BiConsumer<android.widget.ImageView,String> loadLargeLogo,
                  java.util.function.Function<Library.Item,String> channelTitle,Runnable recordScreen){
        this.activity=activity;
        this.phoneMode=phoneMode;
        this.source=source;
        initialBrightness=activity.getWindow().getAttributes().screenBrightness;
        live=item.kind()==0;
        title=item.title();
        resumeAt=resume;
        String original=item.url();
        audioKey=((SalonActivity)activity).viewerPrefix()+"level:"+java.util.UUID.nameUUIDFromBytes(original.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String alternative=null;
        if(live&&source!=null&&!source.user().isEmpty()&&original.startsWith(source.address()+"/live/")){
            if(original.endsWith(".m3u8"))alternative=original.substring(0,original.length()-5)+".ts";
            else if(original.endsWith(".ts"))alternative=original.substring(0,original.length()-3)+".m3u8";
        }
        preferences=activity.getSharedPreferences("salon",android.content.Context.MODE_PRIVATE);
        boolean preferVlc=preferences.getInt(engineKey(),live?0:1)==0;
        preferredQuality=preferences.getInt(qualityKey(),0);
        scaleMode=SalonOptions.option(preferences,"defaultScale",0,SalonOptions.SCALES.length);
        if(live)scaleMode=SalonOptions.option(preferences,"aspect:"+audioKey,scaleMode,SalonOptions.SCALES.length);
        windowScale=SalonOptions.option(preferences,"windowScale",0,SalonOptions.SCALES.length);
        decoderMode=SalonOptions.decoder(preferences);
        if(live)preferVlc=LiveEnginePolicy.vlcFirst(vlcAvailable(),decoderMode,
                preferences.getInt(engineKey(),-1),preferences.getInt("videoEngine:"+audioKey,-1),title);
        else if(decoderMode!=1)preferVlc=false;
        int selectedBuffer=SalonOptions.buffer(preferences);
        bufferLevel=live&&activity instanceof SalonActivity host&&host.lightMode()?Math.min(1,selectedBuffer):selectedBuffer;
        seekSeconds=SalonOptions.SEEK_SECONDS[SalonOptions.option(preferences,"seekStep",0,SalonOptions.SEEK_SECONDS.length)];
        panelMillis=SalonOptions.INFO_SECONDS[SalonOptions.option(preferences,"infoDuration",2,SalonOptions.INFO_SECONDS.length)]*1000;
        clockMode=SalonOptions.option(preferences,mode==2?"clockSeries":mode==1?"clockFilm":"clockLive",2,SalonOptions.CLOCK_MODES.length);
        int clockPosition=SalonOptions.option(preferences,"clockPosition",0,SalonOptions.CLOCK_POSITIONS.length);
        textFactor=SalonOptions.textFactor(preferences);
        hideInitialSubtitles=preferences.getBoolean("hideInitialSubtitles",false);
        attempts.add(new Attempt(original,vlcAvailable()&&preferVlc));
        if(vlcAvailable())attempts.add(new Attempt(original,!preferVlc));
        if(alternative!=null){
            attempts.add(new Attempt(alternative,vlcAvailable()&&preferVlc));
            if(vlcAvailable())attempts.add(new Attempt(alternative,!preferVlc));
        }
        if(live&&!item.adult()&&!SalonRules.base(title).isBlank()){
            int variants=0;
            for(var ch:channels){
                if(ch.adult()||ch.url().isBlank()||!ch.group().equals(item.group())||!SalonRules.base(ch.title()).equals(SalonRules.base(title)))continue;
                boolean duplicate=false;
                for(var x:attempts)if(x.uri().equals(ch.url()))duplicate=true;
                if(duplicate)continue;
                attempts.add(new Attempt(ch.url(),false));
                if(vlcAvailable())attempts.add(new Attempt(ch.url(),true));
                if(++variants==2)break;
            }
        }
        frame=new FrameLayout(activity);
        frame.setBackgroundColor(Color.BLACK);
        controlHint=label("",11);
        controlHint.setGravity(Gravity.CENTER);
        controlHint.setPadding(dp(9),dp(4),dp(9),dp(4));
        var hintBackground=new android.graphics.drawable.GradientDrawable();
        hintBackground.setColor(0xfa101922);
        hintBackground.setCornerRadius(dp(6));
        hintBackground.setStroke(dp(1),0xff8193a1);
        controlHint.setBackground(hintBackground);
        controlHint.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        controlHint.setVisibility(View.GONE);
        video=new FrameLayout(activity);
        light=new SalonLight(activity,video);refreshLight();
        guideData=schedule;
        if(live)timer.post(adCheck);
        FrameLayout.LayoutParams videoArea=new FrameLayout.LayoutParams(-1,-1);
        frame.addView(video,videoArea);
        status=label("",19);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(18),dp(12),dp(18),dp(12));
        status.setBackgroundColor(0xd61a191a);
        frame.addView(status,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        header=new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(12),dp(4),dp(12),dp(5));
        header.setBackground(new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xc0071019,0x16071019}));
        boolean narrow=activity.getResources().getConfiguration().screenWidthDp<580;
        LinearLayout top=new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        if(narrow)top.setOrientation(LinearLayout.VERTICAL);
        top.addView(brand,new LinearLayout.LayoutParams(phoneMode?dp(134):-2,dp(36)));
        top.addView(iconNavigation(navigation.apply(narrow)),narrow?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
        if(clockMode!=0&&clockPosition==0)top.setPadding(0,0,dp(72),0);
        header.addView(top,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout headingRow=new LinearLayout(activity);headingRow.setGravity(Gravity.CENTER_VERTICAL);
        if(!isTvLivePlayback())header.addView(headingRow,new LinearLayout.LayoutParams(-1,dp(34)));
        addControl(headingRow,"←","Geri",back);
        TextView heading=label(title+(live?"   ● "+SalonLanguage.text(activity,"CANLI"):""),15);
        heading.setGravity(Gravity.CENTER_VERTICAL);heading.setPadding(dp(10),0,0,0);
        heading.setSingleLine(true);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.setTypeface(null,android.graphics.Typeface.BOLD);
        if(live){
            android.text.SpannableString styled=new android.text.SpannableString(heading.getText());
            styled.setSpan(new android.text.style.ForegroundColorSpan(0xffff5546),title.length(),styled.length(),0);
            heading.setText(styled);
        }
        headingRow.addView(heading,new LinearLayout.LayoutParams(0,-1,1));
        clock=new android.widget.TextClock(activity);
        clock.setFormat12Hour("HH:mm");clock.setFormat24Hour("HH:mm");
        clock.setTextColor(Color.WHITE);clock.setTextSize(15*textFactor);clock.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable clockBadge=new android.graphics.drawable.GradientDrawable();
        clockBadge.setColor(0xd9071827);clockBadge.setCornerRadius(dp(8));clockBadge.setStroke(dp(1),0xff365d6d);
        clock.setBackground(clockBadge);
        frame.addView(header,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        int clockGravity=switch(clockPosition){case 1->Gravity.LEFT;case 2->Gravity.CENTER_HORIZONTAL;default->Gravity.RIGHT;};
        FrameLayout.LayoutParams clockSlot=new FrameLayout.LayoutParams(dp(64),dp(27),Gravity.TOP|clockGravity);
        clockSlot.setMargins(dp(12),dp(42),dp(12),0);
        frame.addView(clock,clockSlot);
        if(clockMode!=0){
            if(clockPosition==0)heading.setPadding(dp(10),0,dp(70),0);
            if(clockPosition==1)headingRow.setPadding(dp(70),0,0,0);
        }
        if(clockMode==0)clock.setVisibility(View.GONE);
        headingRow.addOnLayoutChangeListener((view,l,t,r,b,oldL,oldT,oldR,oldB)->{
            int clockTop=clockPosition==0?top.getTop():t+(b-t-dp(27))/2;
            if(clockSlot.topMargin!=clockTop){clockSlot.topMargin=clockTop;clock.setLayoutParams(clockSlot);}
            if(clockMode!=0&&clockPosition==2){
                int inset=Math.max(0,(r-l)/2-dp(3));
                if(heading.getPaddingRight()!=inset)heading.setPadding(dp(10),0,inset,0);
            }
        });
        video.addOnLayoutChangeListener((view,l,t,r,b,oldL,oldT,oldR,oldB)->{
            if(r-l!=oldR-oldL||b-t!=oldB-oldT)applyScale();
        });

        dock=new LinearLayout(activity);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(dp(narrow?10:20),dp(7),dp(narrow?10:20),dp(7));
        dock.setBackground(new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00071019,0xf2071019}));
        LinearLayout info=new LinearLayout(activity);
        info.setGravity(Gravity.CENTER_VERTICAL);
        dock.addView(info);
        LinearLayout labels=new LinearLayout(activity);labels.setOrientation(LinearLayout.VERTICAL);
        info.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        TextView now=label(live?"Şimdi · Yayın bilgisi yok":title,12);
        now.setSingleLine(true);now.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(live)labels.addView(now);
        TextView following=label(live?"Sırada · Yayın bilgisi yok":"",10);
        following.setSingleLine(true);following.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(following);
        engine=label("",10);labels.addView(engine);
        android.widget.ProgressBar progress=live
            ?new android.widget.ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal)
            :new android.widget.SeekBar(activity);
        progress.setMax(1000);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(accent(2,0xffffb524)));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff20d8de));
        if(progress instanceof android.widget.SeekBar seekBar){
            seekBar.setContentDescription("Oynatma konumu");
            seekBar.setThumbTintList(android.content.res.ColorStateList.valueOf(accent(2,0xffffb524)));
            seekBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                @Override public void onProgressChanged(android.widget.SeekBar bar,int value,boolean fromUser){
                    if(fromUser&&duration()>0){seek(duration()*value/1000-position());showControls();}
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar bar){timer.removeCallbacks(hideControls);}
                @Override public void onStopTrackingTouch(android.widget.SeekBar bar){showControls();}
            });
        }
        dock.addView(progress,new LinearLayout.LayoutParams(-1,dp(live?5:20)));
        timeline=progress;
        LinearLayout controls=new LinearLayout(activity);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        dock.addView(controls,new LinearLayout.LayoutParams(-1,dp(44)));
        LinearLayout transport=new LinearLayout(activity),tools=new LinearLayout(activity),extra=new LinearLayout(activity);
        for(LinearLayout row:new LinearLayout[]{transport,tools,extra})row.setGravity(Gravity.CENTER);
        TextView record=control("●","Ekran Kaydı");
        record.setTextColor(0xffff3645);
        addIconButton(tools,record,view->recordScreen.run());
        addIconButton(tools,iconButton("TV Yansıtma","player_cast"),view->openCastSettings());
        addIconButton(tools,iconButton("Ses ve Altyazı","player_language","player_subtitles"),this::chooseAudioAndSubtitles);
        qualityButton=iconButton("Kalite","film_monitor");
        addIconButton(tools,qualityButton,view->chooseQuality());
        addIconButton(tools,iconButton("Oynatıcı değiştir","player_switch"),view->openEngineMenu(view,item));
        int utilityStart=tools.getChildCount();
        TextView aspectButton=control("","Ekran Boyutu");
        android.graphics.drawable.Drawable aspectArt=activity.getDrawable(R.drawable.plaque_aspect);
        aspectArt.setBounds(0,0,dp(45),dp(35));
        android.text.SpannableString aspectLabel=new android.text.SpannableString(" ");
        aspectLabel.setSpan(new android.text.style.ImageSpan(aspectArt,android.text.style.DynamicDrawableSpan.ALIGN_CENTER),
            0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        aspectButton.setText(aspectLabel);
        addIconButton(tools,aspectButton,view->cycleScale());
        addIconButton(tools,iconButton("Küçük ekran","player_pip"),view->smallScreen());
        if(phoneMode)addIconButton(tools,iconButton("Döndür","player_rotate"),view->rotate.run());
        addIconButton(tools,iconButton("Kilitle","player_lock"),view->setLocked(true));
        addIconButton(tools,iconButton("Ayarlar","film_gear"),view->playerSettings(view,schedule,channelList,guide,mode,episodes));

        String unit=mode==2?"bölüm":"film";
        if(!live){
            addIconButton(transport,control("↶",seekSeconds+" saniye geri"),view->jump(false));
            if(mode!=0){
                addIconButton(transport,control("⏮","Önceki "+unit),view->changeItem.accept(-1));
                addIconButton(transport,control("⏭","Sonraki "+unit),view->changeItem.accept(1));
            }
            addIconButton(transport,control("↷",seekSeconds+" saniye ileri"),view->jump(true));
        }
        pauseButton=control("Ⅱ","Duraklat");
        playbackButtonRow=new LinearLayout(activity);
        addTransport(playbackButtonRow,pauseButton,this::toggle);
        pauseButton.setLayoutParams(new LinearLayout.LayoutParams(dp(58),dp(58)));
        pauseButton.setTextSize(22);
        bindControlHint(pauseButton);
        frame.addView(playbackButtonRow,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        if(!phoneMode){
            View first=live?tools.getChildAt(0):transport.getChildAt(0);
            pauseButton.setId(View.generateViewId());
            first.setId(View.generateViewId());
            pauseButton.setNextFocusDownId(first.getId());
            first.setNextFocusUpId(pauseButton.getId());
        }
        controls.setOrientation(LinearLayout.VERTICAL);
        if(!live)controls.addView(transport,new LinearLayout.LayoutParams(-1,dp(42)));
        controls.addView(tools,new LinearLayout.LayoutParams(-1,dp(44)));
        controls.addView(extra,new LinearLayout.LayoutParams(-1,dp(44)));
        positionIconRows(controls,tools,extra,utilityStart,narrow);
        frame.addView(dock,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        boolean[] compact={narrow};
        frame.addOnLayoutChangeListener((view,l,t,r,b,oldL,oldT,oldR,oldB)->{
            boolean next=r-l<dp(580);
            if(next==compact[0]||closed)return;
            compact[0]=next;
            if(trackMenu!=null)trackMenu.dismiss();
            top.setOrientation(next?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            top.removeViewAt(1);
            top.addView(iconNavigation(navigation.apply(next)),next?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
            hideControlHint();
            dock.setPadding(dp(next?10:20),dp(7),dp(next?10:20),dp(7));
            positionIconRows(controls,tools,extra,utilityStart,next);
        });
        channelBanner=new LinearLayout(activity);
        channelBanner.setGravity(Gravity.CENTER_VERTICAL);
        channelBanner.setPadding(dp(8),dp(6),dp(13),dp(6));
        channelBanner.setBackgroundColor(phoneMode?0xe6211c27:Color.TRANSPARENT);
        FrameLayout badge=new FrameLayout(activity);
        TextView initials=label(initials(title),12);initials.setGravity(Gravity.CENTER);
        initials.setBackgroundColor(0xff544053);
        badge.addView(initials,new FrameLayout.LayoutParams(-1,-1));
        android.widget.ImageView stationLogo=new android.widget.ImageView(activity);
        stationLogo.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        stationLogo.setBackgroundColor(Color.TRANSPARENT);
        badge.addView(stationLogo,new FrameLayout.LayoutParams(-1,-1));
        if(phoneMode)loadLogo.accept(stationLogo,item.image());else loadLargeLogo.accept(stationLogo,item.image());
        stationLogo.setBackgroundColor(Color.TRANSPARENT);
        if(phoneMode||item.image().isBlank())channelBanner.addView(badge,new LinearLayout.LayoutParams(dp(phoneMode?42:96),dp(phoneMode?34:64)));
        else{
            badge.removeView(stationLogo);
            channelBanner.addView(stationLogo,new LinearLayout.LayoutParams(dp(112),dp(68)));
        }
        TextView station=label(title,16);
        station.setPadding(dp(10),0,0,0);
        station.setMaxWidth(dp(320));station.setSingleLine(true);
        station.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(phoneMode)channelBanner.addView(station);
        FrameLayout.LayoutParams bannerSlot=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START);
        bannerSlot.setMargins(dp(20),0,0,dp(97));
        if(live)frame.addView(channelBanner,bannerSlot);
        else channelBanner.setVisibility(View.GONE);
        frame.setFocusableInTouchMode(true);
        frame.setOnClickListener(v->{if(phoneMode)togglePhoneOverlay();else showControls();});
        if(phoneMode)info.setOnClickListener(v->togglePhoneOverlay());
        if(live)addChannelPanel(item,channels,openChannel,loadLogo,channelTitle);
        unlockButton=control("⚿ Kilidi aç","Kontrollerin kilidini aç");
        unlockButton.setOnClickListener(view->setLocked(false));
        var unlockSlot=new FrameLayout.LayoutParams(-2,dp(44),Gravity.BOTTOM|Gravity.END);
        unlockSlot.setMargins(0,0,dp(20),dp(14));
        frame.addView(unlockButton,unlockSlot);
        unlockButton.setVisibility(View.GONE);
        frame.addView(controlHint,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        if(phoneMode)bindPhoneGestures(changeItem);
        View.OnLayoutChangeListener fit=(view,l,t,r,b,oldL,oldT,oldR,oldB)->fitPhoneVideo();
        frame.addOnLayoutChangeListener(fit);
        header.addOnLayoutChangeListener(fit);
        dock.addOnLayoutChangeListener(fit);
        if(isTvLivePlayback())timeline.addOnLayoutChangeListener(fit);
        timer.post(new Runnable(){
            @Override public void run(){
                if(closed)return;
                if(live){
                    checkLiveProgress();
                    long time=System.currentTimeMillis();
                    Library.Program current=null, upcoming=null;
                    for(Library.Program event:schedule){
                        if(event.start()<=time&&time<event.end())current=event;
                        if(event.start()>time&&(upcoming==null||event.start()<upcoming.start()))upcoming=event;
                    }
                    info.setVisibility(current==null&&upcoming==null?View.GONE:View.VISIBLE);
                    now.setVisibility(current==null?View.GONE:View.VISIBLE);
                    following.setVisibility(upcoming==null?View.GONE:View.VISIBLE);
                    now.setText(current==null?"":"Şimdi · "+current.title());
                    following.setText(upcoming==null?"":"Sırada · "+upcoming.title());
                    progress.setProgress(current==null?0:(int)(1000*(time-current.start())/(current.end()-current.start())));
                }else{
                    long length=duration(), elapsed=Math.max(0,position());
                    progress.setProgress(length>0?(int)(1000*Math.min(elapsed,length)/length):0);
                    following.setText(android.text.format.DateUtils.formatElapsedTime(elapsed/1000)
                        +(length>0?" / "+android.text.format.DateUtils.formatElapsedTime(length/1000):""));
                }
                updateRate();timer.postDelayed(this,1000);
            }
        });
    }
    private void message(String title,String text){
        new android.app.AlertDialog.Builder(activity).setTitle(title).setMessage(text)
            .setPositiveButton("Kapat",null).show();
    }
    private LinearLayout iconNavigation(View navigation){
        LinearLayout tabs=(LinearLayout)navigation;
        for(int i=0;i<tabs.getChildCount();i++)bindControlHint(tabs.getChildAt(i));
        return tabs;
    }

    private TextView iconButton(String name,String... icons){
        TextView button=control("",name);
        var symbols=new android.text.SpannableStringBuilder();
        for(String icon:icons){
            var drawable=playerIcon(icon,icons.length>1?15:21);
            if(drawable==null)continue;
            int start=symbols.length();
            symbols.append(" ");
            symbols.setSpan(new android.text.style.ImageSpan(drawable,android.text.style.DynamicDrawableSpan.ALIGN_CENTER),
                start,symbols.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        button.setText(symbols);
        return button;
    }

    private void addIconButton(LinearLayout row,TextView button,View.OnClickListener action){
        var background=new android.graphics.drawable.GradientDrawable();
        background.setColor(0xe02d2516);
        background.setCornerRadius(dp(8));
        background.setStroke(dp(2),accent(2,0xffffb524));
        var states=new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},phoneMode?background:TvFocus.outline(activity,0xe0172434,8));
        states.addState(new int[0],new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        button.setBackground(states);
        button.setTextSize(19);
        button.setIncludeFontPadding(false);
        button.setPadding(0,0,0,0);
        row.addView(button,new LinearLayout.LayoutParams(dp(52),dp(42)));
        bindControlHint(button);
        button.setOnClickListener(view->{hideControlHint();action.onClick(view);});
    }

    private void positionIconRows(LinearLayout controls,LinearLayout tools,LinearLayout extra,int split,boolean compact){
        if(compact){
            while(tools.getChildCount()>split){
                View item=tools.getChildAt(split);
                tools.removeViewAt(split);
                extra.addView(item);
            }
        }else{
            while(extra.getChildCount()>0){
                View item=extra.getChildAt(0);
                extra.removeViewAt(0);
                tools.addView(item);
            }
        }
        extra.setVisibility(compact?View.VISIBLE:View.GONE);
        for(LinearLayout row:new LinearLayout[]{tools,extra}){
            for(int i=0;i<row.getChildCount();i++){
                var slot=(LinearLayout.LayoutParams)row.getChildAt(i).getLayoutParams();
                slot.width=dp(compact?46:52);
                slot.leftMargin=dp(compact?3:6);
                row.getChildAt(i).setLayoutParams(slot);
            }
        }
        controls.getLayoutParams().height=dp((live?44:86)+(compact?44:0));
        controls.requestLayout();
    }

    private void bindControlHint(View button){
        button.setTooltipText(null);
        button.setOnLongClickListener(view->{showControlHint(view,true);return true;});
        button.setOnHoverListener((view,event)->{
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_HOVER_ENTER)showControlHint(view,false);
            else if(event.getActionMasked()==android.view.MotionEvent.ACTION_HOVER_EXIT&&hintOwner==view&&!view.hasFocus())hideControlHint();
            return false;
        });
        button.setOnFocusChangeListener((view,focused)->{
            if(focused&&!phoneMode)showControlHint(view,false);
            else if(hintOwner==view)hideControlHint();
        });
    }

    private void showControlHint(View anchor,boolean temporary){
        if(!anchor.isShown()||anchor.getContentDescription()==null||frame.getWidth()==0)return;
        hintOwner=anchor;
        controlHint.setText(anchor.getContentDescription());
        controlHint.measure(View.MeasureSpec.UNSPECIFIED,View.MeasureSpec.UNSPECIFIED);
        int width=controlHint.getMeasuredWidth(),height=controlHint.getMeasuredHeight();
        int[] origin=new int[2],position=new int[2];
        frame.getLocationInWindow(origin);
        anchor.getLocationInWindow(position);
        int x=Math.max(dp(4),Math.min(frame.getWidth()-width-dp(4),position[0]-origin[0]+(anchor.getWidth()-width)/2));
        int y=position[1]-origin[1]-height-dp(4);
        if(y<0)y=position[1]-origin[1]+anchor.getHeight()+dp(4);
        var slot=new FrameLayout.LayoutParams(width,height,Gravity.TOP|Gravity.LEFT);
        slot.leftMargin=x;
        slot.topMargin=y;
        controlHint.setLayoutParams(slot);
        controlHint.setVisibility(View.VISIBLE);
        timer.removeCallbacks(hideHint);
        if(temporary)timer.postDelayed(hideHint,1800);
        refreshOverlayTimeout();
    }

    private final Runnable hideHint=this::hideControlHint;
    private void hideControlHint(){
        hintOwner=null;
        controlHint.setVisibility(View.GONE);
        timer.removeCallbacks(hideHint);
    }

    private void fitPhoneVideo(){
        int width=frame.getWidth();
        int height=frame.getHeight();
        if(width==0||height==0||closed)return;
        boolean portrait=width<height&&!activity.isInPictureInPictureMode();
        int headerHeight=header.getVisibility()==View.VISIBLE?header.getHeight():0;
        int dockHeight=dock.getVisibility()==View.VISIBLE?dock.getHeight():0;
        int videoHeight=portrait?width*9/16:height;
        int videoTop=portrait?headerHeight:0;
        layoutOverlay(video,-1,portrait?videoHeight:-1,Gravity.TOP,videoTop);
        if(phoneMode){
            status.setTextSize(portrait?15:14);
            status.setPadding(dp(6),dp(5),dp(6),dp(5));
            layoutOverlay(status,-1,-2,Gravity.TOP,videoTop+(portrait?dp(6):headerHeight));
        }
        layoutOverlay(dock,-1,-2,
            portrait?Gravity.TOP:Gravity.BOTTOM,portrait?videoTop+videoHeight:0);
        int centerTop=portrait?videoTop+(videoHeight-dp(58))/2:
            Math.max(headerHeight,headerHeight+(height-headerHeight-dockHeight-dp(58))/2);
        layoutOverlay(playbackButtonRow,-2,-2,phoneMode||portrait?Gravity.TOP|Gravity.CENTER_HORIZONTAL:Gravity.CENTER,
            phoneMode||portrait?centerTop:0);
        if(channelPanel!=null){
            int panelTop=headerHeight+dp(5);
            int panelBottom=portrait?videoTop+videoHeight:height-dockHeight-dp(6);
            if(isTvLivePlayback()&&dockHeight>0&&timeline.isLaidOut())panelBottom=dock.getTop()+timeline.getTop();
            int available=Math.max(0,panelBottom-panelTop);
            int panelHeight=isTvLivePlayback()?available:Math.min(dp(216),available);
            if(portrait&&phoneMode){
                int top=videoTop+videoHeight+dockHeight+dp(4);
                layoutOverlay(channelPanel,-1,Math.max(0,height-top),Gravity.TOP,top);
                if(controlsVisible()&&height-top>=dp(48)&&trackMenu==null&&channelPanel.getVisibility()!=View.VISIBLE){
                    channelPanel.setVisibility(View.VISIBLE);
                    channelPanel.setSelectionFromTop(channelPanelPosition,0);
                }
            }else layoutOverlay(channelPanel,dp(portrait?132:174),panelHeight,Gravity.TOP|Gravity.START,panelTop);
        }
        if(phoneMode&&live&&!portrait){
            if(controlsVisible()&&pauseButton.getVisibility()==View.INVISIBLE){
                pauseButton.setVisibility(View.VISIBLE);
                refreshOverlayTimeout();
            }
            var bannerSlot=(FrameLayout.LayoutParams)channelBanner.getLayoutParams();
            int margin=dockHeight+dp(6);
            if(bannerSlot.bottomMargin!=margin){
                bannerSlot.bottomMargin=margin;
                channelBanner.setLayoutParams(bannerSlot);
            }
        }
        if(portrait)channelBanner.setVisibility(View.GONE);
    }

    private void layoutOverlay(View view,int width,int height,int gravity,int top){
        var params=(FrameLayout.LayoutParams)view.getLayoutParams();
        if(params.width==width&&params.height==height&&params.gravity==gravity&&params.topMargin==top)return;
        params.width=width;
        params.height=height;
        params.gravity=gravity;
        params.topMargin=top;
        view.setLayoutParams(params);
    }

    private void chooseAudioAndSubtitles(View anchor){
        showPlayerMenu(anchor,230,live?new String[]{"Altyazı","Ses dili","Ses senkronu (VLC)","Türkçeye çevir","Kanal ses düzeyi"}:new String[]{"Altyazı","Ses dili","Ses senkronu (VLC)","Türkçeye çevir"},null,-1,
            choice->{if(choice==0)chooseSubtitles();else if(choice==1)chooseAudio();else if(choice==3)chooseTranslation();else audioProfile(choice==2);});
    }

    private void openEngineMenu(View anchor,Library.Item item){
        showPlayerMenu(anchor,156,engineOptions(),null,activeEngine(),choice->selectEngine(item,choice));
    }

    private void showPlayerMenu(View anchor,int widthDp,String[] labels,String[] icons,int selected,
                                java.util.function.IntConsumer apply){
        if(trackMenu!=null){trackMenu.dismiss();return;}
        var rows=new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(5),dp(3),dp(5),dp(3));
        var surface=new android.graphics.drawable.GradientDrawable();
        surface.setColor(0xff20232b);
        surface.setCornerRadius(dp(8));
        surface.setStroke(dp(1),0xff6b757e);
        int width=dp(widthDp);
        int height=dp(37*labels.length+6);
        var popup=new android.widget.PopupWindow(rows,width,height,true);
        popup.setBackgroundDrawable(surface);
        popup.setOutsideTouchable(true);
        for(int i=0;i<labels.length;i++){
            int choice=i;
            var row=control((i==selected?"✓  ":"")+labels[i],labels[i]);
            row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            row.setOnFocusChangeListener((view,focused)->{if(focused)refreshPopupTimeout();});
            row.setPadding(dp(9),0,dp(5),0);
            if(icons!=null){
                row.setCompoundDrawables(playerIcon(icons[i],19),null,null,null);
                row.setCompoundDrawablePadding(dp(8));
            }
            row.setOnClickListener(view->{popup.dismiss();apply.accept(choice);});
            rows.addView(row,new LinearLayout.LayoutParams(-1,0,1));
            if(i<labels.length-1){
                var divider=new View(activity);
                divider.setBackgroundColor(0xff60646d);
                rows.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
            }
        }
        trackMenu=popup;
        timer.removeCallbacks(hideControls);
        popup.setOnDismissListener(()->{timer.removeCallbacks(hidePopup);trackMenu=null;showControls();});
        refreshPopupTimeout();
        int[] position=new int[2];
        anchor.getLocationInWindow(position);
        int x=Math.max(0,Math.min(frame.getWidth()-width,position[0]+(anchor.getWidth()-width)/2));
        popup.showAtLocation(frame,Gravity.TOP|Gravity.LEFT,x,Math.max(0,position[1]-height-dp(4)));
        if(!anchor.isInTouchMode())rows.getChildAt(0).requestFocus();
    }

    private android.graphics.drawable.Drawable playerIcon(String name,int size){
        int id=activity.getResources().getIdentifier(name,"drawable",activity.getPackageName());
        if(id==0)return null;
        var icon=activity.getDrawable(id);
        icon.setBounds(0,0,dp(size),dp(size));
        return icon;
    }
    private void openCastSettings(){
        try{
            activity.startActivity(new android.content.Intent(android.provider.Settings.ACTION_CAST_SETTINGS));
        }catch(android.content.ActivityNotFoundException|SecurityException error){
            message("TV Yansıtma","Bu cihazda yansıtma ekranı açılamadı.");
        }
    }
    private void cycleScale(){
        setScaleMode((scaleMode+1)%SalonOptions.SCALES.length);
        android.widget.Toast.makeText(activity,SalonLanguage.text(activity,SalonOptions.SCALES[scaleMode]),android.widget.Toast.LENGTH_SHORT).show();
        showControls();
    }
    private void chooseScale(){
        new android.app.AlertDialog.Builder(activity).setTitle("Video Ölçeklendirme")
            .setSingleChoiceItems(SalonLanguage.options(activity,SalonOptions.SCALES),scaleMode,(dialog,choice)->{
                setScaleMode(choice);dialog.dismiss();showControls();
            }).setNegativeButton("Vazgeç",null).show();
    }
    private void setScaleMode(int mode){
        scaleMode=mode;
        preferences.edit().putInt(live?"aspect:"+audioKey:"defaultScale",mode).apply();
        applyScale();
    }

    private void smallScreen(){
        if(activity.getPackageManager().hasSystemFeature("android.software.picture_in_picture")){
            android.util.Rational ratio=SalonOptions.aspect(windowScale);
            if(ratio==null&&windowScale==3){float nativeRatio=nativeAspect();if(nativeRatio>0)
                ratio=new android.util.Rational(Math.round(1000*Math.max(1f/2.39f,Math.min(2.39f,nativeRatio))),1000);}
            if(ratio==null)ratio=new android.util.Rational(16,9);
            var params=new android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build();
            if(activity.enterPictureInPictureMode(params))return;
        }
        message("Küçük ekran","Bu cihazda resim içinde resim kullanılamıyor.");
    }

    void pictureInPictureChanged(boolean active){
        applyScale();
        if(active)setControlsVisible(false);
        else showControls();
    }

    private void setLocked(boolean locked){
        controlsLocked=locked;
        unlockButton.setVisibility(locked?View.VISIBLE:View.GONE);
        if(locked)setControlsVisible(false);
        else showControls();
    }

    private void bindPhoneGestures(java.util.function.IntConsumer changeItem){
        var indicator=label("",16);
        indicator.setGravity(Gravity.CENTER);
        indicator.setBackgroundColor(0xde091723);
        var slot=new FrameLayout.LayoutParams(dp(113),dp(66),Gravity.END|Gravity.CENTER_VERTICAL);
        slot.rightMargin=dp(14);
        frame.addView(indicator,slot);
        indicator.setVisibility(View.GONE);
        Runnable hideIndicator=()->indicator.setVisibility(View.GONE);
        var audio=activity.getSystemService(android.media.AudioManager.class);
        int stream=android.media.AudioManager.STREAM_MUSIC;
        var detector=new android.view.GestureDetector(activity,new android.view.GestureDetector.SimpleOnGestureListener(){
            private float brightness;
            private int volume;
            private boolean channelGesture;
            @Override public boolean onDown(android.view.MotionEvent event){
                float current=activity.getWindow().getAttributes().screenBrightness;
                brightness=current>=0?current:android.provider.Settings.System.getInt(
                    activity.getContentResolver(),android.provider.Settings.System.SCREEN_BRIGHTNESS,128)/255f;
                volume=audio==null?0:audio.getStreamVolume(stream);
                channelGesture=false;
                return true;
            }
            @Override public boolean onSingleTapUp(android.view.MotionEvent event){
                frame.performClick();
                return true;
            }
            @Override public boolean onScroll(android.view.MotionEvent start,android.view.MotionEvent end,float x,float y){
                if(start==null||controlsLocked)return false;
                float dy=start.getY()-end.getY();
                if(Math.abs(dy)<=Math.abs(start.getX()-end.getX()))return false;
                float fraction=start.getX()/Math.max(1,frame.getWidth());
                float delta=dy/Math.max(1,frame.getHeight()/2f);
                if(fraction>0.72f){
                    float value=Math.max(0.02f,Math.min(1,brightness+delta));
                    var attributes=activity.getWindow().getAttributes();
                    attributes.screenBrightness=value;
                    activity.getWindow().setAttributes(attributes);
                    indicator.setText("☀ Parlaklık\n%"+Math.round(value*100));
                }else if(fraction<0.22f&&audio!=null){
                    int max=audio.getStreamMaxVolume(stream);
                    int value=Math.max(0,Math.min(max,volume+Math.round(delta*max)));
                    if(audio.getStreamVolume(stream)!=value)audio.setStreamVolume(stream,value,0);
                    indicator.setText("♪ Ses\n%"+Math.round(value*100f/Math.max(1,max)));
                }else{
                    if(live&&!channelGesture&&Math.abs(dy)>=dp(48)){
                        channelGesture=true;
                    }
                    return true;
                }
                indicator.setVisibility(View.VISIBLE);
                timer.removeCallbacks(hideIndicator);
                timer.postDelayed(hideIndicator,1100);
                return true;
            }
            @Override public boolean onFling(android.view.MotionEvent start,android.view.MotionEvent end,float x,float y){
                if(channelGesture&&!controlsLocked){changeItem.accept(end.getY()<start.getY()?1:-1);return true;}
                return false;
            }
        });
        frame.setOnTouchListener((view,event)->detector.onTouchEvent(event));
    }
    private void addChannelPanel(Library.Item item,List<Library.Item> channels,
                                 java.util.function.Consumer<Library.Item> openChannel,
                                 java.util.function.BiConsumer<android.widget.ImageView,String> loadLogo,
                                 java.util.function.Function<Library.Item,String> channelTitle){
        if(channels.isEmpty())return;
        var panel=new android.widget.ListView(activity);
        panel.setFocusable(true);
        panel.setContentDescription("Kanal Listesi");
        panel.setBackgroundColor(0xe6091723);
        panel.setDividerHeight(0);
        panel.setPadding(dp(6),dp(6),dp(6),dp(6));
        panel.setSelector(phoneMode?new android.graphics.drawable.ColorDrawable(0x88816a25)
            :new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        panel.setDrawSelectorOnTop(true);
        panel.setAdapter(new android.widget.BaseAdapter(){
            @Override public int getCount(){return channels.size();}
            @Override public Library.Item getItem(int position){return channels.get(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View recycled,android.view.ViewGroup parent){
                LinearLayout row;
                if(recycled instanceof LinearLayout existing)row=existing;
                else{
                    row=new LinearLayout(activity);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,dp(34)));
                    var icon=new android.widget.ImageView(activity);
                    icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                    row.addView(icon,new LinearLayout.LayoutParams(dp(38),dp(30)));
                    var caption=label("",12);
                    caption.setSingleLine(true);
                    caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    caption.setPadding(dp(8),0,0,0);
                    row.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
                }
                var channel=getItem(position);
                row.setBackgroundColor(phoneMode&&channel.equals(item)?0xff634610:Color.TRANSPARENT);
                loadLogo.accept((android.widget.ImageView)row.getChildAt(0),channel.image());
                ((TextView)row.getChildAt(1)).setText(channelTitle.apply(channel));
                return row;
            }
        });
        panel.setOnScrollListener(new android.widget.AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(android.widget.AbsListView view,int state){
                if(phoneMode&&panel.isShown())refreshOverlayTimeout();
            }
            @Override public void onScroll(android.widget.AbsListView view,int first,int visible,int total){
                if(phoneMode&&panel.isShown())refreshOverlayTimeout();
            }
        });
        if(isTvLivePlayback())panel.setOnKeyListener((view,key,event)->{
            if(event.getAction()==KeyEvent.ACTION_DOWN)refreshOverlayTimeout();
            return false;
        });
        panel.setOnTouchListener((view,event)->{refreshOverlayTimeout();return false;});
        panel.setOnItemClickListener((list,view,position,id)->{
            var channel=channels.get(position);
            closeChannelPanel();
            if(!channel.equals(item))openChannel.accept(channel);
        });
        var slot=new FrameLayout.LayoutParams(dp(174),dp(216),Gravity.TOP|Gravity.START);
        slot.leftMargin=dp(10);
        frame.addView(panel,slot);
        panel.setVisibility(View.GONE);
        channelPanel=panel;
        channelPanelPosition=Math.max(0,channels.indexOf(item));
    }

    private void showChannelPanel(boolean focus){
        if(channelPanel==null)return;
        showControls();
        boolean opening=channelPanel.getVisibility()!=View.VISIBLE;
        channelPanel.setVisibility(View.VISIBLE);
        refreshOverlayTimeout();
        if(focus)channelPanel.requestFocus();
        if(opening){
            if(focus)channelPanel.setSelection(channelPanelPosition);
            else channelPanel.setSelectionFromTop(channelPanelPosition,0);
        }
    }

    boolean navigateChannelPanel(KeyEvent event){
        if(channelPanel==null||!channelPanel.isShown()||!channelPanel.hasFocus())return false;
        int key=event.getKeyCode();
        if(key!=KeyEvent.KEYCODE_DPAD_UP&&key!=KeyEvent.KEYCODE_DPAD_DOWN)return false;
        if(event.getAction()==KeyEvent.ACTION_DOWN){
            int position=channelPanel.getSelectedItemPosition();
            if(position<0)position=channelPanelPosition;
            int next=Math.max(0,Math.min(position+(key==KeyEvent.KEYCODE_DPAD_UP?-1:1),channelPanel.getCount()-1));
            if(next!=position||channelPanel.getSelectedItemPosition()<0){
                View row=channelPanel.getChildAt(next-channelPanel.getFirstVisiblePosition());
                int rowHeight=row==null?dp(34):row.getHeight();
                int available=channelPanel.getHeight()-channelPanel.getPaddingTop()-channelPanel.getPaddingBottom();
                int top=row!=null?row.getTop()-channelPanel.getPaddingTop()
                    :next<position?0:available-rowHeight;
                channelPanel.setSelectionFromTop(next,Math.max(0,Math.min(top,available-rowHeight)));
            }
            refreshOverlayTimeout();
        }
        return true;
    }

    boolean closeChannelPanel(){
        if(channelPanel==null||channelPanel.getVisibility()!=View.VISIBLE)return false;
        boolean focused=channelPanel.hasFocus();
        channelPanel.setVisibility(View.GONE);
        if(focused)pauseButton.requestFocus();
        showControls();
        return true;
    }

    private void addDock(LinearLayout controls,TextView button,Runnable action){
        LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,dp(32),1);
        if(controls.getChildCount()>0)slot.leftMargin=dp(5);
        controls.addView(button,slot);button.setOnClickListener(view->action.run());
    }
    private void addTransport(LinearLayout row,TextView button,Runnable action){
        int size=dp(50);
        button.setTextSize(19);
        LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(size,size);
        if(row.getChildCount()>0)slot.leftMargin=dp(7);
        android.graphics.drawable.StateListDrawable state=new android.graphics.drawable.StateListDrawable();
        for(boolean focused:new boolean[]{true,false}){
            android.graphics.drawable.GradientDrawable circle=new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(phoneMode&&focused?0xff483419:0xe00a1925);
            if(phoneMode)circle.setStroke(dp(focused?2:1),accent(2,0xffffb524));
            state.addState(focused?new int[]{android.R.attr.state_focused}:new int[0],
                focused&&!phoneMode?TvFocus.over(activity,circle,25):circle);
        }
        button.setBackground(state);button.setPadding(0,0,0,0);
        row.addView(button,slot);button.setOnClickListener(v->action.run());
    }
    static String initials(String name){
        String cleaned=name.replaceFirst("(?i)^TR-","").trim();
        if(cleaned.isEmpty())return "TV";
        String[] words=cleaned.split("\\s+");
        return words.length>1?words[0].substring(0,1)+words[1].substring(0,1)
            :cleaned.substring(0,Math.min(2,cleaned.length())).toUpperCase(java.util.Locale.ROOT);
    }
    private void setControlsVisible(boolean visible){
        clock.setVisibility(!activity.isInPictureInPictureMode()&&(clockMode==1||clockMode==2&&visible)?View.VISIBLE:View.GONE);
        header.setVisibility(visible?View.VISIBLE:View.GONE);
        dock.setVisibility(visible?View.VISIBLE:View.GONE);
        pauseButton.setVisibility(visible?View.VISIBLE:View.GONE);
        if(isTvLivePlayback())channelBanner.setVisibility(visible?View.VISIBLE:View.GONE);
        if(!visible){
            hideControlHint();
            channelBanner.setVisibility(View.GONE);
            if(channelPanel!=null)channelPanel.setVisibility(View.GONE);
            frame.requestFocus();
        }
        if(phoneMode||isTvLivePlayback())fitPhoneVideo();
    }
    private void togglePhoneOverlay(){
        if(closed||controlsLocked||activity.isInPictureInPictureMode())return;
        if(controlsVisible()&&pauseButton.getVisibility()==View.INVISIBLE){
            pauseButton.setVisibility(View.VISIBLE);
            refreshOverlayTimeout();
        }else if(controlsVisible()){
            timer.removeCallbacks(hideControls);
            setControlsVisible(false);
        }else if(channelPanel!=null)showChannelPanel(false);
        else showControls();
    }
    boolean controlsVisible(){return dock.getVisibility()==View.VISIBLE;}
    private void volume(boolean up){
        android.media.AudioManager audio=activity.getSystemService(android.media.AudioManager.class);
        if(audio!=null)audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
            up?android.media.AudioManager.ADJUST_RAISE:android.media.AudioManager.ADJUST_LOWER,
            android.media.AudioManager.FLAG_SHOW_UI);
    }
    void showControls(){
        if(closed||controlsLocked||activity.isInPictureInPictureMode())return;
        if(dock.getVisibility()!=View.VISIBLE){setControlsVisible(true);pauseButton.requestFocus();}
        refreshOverlayTimeout();
    }
    private void refreshOverlayTimeout(){
        timer.removeCallbacks(hideControls);
        if(trackMenu==null&&(isTvLivePlayback()||connected||status.getVisibility()!=View.VISIBLE))
            timer.postDelayed(hideControls,panelMillis);
    }
    private boolean isTvLivePlayback(){return live&&!phoneMode;}

    private void refreshPopupTimeout(){
        timer.removeCallbacks(hidePopup);
        if(trackMenu!=null)timer.postDelayed(hidePopup,8500);
    }
    boolean revealControls(){
        if(dock.getVisibility()==View.VISIBLE)return false;
        showControls();return true;
    }

    boolean openChannelPanelWithOk(KeyEvent event){
        int key=event.getKeyCode();
        if(key!=KeyEvent.KEYCODE_DPAD_CENTER&&key!=KeyEvent.KEYCODE_ENTER&&key!=KeyEvent.KEYCODE_NUMPAD_ENTER)return false;
        if(key==channelPanelOpeningKey){
            if(event.getAction()==KeyEvent.ACTION_UP)channelPanelOpeningKey=KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if(event.getAction()!=KeyEvent.ACTION_DOWN||event.getRepeatCount()!=0||phoneMode||closed||
            controlsLocked||trackMenu!=null||channelPanel==null||activity.isInPictureInPictureMode())return false;
        if(channelPanel.getVisibility()==View.VISIBLE)return false;
        View focused=frame.findFocus();
        if(controlsVisible()&&focused!=null&&focused!=pauseButton&&focused!=frame&&focused!=exoView&&focused!=vlcView)return false;
        showChannelPanel(true);
        refreshOverlayTimeout();
        channelPanelOpeningKey=key;
        return true;
    }
    private void chooseQuality(){
        if(trackMenu!=null){trackMenu.dismiss();return;}
        var choices=new java.util.HashMap<Integer,Runnable>();
        int currentHeight=0;
        var active=exo;
        var activeVlc=vlc;
        if(active!=null){
            currentHeight=active.getVideoSize().height;
            choices.put(0,()->selectExoQuality(active,0,null));
            exoQualityTracks(active.getCurrentTracks()).forEach((height,override)->
                choices.put(height,()->selectExoQuality(active,height,override)));
        }else if(activeVlc!=null&&connected){
            var current=activeVlc.getCurrentVideoTrack();
            if(current!=null)currentHeight=current.height;
            vlcQualityTracks(activeVlc).forEach((height,track)->
                choices.put(height,()->selectVlcQuality(activeVlc,height,track)));
            choices.put(0,()->selectVlcQuality(activeVlc,0,automaticVlcTrack));
        }
        var rows=new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(5),dp(4),dp(5),dp(4));
        int[] heights={0,360,480,720,1080,2160};
        int rowHeight=dp(31);
        int width=dp(146);
        int height=rowHeight*heights.length+dp(8);
        var popup=new android.widget.PopupWindow(rows,width,height,true);
        var surface=new android.graphics.drawable.GradientDrawable();
        surface.setCornerRadius(dp(8));
        surface.setColor(0xff20232b);
        surface.setStroke(dp(1),0xff6b757e);
        popup.setBackgroundDrawable(surface);
        popup.setOutsideTouchable(true);
        for(int level:heights){
            boolean selected=level==manualQuality;
            String title=level==0?(currentHeight>0?"Otomatik · "+currentHeight+"p":"Otomatik")
                :level==2160?"4K":level+"p";
            var row=control((selected?"✓  ":"     ")+title,title);
            row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            row.setOnFocusChangeListener((view,focused)->{if(focused)refreshPopupTimeout();});
            var action=choices.get(level);
            row.setEnabled(action!=null);
            row.setFocusable(action!=null);
            row.setAlpha(action==null?0.43f:1);
            if(action!=null)row.setOnClickListener(view->{popup.dismiss();action.run();});
            rows.addView(row,new LinearLayout.LayoutParams(-1,rowHeight));
        }
        trackMenu=popup;
        timer.removeCallbacks(hideControls);
        popup.setOnDismissListener(()->{timer.removeCallbacks(hidePopup);trackMenu=null;showControls();});
        refreshPopupTimeout();
        int[] location=new int[2];
        qualityButton.getLocationInWindow(location);
        int dx=Math.max(0,Math.min(frame.getWidth()-width,location[0]+(qualityButton.getWidth()-width)/2));
        popup.showAtLocation(frame,Gravity.TOP|Gravity.LEFT,dx,Math.max(0,location[1]-height-dp(4)));
    }

    private java.util.Map<Integer,androidx.media3.common.TrackSelectionOverride> exoQualityTracks(androidx.media3.common.Tracks tracks){
        var choices=new java.util.HashMap<Integer,androidx.media3.common.TrackSelectionOverride>();
        for(var group:tracks.getGroups()){
            if(group.getType()!=androidx.media3.common.C.TRACK_TYPE_VIDEO)continue;
            for(int index=0;index<group.length;index++){
                int height=group.getTrackFormat(index).height;
                if(height>0&&group.isTrackSupported(index))
                    choices.putIfAbsent(height,new androidx.media3.common.TrackSelectionOverride(group.getMediaTrackGroup(),index));
            }
        }
        return choices;
    }
    private java.util.Map<Integer,Integer> vlcQualityTracks(MediaPlayer active){
        var choices=new java.util.HashMap<Integer,Integer>();
        int selected=active.getVideoTrack();
        if(automaticVlcTrack<0)automaticVlcTrack=selected;
        var current=active.getCurrentVideoTrack();
        if(current!=null&&current.height>0&&selected>=0)choices.put(current.height,selected);
        var media=active.getMedia();
        if(media==null)return choices;
        try{
            var tracks=active.getVideoTracks();
            if(tracks!=null){
                var validIds=new java.util.HashSet<Integer>();
                for(var track:tracks)if(track.id>=0)validIds.add(track.id);
                for(int index=0;index<media.getTrackCount();index++){
                    if(media.getTrack(index) instanceof org.videolan.libvlc.interfaces.IMedia.VideoTrack track
                        &&track.height>0&&validIds.contains(track.id))choices.putIfAbsent(track.height,track.id);
                }
            }
        }finally{media.release();}
        return choices;
    }
    private void selectExoQuality(ExoPlayer active,int height,androidx.media3.common.TrackSelectionOverride override){
        if(active!=exo||closed)return;
        var selection=active.getTrackSelectionParameters().buildUpon()
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_VIDEO);
        if(override!=null)selection.addOverride(override);
        updateQualityLabel(height);
        rememberQuality(height);
        active.setTrackSelectionParameters(selection.build());
    }

    private void selectVlcQuality(MediaPlayer active,int height,int track){
        if(active!=vlc||closed)return;
        if(track==active.getVideoTrack()||track>=0&&active.setVideoTrack(track)){
            updateQualityLabel(height);
            rememberQuality(height);
        }
    }
    private String qualityKey(){return live?"liveQuality":"vodQuality";}
    private String engineKey(){return live?"liveEngine":"vodEngine";}
    private void rememberQuality(int height){
        if(preferredQuality==height)return;
        preferredQuality=height;
        preferences.edit().putInt(qualityKey(),height).apply();
    }

    private void updateQualityLabel(int height){
        manualQuality=height;
        String name=SalonLanguage.text(activity,"Kalite");
        qualityButton.setContentDescription(height==0?name:name+" · "+(height==2160?"4K":height+"p"));
    }

    static boolean vlcAvailable(){
        // The TCL BeyondTV Mali driver crashes inside VLC's native surface renderer.
        return !("TCL".equalsIgnoreCase(Build.MANUFACTURER)&&"BeyondTV".equalsIgnoreCase(Build.DEVICE));
    }

    private String[] engineOptions(){
        return new String[]{vlcAvailable()?"VLC":"VLC · Bu TV’de kullanılamıyor","ExoPlayer","Harici oynatıcı…"};
    }

    private int activeEngine(){return vlc!=null?0:exo!=null?1:-1;}

    private void selectEngine(Library.Item item,int choice){
        if(choice==2){externalPlayer(item);return;}
        if(choice==0&&!vlcAvailable()){
            message("Oynatıcı","Bu TCL modelinde dahili oynatma için ExoPlayer kullanılır.");
            return;
        }
        if(choice==0&&(SalonOptions.strictHardware(decoderMode)||decoderMode==4)){
            message("Kod Çözücü","Bu mod ExoPlayer gerektirir.");
            return;
        }
        preferences.edit().putInt(engineKey(),choice).apply();
        if(choice==activeEngine()||index<0||index>=attempts.size())return;
        String uri=attempts.get(index).uri();
        for(int i=0;i<attempts.size();i++){
            Attempt attempt=attempts.get(i);
            if(!attempt.uri().equals(uri)||attempt.vlc()!=(choice==0))continue;
            if(!live)resumeAt=position();
            restartAt(i);
            return;
        }
    }
    private void restartAt(int attempt){
        waitingForForegroundPlayback=false;
        retries.reset();
        sourceMissing=false;index=attempt-1;connected=false;paused=false;pauseIcon();next();
        if(isTvLivePlayback())showControls();
    }
    private void playerSettings(View anchor,List<Library.Program> schedule,Runnable channels,
                                Runnable guide,int mode,Runnable episodes){
        var names=new ArrayList<String>();
        var icons=new ArrayList<String>();
        var actions=new ArrayList<Runnable>();
        names.add("Salon 5");icons.add("film_grid");actions.add(()->((SalonActivity)activity).salonHub());
        if(live){
            names.add("Kanal Listesi");icons.add("film_grid");
            actions.add(()->{if(channelPanel!=null)showChannelPanel(!anchor.isInTouchMode());else channels.run();});
            names.add("Program Rehberi");icons.add("film_tv");actions.add(()->showProgramGuide(schedule,guide));
        }else{
            if(mode==2&&episodes!=null){
                names.add("Sezonlar ve Bölümler");icons.add("film_grid");actions.add(episodes);
            }
            names.add("Baştan Oynat");icons.add("film_reel");actions.add(()->seek(-position()));
        }
        names.add("Kod Çözücü");icons.add("settings_1");actions.add(this::chooseDecoder);
        names.add(live?"Yayını Yeniden Aç":"Yeniden Dene");icons.add("player_rotate");
        actions.add(()->restartAt(index>=0&&index<attempts.size()?index:0));
        showPlayerMenu(anchor,184,names.toArray(new String[0]),icons.toArray(new String[0]),-1,
            choice->actions.get(choice).run());
    }

    private void showProgramGuide(List<Library.Program> schedule,Runnable guide){
        long time=System.currentTimeMillis();
        var clock=new java.text.SimpleDateFormat("HH:mm",java.util.Locale.ROOT);
        var info=new StringBuilder();
        schedule.stream().filter(event->event.end()>time).sorted(java.util.Comparator.comparingLong(Library.Program::start))
            .limit(6).forEach(event->info.append(clock.format(new java.util.Date(event.start())))
                .append(" · ").append(event.title()).append('\n'));
        new android.app.AlertDialog.Builder(activity).setTitle("Program Rehberi")
            .setMessage(info.length()==0?"Bu kanal için program bilgisi yok.":info.toString())
            .setNeutralButton("Tam rehber",(sheet,which)->guide.run()).setPositiveButton("Kapat",null).show();
    }

    private void chooseDecoder(){
        new android.app.AlertDialog.Builder(activity).setTitle("Kod Çözücü")
            .setSingleChoiceItems(SalonLanguage.options(activity,SalonOptions.DECODERS),decoderMode,(dialog,choice)->{
                dialog.dismiss();
                if(decoderMode==choice)return;
                decoderMode=choice;
                preferences.edit().putInt("decoderMode",choice).apply();
                if(index>=0&&index<attempts.size()){
                    if(!live)resumeAt=position();
                    int selected=index;
                    if(choice!=1){
                        String uri=attempts.get(index).uri();
                        for(int i=0;i<attempts.size();i++){
                            Attempt attempt=attempts.get(i);
                            if(!attempt.vlc()&&attempt.uri().equals(uri)){selected=i;break;}
                        }
                    }
                    restartAt(selected);
                }
            }).setNegativeButton("Kapat",null).show();
    }

    private void externalPlayer(Library.Item item){
        String uri=index>=0&&index<attempts.size()?attempts.get(index).uri():item.url();
        boolean wasPaused=paused;
        pause();
        if(!launchExternal(activity,uri)){
            if(!wasPaused)resume();
            message("Harici Oynatıcı","Bu bağlantıyı açabilen harici oynatıcı bulunamadı.");
        }
    }
    static boolean launchExternal(Activity activity,String uri){
        var intent=new android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(uri),"video/*")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(intent.resolveActivity(activity.getPackageManager())==null)return false;
        try{
            activity.startActivity(android.content.Intent.createChooser(intent,SalonLanguage.text(activity,"Harici oynatıcı")));
            return true;
        }catch(android.content.ActivityNotFoundException|SecurityException error){return false;}
    }
    private void chooseAudio(){
        if(vlc!=null){
            MediaPlayer active=vlc;
            var tracks=active.getAudioTracks();
            if(tracks!=null&&tracks.length>0){
                String[] names=new String[tracks.length];int current=-1;
                for(int i=0;i<tracks.length;i++){names[i]=tracks[i].name;if(tracks[i].id==active.getAudioTrack())current=i;}
                new android.app.AlertDialog.Builder(activity).setTitle("Ses izi")
                    .setSingleChoiceItems(names,current,(d,i)->{if(vlc==active&&active.setAudioTrack(tracks[i].id)&&live)preferences.edit().putInt("va:"+audioKey,tracks[i].id).apply();d.dismiss();})
                    .setNegativeButton("Kapat",null).show();return;
            }
        }
        if(exo!=null){
            ExoPlayer active=exo;
            var tracks=new ArrayList<androidx.media3.common.TrackSelectionOverride>();
            var names=new ArrayList<String>();
            for(var group:active.getCurrentTracks().getGroups()){
                if(group.getType()!=androidx.media3.common.C.TRACK_TYPE_AUDIO)continue;
                for(int i=0;i<group.length;i++)if(group.isTrackSupported(i)){
                    var format=group.getTrackFormat(i);
                    names.add(format.label!=null?format.label:format.language!=null?format.language:"Ses "+(names.size()+1));
                    tracks.add(new androidx.media3.common.TrackSelectionOverride(group.getMediaTrackGroup(),i));
                }
            }
            if(!tracks.isEmpty()){
                new android.app.AlertDialog.Builder(activity).setTitle("Ses izi").setItems(names.toArray(new String[0]),(d,i)->{
                    if(exo==active)active.setTrackSelectionParameters(active.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO).addOverride(tracks.get(i)).build());if(exo==active)saveLanguage(tracks.get(i),true);
                }).setNegativeButton("Kapat",null).show();return;
            }
        }
        message("Ses izi","Seçilebilir ses izi bulunamadı.");
    }
    View view(){return frame;}
    boolean videoFocus(View v){return v==frame||v==video||v==exoView||v==vlcView;}
    int scoreTop(){return !phoneMode&&header.isShown()?header.getHeight()+dp(4):0;}
    void start(){
        next();
        if(isTvLivePlayback())showControls();
        pauseButton.requestFocus();
        if(live&&phoneMode)timer.postDelayed(()->channelBanner.setVisibility(View.GONE),3200);
    }
    boolean handleRemote(int key){
        switch(key){
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> toggle();
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> resume();
            case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> pause();
            case android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {if(live)return false;jump(false);}
            case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {if(live)return false;jump(true);}
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> {
                if(!live||frame.findFocus()!=null&&frame.findFocus()!=vlcView&&frame.findFocus()!=exoView)return false;
                pauseButton.requestFocus();

            }
            default -> {return false;}
        }
        return true;
    }
    private void toggle(){if(playbackFailed)restartAt(0);else if(paused)resume();else pause();}
    private int dp(int n){return Math.round(n*activity.getResources().getDisplayMetrics().density);}
    private int accent(int role,int baseline){return activity instanceof SalonActivity salon?salon.playbackAccent(role,baseline):baseline;}
    private TextView label(String value,int size){
        TextView t=new TextView(activity);
        t.setText(SalonLanguage.text(activity,value));t.setTextSize(size*textFactor);t.setTextColor(Color.WHITE);
        return t;
    }
    private TextView control(String icon,String name){
        TextView t=label(icon,13);
        String translated=SalonLanguage.text(activity,name);
        t.setContentDescription(translated);
        t.setTooltipText(translated);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);t.setPadding(dp(5),0,dp(5),0);
        t.setFocusable(true);
        android.graphics.drawable.StateListDrawable bg=new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable focused=new android.graphics.drawable.GradientDrawable();
        focused.setColor(0xff3b2b1c);focused.setCornerRadius(dp(10));focused.setStroke(dp(2),accent(2,0xffffad3f));
        bg.addState(new int[]{android.R.attr.state_focused},phoneMode?focused:TvFocus.outline(activity,0xd9071724,10));
        android.graphics.drawable.GradientDrawable normal=new android.graphics.drawable.GradientDrawable();
        normal.setColor(0xd9071724);normal.setCornerRadius(dp(8));normal.setStroke(dp(1),accent(3,0xff45aab2));
        bg.addState(new int[0],normal);
        t.setBackground(bg);
        return t;
    }
    private void addControl(LinearLayout row,String icon,String name,Runnable action){
        TextView button=control(icon,name);
        row.addView(button);
        button.setOnClickListener(v->action.run());
    }
    private void seek(long change){
        long target=Math.max(0,position()+change);
        if(duration()>0)target=Math.min(duration(),target);
        if(exo!=null&&exo.isCurrentMediaItemSeekable())exo.seekTo(target);
        if(vlc!=null&&vlc.isSeekable())vlc.setTime(target);
    }
    void jump(boolean forward){if(!live){seek((forward?1L:-1L)*seekSeconds*1000);showControls();}}
    private float nativeAspect(){
        if(exo!=null){
            var size=exo.getVideoSize();
            if(size.height>0)return size.width*size.pixelWidthHeightRatio/size.height;
        }else if(vlc!=null){
            var track=vlc.getCurrentVideoTrack();
            if(track!=null&&track.height>0)return (float)track.width/track.height;
        }
        return 0;
    }
    private void applyScale(){
        int mode=activity.isInPictureInPictureMode()?windowScale:scaleMode;
        var view=exoView!=null?exoView:vlcView;
        if(view==null)return;
        int width=-1,height=-1;
        var aspect=SalonOptions.aspect(mode);
        int availableWidth=video.getWidth(),availableHeight=video.getHeight();
        if(aspect!=null&&availableWidth>0&&availableHeight>0){
            width=Math.min(availableWidth,Math.round(availableHeight*aspect.floatValue()));
            height=Math.min(availableHeight,Math.round(width/aspect.floatValue()));
        }
        if(exoView!=null&&mode==3&&availableWidth>0&&availableHeight>0){
            var size=exo.getVideoSize();
            if(size.width>0&&size.height>0){
                float originalWidth=size.width*size.pixelWidthHeightRatio;
                float fit=Math.min(1f,Math.min(availableWidth/originalWidth,(float)availableHeight/size.height));
                width=Math.max(1,Math.round(originalWidth*fit));height=Math.max(1,Math.round(size.height*fit));
            }
        }
        FrameLayout.LayoutParams slot=(FrameLayout.LayoutParams)view.getLayoutParams();
        if(slot.width!=width||slot.height!=height||slot.gravity!=Gravity.CENTER){
            slot.width=width;slot.height=height;slot.gravity=Gravity.CENTER;view.setLayoutParams(slot);
        }
        if(exoView!=null)exoView.setResizeMode(mode==2?4:mode==1||aspect!=null?3:0);
        if(vlc!=null)vlc.setVideoScale(switch(mode){
            case 1,4,5,6->MediaPlayer.ScaleType.SURFACE_FILL;
            case 2->MediaPlayer.ScaleType.SURFACE_FIT_SCREEN;
            case 3->MediaPlayer.ScaleType.SURFACE_ORIGINAL;
            default->MediaPlayer.ScaleType.SURFACE_BEST_FIT;
        });
    }

    private TurkishCues translation;
    private void stopTranslation(){
        if(android.os.Build.VERSION.SDK_INT>=31 && translation!=null)translation.stop();
        translation=null;
    }
    private void chooseTranslation(){
        if(android.os.Build.VERSION.SDK_INT<31 || exo==null || exoView==null){
            message("Türkçeye çevir","Android 12 veya üzeri, cihaz çeviri hizmeti ve Media3 metin altyazısı gerekir.");return;
        }
        String[] codes={"","en","de","fr","es","it","ar","ru","nl","pt"};
        new android.app.AlertDialog.Builder(activity).setTitle("Türkçeye çevir · Altyazının dili")
            .setItems(new String[]{"Çeviriyi kapat","İngilizce","Almanca","Fransızca","İspanyolca","İtalyanca","Arapça","Rusça","Felemenkçe","Portekizce"},(dialog,i)->{
                stopTranslation();
                if(i==0 || exo==null || exoView==null)return;
                android.widget.Toast.makeText(activity,"Cihazın çeviri desteği kontrol ediliyor…",android.widget.Toast.LENGTH_SHORT).show();
                translation=new TurkishCues(activity,exo,exoView.getSubtitleView());
                translation.start(codes[i]);
            }).setNegativeButton("Vazgeç",null).show();
    }
    private void chooseSubtitles(){
        List<String> names=new ArrayList<>();
        List<Runnable> choices=new ArrayList<>();
        if(exo!=null){
            ExoPlayer active=exo;
            int type=androidx.media3.common.C.TRACK_TYPE_TEXT;
            names.add("Kapalı");
            choices.add(()->{if(exo==active)active.setTrackSelectionParameters(active.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type,true).build());if(exo==active&&live)preferences.edit().putBoolean("off:"+audioKey,true).apply();});
            for(var group:active.getCurrentTracks().getGroups()){
                if(group.getType()!=type)continue;
                for(int i=0;i<group.length;i++)if(group.isTrackSupported(i)){
                    var format=group.getTrackFormat(i);
                    names.add(format.label!=null?format.label:format.language!=null?format.language:"Altyazı "+names.size());
                    var track=new androidx.media3.common.TrackSelectionOverride(group.getMediaTrackGroup(),i);
                    choices.add(()->{if(exo==active)active.setTrackSelectionParameters(active.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(type).setTrackTypeDisabled(type,false).addOverride(track).build());if(exo==active)saveLanguage(track,false);});
                }
            }
        }else if(vlc!=null){
            MediaPlayer active=vlc;
            names.add("Kapalı");choices.add(()->{if(vlc==active&&active.setSpuTrack(-1)&&live)preferences.edit().putInt("vs:"+audioKey,-1).apply();});
            var tracks=active.getSpuTracks();
            if(tracks!=null)for(var track:tracks)if(track.id>=0){
                names.add(track.name);choices.add(()->{if(vlc==active&&active.setSpuTrack(track.id)&&live)preferences.edit().putInt("vs:"+audioKey,track.id).apply();});
            }
        }
        if(names.size()<2){message("Altyazı","Bu yayında seçilebilir altyazı bulunamadı.");return;}
        new android.app.AlertDialog.Builder(activity).setTitle("Altyazı")
            .setItems(names.toArray(new String[0]),(dialog,choice)->choices.get(choice).run())
            .setNegativeButton("Kapat",null).show();
    }
    private void pauseIcon(){
        String name=paused?"Oynat":"Duraklat";
        pauseButton.setText(paused?"▶":"Ⅱ");
        pauseButton.setContentDescription(name);
        if(hintOwner==pauseButton)showControlHint(pauseButton,false);
    }
    private void failed(int token){
        if(closed||token!=serial||waitingForForegroundPlayback)return;
        ++serial; // invalidate duplicate decoder errors and callbacks from this attempt
        cancelDeadline();
        connected=false;
        long now=android.os.SystemClock.elapsedRealtime();
        pendingRetry=()->{
            if(closed||paused||waitingForForegroundPlayback||serial!=token+1)return;
            next();
        };
        if(!paused)timer.postDelayed(pendingRetry,retries.delayAfterFailure(now));
    }
    private void next(){
        if(playbackFailed){playbackFailed=false;pauseIcon();}
        if(closed)return;
        lastPosition=-1;
        connected=false;
        if(!isTvLivePlayback())showControls();
        if(!live)resumeAt=Math.max(resumeAt,position());
        ++serial;
        clearEngine();
        automaticVlcTrack=-1;updateQualityLabel(0);
        long now=android.os.SystemClock.elapsedRealtime();
        if(retries.stable(now))index--; // reconnect to the last working source first
        if(!retries.begin(now)){
            index=attempts.size();
            status.setText(SalonLanguage.text(activity,"Yayın bulunmadı")+(sourceMissing?" (404)":""));
            if(phoneMode){showControls();if(controlsVisible())pauseButton.setVisibility(View.VISIBLE);}
            status.setVisibility(View.VISIBLE);engine.setText("");
            playbackFailed=true;
            pauseButton.setText("↻");
            pauseButton.setContentDescription(SalonLanguage.text(activity,"Yeniden Dene"));
            if(hintOwner==pauseButton)showControlHint(pauseButton,false);
            frame.setKeepScreenOn(false);
            android.util.Log.w("SalonPlayback","All playback attempts failed");
            return;
        }
        do{index=(index+1)%attempts.size();}
        while(attempts.get(index).vlc()&&(SalonOptions.strictHardware(decoderMode)||decoderMode==4));
        Attempt attempt=attempts.get(index);
        frame.setKeepScreenOn(!paused);
        int token=serial;
        String name=attempt.vlc()?"VLC":"ExoPlayer";
        engine.setText(name);
        status.setText(retries.label()+" · "+name+" · "+SalonLanguage.text(activity,"Yayın açılıyor…"));
        status.setVisibility(View.VISIBLE);
        android.util.Log.i("SalonPlayback","Starting "+name+" attempt "+retries.label());
        try{
            if(attempt.vlc())startVlc(attempt.uri(),token);
            else startExo(attempt.uri(),token);
            watch(token);
        }catch(RuntimeException|LinkageError failure){
            android.util.Log.w("SalonPlayback",name+" startup failed: "+failure.getClass().getSimpleName());
            failed(token);
        }
    }
    private void watch(int token){
        cancelDeadline();
        deadline=()->{if(token==serial&&!closed&&!paused){android.util.Log.w("SalonPlayback","Playback timed out");failed(token);}};
        timer.postDelayed(deadline,(live?8500:12000)+SalonOptions.vlcCache(bufferLevel,live));
    }
    private void cancelDeadline(){if(deadline!=null){timer.removeCallbacks(deadline);deadline=null;}}
    private void videoConfirmed(int token,int choice){
        if(!live||decoderMode!=1||!vlcAvailable()||preferences.contains(engineKey())
                ||index<0||index>=attempts.size()||!attempts.get(index).uri().equals(attempts.get(0).uri()))return;
        timer.postDelayed(()->{
            if(closed||paused||serial!=token||!connected||activeEngine()!=choice||preferences.contains(engineKey()))return;
            if(choice==1&&!exo.isPlaying())return;
            if(choice==0&&!vlc.isPlaying())return;
            preferences.edit().putInt("videoEngine:"+audioKey,choice).apply();
        },8000);
    }
    private void ready(int token,String name){
        if(closed||token!=serial)return;
        cancelDeadline();
        boolean first=!connected;connected=true;
        retries.ready(android.os.SystemClock.elapsedRealtime());
        if(startup<0){startup=android.os.SystemClock.elapsedRealtime()-began;
            if(live&&activity instanceof SalonActivity host)host.liveReady(this,startup);
        }
        if(first&&vlc!=null)restoreTracks();
        if(first&&!isTvLivePlayback())showControls();
        if(status.getVisibility()!=View.GONE)android.util.Log.i("SalonPlayback",name+" playback started");
        sourceMissing=false;status.setVisibility(View.GONE);
    }
    private void startExo(String uri,int token){
        exo=new ExoPlayer.Builder(activity,SalonOptions.renderers(activity,decoderMode))
            .setLoadControl(SalonOptions.loadControl(bufferLevel,live))
            .setMediaSourceFactory(PlaylistOptions.mediaFactory(activity,source))
            .setTrackSelector(SalonOptions.trackSelector(activity,decoderMode,hideInitialSubtitles)).build();
        exoView=new PlayerView(activity);
        exoView.setPlayer(exo);exoView.setUseController(false);
        video.addView(exoView,0,new FrameLayout.LayoutParams(-1,-1));

        exo.addListener(new Player.Listener(){
            private boolean firstFrame;
            @Override public void onTracksChanged(androidx.media3.common.Tracks tracks){
                if(closed||token!=serial||preferredQuality==0||manualQuality==preferredQuality)return;
                var override=exoQualityTracks(tracks).get(preferredQuality);
                if(override!=null)selectExoQuality(exo,preferredQuality,override);
            }
            @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size){
                if(!closed&&token==serial)applyScale();
            }
            @Override public void onRenderedFirstFrame(){
                if(closed||token!=serial)return;
                if(!firstFrame)videoConfirmed(token,1);
                firstFrame=true;ready(token,"ExoPlayer");
            }
            @Override public void onPlaybackStateChanged(int state){
                if(closed||token!=serial)return;
                if(state==Player.STATE_READY){
                    if(firstFrame||(!(live&&LiveEnginePolicy.uhd(title))&&exo.getCurrentTracks().getGroups().stream().noneMatch(g->g.getType()==androidx.media3.common.C.TRACK_TYPE_VIDEO)))ready(token,"ExoPlayer");
                    else if(!paused&&deadline==null)watch(token);
                }
                else if(state==Player.STATE_BUFFERING&&!paused){if(connected)stalls++;watch(token);}
                else if(state==Player.STATE_ENDED&&live&&!paused)failed(token);
                else if(state==Player.STATE_ENDED&&!live&&!paused)episodeEnd.run();
            }
            @Override public void onPlayerError(PlaybackException error){
                if(closed||token!=serial)return;
                if(error.getCause() instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException response)
                    sourceMissing=response.responseCode==404;
                android.util.Log.w("SalonPlayback","ExoPlayer error: "+error.getErrorCodeName());
                failed(token);
            }
        });
        exo.setMediaItem(MediaItem.fromUri(uri));
        if(!live&&resumeAt>0)exo.seekTo(resumeAt);
        restoreTracks();applyScale();applyAudioProfile();exo.prepare();exo.play();
    }
    private void startVlc(String uri,int token){
        lib=new LibVLC(activity,new ArrayList<>());
        vlc=new MediaPlayer(lib);
        vlcView=new VLCVideoLayout(activity);
        video.addView(vlcView,0,new FrameLayout.LayoutParams(-1,-1));
        vlc.attachViews(vlcView,null,false,false);
        boolean[] videoOutput={false};
        vlc.setEventListener(event->{
            int type=event.type;
            boolean showingVideo=type==MediaPlayer.Event.Vout&&event.getVoutCount()>0;
            float buffering=type==MediaPlayer.Event.Buffering?event.getBuffering():100f;
            timer.post(()->{
                if(closed||token!=serial)return;
                if(type==MediaPlayer.Event.EndReached&&!live&&!paused)episodeEnd.run();
                if(type==MediaPlayer.Event.EncounteredError||(type==MediaPlayer.Event.EndReached&&live&&!paused)){
                    android.util.Log.w("SalonPlayback","VLC playback failed");failed(token);
                }else if(type==MediaPlayer.Event.Playing){
                    applyAudioProfile();
                    if(!live&&resumeAt>0){vlc.setTime(resumeAt);resumeAt=0;}
                    restoreVlcQuality();
                    if(videoOutput[0]||!live||!LiveEnginePolicy.uhd(title))ready(token,"VLC");
                    else if(deadline==null&&!paused)watch(token);
                }else if(showingVideo){
                    if(!videoOutput[0])videoConfirmed(token,0);
                    videoOutput[0]=true;
                    restoreVlcQuality();ready(token,"VLC");}
                else if(type==MediaPlayer.Event.Buffering&&buffering<100f&&!paused&&deadline==null)watch(token);
            });
        });
        Media media=new Media(lib,Uri.parse(uri));
        try{
            media.setHWDecoderEnabled(decoderMode!=5,false);
            if(hideInitialSubtitles)media.addOption(":sub-track=-1");
            media.addOption(":network-caching="+SalonOptions.vlcCache(bufferLevel,live));
            media.addOption(":http-user-agent="+(source==null?PlaylistOptions.DEFAULT_AGENT:source.options().userAgent()));
            vlc.setMedia(media);
        }finally{media.release();}
        applyScale();vlc.play();
    }
    private void restoreVlcQuality(){
        if(preferredQuality==0||manualQuality==preferredQuality)return;
        Integer track=vlcQualityTracks(vlc).get(preferredQuality);
        if(track!=null)selectVlcQuality(vlc,preferredQuality,track);
    }
    long position(){return exo!=null?exo.getCurrentPosition():vlc!=null?Math.max(0,vlc.getTime()):resumeAt;}
    long duration(){return exo!=null?exo.getDuration():vlc!=null?vlc.getLength():0;}
    void pause(){
        paused=true;
        if(pendingRetry!=null)timer.removeCallbacks(pendingRetry);
        frame.setKeepScreenOn(false);
        showControls();
        pauseIcon();
        cancelDeadline();
        if(exo!=null)exo.pause();
        if(vlc!=null)vlc.pause();
    }

    void resume(){
        if(playbackFailed){restartAt(0);return;}
        paused=false;
        pauseIcon();
        if(waitingForForegroundPlayback){
            waitingForForegroundPlayback=false;
            restartAt(index);
            return;
        }
        if(pendingRetry!=null){timer.removeCallbacks(pendingRetry);timer.post(pendingRetry);return;}
        frame.setKeepScreenOn(exo!=null||vlc!=null);
        showControls();
        if(exo!=null)exo.play();
        if(vlc!=null)vlc.play();
        if(status.getVisibility()==View.VISIBLE&&index<attempts.size())watch(serial);
    }

    void suspendForBackground(){
        frame.setKeepScreenOn(false);
        if(waitingForForegroundPlayback||closed||index<0||index>=attempts.size())return;
        if(!live)resumeAt=position();
        waitingForForegroundPlayback=true;
        connected=false;
        ++serial;
        clearEngine();
    }

    void restoreAfterBackground(){
        if(!waitingForForegroundPlayback||closed)return;
        if(!paused)resume();
        else showControls();
    }

    private static final java.util.concurrent.Executor VLC_RELEASE=
        java.util.concurrent.Executors.newSingleThreadExecutor();

    private void clearEngine(){
        if(pendingRetry!=null){timer.removeCallbacks(pendingRetry);pendingRetry=null;}
        cancelDeadline();
        stopTranslation();
        if(exoView!=null){exoView.setPlayer(null);video.removeView(exoView);exoView=null;}
        if(exo!=null){exo.release();exo=null;}
        var oldPlayer=vlc;
        var oldCore=lib;
        vlc=null;
        lib=null;
        if(oldPlayer!=null){
            oldPlayer.setEventListener(null);
            oldPlayer.detachViews();
        }
        if(vlcView!=null){video.removeView(vlcView);vlcView=null;}
        if(oldPlayer!=null||oldCore!=null)VLC_RELEASE.execute(()->{
            try{
                if(oldPlayer!=null){
                    try{oldPlayer.stop();}
                    finally{oldPlayer.release();}
                }
            }finally{
                if(oldCore!=null)oldCore.release();
            }
        });
    }
    void close(){if(closed)return;closed=true;light.close();frame.setKeepScreenOn(false);if(trackMenu!=null)trackMenu.dismiss();timer.removeCallbacksAndMessages(null);var attributes=activity.getWindow().getAttributes();attributes.screenBrightness=initialBrightness;activity.getWindow().setAttributes(attributes);clearEngine();}
}


