package com.zorlu.salon;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

public final class SalonActivity extends Activity {
    private static final int BLACK=0xff101012, PANEL=0xff1d1c20, AMBER=0xffffad3f, WHITE=0xfff7f4ef, GRAY=0xffb7b4b0;
    private static final int MATCH=-1, WRAP=-2;
    private static final int SAVE_BACKUP=42, RESTORE_BACKUP=43;
    private static final int PLAYLIST_FILE=44;
    private java.util.function.Consumer<android.net.Uri> playlistFileReceiver;
    private final Runnable playlistRefresh=this::refreshPlaylistIfDue;
    private long playlistRetryAfter;
    private long sleepUntil;
    private final Runnable sleepTimer=this::finishSleepTimer;
    private static final String[] LIVE_GROUPS={"Ulusal","Haber","Spor","Belgesel","Çocuk","Müzik","Yerel","Diğer"};
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final ExecutorService guideWorker=Executors.newSingleThreadExecutor();
    private Library.Source startupSource;
    private Library.Catalog startupLead;
    private final ExecutorService artwork=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(24),new ThreadPoolExecutor.DiscardOldestPolicy());
    private final android.util.LruCache<String,Bitmap> images=new android.util.LruCache<>(5*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return value.getAllocationByteCount();}
    };
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final List<Library.Item> recent=new ArrayList<>();
    private SharedPreferences preferences;
    private Library.Source source;
    private static final long REMINDER_LEAD=5*60*1000L;
    private record ProgrammeReminder(String channelId,String channelName,String title,long startsAt){}
    private boolean foreground;
    private AlertDialog reminderAlert;
    private final Runnable reminderCheck=this::checkProgrammeReminders;
    private Library.Catalog data=new Library.Catalog(Collections.emptyList(),"");
    private LinearLayout page, body;
    private SalonPlayback player;
    private SalonMultiScreen multiScreen;
    private List<List<Library.Item>> indexed=Arrays.asList(Collections.emptyList(),Collections.emptyList(),Collections.emptyList());
    private Map<String,List<Library.Item>> filmGenres=Collections.emptyMap();
    private Map<String,List<Library.Item>> seriesGenres=Collections.emptyMap();
    private Map<String,String> alternateFilmArt=Collections.emptyMap();
    private int filmGenre,filmPosition;
    private Library.Item filmDetailItem;
    private Library.Item playing;
    private android.media.MediaPlayer introSound;
    private ExoPlayer livePreviewPlayer;
    private PlayerView livePreviewView;
    private Runnable pendingLivePreview, updateLiveProgramme, livePreviewTimeout;
    private Library.Item selectedLiveChannel;
    private String browserCategory="Tüm Kanallar";
    private final List<Library.Item> recentLive=new ArrayList<>();
    private final Map<Library.Item,Integer> channelNumbers=new HashMap<>();
    private String screen="Anasayfa";
    private Library.Item replayChannel;
    private int replayDay;
    private long replayProgram=-1;
    private Runnable duringBack;
    private boolean busy, opened;
    private Map<String,List<Library.Program>> programs=Collections.emptyMap();
    private boolean guideLoading;
    private String guideStatus="";
    private volatile int guideRequest;
    private long guideStart;
    private String liveFilter="Tüm Kanallar";
    private Map<String,List<Library.Item>> channelGenres=Collections.emptyMap();
    private Library.Item lastGuideChannel;
    private String guideFocus, homeFocus;
    private boolean guideFromHome;
    private final java.text.SimpleDateFormat clockFormat=new java.text.SimpleDateFormat("HH:mm",Locale.ROOT);

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        preferences=getSharedPreferences("salon",MODE_PRIVATE);
        String prior=preferences.getString("address","");
        if(!prior.isEmpty()){
            startupSource=new Library.Source(prior,preferences.getString("user",""),
                preferences.getString("password",""),preferences.getString("guide",""),preferences.getString("listName",""),
                readPlaylistOptions(preferences.getString("playlistOptions","")));
            if(!startupSource.options().enabled())startupSource=null;
            Library.Source savedSource=startupSource;
            if(savedSource!=null)network.execute(()->{
                Library.Catalog lead=Library.readCache(this,savedSource,true);
                if(lead!=null)runOnUiThread(()->{if(!opened)startupLead=lead;});
            });
        }
        applyDeviceOrientation();
        FrameLayout stage=new FrameLayout(this);
        stage.setBackgroundColor(0xff040b19);
        stage.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        Bitmap emblem=BitmapFactory.decodeResource(getResources(),R.drawable.intro_gold_emblem);
        View logo=new View(this){
            private final Paint imagePaint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            private final Paint lightPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF frame=new RectF();
            private final RectF rimBounds=new RectF();
            private final Path rim=new Path();
            private final LinearGradient light=new LinearGradient(-1f,0f,1f,0f,
                new int[]{0x00ffda98,0x50ffdf9d,0x00ffda98},null,Shader.TileMode.CLAMP);
            private final Matrix lightPosition=new Matrix();
            private final long started=SystemClock.uptimeMillis();

            @Override protected void onDraw(Canvas canvas){
                boolean animated=android.animation.ValueAnimator.areAnimatorsEnabled();
                long elapsed=animated?SystemClock.uptimeMillis()-started:2500L;
                float entry=Math.min(1f,elapsed/1050f);
                float eased=1f-(1f-entry)*(1f-entry);
                float fit=Math.min(getWidth()/(float)emblem.getWidth(),getHeight()/(float)emblem.getHeight());
                float width=emblem.getWidth()*fit*(0.9f+0.1f*eased);
                float height=emblem.getHeight()*fit*(0.9f+0.1f*eased);
                float left=(getWidth()-width)/2f;
                float top=(getHeight()-height)/2f;
                frame.set(left,top,left+width,top+height);
                imagePaint.setAlpha(Math.round(255f*eased));
                canvas.drawBitmap(emblem,null,frame,imagePaint);

                if(elapsed>=650 && elapsed<2250){
                    float progress=(elapsed-650f)/1600f;
                    rimBounds.set(left+width*.292f,top+height*.113f,left+width*.708f,top+height*.865f);
                    rim.rewind();
                    rim.addOval(rimBounds,Path.Direction.CW);
                    float beamCenter=rimBounds.left+rimBounds.width()*(1.3f*progress-.15f);
                    lightPosition.setScale(width*.055f,1f);
                    lightPosition.postTranslate(beamCenter,0f);
                    light.setLocalMatrix(lightPosition);
                    lightPaint.setShader(light);
                    lightPaint.setAlpha(Math.round(255f*(float)Math.sin(Math.PI*progress)));
                    int layer=canvas.save();
                    canvas.clipPath(rim);
                    canvas.drawRect(rimBounds,lightPaint);
                    canvas.restoreToCount(layer);
                }
                if(elapsed<2250)postInvalidateOnAnimation();
            }
        };
        stage.addView(logo,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        setContentView(stage);
        introSound=android.media.MediaPlayer.create(this,R.raw.intro_sound);
        if(introSound!=null)introSound.start();
        timer.postDelayed(()->{
            if(isFinishing()||isDestroyed())return;
            releaseIntroSound();appUpdate=new SalonUpdate(this);appUpdate.checkAtStartup(this::start);
        },3100);
    }
    private String installedVersion(){
        try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException e){return "";}
    }
    private void showAppInformation(){
        String info=tr("Sürüm")+" "+installedVersion()+"\n"
            +tr("Yapımcı")+" · "+getString(R.string.salon_developer_email)+"\n\n"
            +tr("ZORLUIPTV, Android telefon ve Android TV için bir IPTV oynatıcısıdır. M3U dosyası, M3U bağlantısı veya Xtream hesabı ekleyerek kendi listenizi oynatabilirsiniz.")
            +"\n\n"+tr("Uygulama yayın, abonelik veya hazır oynatma listesi sunmaz.");
        String email=getString(R.string.salon_developer_email);
        String[] labels={"GitHub","X","YouTube","Instagram","Facebook","E-posta"};
        String[] links={"https://github.com/mustafazorlu1975-arch/ZORLUIPTV-Salon","https://x.com/ninjamusti",
            "https://www.youtube.com/channel/UCDYTLbb7KK3lE71BKPWt7uA","https://www.instagram.com/mustafazorlu1975/",
            "https://www.facebook.com/me","mailto:"+email};
        LinearLayout details=column();
        details.setPadding(dp(18),dp(12),dp(18),dp(12));
        details.addView(text(info,15,WHITE,false));
        for(int i=0;i<labels.length;i++){
            String label=labels[i],link=links[i];
            details.addView(button(label,false,()->openInformationLink(label,link)));
            gap(details,4);
        }
        ScrollView list=new ScrollView(this);list.addView(details);
        new AlertDialog.Builder(this).setTitle(tr("Uygulama Bilgisi")).setView(list)
            .setPositiveButton(tr("Kapat"),null).show();
    }

    private void openInformationLink(String label,String link){
        try{
            startActivity(new Intent(link.startsWith("mailto:")?Intent.ACTION_SENDTO:Intent.ACTION_VIEW,android.net.Uri.parse(link)));
        }catch(RuntimeException unavailable){
            new AlertDialog.Builder(this).setTitle(label).setMessage(link.replace("mailto:",""))
                .setPositiveButton("Kapat",null).show();
        }
    }
    private void start() {
        if(opened || isFinishing() || isDestroyed()) return;
        opened=true;
        releaseIntroSound();
        if(!preferences.contains("deviceMode")){chooseDeviceMode(true);return;}
        finishStartup();
    }
    private void releaseIntroSound(){
        if(introSound==null)return;
        introSound.release();
        introSound=null;
    }
    private boolean phoneMode(){return "phone".equals(preferences.getString("deviceMode","tv"));}
    private void applyDeviceOrientation(){
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }
    private void finishStartup(){
        applyDeviceOrientation();
        if(startupSource==null)setup();
        else{
            if(startupLead!=null){
                publishCatalog(startupSource,startupLead,false);
                startupLead=null;
            }
            connect(startupSource,false,null,true);
        }
    }
    private void chooseDeviceMode(boolean firstLaunch){
        startPage("Cihazını Seç",false);
        page.removeViewAt(0);
        page.setBackground(new GradientDrawable(GradientDrawable.Orientation.BL_TR,
            new int[]{0xff05366d,0xff020a1a,0xff05101f,0xff4b2406}));
        if(!firstLaunch)duringBack=()->settingsDetail(5);
        boolean compact=getResources().getConfiguration().screenWidthDp<600;
        gap(body,compact?66:18);
        LinearLayout mark=brand(compact?32:54,compact?62:96);
        LinearLayout.LayoutParams markSlot=new LinearLayout.LayoutParams(WRAP,WRAP);
        markSlot.gravity=Gravity.CENTER_HORIZONTAL;body.addView(mark,markSlot);
        gap(body,compact?15:5);
        TextView heading=text("Cihazını Seç",compact?30:41,WHITE,true);heading.setGravity(Gravity.CENTER);
        body.addView(heading);gap(body,compact?18:22);
        LinearLayout cards=row();
        LinearLayout.LayoutParams cardsSlot=new LinearLayout.LayoutParams(compact?MATCH:dp(Math.min(660,getResources().getConfiguration().screenWidthDp-66)),WRAP);
        cardsSlot.gravity=Gravity.CENTER_HORIZONTAL;body.addView(cards,cardsSlot);
        boolean television=(getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_TYPE_MASK)
            ==android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
        for(boolean phone:new boolean[]{false,true}){
            LinearLayout card=column();card.setGravity(Gravity.CENTER);
            card.setFocusable(true);card.setFocusableInTouchMode(true);
            StateListDrawable backdrop=new StateListDrawable();
            for(boolean focused:new boolean[]{true,false}){
                GradientDrawable surface=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    focused?new int[]{0xff302016,0xff071626}:new int[]{0xff081c35,0xff030e20});
                surface.setCornerRadius(dp(22));surface.setStroke(dp(focused?3:1),focused?0xffffbd26:0xff436b9d);
                backdrop.addState(focused?new int[]{android.R.attr.state_focused}:new int[0],surface);
            }
            card.setBackground(backdrop);
            ImageView icon=new ImageView(this);
            icon.setImageResource(phone?R.drawable.device_phone:R.drawable.film_tv);
            icon.setColorFilter(phone?FILM_CYAN:WHITE);
            int iconSize=dp(compact?66:104);
            card.addView(icon,new LinearLayout.LayoutParams(iconSize,iconSize));
            gap(card,10);
            card.addView(text(phone?"Telefon":"TV",compact?23:37,WHITE,true));
            TextView hint=text(phone?"Dokunarak kullan":"Kumandayla kullan",compact?12:18,WHITE,false);
            hint.setGravity(Gravity.CENTER);card.addView(hint);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,dp(compact?180:238),1);
            if(!phone)slot.rightMargin=dp(12);
            cards.addView(card,slot);
            card.setOnClickListener(v->{
                preferences.edit().putString("deviceMode",phone?"phone":"tv").apply();
                if(firstLaunch)finishStartup();
                else{applyDeviceOrientation();settingsDetail(5);}
            });
            if(firstLaunch?phone!=television:phone==phoneMode())card.requestFocus();
        }
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){ LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private LinearLayout row(){ LinearLayout v=new LinearLayout(this);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private TextView text(String label,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(tr(label));
        v.setTextSize(size*SalonOptions.textFactor(preferences));
        v.setTextColor(color);
        if(bold)v.setTypeface(null,Typeface.BOLD);
        return v;
    }
    private String tr(String label){return SalonLanguage.text(this,label);}
    private GradientDrawable shape(int fill,int border){
        GradientDrawable d=new GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(8));
        if(border!=0)d.setStroke(dp(2),border);return d;
    }
    private void selectable(View v,int fill){
        StateListDrawable state=new StateListDrawable();
        state.addState(new int[]{android.R.attr.state_focused},shape(fill,themeColor(2)));
        state.addState(new int[0],shape(fill,0));
        v.setBackground(state);v.setFocusable(true);v.setFocusableInTouchMode(true);
    }
    private View button(String label,boolean primary,Runnable action){
        TextView v=text(label,14,primary?BLACK:WHITE,true);
        v.setGravity(Gravity.CENTER);v.setPadding(dp(13),dp(8),dp(13),dp(8));
        selectable(v,primary?AMBER:PANEL);v.setOnClickListener(w->action.run());return v;
    }
    private void gap(LinearLayout parent,int size){parent.addView(new View(this),new LinearLayout.LayoutParams(1,dp(size)));}
    private LinearLayout brand(){
        LinearLayout line=row();
        ImageView logo=new ImageView(this);
        logo.setImageResource(R.drawable.brand_zorlu_banner);
        logo.setContentDescription("ZORLU IPTV");
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        line.addView(logo,new LinearLayout.LayoutParams(dp(compactFilms()?104:150),MATCH));
        return line;
    }
    private LinearLayout brand(int labelSize,int logoSize){
        LinearLayout line=row();ImageView logo=new ImageView(this);
        logo.setImageResource(R.drawable.logo);line.addView(logo,new LinearLayout.LayoutParams(dp(logoSize),dp(logoSize)));
        TextView name=text("ZORLUIPTV",labelSize,WHITE,true);
        android.text.SpannableString style=new android.text.SpannableString("ZORLUIPTV");
        style.setSpan(new android.text.style.ForegroundColorSpan(0xff26dcfa),5,9,0);
        style.setSpan(new android.text.style.ForegroundColorSpan(0xfff5f9ff),0,5,0);name.setText(style);
        line.addView(name);return line;
    }
    private void startPage(String active,boolean tabs){
        playlistFileReceiver=null;
        closeMultiScreen();
        if(body!=null&&screen.equals("Anasayfa")&&!active.equals("Anasayfa")){
            View focused=page.findFocus();if(focused!=null&&focused.getTag() instanceof String key)homeFocus=key;
        }
        stopLivePreview();cancelMediaPreview();updateLiveProgramme=null;
        screen=active; duringBack=null;
        page=column();page.setBackgroundColor(themeColor(0));
        int inset=compactHome()?12:27;
        page.setPadding(dp(inset),dp(11),dp(inset),dp(12));
        LinearLayout navbar=row();navbar.addView(brand(),new LinearLayout.LayoutParams(tabs?dp(180):WRAP,dp(42)));
        if(tabs){
            String[] labels={"Canlı TV","Filmler","Diziler","Ara","Ayarlar"};
            Runnable[] actions={this::live,()->catalog(1),()->catalog(2),this::search,this::settings};
            for(int i=0;i<labels.length;i++){
                boolean selected=active.equals(labels[i]);
                int index=i;
                TextView tab=text(labels[i],15,selected?AMBER:WHITE,true);
                tab.setGravity(Gravity.CENTER);
                selectable(tab,selected?0xff302317:BLACK);
                tab.setOnClickListener(v->actions[index].run());
                navbar.addView(tab,new LinearLayout.LayoutParams(0,dp(38),1));
                if(selected) tab.requestFocus();
            }
        }
        boolean homePage=active.equals("Anasayfa");
        if(homePage)page.addView(navbar,new LinearLayout.LayoutParams(MATCH,dp(46)));
        else page.addView(navbar);
        gap(page,homePage?4:9);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);
        body=column();scroll.addView(body);
        page.addView(scroll,new LinearLayout.LayoutParams(MATCH,0,1));
        setContentView(page);
    }
    private void setup(){
        startPage("Kurulum",false);
        if(source!=null)duringBack=this::home;
        gap(body,31);
        body.addView(text("Yayın kaynağını ekle",36,WHITE,true));
        body.addView(text("Başlamak için bir bağlantı yöntemi seç.",18,GRAY,false));
        gap(body,28);
        LinearLayout sources=row();
        String[] names={"Xtream","M3U Bağlantısı","Dosyadan Ekle"};
        String[] tips={"Sunucu, kullanıcı adı ve şifre","Oynatma listesi adresi","Cihazdan M3U dosyası seç"};
        for(int i=0;i<names.length;i++){
            int mode=i;
            LinearLayout tile=column();tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(12),dp(10),dp(12),dp(10));
            String[] symbols={"▤","≡","↓"};
            TextView icon=text(symbols[i],28,AMBER,true);icon.setGravity(Gravity.CENTER);tile.addView(icon);
            TextView heading=text(names[i],22,WHITE,true);heading.setGravity(Gravity.CENTER);tile.addView(heading);
            gap(tile,6);
            TextView description=text(tips[i],14,GRAY,false);description.setGravity(Gravity.CENTER);tile.addView(description);
            selectable(tile,PANEL);
            tile.setOnClickListener(v->{form(mode==0,null,mode==2);});
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,dp(140),1);params.rightMargin=dp(10);
            sources.addView(tile,params);
        }
        body.addView(sources);
        if(!savedProfiles().isEmpty())body.addView(button("Kayıtlı Listeler",false,this::chooseProfile));
        sources.getChildAt(0).requestFocus();
    }
    private EditText field(LinearLayout form,String label,String hint,int type){
        gap(form,8);form.addView(text(label,14,WHITE,true));
        EditText edit=new EditText(this);edit.setTextSize(16);edit.setInputType(type);
        edit.setSingleLine(true);
        if(type==129)edit.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        edit.setHint(hint);edit.setTextColor(WHITE);edit.setHintTextColor(GRAY);
        edit.setPadding(dp(12),0,dp(12),0);selectable(edit,PANEL);
        form.addView(edit,new LinearLayout.LayoutParams(MATCH,dp(40)));return edit;
    }
    private void form(boolean xtream,Library.Source editing,boolean pickImmediately){
        startPage("Bağlantı",false);duringBack=this::setup;
        LinearLayout form=column();
        LinearLayout.LayoutParams width=new LinearLayout.LayoutParams(Math.min(dp(630),getResources().getDisplayMetrics().widthPixels-dp(74)),WRAP);
        width.gravity=Gravity.CENTER_HORIZONTAL;body.addView(form,width);
        LinearLayout heading=row();
        form.addView(heading,new LinearLayout.LayoutParams(MATCH,WRAP));
        TextView back=(TextView)button("←",false,this::setup);back.setContentDescription(tr("Geri"));
        heading.addView(back,new LinearLayout.LayoutParams(dp(48),WRAP));
        TextView headingText=text(xtream?"Xtream ile bağlan":"Yeni M3U Listesi",24,WHITE,true);
        headingText.setPadding(dp(10),0,dp(6),0);
        heading.addView(headingText,new LinearLayout.LayoutParams(0,WRAP,1));
        TextView save=(TextView)button("✓",true,()->{});save.setContentDescription(tr("Kaydet"));
        heading.addView(save,new LinearLayout.LayoutParams(dp(52),WRAP));
        EditText listName=field(form,"Liste adı","İsteğe bağlı",1);
        listName.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        EditText user=xtream?field(form,"Kullanıcı adı","",1):null;
        EditText password=xtream?field(form,"Şifre","",129):null;
        if(password!=null){
            form.removeView(password);
            FrameLayout passwordBox=new FrameLayout(this);
            form.addView(passwordBox,new LinearLayout.LayoutParams(MATCH,dp(40)));
            password.setPaddingRelative(dp(12),0,dp(53),0);
            passwordBox.addView(password,new FrameLayout.LayoutParams(MATCH,MATCH));
            TextView visibility=(TextView)button("👁︎",false,()->{});
            visibility.setTextSize(21);
            visibility.setPadding(0,0,0,0);
            visibility.setContentDescription("Şifreyi göster");
            password.setId(View.generateViewId());
            visibility.setId(View.generateViewId());
            password.setNextFocusRightId(visibility.getId());
            visibility.setNextFocusLeftId(password.getId());
            visibility.setOnClickListener(view->{
                boolean reveal=password.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod;
                int selectionStart=password.getSelectionStart(),selectionEnd=password.getSelectionEnd();
                password.setTransformationMethod(reveal?null:android.text.method.PasswordTransformationMethod.getInstance());
                if(selectionStart>=0&&selectionEnd>=0)password.setSelection(selectionStart,selectionEnd);
                visibility.setContentDescription(reveal?"Şifreyi gizle":"Şifreyi göster");
                visibility.setTextColor(reveal?AMBER:WHITE);
            });
            FrameLayout.LayoutParams eyePosition=new FrameLayout.LayoutParams(dp(44),MATCH,Gravity.END);
            eyePosition.setMargins(dp(3),dp(3),dp(3),dp(3));
            passwordBox.addView(visibility,eyePosition);
        }
        EditText address=field(form,xtream?"Sunucu adresi":"Liste bağlantısı",xtream?"https://sunucu.example:8080":"https://sunucu.example/liste.m3u",17);
        String draftKey=playlistDraftKey(xtream,editing);
        org.json.JSONObject draft=readOptionsJson(preferences.getString(draftKey,""));
        PlaylistOptions initial=draft!=null?PlaylistOptions.from(draft):editing==null?PlaylistOptions.DEFAULTS:editing.options();
        String[] localFile={editing!=null&&editing.address().startsWith("content:")?editing.address():""};
        if(editing!=null){
            listName.setText(editing.name());
            if(localFile[0].isEmpty())address.setText(editing.address());
            if(xtream){user.setText(editing.user());password.setText(editing.password());}
        }
        if(!xtream){
            gap(form,8);
            form.addView(button("Dosya seç",false,this::pickPlaylistFile),new LinearLayout.LayoutParams(MATCH,WRAP));
            TextView fileLabel=text(localFile[0].isEmpty()?"":"M3U dosyası seçildi",13,WHITE,false);
            fileLabel.setVisibility(localFile[0].isEmpty()?View.GONE:View.VISIBLE);
            form.addView(fileLabel);
            form.addView(text("http:// veya https:// ile başlayan bir liste bağlantısı gir veya cihazdan M3U dosyası seç.",13,GRAY,false));
            playlistFileReceiver=uri->{
                localFile[0]=uri.toString();address.setText("");
                fileLabel.setText(tr("M3U dosyası seçildi"));fileLabel.setVisibility(View.VISIBLE);
            };
        }
        EditText guide=xtream?null:field(form,"Yayın Rehberi (EPG) bağlantısı","İsteğe bağlı",17);
        if(guide!=null&&editing!=null)guide.setText(editing.guide());
        TextView feedback=text("",14,AMBER,true);
        form.addView(feedback);
        CheckBox defaultAgent=new CheckBox(this);defaultAgent.setText(tr("Varsayılan User-Agent’ı kullan"));
        defaultAgent.setTextColor(WHITE);defaultAgent.setButtonTintList(android.content.res.ColorStateList.valueOf(themeColor(2)));
        defaultAgent.setChecked(draft==null?initial.customAgent().isEmpty():draft.optBoolean("defaultAgent",true));
        form.addView(defaultAgent);
        LinearLayout agentFields=column();form.addView(agentFields);
        EditText customAgent=field(agentFields,"Özel User-Agent","",1);
        customAgent.setText(initial.customAgent());
        agentFields.setVisibility(defaultAgent.isChecked()?View.GONE:View.VISIBLE);
        Runnable[] draftWriter={()->{}};
        Runnable changed=()->draftWriter[0].run();
        Switch enabled=playlistSwitch(form,"Listeyi etkinleştir",initial.enabled());
        int[] format=playlistChoice(form,"Akış türü",PlaylistOptions.FORMATS,"m3u8".equals(initial.format())?1:0,
            xtream?"Sunucu desteklediğinde seçilen canlı yayın biçimini kullanır.":"Listede aynı yayının iki biçimi de varsa tercih edilen bağlantıyı kullanır.",changed);
        int[] frequency=playlistChoice(form,"Güncelleme sıklığı",PlaylistOptions.UPDATES,
            PlaylistOptions.indexOf(PlaylistOptions.HOURS,initial.updateHours()),"Uygulama açıkken listenin ne sıklıkla yenileneceğini belirler.",changed);
        int[] archive=playlistChoice(form,"Yayın arşivi türü",PlaylistOptions.ARCHIVES,initial.archiveType(),
            "Sağlayıcı geçmiş yayın sunuyorsa arşivin nasıl açılacağını belirler.",changed);
        int[] days=playlistChoice(form,"Yayın arşivi süresi",PlaylistOptions.DURATIONS,
            PlaylistOptions.indexOf(PlaylistOptions.DAYS,initial.archiveDays()),"Sağlayıcının sunduğu yayın arşivinde kaç gün geriye gidileceğini sınırlar.",changed);
        Switch loadGuide=playlistSwitch(form,"Çalma listesinden EPG yükle",initial.loadEpg());
        Switch allGuides=playlistSwitch(form,"Tüm EPG’leri kullan",initial.allEpg());
        java.util.function.Function<String,PlaylistOptions> optionsFor=agent->new PlaylistOptions(
            format[0]==0?"ts":"m3u8",agent,enabled.isChecked(),PlaylistOptions.HOURS[frequency[0]],archive[0],
            PlaylistOptions.DAYS[days[0]],loadGuide.isChecked(),allGuides.isChecked());
        draftWriter[0]=()->{
            try{
                var options=optionsFor.apply(customAgent.getText().toString());
                preferences.edit().putString(draftKey,options.json().put("defaultAgent",defaultAgent.isChecked()).toString()).apply();
            }catch(org.json.JSONException ignored){}
        };
        defaultAgent.setOnCheckedChangeListener((control,checked)->{
            agentFields.setVisibility(checked?View.GONE:View.VISIBLE);changed.run();
        });
        for(Switch toggle:new Switch[]{enabled,loadGuide,allGuides})toggle.setOnCheckedChangeListener((control,checked)->changed.run());
        customAgent.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence value,int start,int before,int count){changed.run();}
            @Override public void afterTextChanged(android.text.Editable value){}
        });
        save.setOnClickListener(view->{
            String url=address.getText().toString().trim();
            String login=user==null?"":user.getText().toString().trim();
            String secret=password==null?"":password.getText().toString();
            if(!xtream&&url.isEmpty())url=localFile[0];
            String guideUrl=guide==null?(editing==null?"":editing.guide()):guide.getText().toString().trim();
            if((!Library.webUrl(url)&&(xtream||!url.startsWith("content:")))
                ||(xtream&&(login.isEmpty()||secret.isEmpty()))||(!guideUrl.isEmpty()&&!Library.webUrl(guideUrl))){
                feedback.setText(tr("Bağlantı bilgilerini kontrol et."));
                address.requestFocus();return;
            }
            String agent=defaultAgent.isChecked()?"":customAgent.getText().toString().trim();
            if(!defaultAgent.isChecked()&&(agent.isEmpty()||agent.length()>256||agent.chars().anyMatch(c->c<32||c>126))){
                customAgent.setError(tr("Geçerli bir User-Agent gir."));customAgent.requestFocus();return;
            }
            PlaylistOptions options=optionsFor.apply(agent);
            Library.Source candidate=new Library.Source(xtream?url.replaceAll("/+$",""):url,login,secret,
                guideUrl,listName.getText().toString().trim(),options);
            if(options.enabled())connect(candidate,true,feedback);
            else saveDisabledPlaylist(candidate);
        });
        if(!phoneMode())back.requestFocus();
        if(pickImmediately)pickPlaylistFile();
    }
    private Switch playlistSwitch(LinearLayout form,String title,boolean checked){
        Switch control=new Switch(this);control.setText(tr(title));control.setTextColor(WHITE);
        control.setChecked(checked);control.setPadding(dp(12),0,dp(12),0);control.setMinimumHeight(dp(46));
        control.setThumbTintList(new android.content.res.ColorStateList(
            new int[][]{new int[]{android.R.attr.state_checked},new int[0]},new int[]{themeColor(2),GRAY}));
        selectable(control,catalogColor(1,FILM_PANEL));if(phoneMode())control.setFocusableInTouchMode(false);
        gap(form,4);form.addView(control,new LinearLayout.LayoutParams(MATCH,WRAP));
        return control;
    }
    private int[] playlistChoice(LinearLayout form,String title,String[] choices,int initial,String note,Runnable changed){
        int[] selected={Math.max(0,initial)};
        LinearLayout control=row();
        control.setPadding(dp(12),0,dp(12),0);control.setMinimumHeight(dp(46));
        TextView label=text(title,15,WHITE,true);
        control.addView(label,new LinearLayout.LayoutParams(0,WRAP,1));
        TextView value=text(choices[selected[0]]+"  ›",14,secondaryInk(),true);
        value.setGravity(Gravity.END);value.setMaxWidth(dp(185));value.setPadding(dp(8),0,0,0);
        control.addView(value,new LinearLayout.LayoutParams(WRAP,WRAP));
        selectable(control,catalogColor(1,FILM_PANEL));if(phoneMode())control.setFocusableInTouchMode(false);
        control.setOnClickListener(view->{
            AlertDialog dialog=explainedDialog(title,note).setSingleChoiceItems(SalonLanguage.options(this,choices),selected[0],(sheet,choice)->{
                selected[0]=choice;value.setText(tr(choices[choice])+"  ›");changed.run();sheet.dismiss();
            }).setNegativeButton(tr("Vazgeç"),null).create();
            dialog.setOnDismissListener(sheet->{if(!control.isInTouchMode())control.requestFocus();});
            dialog.show();dialog.getListView().setSelection(selected[0]);
        });
        gap(form,4);form.addView(control,new LinearLayout.LayoutParams(MATCH,WRAP));
        return selected;
    }
    private void pickPlaylistFile(){
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"),PLAYLIST_FILE);
        }catch(ActivityNotFoundException failure){Toast.makeText(this,tr("Dosya seçici açılamadı."),Toast.LENGTH_LONG).show();}
    }
    private void pickFile(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i,1);
    }
    @Override protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        if(request==SalonUpdate.INSTALL_PERMISSION){
            if(appUpdate!=null)appUpdate.installAfterPermission();
            return;
        }
        if(request==41){
            if(result==RESULT_OK&&intent!=null){
                Intent record=new Intent(this,SalonRecording.class)
                    .putExtra(SalonRecording.RESULT,result).putExtra(SalonRecording.CONSENT,intent)
                    .putExtra(SalonRecording.TITLE,playing==null?"Ekran":playing.title());
                try{startForegroundService(record);}
                catch(RuntimeException e){dashboardUnavailable("Ekran Kaydı","Kayıt servisi başlatılamadı.");}
            }
            return;
        }
        if(result!=RESULT_OK||intent==null||intent.getData()==null) return;
        if(request==PLAYLIST_FILE){
            if(playlistFileReceiver==null)return;
            android.net.Uri uri=intent.getData();
            try{
                getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                playlistFileReceiver.accept(uri);
            }catch(SecurityException failure){Toast.makeText(this,tr("Dosyaya erişilemedi."),Toast.LENGTH_LONG).show();}
            return;
        }
        if(request==SAVE_BACKUP||request==RESTORE_BACKUP){
            transferBackup(intent.getData(),request==SAVE_BACKUP);
            return;
        }
        if(request==2){
            android.net.Uri video=intent.getData();
            play(new Library.Item("Yerel Video","","",video.toString(),1,"local",0,0));
            return;
        }
        if(request!=1)return;
        android.net.Uri uri=intent.getData();
        try{
            getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            connect(new Library.Source(uri.toString(),"","",""),true,null);
        }catch(Exception e){Toast.makeText(this,"Dosyaya erişilemedi.",Toast.LENGTH_LONG).show();}
    }
    private void connect(Library.Source candidate,boolean save,TextView feedback){
        connect(candidate,save,feedback,false);
    }
    private void connect(Library.Source candidate,boolean save,TextView feedback,boolean cacheFirst){
        connect(candidate,save,feedback,cacheFirst,false);
    }
    private void connect(Library.Source candidate,boolean save,TextView feedback,boolean cacheFirst,boolean automatic){
        boolean switching=save&&feedback==null&&source!=null&&!candidate.equals(source);
        if(busy){
            if(switching)Toast.makeText(this,"Bir yayın listesi yükleniyor. Bitince tekrar dene.",Toast.LENGTH_LONG).show();
            return;
        }
        busy=true;
        if(feedback!=null)feedback.setText("Kaynak doğrulanıyor…");
        else if(source==null){
            startPage("Yükleniyor",false);body.addView(text("Yayın listesi yükleniyor…",22,WHITE,true));
        }else if(switching)Toast.makeText(this,"Seçilen kullanıcı açılıyor…",Toast.LENGTH_SHORT).show();
        else if(!cacheFirst&&!automatic)Toast.makeText(this,"Yayın listesi güncelleniyor…",Toast.LENGTH_SHORT).show();
        network.execute(()->{
            try{
                Library.Catalog cached=cacheFirst?Library.readCache(this,candidate,false):null;
                if(cached!=null){
                    android.util.Log.i("SalonCatalog","Opened saved catalogue");
                    publishCatalog(candidate,cached,save);
                    if(Library.readCache(this,candidate,true)==null)Library.writeLead(this,candidate,cached);
                    return;
                }
                Library.Catalog result;
                if(candidate.address().startsWith("content:")){
                    StringBuilder content=new StringBuilder();
                    try(java.io.BufferedReader input=new java.io.BufferedReader(new java.io.InputStreamReader(
                            getContentResolver().openInputStream(android.net.Uri.parse(candidate.address())),java.nio.charset.StandardCharsets.UTF_8))){
                        for(String line;(line=input.readLine())!=null;){if(content.length()>48000000)throw new java.io.IOException();content.append(line).append('\n');}
                    }
                    result=Library.m3uCatalog(content.toString(),null,candidate.options());
                }else result=Library.load(candidate,cacheFirst&&!save?live->publishCatalog(candidate,live,false):null);
                if(source!=null&&source.equals(candidate)&&!cacheFirst&&result.items().size()<data.items().size()/2)
                    throw new java.io.IOException("Incomplete catalogue");
                publishCatalog(candidate,result,save);
                Library.writeCache(this,candidate,result);
                if(!save&&!cacheFirst)runOnUiThread(()->{
                    if(screen.equals("Canlı TV")&&player==null)live();
                    if(!automatic)Toast.makeText(this,"Yayın listesi güncellendi.",Toast.LENGTH_SHORT).show();
                });
            }catch(Exception failure){
                runOnUiThread(()->{
                    busy=false;if(isFinishing()||isDestroyed())return;
                    if(automatic){schedulePlaylistRefresh();return;}
                    if(feedback!=null)feedback.setText("Kaynak açılamadı. Adresi ve giriş bilgilerini kontrol et.");
                    else if(switching)dashboardUnavailable("Kullanıcı değiştirilemedi",
                            "Seçilen hesabın yayın listesi açılamadı. Sunucu adresini ve giriş bilgilerini kontrol et.");
                    else if(source!=null)Toast.makeText(this,"Liste güncellenemedi. Önceki liste kullanılmaya devam ediyor.",Toast.LENGTH_LONG).show();
                    else{setup();Toast.makeText(this,"Kaynak açılamadı.",Toast.LENGTH_LONG).show();}
                });
            }
        });
    }
    private void publishCatalog(Library.Source candidate,Library.Catalog result,boolean save){
        List<List<Library.Item>> groups=Arrays.asList(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
        for(Library.Item item:result.items())if(!item.adult())groups.get(item.kind()).add(item);
        groups.get(1).sort(Comparator.comparingLong(Library.Item::added).reversed());
        groups.get(2).sort(Comparator.comparingLong(Library.Item::added).reversed());
        Map<String,Library.Item> uniqueChannels=new LinkedHashMap<>();
        for(Library.Item channel:groups.get(0)){
            String key=channel.title().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
            uniqueChannels.putIfAbsent(key,channel);
        }
        List<Library.Item> guideChannels=new ArrayList<>(uniqueChannels.values());
        Map<String,List<Library.Item>> channelIndex=new LinkedHashMap<>();
        channelIndex.put("Tüm Kanallar",guideChannels);
        for(String category:LIVE_GROUPS)channelIndex.put(category,new ArrayList<>());
        for(Library.Item channel:guideChannels)channelIndex.get(channelGroup(channel)).add(channel);
        Map<String,List<Library.Item>> filmIndex=indexGenres(groups.get(1));
        Map<String,List<Library.Item>> seriesIndex=indexSeriesGroups(groups.get(2));
        Map<String,String> alternateArt=new HashMap<>();
        for(Library.Item film:groups.get(1)){
            String key=filmArtKey(film);
            if(!key.isEmpty()&&film.image().startsWith("https://image.tmdb.org/"))
                alternateArt.putIfAbsent(key,film.image());
        }
        runOnUiThread(()->{
            if(isFinishing()||isDestroyed())return;
            boolean newAccount=!candidate.equals(source);
            boolean guideChanged=newAccount||!result.guides().equals(data.guides())
                ||result.items().size()!=data.items().size()||result.updated()>data.updated();
            if(!newAccount&&player==null&&!busy&&screen.equals("Kurulum"))return;
            busy=false;
            source=candidate;data=result;indexed=groups;filmGenres=filmIndex;seriesGenres=seriesIndex;channelGenres=channelIndex;
            alternateFilmArt=alternateArt;
            channelNumbers.clear();
            List<Library.Item> numberedChannels=channelGenres.getOrDefault("Tüm Kanallar",items(0));
            for(int i=0;i<numberedChannels.size();i++)channelNumbers.putIfAbsent(numberedChannels.get(i),i+1);
            if(newAccount&&reminderAlert!=null)reminderAlert.dismiss();
            timer.post(reminderCheck);
            if(newAccount){
                lastGuideChannel=null;programs=Collections.emptyMap();guideLoading=false;guideRequest++;guideStatus="";guideStart=0;liveFilter="Tüm Kanallar";
                recent.clear();recentLive.clear();selectedLiveChannel=null;browserCategory="Tüm Kanallar";
                filmGenre=0;filmPosition=0;seriesGenre=0;seriesPosition=0;
                browsePlaybackQueue=Collections.emptyList();returnToEpisodes=null;
                filmDetailItem=null;previewDetails.clear();
            }
            if(guideChanged){guideRequest++;guideLoading=false;refreshGuide();}
            if(save)remember(candidate,true,false);
            playlistRetryAfter=0;
            schedulePlaylistRefresh();
            if(!result.items().isEmpty()){
                if(recent.isEmpty())restoreRecent();
                restoreRecentLive();
            }
            if(player==null&&(save||!screen.equals("Bağlantı")&&!screen.equals("Kurulum"))){
                if(newAccount||screen.equals("Yükleniyor")||screen.equals("Bağlantı")||screen.equals("Anasayfa"))home();
                else if(screen.equals("Filmler"))filmBrowser(false);
                else if(screen.equals("Diziler")&&body.getTag()!=null)browseMedia(2,false);
            }
        });
    }

    private void schedulePlaylistRefresh(){
        timer.removeCallbacks(playlistRefresh);
        if(!foreground||source==null||!source.options().enabled())return;
        long interval=source.options().refreshInterval();
        if(interval==0)return;
        long due=Math.max(data.updated()+interval,playlistRetryAfter);
        timer.postDelayed(playlistRefresh,Math.max(4000,due-System.currentTimeMillis()));
    }
    private void refreshPlaylistIfDue(){
        if(!foreground||source==null||!source.options().enabled()||source.options().refreshInterval()==0)return;
        if(busy||player!=null||multiScreen!=null||screen.equals("Bağlantı")){
            timer.postDelayed(playlistRefresh,30000);return;
        }
        playlistRetryAfter=System.currentTimeMillis()+300000;
        connect(source,false,null,false,true);
    }
    private static PlaylistOptions readPlaylistOptions(String value){
        return PlaylistOptions.from(readOptionsJson(value));
    }
    private static org.json.JSONObject readOptionsJson(String value){
        try{return value.isEmpty()?null:new org.json.JSONObject(value);}
        catch(org.json.JSONException ignored){return null;}
    }
    private String playlistDraftKey(boolean xtream,Library.Source editing){
        return "playlistDraft."+(editing!=null?historyKey(editing):xtream?"xtream":"m3u");
    }
    private void saveDisabledPlaylist(Library.Source candidate){
        if(busy){Toast.makeText(this,tr("Liste yükleniyor. Biraz sonra tekrar dene."),Toast.LENGTH_SHORT).show();return;}
        boolean wasActive=candidate.sameAccount(source);
        remember(candidate,false,wasActive);
        if(wasActive){
            stopLivePreview();release();closeMultiScreen();guideRequest++;guideLoading=false;
            source=null;programs=Collections.emptyMap();
            data=new Library.Catalog(Collections.emptyList(),"");
            indexed=Arrays.asList(Collections.emptyList(),Collections.emptyList(),Collections.emptyList());
            channelGenres=Collections.emptyMap();filmGenres=Collections.emptyMap();seriesGenres=Collections.emptyMap();
            recent.clear();recentLive.clear();
            timer.removeCallbacks(playlistRefresh);
        }
        if(source!=null)home();else setup();
        Toast.makeText(this,tr("Liste kapalı olarak kaydedildi."),Toast.LENGTH_SHORT).show();
    }
    private List<Library.Source> savedProfiles(){
        List<Library.Source> profiles=new ArrayList<>();
        try{
            org.json.JSONArray entries=new org.json.JSONArray(preferences.getString("profiles","[]"));
            for(int i=0;i<entries.length();i++){
                org.json.JSONObject entry=entries.getJSONObject(i);
                profiles.add(new Library.Source(entry.getString("address"),entry.getString("user"),
                        entry.getString("password"),entry.getString("guide"),entry.optString("name"),
                        PlaylistOptions.from(entry.optJSONObject("options"))));
            }
        }catch(org.json.JSONException ignored){}
        return profiles;
    }
    private void remember(Library.Source candidate,boolean activate,boolean clearActive){
        List<Library.Source> profiles=savedProfiles();
        profiles.removeIf(candidate::sameAccount);
        profiles.add(0,candidate);
        org.json.JSONArray entries=new org.json.JSONArray();
        try{
            for(Library.Source profile:profiles)entries.put(new org.json.JSONObject()
                    .put("address",profile.address()).put("user",profile.user())
                    .put("password",profile.password()).put("guide",profile.guide()).put("name",profile.name())
                    .put("options",profile.options().json()));
            SharedPreferences.Editor editor=preferences.edit().putString("profiles",entries.toString());
            if(activate)editor.putString("address",candidate.address()).putString("user",candidate.user())
                .putString("password",candidate.password()).putString("guide",candidate.guide())
                .putString("listName",candidate.name()).putString("playlistOptions",candidate.options().json().toString());
            else if(clearActive)editor.remove("address").remove("user").remove("password").remove("guide")
                .remove("listName").remove("playlistOptions");
            editor.apply();
        }catch(org.json.JSONException ignored){}
    }
    private void chooseProfile(){
        List<Library.Source> profiles=savedProfiles();
        String[] choices=new String[profiles.size()+1];
        for(int i=0;i<profiles.size();i++){
            Library.Source profile=profiles.get(i);
            String name=profile.name().isBlank()&&profile.user().isEmpty()?"M3U listesi "+(i+1):profile.displayName();
            choices[i]=!profile.options().enabled()?name+" · Kapalı":profile.equals(source)?name+" · Etkin":name;
        }
        choices[choices.length-1]="Yeni Kaynak Ekle";
        new AlertDialog.Builder(this).setTitle("Kullanıcı Değiştir")
            .setItems(choices,(dialog,index)->{
                if(index==profiles.size())setup();
                else{
                    Library.Source selected=profiles.get(index);
                    if(!selected.options().enabled())form(!selected.user().isEmpty(),selected,false);
                    else if(!selected.equals(source))connect(selected,true,null,true);
                }
            })
            .setNegativeButton("Vazgeç",null).show();
    }
    private String historyKey(){
        return historyKey(source);
    }
    private String historyKey(Library.Source account){
        String identity=account.address()+"\n"+account.user();
        return "history."+UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private void restoreRecent(){
        String history=preferences.getString(historyKey(),"[]");
        if(history.equals("[]"))return;
        Map<String,Library.Item> byUrl=new HashMap<>();
        for(Library.Item item:data.items())if(!item.url().isEmpty()&&!item.adult())byUrl.put(item.url(),item);
        try{
            org.json.JSONArray saved=new org.json.JSONArray(history);
            for(int i=0;i<saved.length();i++){
                org.json.JSONObject entry=saved.getJSONObject(i);
                Library.Item item=byUrl.get(entry.getString("url"));
                if(item==null&&entry.optInt("kind")==2)item=new Library.Item(entry.optString("title"),
                    entry.optString("group"),entry.optString("image"),entry.getString("url"),2,"",0,0);
                if(item!=null&&!item.adult())recent.add(item);
            }
        }catch(org.json.JSONException ignored){}
    }
    private String recentLiveKey(){return "recentLive."+historyKey();}
    private String liveHistoryId(Library.Item item){
        return !source.user().isEmpty()&&!item.id().isBlank()?"id:"+item.id():"url:"+item.url();
    }
    private void restoreRecentLive(){
        Map<String,Library.Item> channels=new HashMap<>();
        for(Library.Item channel:items(0))channels.putIfAbsent(liveHistoryId(channel),channel);
        recentLive.clear();
        try{
            org.json.JSONArray saved=new org.json.JSONArray(preferences.getString(recentLiveKey(),"[]"));
            for(int i=0;i<saved.length()&&recentLive.size()<30;i++){
                Library.Item channel=channels.get(saved.optString(i));
                if(channel!=null&&!recentLive.contains(channel))recentLive.add(channel);
            }
        }catch(org.json.JSONException ignored){}
    }
    private void rememberLive(Library.Item channel){
        selectedLiveChannel=channel;
        recentLive.remove(channel);
        recentLive.add(0,channel);
        if(recentLive.size()>30)recentLive.remove(30);
        if(source==null)return;
        org.json.JSONArray saved=new org.json.JSONArray();
        for(Library.Item item:recentLive)saved.put(liveHistoryId(item));
        preferences.edit().putString(recentLiveKey(),saved.toString()).apply();
    }
    private String channelTitle(Library.Item item){
        Integer number=channelNumbers.get(item);
        return number!=null&&preferences.getInt("showChannelNumbers",0)==1
            ? number+" · "+title(item.title()):title(item.title());
    }
    private String positionKey(Library.Item item){
        return historyKey()+"."+UUID.nameUUIDFromBytes(item.url().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private void rememberPlayback(){
        if(player==null||playing==null||playing.kind()==0||source==null)return;
        org.json.JSONArray entries=new org.json.JSONArray();
        for(Library.Item item:recent){
            try{entries.put(new org.json.JSONObject().put("url",item.url()).put("title",item.title())
                .put("image",item.image()).put("group",item.group()).put("kind",item.kind()));}
            catch(org.json.JSONException ignored){}
        }
        long pos=player.position(),duration=player.duration();
        if(duration>0&&pos>=duration-5000){recent.remove(playing);return;}
        preferences.edit().putLong(positionKey(playing),pos).putString(historyKey(),entries.toString()).apply();
    }
    private boolean hideAdult(){return preferences.getBoolean("hideAdult",true);}
    private List<Library.Item> items(int kind){
        return indexed.get(kind);
    }
    private List<Library.Item> newest(List<Library.Item> values,int limit){
        return values.stream().filter(i->!i.image().isEmpty()).limit(limit).collect(java.util.stream.Collectors.toList());
    }
    private void poster(ImageView view,String path){
        poster(view,path,480);
    }
    private void poster(ImageView view,String path,int maxSize){
        String cacheKey=maxSize==480?path:maxSize+":"+path;
        if(!path.equals(view.getTag()))view.setImageDrawable(null);
        view.setBackgroundColor(PANEL);view.setTag(path);
        if(!path.startsWith("https://")&&!path.startsWith("http://"))return;
        Bitmap cache=images.get(cacheKey);
        if(cache!=null){view.setImageBitmap(cache);return;}
        artwork.submit(()->{
            try(java.io.InputStream input=Library.stream(path)){
                java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                byte[] buffer=new byte[8192];
                for(int n;(n=input.read(buffer))!=-1;){
                    if(bytes.size()+n>(maxSize==480?3:12)*1024*1024)return;
                    bytes.write(buffer,0,n);
                }
                byte[] content=bytes.toByteArray();
                BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(content,0,content.length,bounds);
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inSampleSize=1;
                while(Math.max(bounds.outWidth,bounds.outHeight)/options.inSampleSize>maxSize)options.inSampleSize*=2;
                Bitmap bmp=BitmapFactory.decodeByteArray(content,0,content.length,options);
                if(bmp==null)return;
                images.put(cacheKey,bmp);
                runOnUiThread(()->{if(path.equals(view.getTag()))view.setImageBitmap(bmp);});
            }catch(Exception ignored){}
        });
    }
    private static final java.util.regex.Pattern FILM_YEAR=java.util.regex.Pattern.compile("\\b(?:19|20)\\d{2}\\b");
    private String filmArtKey(Library.Item item){
        var year=FILM_YEAR.matcher(item.title());
        if(!year.find())return "";
        String prefix=item.title().substring(0,year.start()).replaceAll("[^\\p{L}\\p{N}]+"," ").trim();
        return prefix.isEmpty()?"":prefix.toLowerCase(Locale.ROOT)+"|"+year.group();
    }
    private String catalogueArtwork(Library.Item item){
        Library.MediaDetails details=previewDetails.get(item);
        if(details!=null&&(details.cover().startsWith("https://")||details.cover().startsWith("http://")))return details.cover();
        if(item.kind()!=1||item.image().startsWith("https://image.tmdb.org/"))return item.image();
        return alternateFilmArt.getOrDefault(filmArtKey(item),item.image());
    }
    private String title(String raw){return raw.split("[▪■⇨⇒]",2)[0].trim();}
    private void hero(Library.Item item,String action,Runnable click){
        FrameLayout frame=new FrameLayout(this);frame.setBackgroundColor(PANEL);
        ImageView picture=new ImageView(this);picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster(picture,item.image());frame.addView(picture,new FrameLayout.LayoutParams(dp(540),MATCH,Gravity.END));
        View shade=new View(this);shade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,new int[]{BLACK,0xf0101012,0x30101012}));
        frame.addView(shade,new FrameLayout.LayoutParams(MATCH,MATCH));
        LinearLayout information=column();information.setGravity(Gravity.CENTER_VERTICAL);
        information.setPadding(dp(22),dp(12),dp(10),dp(12));
        TextView name=text(title(item.title()),35,WHITE,true);name.setMaxLines(2);information.addView(name);
        String details=item.group()+(item.rating()>0?"  ·  IMDb "+item.rating():"");
        if(!details.trim().isEmpty())information.addView(text(details,15,GRAY,false));
        gap(information,13);information.addView(button(action,true,click),new LinearLayout.LayoutParams(WRAP,WRAP));
        frame.addView(information,new FrameLayout.LayoutParams(dp(440),MATCH,Gravity.START));
        body.addView(frame,new LinearLayout.LayoutParams(MATCH,dp(225)));
    }
    private void shelf(String label,List<Library.Item> values,boolean wide){
        if(values.isEmpty())return;
        gap(body,14);if(!label.isEmpty()){body.addView(text(label,22,WHITE,true));gap(body,7);}
        LinearLayout items=row();
        for(Library.Item item:values){
            LinearLayout card=column();selectable(card,PANEL);card.setClipToOutline(true);
            ImageView art=new ImageView(this);art.setScaleType(wide?ImageView.ScaleType.CENTER_INSIDE:ImageView.ScaleType.CENTER_CROP);
            poster(art,item.image());card.addView(art,new LinearLayout.LayoutParams(MATCH,0,1));
            TextView name=text(title(item.title()),14,WHITE,true);name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);name.setPadding(dp(8),dp(6),dp(6),dp(6));card.addView(name);
            card.setOnClickListener(v->open(item));
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(wide?207:134),dp(wide?116:178));
            params.rightMargin=dp(9);items.addView(card,params);
        }
        HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(items);body.addView(scroll);
    }
    private boolean compactHome(){return preferences!=null&&phoneMode()&&getResources().getConfiguration().screenWidthDp<600;}
    private void home(){
        if(source==null){setup();return;}
        startPage("Anasayfa",false);
        boolean compact=compactHome();
        FrameLayout toolbarArea=new FrameLayout(this);
        LinearLayout toolbar=row();
        FrameLayout.LayoutParams toolbarSlot=new FrameLayout.LayoutParams(MATCH,dp(36),Gravity.BOTTOM);
        toolbarArea.addView(toolbar,toolbarSlot);
        TextView shortcutLabel=text("",12,AMBER,true);
        shortcutLabel.setGravity(Gravity.CENTER);
        shortcutLabel.setSingleLine();
        shortcutLabel.setVisibility(View.INVISIBLE);
        shortcutLabel.setBackground(shape(0xff241d15,0xffc6944d));
        shortcutLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        toolbarArea.addView(shortcutLabel,new FrameLayout.LayoutParams(dp(140),dp(19),Gravity.TOP|Gravity.LEFT));
        int weatherPanelHeight=phoneMode()?110:94;
        SalonWeatherPanel weatherPanel=new SalonWeatherPanel(this,preferences);
        if(weatherLocation==null)weatherLocation=new SalonWeatherLocation(this,preferences);
        weatherPanel.setFocusable(true);
        weatherPanel.setContentDescription("Hava durumu, saat ve konum ayarları");
        weatherPanel.setOnClickListener(v->weatherLocation.options());
        int innerWidth=getResources().getConfiguration().screenWidthDp-(compact?24:54);
        boolean fixedTvHeader=!phoneMode()&&innerWidth>=780;
        FrameLayout weatherArea=new FrameLayout(this);
        int panelOffset=Math.round(innerWidth*.185f);
        int panelWidth=dp(fixedTvHeader?Math.min(405,innerWidth-panelOffset-330):Math.min(380,innerWidth));
        FrameLayout.LayoutParams weatherSlot=new FrameLayout.LayoutParams(panelWidth,MATCH,Gravity.CENTER_HORIZONTAL);
        weatherArea.addView(weatherPanel,weatherSlot);
        if(fixedTvHeader){
            FrameLayout.LayoutParams position=new FrameLayout.LayoutParams(panelWidth,dp(weatherPanelHeight),Gravity.TOP|Gravity.LEFT);
            position.leftMargin=dp(panelOffset);
            position.topMargin=dp(21);
            toolbarArea.addView(weatherArea,position);
        }else body.addView(weatherArea,new LinearLayout.LayoutParams(MATCH,dp(weatherPanelHeight)));
        weatherLocation.attach(weatherPanel);
        toolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        LinearLayout dashboardActions=row();
        LinearLayout.LayoutParams actionsSlot=new LinearLayout.LayoutParams(WRAP,MATCH);
        actionsSlot.leftMargin=dp(12);toolbar.addView(dashboardActions,actionsSlot);
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_search,"Ara","Ara",this::search);
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_refresh,"Yenile","Yenile",()->connect(source,false,null));
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_time,"Zaman","Uyku Zamanlayıcısı",()->chooseSleepTimer(-1));
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_info,"Bilgi","Uygulama Bilgisi",this::showAppInformation);
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_settings,"Ayarlar","Ayarlar",this::settings);
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_user,"Kullanıcı","Kullanıcı",()->new AlertDialog.Builder(this)
            .setTitle(tr("Kullanıcı")).setItems(new String[]{tr("Kullanıcı Ekle"),tr("Kullanıcı Değiştir")},
                (dialog,choice)->{if(choice==0)setup();else chooseProfile();}).show());
        dashboardShortcut(dashboardActions,shortcutLabel,R.drawable.shortcut_art_exit,"Çıkış","Çıkış",this::confirmExit);
        if(compact){

            LinearLayout quickRows=column();
            for(int row=0;row<2;row++){
                LinearLayout quick=row();
                for(int item=0;item<4&&dashboardActions.getChildCount()>0;item++){
                    View shortcut=dashboardActions.getChildAt(0);dashboardActions.removeViewAt(0);
                    dashboardSlot(quick,shortcut);
                }
                quickRows.addView(quick,new LinearLayout.LayoutParams(MATCH,dp(40)));gap(quickRows,4);
            }
            FrameLayout.LayoutParams quickSlot=new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM);
            toolbarArea.addView(quickRows,quickSlot);
        }
        if(fixedTvHeader){
            LinearLayout homeBrand=(LinearLayout)page.getChildAt(0);
            homeBrand.getChildAt(0).getLayoutParams().height=MATCH;
            page.removeViewAt(0);
            page.removeViewAt(0);
            toolbarArea.addView(homeBrand,0,new FrameLayout.LayoutParams(WRAP,dp(62),Gravity.TOP|Gravity.LEFT));
            addDashboardFeed(toolbarArea, panelOffset, panelWidth, innerWidth);
            page.addView(toolbarArea,0,new LinearLayout.LayoutParams(MATCH,dp(117)));
        }else {
            body.addView(toolbarArea,new LinearLayout.LayoutParams(MATCH,dp(compact?109:55)));
            addDashboardFeed(null,0,0,innerWidth);
        }
        shortcutLabel.bringToFront();
        gap(body,8);

        List<Library.Item> channels=items(0), films=items(1), shows=items(2);
        int cardHeight=Math.max(185,Math.round(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density)-(fixedTvHeader?200:199));
        LinearLayout featured=compact?column():row();
        View liveCard=dashboardCard("Canlı TV",0xffeb2038,0xffba112c,0,this::live);
        LinearLayout.LayoutParams left=compact?new LinearLayout.LayoutParams(MATCH,dp(101)):
            new LinearLayout.LayoutParams(0,dp(cardHeight),1);
        left.rightMargin=dp(8);featured.addView(liveCard,left);
        LinearLayout right=column();
        featured.addView(right,compact?new LinearLayout.LayoutParams(MATCH,WRAP):new LinearLayout.LayoutParams(0,dp(cardHeight),2));
        LinearLayout catalogCards=row();
        if(compact)gap(right,6);
        right.addView(catalogCards,compact?new LinearLayout.LayoutParams(MATCH,dp(100)):new LinearLayout.LayoutParams(MATCH,0,1));
        dashboardSlot(catalogCards,dashboardCard("Filmler",0xff2353df,0xff162fa5,1,()->catalog(1)));
        dashboardSlot(catalogCards,dashboardCard("Diziler",0xfff7c526,0xffeca016,2,()->catalog(2)));
        gap(right,7);
        LinearLayout tools=row();
        right.addView(tools,new LinearLayout.LayoutParams(MATCH,dp(47)));
        dashboardSlot(tools,dashboardAction("◉  Ekran Kaydı",0,0xffee1949,0xffa21136,this::screenRecordingAction));
        dashboardSlot(tools,dashboardAction("▤  Çoklu Ekran",R.drawable.home_symbol_6,0xff0088ef,0xff07539f,this::chooseMultiLayout));
        dashboardSlot(tools,dashboardAction("▦  Yayın Akış Rehberi",R.drawable.home_symbol_7,0xffee7800,0xffa34e00,()->{guideFromHome=true;guidePage();}));
        dashboardSlot(tools,dashboardAction("◷  Tekrar İzle",R.drawable.home_symbol_8,0xff923bf5,0xff5822ad,()->{
            replayChannel=null;replayDay=0;replayProgram=-1;
            if(programs.isEmpty())refreshGuide();
            replayPage();
        }));
        if(compact){
            LinearLayout lowerTools=row();
            for(int i=0;i<2;i++){
                View tile=tools.getChildAt(2);tools.removeViewAt(2);dashboardSlot(lowerTools,tile);
            }
            gap(right,5);
            right.addView(lowerTools,new LinearLayout.LayoutParams(MATCH,dp(47)));
        }
        body.addView(featured);
        View remembered=homeFocus==null?null:body.findViewWithTag(homeFocus);
        if(remembered!=null)remembered.requestFocus();else liveCard.requestFocus();
        ScrollView homeScroll=(ScrollView)body.getParent();
        if(remembered==null)homeScroll.post(()->homeScroll.scrollTo(0,0));
        gap(body,8);

        LinearLayout membership=row();
        int[] statIcons={R.drawable.home_symbol_0,R.drawable.home_symbol_1,R.drawable.home_symbol_2,R.drawable.home_symbol_3,R.drawable.home_symbol_4,R.drawable.home_symbol_5};
        String[] facts={(source.name().isBlank()?"Kullanıcı Adı\n"+(source.user().isEmpty()?"—":source.user()):"Liste adı\n"+source.name()),"Üyelik Bitişi\n"+(data.expires().isEmpty()?"—":data.expires()),
            "Toplam Yayın\n"+(films.size()+shows.size()+channels.size()),"Canlı TV\n"+channels.size(),"Film Sayısı\n"+films.size(),"Dizi Sayısı\n"+shows.size()};
        for(int i=0;i<facts.length;i++){
            if(compact&&i==3){
                body.addView(membership,new LinearLayout.LayoutParams(MATCH,dp(36)));gap(body,5);
                membership=row();
            }
            String fact=facts[i];
            int lineBreak=fact.indexOf('\n');
            LinearLayout value=row();
            value.setGravity(Gravity.CENTER_VERTICAL);
            value.setPadding(dp(4),0,dp(4),0);
            int[] cardColors={0xff183654,0xff57243c,0xff174947,0xff233d72,0xff753d19,0xff4b2869};
            value.setBackground(shape(cardColors[i],0));
            ImageView symbol=new ImageView(this);
            symbol.setImageResource(statIcons[i]);
            symbol.setScaleType(ImageView.ScaleType.FIT_CENTER);
            value.addView(symbol,new LinearLayout.LayoutParams(dp(compact?39:58),dp(32)));
            LinearLayout details=column();
            details.setPadding(dp(5),0,0,0);
            TextView title=text(fact.substring(0,lineBreak),compact?9:11,GRAY,true);
            TextView amount=text(fact.substring(lineBreak+1),compact?11:14,WHITE,true);
            for(TextView line:new TextView[]{title,amount}){
                line.setSingleLine();
                line.setEllipsize(android.text.TextUtils.TruncateAt.END);
                details.addView(line);
            }
            value.addView(details,new LinearLayout.LayoutParams(0,WRAP,1));
            dashboardSlot(membership,value);
        }
        body.addView(membership,new LinearLayout.LayoutParams(MATCH,dp(36)));
    }
    private void addDashboardFeed(FrameLayout toolbar,int weatherOffset,int weatherWidth,int innerWidth){
        LinearLayout market=column();
        market.setPadding(dp(6),dp(2),dp(6),dp(2));
        market.setBackground(shape(0xff252018,0xff85633b));
        SalonTicker indices=addDashboardTicker(market,null,WHITE,23,0);
        SalonTicker currencies=addDashboardTicker(market,null,0xffffdf99,23,0);
        LinearLayout scores=column();
        scores.setPadding(dp(9),dp(3),dp(9),dp(3));
        scores.setBackground(shape(0xff102939,0xff24516a));
        int green=0xff62ed8d, red=0xffff737b;
        SalonTicker live=addDashboardTicker(scores,"CANLI:",green,30,red);
        SalonTicker finished=addDashboardTicker(scores,"BİTTİ:",red,30,green);
        if(toolbar==null){
            LinearLayout feed=row();
            feed.addView(market,new LinearLayout.LayoutParams(dp(155),MATCH));
            LinearLayout.LayoutParams ticker=new LinearLayout.LayoutParams(0,MATCH,1);
            ticker.leftMargin=dp(5);
            feed.addView(scores,ticker);
            body.addView(feed,new LinearLayout.LayoutParams(MATCH,dp(48)));
        }else{
            FrameLayout.LayoutParams marketSlot=new FrameLayout.LayoutParams(dp(weatherOffset-8),dp(44),Gravity.TOP|Gravity.LEFT);
            marketSlot.topMargin=dp(68);
            toolbar.addView(market,marketSlot);
            FrameLayout.LayoutParams scoresSlot=new FrameLayout.LayoutParams(
                dp(innerWidth-weatherOffset-12)-weatherWidth,dp(52),Gravity.TOP|Gravity.RIGHT);
            scoresSlot.topMargin=dp(13);
            toolbar.addView(scores,scoresSlot);
        }
        refreshDashboardFeed(market,SalonDashboardFeed::market,"Borsa verisi alınamadı\nDöviz kurları alınamadı",
            15*60_000,message->updateDashboardTickers(message,indices,currencies));
        refreshDashboardFeed(scores,SalonDashboardFeed::combinedScores,
            "Veri alınamadı\nVeri alınamadı",30_000,message->updateDashboardTickers(message,live,finished));
    }

    private SalonTicker addDashboardTicker(LinearLayout panel,String name,int color,int speed,int lineColor){
        LinearLayout line=row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        if(name!=null){
            TextView caption=text(name,11,color,true);
            caption.setSingleLine();
            ColorDrawable underline=new ColorDrawable(lineColor);
            int width=(int)Math.ceil(caption.getPaint().measureText(caption.getText().toString()));
            underline.setBounds(0,0,width,dp(2));
            caption.setCompoundDrawablePadding(dp(1));
            caption.setCompoundDrawables(null,null,null,underline);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(WRAP,WRAP);
            slot.rightMargin=dp(8);
            line.addView(caption,slot);
        }
        SalonTicker ticker=new SalonTicker(this,color,speed);
        line.addView(ticker,new LinearLayout.LayoutParams(0,MATCH,1));
        panel.addView(line,new LinearLayout.LayoutParams(MATCH,0,1));
        return ticker;
    }

    private static void updateDashboardTickers(String message,SalonTicker upper,SalonTicker lower){
        String[] lines=message.split("\n",2);
        upper.setValue(lines[0]);
        lower.setValue(lines.length==2?lines[1]:"Veri alınamadı");
    }

    private void refreshDashboardFeed(View view,Callable<String> request,String fallback,long interval,Consumer<String> update){
        View.OnAttachStateChangeListener lifecycle=new View.OnAttachStateChangeListener(){
            private Future<?> pending;
            private final Runnable refresh=this::load;
            private void load(){
                if(!view.isAttachedToWindow())return;
                pending=dashboardFeeds.submit(()->{
                    String result;
                    try{result=request.call();}catch(Exception ignored){result=fallback;}
                    String message=result;
                    view.post(()->{
                        if(view.isAttachedToWindow()){
                            update.accept(message);
                            view.postDelayed(refresh,interval);
                        }
                    });
                });
            }
            @Override public void onViewAttachedToWindow(View attached){view.post(refresh);}
            @Override public void onViewDetachedFromWindow(View detached){
                view.removeCallbacks(refresh);
                if(pending!=null)pending.cancel(true);
            }
        };
        view.addOnAttachStateChangeListener(lifecycle);
        if(view.isAttachedToWindow())lifecycle.onViewAttachedToWindow(view);
    }

    private final ExecutorService dashboardFeeds=Executors.newFixedThreadPool(2);
    private void dashboardShortcut(LinearLayout toolbar,TextView focusLabel,int icon,String caption,String label,Runnable action){
        TextView shortcut=text(caption,8,WHITE,true);
        shortcut.setGravity(Gravity.CENTER);
        shortcut.setSingleLine(true);
        shortcut.setIncludeFontPadding(false);
        Drawable illustration=getDrawable(icon);
        illustration.setBounds(0,0,dp(22),dp(22));
        shortcut.setCompoundDrawables(null,illustration,null,null);
        shortcut.setBackground(shape(0xff071826,0xff375961));
        shortcut.setClipToOutline(true);
        shortcut.setFocusable(true);
        shortcut.setOnClickListener(v->action.run());
        shortcut.setForeground(plaqueFocus());
        shortcut.setContentDescription(label);shortcut.setTag("home:"+label);
        shortcut.setOnFocusChangeListener((view,focused)->{
            if(!focused){
                if(label.contentEquals(focusLabel.getText()))focusLabel.setVisibility(View.INVISIBLE);
                return;
            }
            focusLabel.setText(label);
            focusLabel.post(()->{
                if(!shortcut.hasFocus()||!shortcut.isAttachedToWindow())return;
                FrameLayout frame=(FrameLayout)focusLabel.getParent();
                Rect bounds=new Rect(0,0,shortcut.getWidth(),shortcut.getHeight());
                frame.offsetDescendantRectToMyCoords(shortcut,bounds);
                float x=bounds.exactCenterX()-focusLabel.getWidth()/2f;
                focusLabel.setTranslationX(Math.max(0,Math.min(frame.getWidth()-focusLabel.getWidth(),x)));
                focusLabel.setTranslationY(Math.max(0,bounds.top-focusLabel.getHeight()-dp(3)));
                focusLabel.bringToFront();
                focusLabel.setVisibility(View.VISIBLE);
            });
        });
        LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(dp(36),dp(33));
        slot.leftMargin=dp(4);shortcut.setPadding(0,0,0,0);toolbar.addView(shortcut,slot);
    }
    private void artworkFocus(View view){
        view.setDefaultFocusHighlightEnabled(false);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF bounds=new RectF();
        int[] opacity={225};
        Drawable light=new Drawable(){
            @Override public void draw(Canvas canvas){
                if(!view.hasFocus())return;
                bounds.set(0,0,view.getWidth(),view.getHeight());
                if(view instanceof ImageView image&&image.getDrawable()!=null){
                    bounds.set(image.getDrawable().getBounds());
                    image.getImageMatrix().mapRect(bounds);
                }
                paint.setColor(0xffffdf86);
                paint.setAlpha(opacity[0]);
                canvas.drawCircle(bounds.right-dp(13),bounds.top+dp(12),dp(4),paint);
            }
            @Override public void setAlpha(int alpha){}
            @Override public void setColorFilter(android.graphics.ColorFilter filter){}
            @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        };
        view.setForeground(light);
        android.animation.ValueAnimator pulse=android.animation.ValueAnimator.ofInt(230,95,230);
        pulse.setDuration(1400);
        pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        pulse.addUpdateListener(animation->{
            opacity[0]=(int)animation.getAnimatedValue();
            view.invalidate();
        });
        view.setOnFocusChangeListener((tile,focused)->{
            pulse.cancel();
            opacity[0]=225;
            if(focused&&android.animation.ValueAnimator.areAnimatorsEnabled())pulse.start();
            tile.invalidate();
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View attached){}
            @Override public void onViewDetachedFromWindow(View detached){pulse.cancel();}
        });
    }


    private Drawable plaqueFocus(){
        StateListDrawable focus=new StateListDrawable();
        focus.addState(new int[]{android.R.attr.state_focused},TvFocus.outline(this,Color.TRANSPARENT,8));
        focus.addState(new int[0],new ColorDrawable(Color.TRANSPARENT));
        return focus;
    }
    private View dashboardAction(String label,int icon,int light,int dark,Runnable action){
        if(icon!=0){
            LinearLayout tile=row();
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setPadding(dp(5),0,dp(14),0);
            tile.setBackground(shape(dark,light));
            ImageView art=new ImageView(this);
            art.setImageResource(icon);
            art.setScaleType(ImageView.ScaleType.FIT_CENTER);
            tile.addView(art,new LinearLayout.LayoutParams(dp(52),MATCH));
            TextView caption=text(label.substring(label.indexOf(' ')+1).trim(),12,WHITE,true);
            caption.setPadding(dp(5),0,dp(4),0);
            caption.setMaxLines(2);
            tile.addView(caption,new LinearLayout.LayoutParams(0,WRAP,1));
            artworkFocus(tile);
            tile.setTag("home:"+label);
            tile.setFocusable(true);
            tile.setOnClickListener(v->action.run());
            return tile;
        }

        TextView tile=(TextView)button(label,false,action);
        tile.setShadowLayer(dp(2),0,dp(1),0xb8000000);
        int[] colors=tileColors(2,light,dark);
        StateListDrawable states=new StateListDrawable();
        for(boolean focused:new boolean[]{true,false}){
            GradientDrawable fill=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);
            fill.setCornerRadius(dp(14));fill.setStroke(dp(focused?3:1),focused?0xffffffff:0x33ffffff);
            states.addState(focused?new int[]{android.R.attr.state_focused}:new int[0],fill);
        }
        tile.setBackground(states);
        return tile;
    }
    private void dashboardSlot(LinearLayout row,View tile){
        if(tile.isClickable()&&tile instanceof TextView text)tile.setTag("home:"+text.getText());
        LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,MATCH,1);
        if(row.getChildCount()>0)slot.leftMargin=dp(5);
        row.addView(tile,slot);
    }
    private Bitmap legacyDashboardArt;
    private View dashboardCard(String name,int tint,int accent,int kind,Runnable action){
        FrameLayout card=new FrameLayout(this);
        int[] colors=tileColors(2+kind%2,tint,accent);
        StateListDrawable states=new StateListDrawable();
        for(boolean focused:new boolean[]{true,false}){
            GradientDrawable background=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);
            background.setCornerRadius(dp(18));background.setStroke(dp(focused?3:1),focused?0xffffffff:0x2effffff);
            states.addState(focused?new int[]{android.R.attr.state_focused}:new int[0],background);
        }
        card.setBackground(states);card.setFocusable(true);card.setFocusableInTouchMode(true);
{
    GradientDrawable shineShape=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x38ffffff,0x00ffffff,0x22000000});
    shineShape.setCornerRadius(dp(18));
    View shine=new View(this);shine.setBackground(shineShape);
    card.addView(shine,new FrameLayout.LayoutParams(MATCH,MATCH));
}
card.setOnFocusChangeListener((cardView,hasFocus)->cardView.animate().scaleX(hasFocus?1.03f:1f).scaleY(hasFocus?1.03f:1f).setDuration(140).start());
        View emblem;
        if(kind==2){
            ImageView seriesArt=new ImageView(this);
            seriesArt.setScaleType(ImageView.ScaleType.FIT_CENTER);
            seriesArt.setPadding(dp(16),dp(6),dp(16),dp(30));
            seriesArt.setImageResource(R.drawable.dashboard_series_medal);
            emblem=seriesArt;
        }else{
            if(legacyDashboardArt==null)legacyDashboardArt=BitmapFactory.decodeResource(getResources(),R.drawable.dashboard_art);
            int width=legacyDashboardArt.getWidth(),height=legacyDashboardArt.getHeight();
            Rect crop=new Rect(Math.round(width*(kind==0?.041f:.349f)),Math.round(height*(kind==0?.05f:.10f)),
                Math.round(width*(kind==0?.302f:.650f)),Math.round(height*(kind==0?.945f:.917f)));
            emblem=new View(this){
                private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
                private final RectF bounds=new RectF();
                @Override protected void onDraw(Canvas canvas){
                    float scale=Math.min(getWidth()*(kind==0?.56f:.72f)/crop.width(),
                        getHeight()*(kind==0?.63f:.73f)/crop.height());
                    float w=crop.width()*scale,h=crop.height()*scale;
                    float x=(getWidth()-w)/2f,y=getHeight()*.43f-h/2f;
                    bounds.set(x,y,x+w,y+h);
                    canvas.drawBitmap(legacyDashboardArt,crop,bounds,paint);
                }
            };
        }
        card.setClipToOutline(true);
        card.addView(emblem,new FrameLayout.LayoutParams(MATCH,MATCH));
        if(android.animation.ValueAnimator.areAnimatorsEnabled()){
            android.animation.ObjectAnimator motion=android.animation.ObjectAnimator.ofFloat(emblem,View.TRANSLATION_Y,dp(3),-dp(3),dp(3));
            motion.setDuration(2900L+kind*230L);
            motion.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            motion.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            emblem.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                @Override public void onViewAttachedToWindow(View view){motion.start();}
                @Override public void onViewDetachedFromWindow(View view){motion.cancel();}
            });
        }
        boolean compact=compactFilms();
        TextView label=text(name,compact?18:24,themeIndex()==0&&kind==2?0xff24170b:WHITE,true);
        label.setPadding(dp(14),0,dp(8),dp(10));
        card.addView(label,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
        card.setContentDescription(name);card.setTag("home:"+name);card.setOnClickListener(v->action.run());
        return card;
    }
    private void screenRecordingAction(){
        if(SalonRecording.active()){
            new AlertDialog.Builder(this).setTitle("Ekran Kaydı").setMessage("Kayıt sürüyor.")
                .setNegativeButton("Geri",null).setPositiveButton("Kaydı Durdur",(dialog,choice)->
                    startService(new Intent(this,SalonRecording.class).setAction(SalonRecording.STOP))).show();
            return;
        }
        if(player==null){
            chooseChannel("Kaydedilecek Kanal",null,channel->{open(channel);if(player!=null)confirmScreenRecording();});
        }else confirmScreenRecording();
    }
    private void confirmScreenRecording(){
        new AlertDialog.Builder(this).setTitle("Ekran Kaydı")
            .setMessage("TV ekranı kaydedilir. Cihaz ve yayın izin veriyorsa yayın sesi de eklenir.")
            .setNegativeButton("Geri",null).setPositiveButton("Kaydı Başlat",(dialog,choice)->{
                if(Build.VERSION.SDK_INT>=29&&checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},42);
                else requestScreenCapture();
            }).show();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] result){
        super.onRequestPermissionsResult(request,permissions,result);
        if(request==42)requestScreenCapture();
        if(request==SalonWeatherLocation.LOCATION_REQUEST&&weatherLocation!=null)
            weatherLocation.permission(result.length>0&&result[0]==android.content.pm.PackageManager.PERMISSION_GRANTED);
    }
    private void requestScreenCapture(){
        var capture=getSystemService(android.media.projection.MediaProjectionManager.class);
        if(capture==null){dashboardUnavailable("Ekran Kaydı","Bu cihaz ekran yakalamayı desteklemiyor.");return;}
        try{startActivityForResult(capture.createScreenCaptureIntent(),41);}
        catch(ActivityNotFoundException|SecurityException error){
            dashboardUnavailable("Ekran Kaydı","TV ekran kaydı onay ekranını açamadı.");
        }
    }
    private void screenRecordings(){
        startPage("Ekran Kayıtları",true);
        body.addView(text("Ekran Kayıtları",27,WHITE,true));gap(body,5);
        body.addView(text("OK ile oynat · OK’ye basılı tutarak kayıt seçeneklerini aç",14,GRAY,false));gap(body,7);
        java.io.File[] recordings=SalonRecording.directory(this).listFiles((folder,name)->name.endsWith(".mp4"));
        if(recordings==null||recordings.length==0){body.addView(text("Henüz kaydedilmiş video yok.",16,GRAY,false));return;}
        Arrays.sort(recordings,Comparator.comparingLong(java.io.File::lastModified).reversed());
        View first=null;
        for(java.io.File file:recordings){
            String name=file.getName().substring(0,file.getName().length()-4);
            View row=button(name,false,()->playRecording(name,file));
            row.setOnLongClickListener(v->{recordingOptions(name,file);return true;});
            body.addView(row);gap(body,5);if(first==null)first=row;
        }
        first.requestFocus();
    }
    private void playRecording(String name,java.io.File file){
        play(new Library.Item(name,"","",android.net.Uri.fromFile(file).toString(),1,"recording",0,0));
    }
    private void recordingOptions(String name,java.io.File file){
        String[] options={"ZORLUIPTV’de Oynat","MX Player Pro ile Oynat","MX Player ile Oynat","Diğer Harici Oynatıcılar","Kaydı Sil"};
        new AlertDialog.Builder(this).setTitle(name).setItems(options,(dialog,index)->{
            if(index==0){playRecording(name,file);return;}
            if(index==4){
                new AlertDialog.Builder(this).setTitle("Kaydı sil?").setMessage(name)
                    .setNegativeButton("Vazgeç",null).setPositiveButton("Sil",(confirmation,choice)->{
                        if(file.delete())screenRecordings();
                        else dashboardUnavailable("Ekran Kayıtları","Kayıt silinemedi.");
                    }).show();return;
            }
            android.net.Uri uri=new android.net.Uri.Builder().scheme("content").authority(getPackageName()+".recordings")
                .appendPath(file.getName()).build();
            Intent open=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(index<3)open.setPackage(index==1?"com.mxtech.videoplayer.pro":"com.mxtech.videoplayer.ad");
            try{startActivity(index==3?Intent.createChooser(open,"Harici Oynatıcı"):open);}
            catch(ActivityNotFoundException|SecurityException error){
                dashboardUnavailable("Harici Oynatıcı","Seçilen oynatıcı bu cihazda kullanılamıyor.");
            }
        }).setNegativeButton("Kapat",null).show();
    }
    private void dashboardUnavailable(String title,String message){
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("Kapat",null).show();
    }
    private void pickDownloadedVideo(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*");
        try{startActivityForResult(intent,2);}
        catch(ActivityNotFoundException e){dashboardUnavailable("İndirilenler","Bu cihazda dosya seçici bulunamadı.");}
    }
    private void catalog(int kind){
        browseMedia(kind,false);
    }
    private static final String[] FILM_GENRES={"Aksiyon","Macera","Korku","Bilim Kurgu","Suç","Animasyon","Aile","Gerilim","Dram","Fantastik","Western","Tarih","Romantik Komedi"};
    private static final int[] GENRE_ICONS={R.drawable.film_grid,R.drawable.film_flame,R.drawable.film_mountain,R.drawable.film_ghost,
        R.drawable.film_atom,R.drawable.film_cuffs,R.drawable.film_reel,R.drawable.film_users,R.drawable.film_pulse,
        R.drawable.film_mask,R.drawable.film_wand,R.drawable.film_horse,R.drawable.film_landmark,R.drawable.film_heart,R.drawable.film_lock};
    private Map<String,List<Library.Item>> indexGenres(List<Library.Item> entries){
        Map<String,List<Library.Item>> index=new LinkedHashMap<>();
        for(String genre:FILM_GENRES)index.put(genre,new ArrayList<>());
        for(Library.Item item:entries){
            String group=" "+java.text.Normalizer.normalize(item.group().toLowerCase(Locale.forLanguageTag("tr")).replace('ı','i'),
                java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+","").replaceAll("[^a-z0-9]+"," ").trim()+" ";
            for(String genre:FILM_GENRES)for(String alias:filmGenreAliases(genre)){
                if(group.contains(" "+alias+" ")){index.get(genre).add(item);break;}
            }
        }
        return index;
    }
    private Map<String,List<Library.Item>> indexSeriesGroups(List<Library.Item> entries){
        Map<String,List<Library.Item>> groups=new java.util.TreeMap<>(java.text.Collator.getInstance(Locale.forLanguageTag("tr")));
        List<Library.Item> other=new ArrayList<>();
        for(Library.Item item:entries){
            String group=item.group().strip();
            if(group.isEmpty()||group.equalsIgnoreCase("Diğer"))other.add(item);
            else groups.computeIfAbsent(group,key->new ArrayList<>()).add(item);
        }
        Map<String,List<Library.Item>> sorted=new LinkedHashMap<>(groups);
        if(!other.isEmpty())sorted.put("Diğer",other);
        return sorted;
    }
    private String[] filmGenreAliases(String genre){
        return switch(genre){
            case "Aksiyon" -> new String[]{"aksiyon","action"};
            case "Macera" -> new String[]{"macera","adventure"};
            case "Korku" -> new String[]{"korku","horror"};
            case "Bilim Kurgu" -> new String[]{"bilim kurgu","bilimkurgu","science fiction","sci fi"};
            case "Suç" -> new String[]{"suc","crime"};
            case "Animasyon" -> new String[]{"animasyon","animation"};
            case "Aile" -> new String[]{"aile","family"};
            case "Gerilim" -> new String[]{"gerilim","thriller"};
            case "Dram" -> new String[]{"dram","drama"};
            case "Fantastik" -> new String[]{"fantastik","fantasy"};
            case "Western" -> new String[]{"western","kovboy","bati"};
            case "Tarih" -> new String[]{"tarih","tarihi","history","historical"};
            case "Romantik Komedi" -> new String[]{"romantik komedi","romantic comedy","rom com","romcom"};
            default -> new String[]{genre};
        };
    }
    private static final int FILM_BG=0xff071019,FILM_PANEL=0xff101d29,FILM_CYAN=0xff20f0ed,FILM_GOLD=0xffffbd28;
    private boolean compactFilms(){return getResources().getConfiguration().screenWidthDp<700;}
    private View filmMenuButton(String title,int icon,boolean active,boolean stacked,boolean genre,Runnable action){
        LinearLayout view=stacked?column():row();
        view.setGravity(genre?Gravity.CENTER_VERTICAL:Gravity.CENTER);
        view.setPadding(dp(genre?8:2),0,dp(genre?8:2),0);
        boolean highlightActive=active&&phoneMode();
        drawableFilmFocus(view,highlightActive?catalogColor(1,0xff352509):genre?catalogColor(1,FILM_PANEL):catalogColor(0,FILM_BG),highlightActive);
        ImageView symbol=new ImageView(this);
        symbol.setImageResource(icon);symbol.setColorFilter(highlightActive?catalogColor(2,FILM_GOLD):genre?secondaryInk():WHITE);
        int iconSize=dp(stacked?17:20);
        view.addView(symbol,new LinearLayout.LayoutParams(iconSize,iconSize));
        TextView label=text(title,stacked?10:genre?14:16,highlightActive?catalogColor(2,FILM_GOLD):WHITE,true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(!stacked)label.setPadding(dp(6),0,0,0);
        label.setSingleLine(true);
        view.addView(label);view.setOnClickListener(v->action.run());
        return view;
    }
    private int categoryArtworkColor(ImageView artwork){
        if(!(artwork.getDrawable() instanceof BitmapDrawable drawable))return catalogColor(1,FILM_PANEL);
        Bitmap bitmap=drawable.getBitmap();
        int pixel=bitmap.getPixel(bitmap.getWidth()*83/100,bitmap.getHeight()*36/100);
        float[] hsv=new float[3];
        Color.colorToHSV(pixel,hsv);
        return Color.HSVToColor(new float[]{hsv[0],Math.max(.45f,hsv[1]),.31f});
    }


    private void drawableFilmFocus(View view,int fill,boolean active){
        StateListDrawable style=new StateListDrawable();
        int accent=catalogColor(2,FILM_GOLD);
        style.addState(new int[]{android.R.attr.state_focused},phoneMode()?shape(fill,accent):TvFocus.outline(this,fill,10));
        style.addState(new int[]{android.R.attr.state_pressed},shape(fill,phoneMode()?accent:0));
        style.addState(new int[0],shape(fill,phoneMode()&&active?accent:0));
        view.setBackground(style);view.setFocusable(true);
    }
    private void filmHeader(boolean compact,int active){
        page.setBackgroundColor(catalogColor(0,FILM_BG));
        page.removeViewAt(0);
        LinearLayout header=compact?column():row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(brand(),new LinearLayout.LayoutParams(WRAP,dp(compact?42:72)));
        LinearLayout tabs=mediaTabs(active,compact,false);
        header.addView(tabs,compact?new LinearLayout.LayoutParams(MATCH,WRAP):new LinearLayout.LayoutParams(0,WRAP,1));
        page.addView(header,0);
        View rule=new View(this);rule.setBackgroundColor(0xff244150);
        page.addView(rule,1,new LinearLayout.LayoutParams(MATCH,dp(1)));
    }
    private LinearLayout mediaTabs(int active,boolean compact,boolean fromPlayer){
        LinearLayout tabs=row();
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        String[] titles={"Canlı TV","Filmler","Diziler","Ara","Ayarlar"};
        int[] icons={R.drawable.tile_live,R.drawable.tile_movies,R.drawable.tile_series,R.drawable.tile_search,R.drawable.tile_settings};
        Runnable[] actions={this::live,()->catalog(1),()->catalog(2),this::search,this::settings};
        for(int i=0;i<titles.length;i++){
            int index=i;
            ImageView slotView=new ImageView(this);
            slotView.setImageResource(icons[i]);
            slotView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            slotView.setBackground(shape(Color.TRANSPARENT,0));
            slotView.setClipToOutline(true);
            slotView.setContentDescription(tr(titles[i]));
            slotView.setFocusable(true);
            slotView.setSelected(i==active);
            slotView.setForeground(plaqueFocus());
            slotView.setOnClickListener(view->{
                if(fromPlayer){release();stopLivePreview();}
                actions[index].run();
            });
            FrameLayout cell=new FrameLayout(this);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,dp(compact?48:70),1);
            slot.leftMargin=dp(4);
            tabs.addView(cell,slot);
            cell.addView(slotView,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
            cell.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                int width=Math.min(right-left,dp(compact?68:108));
                if(width>0&&slotView.getLayoutParams().width!=width){
                    slotView.getLayoutParams().width=width;
                    slotView.requestLayout();
                }
            });
        }
        return tabs;
    }

    private record BrowseCategory(String name,int icon,List<Library.Item> values){}
    private final ExecutorService previewMetadata=Executors.newSingleThreadExecutor();
    private final Map<Library.Item,Library.MediaDetails> previewDetails=new LinkedHashMap<>();
    private java.util.concurrent.Future<?> mediaPreviewRequest;
    private Runnable pendingMetadata;
    private int seriesGenre,seriesPosition;

    private String tabFor(int kind){return kind==0?"Canlı TV":kind==1?"Filmler":"Diziler";}
    private void filmBrowser(boolean focusPoster){browseMedia(1,focusPoster);}
    private void live(){browseMedia(0,true);}
    private void browseMedia(int kind,boolean focusGrid){
        boolean compact=compactFilms();
        String heading=tabFor(kind);
        startPage(heading,false);filmHeader(compact,kind);body.setTag("catalogue");
        ScrollView outer=(ScrollView)body.getParent();
        outer.removeView(body);page.removeView(outer);
        page.addView(body,new LinearLayout.LayoutParams(MATCH,0,1));
        LinearLayout content=compact?column():row();content.setGravity(Gravity.TOP);
        body.addView(content,new LinearLayout.LayoutParams(MATCH,0,1));
        LinearLayout rail=compact?row():column();
        if(compact){
            HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.addView(rail);
            content.addView(scroll,new LinearLayout.LayoutParams(MATCH,dp(40)));
        }else{
            ScrollView scroll=new ScrollView(this);scroll.addView(rail);
            content.addView(scroll,new LinearLayout.LayoutParams(dp(188),MATCH));
        }
        List<BrowseCategory> categories=browseCategories(kind);
        List<View> categoryButtons=new ArrayList<>();
        int genre=kind==1?filmGenre:kind==2?seriesGenre:0;
        if(kind==0)for(int i=0;i<categories.size();i++)if(categories.get(i).name().equals(browserCategory))genre=i;
        if(genre>=categories.size()){
            genre=0;
            if(kind==1){filmGenre=0;filmPosition=0;}
            else if(kind==2){seriesGenre=0;seriesPosition=0;}
        }
        List<Library.Item> values=categories.get(genre).values();
        int activeGenre=genre;
        boolean[] moveToGrid={false};
        View currentCategory=null;
        for(int i=0;i<categories.size();i++){
            int category=i;
            BrowseCategory group=categories.get(i);
            View entry=filmMenuButton(group.name(),
                group.icon(),i==genre,false,true,()->{
                    Runnable select=()->{
                        if(kind==0){browserCategory=group.name();selectedLiveChannel=null;}
                        else if(kind==1){filmGenre=category;filmPosition=0;}
                        else{seriesGenre=category;seriesPosition=0;}
                        browseMedia(kind,moveToGrid[0]);
                    };
                    if(group.name().equals("18+")&&(kind==1?filmGenre:seriesGenre)!=category)pinGate(select);else select.run();
                });
            LinearLayout categoryRow=(LinearLayout)entry;
            ImageView badge=(ImageView)categoryRow.getChildAt(0);
            badge.clearColorFilter();
            boolean rectangular=group.icon()!=R.drawable.film_clapper&&group.icon()!=R.drawable.film_monitor&&
                group.icon()!=R.drawable.film_lock&&group.icon()!=R.drawable.badge_all_movies&&group.icon()!=R.drawable.badge_all_series;
            if(!compact){
                TextView caption=(TextView)categoryRow.getChildAt(1);
                caption.setLayoutParams(new LinearLayout.LayoutParams(0,WRAP,1));
                caption.setTextColor(WHITE);
                caption.setTextSize(12);
                badge.setLayoutParams(new LinearLayout.LayoutParams(dp(rectangular?60:30),MATCH));
                categoryRow.setPadding(dp(3),dp(3),dp(6),dp(3));
                int fill=categoryArtworkColor(badge);
                drawableFilmFocus(categoryRow,fill,false);
            }else{
                badge.setLayoutParams(new LinearLayout.LayoutParams(dp(34),dp(34)));
            }
            badge.setScaleType(ImageView.ScaleType.FIT_CENTER);

            TextView count=text(java.text.NumberFormat.getIntegerInstance(Locale.forLanguageTag("tr")).format(group.values().size()),14,WHITE,true);
            count.setMinWidth(dp(31));count.setGravity(Gravity.CENTER);
            count.setPadding(dp(5),dp(2),dp(5),dp(2));count.setBackground(shape(0xff101b2b,0xff87accb));
            LinearLayout.LayoutParams countSlot=new LinearLayout.LayoutParams(WRAP,WRAP);countSlot.leftMargin=dp(5);
            categoryRow.addView(count,countSlot);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(compact?WRAP:MATCH,dp(compact?38:41));
            if(compact)slot.rightMargin=dp(6);else slot.bottomMargin=dp(2);
            rail.addView(entry,slot);
            entry.setId(View.generateViewId());categoryButtons.add(entry);
            if(!compact)entry.setOnKeyListener((view,key,event)->{
                if(key!=android.view.KeyEvent.KEYCODE_DPAD_RIGHT)return false;
                if(event.getAction()==android.view.KeyEvent.ACTION_DOWN&&category!=activeGenre){
                    moveToGrid[0]=true;view.performClick();
                }
                return true;
            });
            if(i==genre)currentCategory=entry;
        }
        LinearLayout main=column();
        LinearLayout.LayoutParams mainSlot=compact?new LinearLayout.LayoutParams(MATCH,0,1):new LinearLayout.LayoutParams(0,MATCH,1);
        if(!compact)mainSlot.leftMargin=dp(9);
        content.addView(main,mainSlot);
        if(values.isEmpty()){
            main.addView(text(kind!=0&&categories.get(genre).name().equals("Favoriler")
                ?"Favorilere eklediğin içerikler burada görünür.":"Bu kategoride içerik bulunamadı.",17,GRAY,false));
            if(currentCategory!=null)currentCategory.requestFocus();
            return;
        }
        LinearLayout hero=compact?column():row();
        hero.setGravity(Gravity.TOP);
        int availableHeight=getResources().getConfiguration().screenHeightDp;
        int heroHeight=compact?Math.min(kind==0?350:290,availableHeight/2)
            :Math.min(kind==0?295:235,availableHeight*(kind==0?3:2)/4);
        if(kind==0&&phoneMode())heroHeight=Math.min(152,Math.max(80,(availableHeight-126)/2));
        main.addView(hero,new LinearLayout.LayoutParams(MATCH,dp(heroHeight)));
        FrameLayout artworkBox=new FrameLayout(this);
        artworkBox.setBackground(shape(catalogColor(1,FILM_PANEL),0));artworkBox.setClipToOutline(true);
        if(kind==0){
            int screenWidth=getResources().getConfiguration().screenWidthDp;
            int widthBudget=compact?screenWidth-40:Math.max(120,screenWidth-405);
            int heightBudget=compact?heroHeight*3/5:heroHeight;
            int previewHeight=Math.min(heightBudget,widthBudget*9/16);
            hero.addView(artworkBox,new LinearLayout.LayoutParams(dp(previewHeight*16/9),dp(previewHeight)));
        }else{
            hero.addView(artworkBox,compact?new LinearLayout.LayoutParams(MATCH,0,1):
                new LinearLayout.LayoutParams(0,MATCH,3));
        }
        ImageView featured=new ImageView(this);featured.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(kind!=0){
            ImageView artworkPlaceholder=new ImageView(this);
            artworkPlaceholder.setImageResource(R.drawable.film_clapper);artworkPlaceholder.setColorFilter(0xff398a9a);
            artworkBox.addView(artworkPlaceholder,new FrameLayout.LayoutParams(dp(54),dp(54),Gravity.CENTER));
            artworkBox.addView(featured,new FrameLayout.LayoutParams(MATCH,MATCH));
        }
        TextView status=text("",13,WHITE,true);status.setGravity(Gravity.CENTER);
        if(kind==0)artworkBox.addView(status,new FrameLayout.LayoutParams(MATCH,MATCH));
        LinearLayout details=column();
        details.setPadding(dp(compact?0:12),dp(compact?4:0),0,0);
        hero.addView(details,compact?new LinearLayout.LayoutParams(MATCH,WRAP):new LinearLayout.LayoutParams(0,MATCH,kind==0?1:2));
        TextView name=text("",compact?18:26,WHITE,true);
        name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);details.addView(name);
        TextView facts=text("",13,secondaryInk(),true);facts.setMaxLines(2);
        if(kind!=1)details.addView(facts);
        ScrollView descriptionScroll=new ScrollView(this);
        descriptionScroll.setFocusable(false);
        LinearLayout information=column();
        TextView[] filmFields=kind==1?addFilmFields(information):null;
        TextView summary=text("",13,WHITE,false);
        if(compact){summary.setMaxLines(3);summary.setEllipsize(android.text.TextUtils.TruncateAt.END);}
        information.addView(summary);
        descriptionScroll.addView(information);
        details.addView(descriptionScroll,compact?new LinearLayout.LayoutParams(MATCH,WRAP):new LinearLayout.LayoutParams(MATCH,0,1));

        Library.Item[] current={null};
        String[] trailer={""};
        Runnable playFeatured=()->{if(current[0]!=null){browsePlaybackQueue=values;open(current[0]);}};
        if(kind==0){
            artworkBox.setContentDescription("Seçili kanalı oynat");
            artworkBox.setFocusable(true);
            artworkBox.setOnClickListener(view->playFeatured.run());
            artworkBox.setOnFocusChangeListener((view,focused)->
                artworkBox.setForeground(focused
                    ? phoneMode()?shape(Color.TRANSPARENT,catalogColor(2,FILM_GOLD)):TvFocus.outline(this,Color.TRANSPARENT,10)
                    : null));
            TextView favourite=(TextView)button("",false,()->{});
            updateFavouriteBadge(favourite,false);
            if(!phoneMode())drawableFilmFocus(favourite,Color.TRANSPARENT,false);
            else favourite.setBackgroundColor(Color.TRANSPARENT);
            favourite.setTag("live-favourite");
            favourite.setId(View.generateViewId());
            artworkBox.setId(View.generateViewId());
            artworkBox.setNextFocusRightId(favourite.getId());
            favourite.setNextFocusLeftId(artworkBox.getId());
            favourite.setOnClickListener(view->{
                if(current[0]==null||source==null)return;
                boolean saved=toggleFavourite(0,current[0]);
                if(browserCategory.equals("Favoriler")&&!saved)browseMedia(0,true);
                else{
                    updateFavouriteBadge(favourite,saved);
                    Set<String> updated=favourites(0);
                    long count=categories.get(0).values().stream()
                        .filter(channel->updated.contains(favouriteId(0,channel))).count();
                    for(int i=0;i<categories.size();i++){
                        if(!categories.get(i).name().equals("Favoriler"))continue;
                        LinearLayout category=(LinearLayout)categoryButtons.get(i);
                        ((TextView)category.getChildAt(2)).setText(
                            java.text.NumberFormat.getIntegerInstance(Locale.forLanguageTag("tr")).format(count));
                        break;
                    }
                }
            });
            details.addView(favourite,new LinearLayout.LayoutParams(MATCH,WRAP));
        }else{
            LinearLayout actions=row();details.addView(actions);
            actions.addView(button(kind==1?"Filmi Oynat":"Sezonlar ve Bölümler",true,playFeatured),
                new LinearLayout.LayoutParams(0,WRAP,1));
            actions.addView(button("YouTube’da Fragman",false,()->{
                if(current[0]!=null)openTrailer(current[0],trailer[0]);
            }),new LinearLayout.LayoutParams(0,WRAP,1));
            TextView favourite=(TextView)button("♡",false,()->{});
            favourite.setContentDescription(tr("Favorilere ekle"));
            actions.addView(favourite,new LinearLayout.LayoutParams(dp(46),WRAP));
            favourite.setOnClickListener(view->{
                if(current[0]!=null&&source!=null){
                    toggleFavourite(kind,current[0]);
                    browseMedia(kind,true);
                }
            });
            favourite.setTag("catalogue-favourite");
        }
        gap(main,7);
        GridView grid=new GridView(this);
        grid.setId(View.generateViewId());
        if(!compact){
            for(int i=0;i<categoryButtons.size();i++){
                View category=categoryButtons.get(i);
                int position=i;
                category.setNextFocusRightId(grid.getId());
                category.setNextFocusDownId(categoryButtons.get(Math.min(i+1,categoryButtons.size()-1)).getId());
                if(i>0)category.setNextFocusUpId(categoryButtons.get(i-1).getId());
                category.setOnKeyListener((view,key,event)->{
                    if(key!=android.view.KeyEvent.KEYCODE_DPAD_RIGHT)return false;
                    if(event.getAction()==android.view.KeyEvent.ACTION_DOWN){
                        if(position!=activeGenre){
                            moveToGrid[0]=true;view.performClick();
                        }else{
                            grid.setNextFocusLeftId(view.getId());
                            grid.requestFocus();
                        }
                    }
                    return true;
                });
            }
            if(currentCategory!=null)grid.setNextFocusLeftId(currentCategory.getId());
        }
        grid.setNumColumns(compact?2:5);
        grid.setHorizontalSpacing(dp(6));grid.setVerticalSpacing(dp(6));
        int focusColor=catalogColor(2,FILM_GOLD);
        if(phoneMode())grid.setSelector(shape((focusColor&0x00ffffff)|0x19000000,focusColor));
        else{
            grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            grid.setOnFocusChangeListener((view,focused)->{
                grid.setSelector(focused?TvFocus.outline(this,Color.TRANSPARENT,10)
                    :new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                grid.invalidate();
            });
        }
        if(kind==0&&!compact){
            View favourite=details.findViewWithTag("live-favourite");
            grid.setNextFocusUpId(artworkBox.getId());
            grid.setOnKeyListener((view,key,event)->{
                if(key!=KeyEvent.KEYCODE_DPAD_UP||event.getAction()!=KeyEvent.ACTION_DOWN)return false;
                int selected=grid.getSelectedItemPosition(),columns=grid.getNumColumns();
                if(selected!=columns-1)return false;
                return favourite.requestFocus();
            });
            artworkBox.setNextFocusDownId(grid.getId());
            favourite.setNextFocusDownId(grid.getId());
        }
        grid.setDrawSelectorOnTop(true);
        main.addView(grid,new LinearLayout.LayoutParams(MATCH,0,1));
        grid.setAdapter(new BaseAdapter(){
            public int getCount(){return values.size();}
            public Object getItem(int position){return values.get(position);}
            public long getItemId(int position){return position;}
            public View getView(int position,View previous,android.view.ViewGroup parent){
                LinearLayout card=previous instanceof LinearLayout row?row:column();
                if(previous==null){
                    card.setLayoutParams(new AbsListView.LayoutParams(MATCH,dp(kind==0?(phoneMode()?76:108):compact?190:175)));
                    card.setBackground(shape(catalogColor(1,FILM_PANEL),0));card.setClipToOutline(true);
                    FrameLayout cover=new FrameLayout(SalonActivity.this);
                    cover.setBackgroundColor(catalogColor(1,FILM_PANEL));
                    ImageView symbol=new ImageView(SalonActivity.this);
                    symbol.setImageResource(kind==0?R.drawable.film_tv:R.drawable.film_clapper);
                    symbol.setColorFilter(0xff398a9a);
                    cover.addView(symbol,new FrameLayout.LayoutParams(dp(32),dp(32),Gravity.CENTER));
                    ImageView art=new ImageView(SalonActivity.this){
                        @Override protected void onDraw(android.graphics.Canvas canvas){
                            if(getDrawable()!=null)canvas.drawColor(catalogColor(1,FILM_PANEL));
                            super.onDraw(canvas);
                        }
                    };
                    art.setScaleType(kind==0?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
                    cover.addView(art,new FrameLayout.LayoutParams(MATCH,MATCH));
                    card.addView(cover,new LinearLayout.LayoutParams(MATCH,0,1));
                    TextView caption=text("",12,WHITE,true);caption.setSingleLine(true);
                    caption.setEllipsize(android.text.TextUtils.TruncateAt.END);caption.setPadding(dp(5),dp(4),dp(5),dp(4));
                    card.addView(caption);
                }
                Library.Item item=values.get(position);
                ImageView image=(ImageView)((FrameLayout)card.getChildAt(0)).getChildAt(1);
                poster(image,catalogueArtwork(item));
                image.setBackgroundColor(Color.TRANSPARENT);
                ((TextView)card.getChildAt(1)).setText(kind==0?channelTitle(item):title(item.title()));
                return card;
            }
        });
        if(kind==0)updateLiveProgramme=()->{
            Library.Item channel=current[0];
            if(channel==null)return;
            long now=System.currentTimeMillis();
            Library.Program running=null,next=null;
            for(Library.Program event:programs.getOrDefault(channel.id(),Collections.emptyList())){
                if(event.start()<=now&&now<event.end())running=event;
                if(event.start()>now&&(next==null||event.start()<next.start()))next=event;
            }
            facts.setText(running==null?"CANLI":"CANLI  ·  "+clockFormat.format(new Date(running.start()))+"–"+clockFormat.format(new Date(running.end())));
            String currentTitle=running==null?"Şimdi · Program bilgisi yok":"Şimdi · "+running.title();
            summary.setText(currentTitle+(next==null?"":"\nSırada · "+clockFormat.format(new Date(next.start()))+"  "+next.title()));
        };
        java.util.function.IntConsumer select=position->{
            if(position<0||position>=values.size())return;
            Library.Item item=values.get(position);
            if(kind==1)filmPosition=position;else if(kind==2)seriesPosition=position;
            if(current[0]==item)return;
            current[0]=item;trailer[0]="";
            name.setText(kind==0?channelTitle(item):title(item.title()));
            if(kind==0){
                TextView favourite=details.findViewWithTag("live-favourite");
                updateFavouriteBadge(favourite,isFavourite(0,item));
            }
            if(kind!=0){
                TextView heart=details.findViewWithTag("catalogue-favourite");
                boolean saved=isFavourite(kind,item);
                heart.setText(saved?"♥":"♡");
                heart.setContentDescription(tr(saved?"Favorilerden çıkar":"Favorilere ekle"));
            }
            if(kind==0){
                selectedLiveChannel=item;updateLiveProgramme.run();
                stopLivePreview();status.setVisibility(View.VISIBLE);status.setText("Önizleme açılıyor…");
                pendingLivePreview=()->{pendingLivePreview=null;startLivePreview(artworkBox,status,item);};
                timer.postDelayed(pendingLivePreview,400);
            }else{
                poster(featured,catalogueArtwork(item));featured.setBackgroundColor(Color.TRANSPARENT);
                facts.setText(mediaFacts(item,null));summary.setText("");
                if(filmFields!=null)fillFilmFields(filmFields,item,null);
                fetchMediaPreview(item,info->{
                    if(current[0]!=item||!featured.isAttachedToWindow())return;
                    facts.setText(mediaFacts(item,info));summary.setText(info.summary());trailer[0]=info.trailer();
                    if(filmFields!=null)fillFilmFields(filmFields,item,info);
                    String art=info.image().startsWith("http")?info.image():catalogueArtwork(item);
                    poster(featured,art);featured.setBackgroundColor(Color.TRANSPARENT);
                    if(!info.cover().isEmpty()){
                        int offset=filmPosition-grid.getFirstVisiblePosition();
                        View row=grid.getChildAt(offset);
                        if(kind==1&&row instanceof LinearLayout card){
                            ImageView cover=(ImageView)((FrameLayout)card.getChildAt(0)).getChildAt(1);
                            poster(cover,catalogueArtwork(item));cover.setBackgroundColor(Color.TRANSPARENT);
                        }
                    }
                });
            }
        };
        grid.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View view,int position,long id){select.accept(position);}
            public void onNothingSelected(AdapterView<?> parent){}
        });
        grid.setOnItemClickListener((parent,view,position,id)->{
            select.accept(position);
            Library.Item item=values.get(position);
            browsePlaybackQueue=values;
            if(kind==1)showFilmDetail(item);else open(item);
        });
        if(kind!=0)grid.setOnItemLongClickListener((parent,view,position,id)->{
            if(source==null)return false;
            select.accept(position);
            toggleFavourite(kind,values.get(position));
            browseMedia(kind,true);
            return true;
        });
        int initial=kind==0?Math.max(0,values.indexOf(selectedLiveChannel)):kind==1?filmPosition:seriesPosition;
        initial=Math.min(initial,values.size()-1);
        select.accept(initial);grid.setSelection(initial);
        if(focusGrid)grid.requestFocus();else if(currentCategory!=null)currentCategory.requestFocus();
    }

    private int categoryBadge(String category,int fallback){
        return switch(category){
            case "Ulusal" -> R.drawable.tile_national;
            case "Haber" -> R.drawable.tile_news;
            case "Spor" -> R.drawable.tile_sports;
            case "Belgesel" -> R.drawable.tile_documentary;
            case "Çocuk" -> R.drawable.tile_kids;
            case "Müzik" -> R.drawable.tile_music;
            case "Yerel" -> R.drawable.tile_local;
            case "Diğer" -> R.drawable.tile_other;
            case "Aksiyon" -> R.drawable.tile_action;
            case "Macera" -> R.drawable.tile_adventure;
            case "Korku" -> R.drawable.tile_horror;
            case "Bilim Kurgu" -> R.drawable.tile_scifi;
            case "Suç" -> R.drawable.tile_crime;
            case "Animasyon" -> R.drawable.tile_animation;
            case "Aile" -> R.drawable.tile_family;
            case "Gerilim" -> R.drawable.tile_thriller;
            case "Dram" -> R.drawable.tile_drama;
            case "Fantastik" -> R.drawable.tile_fantasy;
            case "Western" -> R.drawable.tile_western;
            case "Tarih" -> R.drawable.tile_history;
            case "Romantik Komedi" -> R.drawable.tile_romcom;
            default -> fallback;
        };
    }

    private List<BrowseCategory> browseCategories(int kind){
        List<BrowseCategory> groups=new ArrayList<>();
        List<Library.Item> values=kind==0?channelGenres.getOrDefault("Tüm Kanallar",items(0)):items(kind);
        groups.add(new BrowseCategory(kind==0?"Tüm Kanallar":kind==1?"Tüm Filmler":"Tüm Diziler",kind==0?R.drawable.tile_all_channels:kind==1?R.drawable.badge_all_movies:R.drawable.badge_all_series,values));
        if(kind!=0)groups.add(new BrowseCategory("Son Eklenenler",R.drawable.film_clapper,
            values.subList(0,Math.min(100,values.size()))));
        Set<String> saved=favourites(kind);
        groups.add(new BrowseCategory("Favoriler",R.drawable.tile_favorites,values.stream()
            .filter(item->saved.contains(favouriteId(kind,item))).collect(java.util.stream.Collectors.toList())));
        if(kind==0){
            groups.add(new BrowseCategory("Son İzlenenler",R.drawable.tile_recent,new ArrayList<>(recentLive)));
            for(String category:LIVE_GROUPS){
                int icon=switch(category){
                    case "Ulusal" -> R.drawable.film_tv;
                    case "Haber" -> R.drawable.film_monitor;
                    case "Spor" -> R.drawable.film_pulse;
                    case "Belgesel" -> R.drawable.film_mountain;
                    case "Çocuk" -> R.drawable.film_users;
                    case "Müzik" -> R.drawable.film_reel;
                    case "Yerel" -> R.drawable.film_landmark;
                    default -> R.drawable.film_grid;
                };
                groups.add(new BrowseCategory(category,categoryBadge(category,icon),channelGenres.getOrDefault(category,Collections.emptyList())));
            }
        }else{
            if(kind==1){
                for(int i=0;i<FILM_GENRES.length;i++)groups.add(new BrowseCategory(FILM_GENRES[i],categoryBadge(FILM_GENRES[i],GENRE_ICONS[i+1]),filmGenres.getOrDefault(FILM_GENRES[i],Collections.emptyList())));
            }else{
                seriesGenres.forEach((name,items)->groups.add(new BrowseCategory(name,categoryBadge(name,R.drawable.film_monitor),items)));
            }
            if(!hideAdult())groups.add(new BrowseCategory("18+",R.drawable.film_lock,data.items().stream()
                .filter(item->item.kind()==kind&&item.adult()).collect(java.util.stream.Collectors.toList())));
        }
        return groups;
    }
    private String favouritesKey(int kind){
        return "favourites."+(kind==1?"movies.":kind==2?"series.":"")+historyKey();
    }
    private Set<String> favourites(int kind){
        return source==null?Collections.emptySet():preferences.getStringSet(favouritesKey(kind),Collections.emptySet());
    }
    private String favouriteId(int kind,Library.Item item){
        if(kind!=0&&source!=null&&!source.user().isEmpty()&&!item.id().isBlank())return "id:"+item.id();
        return item.url();
    }
    private boolean isFavourite(int kind,Library.Item item){return favourites(kind).contains(favouriteId(kind,item));}
    private boolean toggleFavourite(int kind,Library.Item item){
        Set<String> saved=new HashSet<>(favourites(kind));
        String id=favouriteId(kind,item);
        boolean added=saved.add(id);
        if(!added)saved.remove(id);
        preferences.edit().putStringSet(favouritesKey(kind),saved).apply();
        Toast.makeText(this,tr(added?"Favorilere eklendi":"Favorilerden çıkarıldı"),Toast.LENGTH_SHORT).show();
        return added;
    }
    private void addFavouriteAction(int kind,Library.Item item){
        if(source==null)return;
        TextView action=(TextView)button(favouriteLabel(isFavourite(kind,item)),false,()->{});
        action.setOnClickListener(view->action.setText(favouriteLabel(toggleFavourite(kind,item))));
        body.addView(action);
    }
    private void updateFavouriteBadge(TextView button,boolean saved){
        android.graphics.drawable.Drawable badge=getDrawable(saved?R.drawable.favorite_badge:R.drawable.tile_favorite_action).mutate();
        int size=dp(phoneMode()?36:48);
        badge.setBounds(0,0,saved?size:Math.round(size*1.65f),size);
        if(saved)badge.setAlpha(230);
        button.setText("");
        button.setPadding(0,dp(4),0,dp(4));
        button.setCompoundDrawables(null,badge,null,null);
        button.setContentDescription(favouriteLabel(saved));
    }
    private String favouriteLabel(boolean saved){return tr(saved?"Favorilerden çıkar":"Favorilere ekle");}
    private String channelGroup(Library.Item channel){
        String group=channel.group().trim();
        String key=java.text.Normalizer.normalize(group.toLowerCase(Locale.forLanguageTag("tr")).replace('ı','i'),
            java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+","").trim();
        return switch(key){
            case "general","national","ulusal" -> "Ulusal";
            case "news","haber" -> "Haber";
            case "sport","sports","spor" -> "Spor";
            case "documentary","documentaries","belgesel" -> "Belgesel";
            case "kids","children","cocuk" -> "Çocuk";
            case "music","muzik" -> "Müzik";
            case "local","regional","yerel" -> "Yerel";
            case "", "undefined", "uncategorized", "unclassified" -> {
                String inferred="Diğer";
                for(String category:new String[]{"Spor","Haber","Belgesel","Çocuk"}){
                    if(matchChannel(channel,category)){inferred=category;break;}
                }
                yield inferred;
            }
            default -> "Diğer";
        };
    }
    private String mediaFacts(Library.Item item,Library.MediaDetails info){
        List<String> facts=new ArrayList<>();
        if(info!=null&&!info.year().isEmpty())facts.add(info.year());
        else{
            var year=java.util.regex.Pattern.compile("\\b(?:19|20)\\d{2}\\b").matcher(item.title());
            if(year.find())facts.add(year.group());
        }
        if(info!=null&&!info.duration().isEmpty()&&item.kind()==1)facts.add(info.duration());
        if(info!=null&&info.seasons()>0&&item.kind()==2)facts.add(info.seasons()+" Sezon");
        if(!item.group().isEmpty())facts.add(item.group());
        return String.join("  ·  ",facts);
    }
    private TextView[] addFilmFields(LinearLayout panel){
        String[] labels={"Yönetmen","Oyuncular","Yapım Yılı","Türü","Kategori","Dil","Süre"};
        TextView[] values=new TextView[labels.length];
        for(int i=0;i<labels.length;i++){
            LinearLayout line=row();line.setGravity(Gravity.TOP);
            line.addView(text(labels[i],12,secondaryInk(),true),new LinearLayout.LayoutParams(dp(79),WRAP));
            values[i]=text("",12,WHITE,false);
            values[i].setMaxLines(i==1?2:1);
            values[i].setEllipsize(android.text.TextUtils.TruncateAt.END);
            line.addView(values[i],new LinearLayout.LayoutParams(0,WRAP,1));
            panel.addView(line,new LinearLayout.LayoutParams(MATCH,WRAP));
        }
        return values;
    }
    private void fillFilmFields(TextView[] fields,Library.Item item,Library.MediaDetails info){
        var year=FILM_YEAR.matcher(item.title());
        String release=info!=null&&!info.year().isBlank()?info.year():year.find()?year.group():"";
        String tags=item.group()+" "+item.title();
        List<String> category=new ArrayList<>(),languages=new ArrayList<>();
        if(java.util.regex.Pattern.compile("(?iu)\\byabancı(?: filmler)?\\b").matcher(tags).find())category.add("Yabancı Filmler");
        if(java.util.regex.Pattern.compile("(?i)\\b(?:4k|2160p|uhd)\\b").matcher(tags).find())category.add("4K");
        if(java.util.regex.Pattern.compile("(?i)\\b1080p\\b").matcher(tags).find())category.add("1080p");
        if(java.util.regex.Pattern.compile("(?iu)t[uü]rk[cç]e\\s+dublaj").matcher(tags).find())languages.add("Türkçe Dublaj");
        if(java.util.regex.Pattern.compile("(?iu)t[uü]rk[cç]e\\s+alt[y ]?yaz[ıi]").matcher(tags).find())languages.add("Türkçe Altyazılı");
        String group=item.group().replaceFirst("^[\\p{So}\\p{Punct}\\s]+","").trim();
        String[] values={info==null?"":info.director(),info==null?"":info.cast(),release,
            info!=null&&!info.genre().isBlank()?info.genre():group,
            category.isEmpty()?group:String.join(" · ",category),
            languages.isEmpty()?(info==null?"":info.language()):String.join(" / ",languages),info==null?"":info.duration()};
        for(int i=0;i<fields.length;i++)fields[i].setText(values[i].isBlank()||values[i].equalsIgnoreCase("null")?"Kaynakta belirtilmemiş":values[i]);
    }
    private void fetchMediaPreview(Library.Item item,Consumer<Library.MediaDetails> update){
        cancelMediaPreview();
        Library.MediaDetails cached=previewDetails.get(item);
        if(cached!=null){update.accept(cached);return;}
        Library.Source account=source;
        if(account==null||account.user().isEmpty()||item.id().isEmpty())return;
        pendingMetadata=()->{
            pendingMetadata=null;
            mediaPreviewRequest=previewMetadata.submit(()->{
                try{
                    Library.MediaDetails info=Library.mediaDetails(account,item);
                    runOnUiThread(()->{
                        if(isDestroyed()||source!=account)return;
                        if(previewDetails.size()>=64)previewDetails.remove(previewDetails.keySet().iterator().next());
                        previewDetails.put(item,info);update.accept(info);
                    });
                }catch(Exception ignored){}
            });
        };
        timer.postDelayed(pendingMetadata,350);
    }
    private void cancelMediaPreview(){
        if(pendingMetadata!=null){timer.removeCallbacks(pendingMetadata);pendingMetadata=null;}
        if(mediaPreviewRequest!=null){mediaPreviewRequest.cancel(true);mediaPreviewRequest=null;}
    }
    private void openTrailer(Library.Item item,String supplied){
        String clip=supplied==null?"":supplied.trim();
        android.net.Uri link;
        if(clip.matches("[A-Za-z0-9_-]{11}"))link=android.net.Uri.parse("https://www.youtube.com/watch?v="+clip);
        else{
            android.net.Uri input=android.net.Uri.parse(clip);
            String host=input.getHost();
            if("https".equals(input.getScheme())&&("www.youtube.com".equals(host)||"youtube.com".equals(host)||"youtu.be".equals(host)))link=input;
            else link=android.net.Uri.parse("https://www.youtube.com/results").buildUpon()
                .appendQueryParameter("search_query",title(item.title())+" resmi fragman").build();
        }
        try{startActivity(new Intent(Intent.ACTION_VIEW,link));}
        catch(ActivityNotFoundException error){dashboardUnavailable("YouTube","Bu cihazda YouTube veya tarayıcı bulunamadı.");}
    }
    private void showFilmDetail(Library.Item item){
        filmDetailItem=item;
        startPage("Film Detayı",false);filmHeader(compactFilms(),1);duringBack=()->filmBrowser(true);
        ImageView art=new ImageView(this);art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        body.addView(art,new LinearLayout.LayoutParams(MATCH,dp(152)));poster(art,item.image());
        body.addView(text(title(item.title()),28,WHITE,true));
        body.addView(text(item.group(),15,secondaryInk(),true));gap(body,8);
        TextView plot=text("",15,WHITE,false);body.addView(plot);
        View watch=button("▶  Oynat",true,()->play(item));body.addView(watch);watch.requestFocus();
        addFavouriteAction(1,item);
        String[] trailer={""};
        body.addView(button("YouTube’da Fragman",false,()->openTrailer(item,trailer[0])));
        fetchMediaPreview(item,info->{
            if(!plot.isAttachedToWindow())return;
            plot.setText(info.summary());trailer[0]=info.trailer();
            if(!info.image().isEmpty())poster(art,info.image());
        });
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig){
        super.onConfigurationChanged(newConfig);
        if(!opened||player!=null)return;
        if(body!=null&&"catalogue".equals(body.getTag())){
            int kind=screen.equals("Canlı TV")?0:screen.equals("Filmler")?1:2;
            browseMedia(kind,false);
        }
        else if(screen.equals("Film Detayı")&&filmDetailItem!=null)showFilmDetail(filmDetailItem);
        else if(screen.equals("Anasayfa"))home();
    }
    private void listPage(String title,List<Library.Item> values){
        startPage(title,true);duringBack=()->catalog(1);
        body.addView(text(title,27,WHITE,true));
        renderList(values);
    }
    private void renderList(List<Library.Item> values){
        if(values.isEmpty()){body.addView(text("İçerik bulunamadı.",16,GRAY,false));return;}
        for(int offset=0;offset<Math.min(values.size(),96);offset+=8)
            shelf("",values.subList(offset,Math.min(offset+8,values.size())),false);
        if(values.size()>96)body.addView(button("Sonraki 96",false,()->listPage(screen,values.subList(96,values.size()))));
    }
    private void search(){
        startPage("Ara",true);
        EditText query=field(body,"Kanal, film veya dizi ara","İçerik adı",1);
        body.addView(button("Ara",true,()->{
            String value=query.getText().toString().trim().toLowerCase(Locale.forLanguageTag("tr"));
            if(value.isEmpty())return;
            listPage("Arama Sonuçları",data.items().stream().filter(i->!i.adult()&&i.title().toLowerCase(Locale.forLanguageTag("tr")).contains(value)).collect(java.util.stream.Collectors.toList()));
        }));
        query.requestFocus();
    }
    private void refreshGuide(){
        if(guideLoading||source==null)return;
        Library.Source active=source;
        List<Library.Source> other=active.options().allEpg()?savedProfiles():Collections.emptyList();
        List<String> discovered=data.guides();
        Set<String> identifiers=new HashSet<>();
        int archiveLookback=0;
        for(Library.Item item:indexed.get(0)){
            if(!item.id().isBlank())identifiers.add(item.id());
            if(!item.archive().isEmpty())archiveLookback=Math.max(archiveLookback,item.archiveDays()>0?Math.min(30,item.archiveDays()):7);
        }
        int pastDays=archiveLookback;
        guideLoading=true;guideStatus="Yayın akışı yükleniyor…";
        int request=++guideRequest;
        guideWorker.execute(()->{
            if(request!=guideRequest)return;
            Map<String,String> inputs=new LinkedHashMap<>();
            addGuideInputs(inputs,active,discovered);
            for(Library.Source profile:other)if(!profile.sameAccount(active)){
                Library.Catalog cached=profile.options().loadEpg()?Library.readCache(this,profile,true):null;
                addGuideInputs(inputs,profile,cached==null?Collections.emptyList():cached.guides());
            }
            boolean fetched=false;
            Map<String,TreeMap<Long,Library.Program>> timeline=new HashMap<>();
            for(var input:inputs.entrySet()){
                if(Thread.currentThread().isInterrupted()||request!=guideRequest)return;
                try{
                    var guide=Library.guide(input.getKey(),input.getValue(),identifiers,pastDays);
                    fetched=true;
                    guide.forEach((channel,events)->{
                        var slots=timeline.computeIfAbsent(channel,key->new TreeMap<>());
                        for(Library.Program event:events)slots.putIfAbsent(event.start(),event);
                    });
                }catch(Exception error){android.util.Log.w("SalonGuide","EPG fetch failed: "+error.getClass().getSimpleName());}
            }
            boolean succeeded=fetched;
            Map<String,List<Library.Program>> result=new HashMap<>();
            timeline.forEach((channel,slots)->result.put(channel,new ArrayList<>(slots.values())));
            runOnUiThread(()->{
                if(isDestroyed()||!active.equals(source)||request!=guideRequest)return;
                guideLoading=false;
                if(succeeded||inputs.isEmpty())programs=result;
                guideStatus=inputs.isEmpty()?"Program bilgisi için XMLTV bağlantısı ekle.":
                    !succeeded?"EPG yüklenemedi. Bağlantıyı kontrol et.":result.isEmpty()?"Bu kaynakta program bilgisi bulunamadı.":"";
                if(screen.equals("Yayın Rehberi")&&player==null)guidePage();
                else if(screen.equals("Tekrar İzle")&&player==null)replayPage();
                else if(updateLiveProgramme!=null)updateLiveProgramme.run();
            });
        });
    }
    private void addGuideInputs(Map<String,String> inputs,Library.Source profile,List<String> discovered){
        String agent=profile.options().userAgent();
        String manual=preferences.getString("epg."+historyKey(profile),profile.guide());
        if(Library.webUrl(manual))inputs.putIfAbsent(manual,agent);
        if(profile.options().loadEpg()){
            String generated=profile.defaultGuide();
            if(Library.webUrl(generated))inputs.putIfAbsent(generated,agent);
            for(String url:discovered)if(Library.webUrl(url))inputs.putIfAbsent(url,agent);
        }
    }
    private void replayPage(){
        startPage("Tekrar İzle",false);
        body.addView(text("Tekrar İzle",30,WHITE,true));
        List<Library.Item> channels=new ArrayList<>();
        for(Library.Item item:data.items()){
            if(item.kind()==0&&!item.archive().isEmpty()&&!item.adult())channels.add(item);
        }
        if(channels.isEmpty()){
            body.addView(text("Bu listede yayın arşivi bağlantısı bulunan kanal yok.",18,GRAY,false));
            body.addView(button("Geri",false,this::home));
            return;
        }
        if(!channels.contains(replayChannel))replayChannel=channels.get(0);
        int maxDay=replayChannel.archiveDays()>0?Math.min(30,replayChannel.archiveDays()):7;
        replayDay=Math.min(replayDay,maxDay);
        java.time.LocalDate date=java.time.LocalDate.now().minusDays(replayDay);
        java.time.ZoneId zone=java.time.ZoneId.systemDefault();
        long start=date.atStartOfDay(zone).toInstant().toEpochMilli();
        long end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        long now=System.currentTimeMillis();
        LinearLayout dates=row();
        View older=button("‹",false,()->{replayDay=Math.min(maxDay,replayDay+1);replayProgram=-1;replayPage();});
        dates.addView(older);
        TextView label=text(date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy",Locale.forLanguageTag("tr"))),18,WHITE,true);
        label.setGravity(Gravity.CENTER);
        dates.addView(label,new LinearLayout.LayoutParams(0,dp(42),1));
        dates.addView(button("›",false,()->{replayDay=Math.max(0,replayDay-1);replayProgram=-1;replayPage();}));
        body.addView(dates);
        gap(body,8);
        LinearLayout columns=row();
        LinearLayout channelList=column(),eventList=column();
        channelList.addView(text("Kanallar",17,AMBER,true));
        eventList.addView(text("Programlar",17,AMBER,true));
        ScrollView channelScroll=new ScrollView(this),eventScroll=new ScrollView(this);
        channelScroll.addView(channelList);eventScroll.addView(eventList);
        columns.addView(channelScroll,new LinearLayout.LayoutParams(0,MATCH,1));
        columns.addView(eventScroll,new LinearLayout.LayoutParams(0,MATCH,2));
        body.addView(columns,new LinearLayout.LayoutParams(MATCH,dp(285)));
        View selected=null;
        for(Library.Item channel:channels){
            boolean current=channel.equals(replayChannel);
            View entry=button(channel.title(),current,()->{
                replayChannel=channel;replayProgram=-1;replayPage();
            });
            channelList.addView(entry);
            if(current)selected=entry;
        }
        Library.Item channel=replayChannel;
        long cutoff=channel.archiveDays()>0?now-channel.archiveDays()*86400000L:Long.MIN_VALUE;
        int count=0;
        for(Library.Program event:programs.getOrDefault(channel.id(),Collections.emptyList())){
            if(event.start()<start||event.start()>=end||event.end()>now||event.start()<cutoff)continue;
            String url=Library.replayUrl(channel,event,now);
            if(url.isEmpty())continue;
            View entry=button(new java.text.SimpleDateFormat("HH:mm",Locale.ROOT).format(new Date(event.start()))+"  "+event.title(),false,()->{
                replayProgram=event.start();
                play(new Library.Item(event.title(),channel.group(),channel.image(),url,1,"archive:"+channel.id()+":"+event.start(),0,0));
            });
            eventList.addView(entry);
            if(event.start()==replayProgram)selected=entry;
            count++;
        }
        if(count==0)eventList.addView(text(guideStatus.isEmpty()?"Bu tarihte oynatılabilecek program bulunamadı.":guideStatus,17,GRAY,false));
        if(selected!=null)selected.requestFocus();
    }
    private void editGuideSource(){
        editGuideSource(this::guidePage);
    }
    private void editGuideSource(Runnable afterSave){
        if(source==null)return;
        Library.Source active=source;
        String key="epg."+historyKey();
        EditText address=new EditText(this);
        address.setSingleLine(true);address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("https://sağlayıcı/rehber.xml");
        address.setText(preferences.getString(key,active.guide()));
        FrameLayout field=new FrameLayout(this);
        field.setPadding(dp(20),0,dp(20),0);field.addView(address,new FrameLayout.LayoutParams(MATCH,WRAP));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("EPG Kaynağı")
            .setMessage("Bu yayın listesine ait XMLTV bağlantısını gir.")
            .setView(field).setNegativeButton("Vazgeç",null).setPositiveButton("Kaydet ve Güncelle",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
            String url=address.getText().toString().trim();
            android.net.Uri uri=android.net.Uri.parse(url);
            if(!url.isEmpty()&&(!("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme()))||uri.getHost()==null)){
                address.setError("HTTP veya HTTPS XMLTV bağlantısı gir.");return;
            }
            if(source!=active){dialog.dismiss();return;}
            preferences.edit().putString(key,url).apply();
            guideRequest++;guideLoading=false;programs=Collections.emptyMap();
            refreshGuide();dialog.dismiss();afterSave.run();
        }));
        dialog.show();
    }
    private boolean matchChannel(Library.Item channel,String category){
        String value=(channel.group()+" "+channel.title()).toLowerCase(Locale.ROOT);
        String[] keywords=switch(category){
            case "Spor" -> new String[]{"spor","sport","bein","s sport","eurosport","espn","tivibu"};
            case "Haber" -> new String[]{"haber","news","ntv","cnn","bloomberg","trt world","halk tv","tele1","sözcü","sozcu","tv100"};
            case "Belgesel" -> new String[]{"belgesel","document","discovery","geographic","animal planet","history"};
            default -> new String[]{"çocuk","cocuk","kids","cartoon","minika","disney","nickelodeon"};
        };
        for(String key:keywords)if(value.contains(key))return true;
        return false;
    }
    private View channelRow(Library.Item channel){
        LinearLayout entry=row();entry.setPadding(dp(7),dp(4),dp(5),dp(4));
        entry.setMinimumHeight(dp(36));
        FrameLayout logoBox=new FrameLayout(this);
        TextView initials=text(SalonPlayback.initials(channel.title()),10,WHITE,true);
        initials.setGravity(Gravity.CENTER);initials.setBackground(shape(PANEL,0));
        logoBox.addView(initials,new FrameLayout.LayoutParams(MATCH,MATCH));
        ImageView logo=new ImageView(this);logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoBox.addView(logo,new FrameLayout.LayoutParams(MATCH,MATCH));
        poster(logo,channel.image());logo.setBackgroundColor(Color.TRANSPARENT);
        entry.addView(logoBox,new LinearLayout.LayoutParams(dp(34),dp(25)));
        TextView name=text(title(channel.title()),14,WHITE,true);
        name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(6),0,0,0);entry.addView(name,new LinearLayout.LayoutParams(0,WRAP,1));
        return entry;
    }
    private void startLivePreview(FrameLayout frame,TextView message,Library.Item channel){
        if(isFinishing()||isDestroyed()||!foreground||!frame.isAttachedToWindow()||player!=null
            ||(!screen.equals("Canlı TV")&&!screen.equals("Yayın Rehberi")))return;
        try{
            int decoder=SalonOptions.decoder(preferences);
            ExoPlayer preview=new ExoPlayer.Builder(this,SalonOptions.renderers(this,decoder))
                .setLoadControl(SalonOptions.loadControl(SalonOptions.buffer(preferences)))
                .setMediaSourceFactory(PlaylistOptions.mediaFactory(this,source))
                .setTrackSelector(SalonOptions.trackSelector(this,decoder,true)).build();
            livePreviewPlayer=preview;
            livePreviewView=(PlayerView)getLayoutInflater().inflate(R.layout.live_preview_player,frame,false);
            livePreviewView.setPlayer(preview);
            frame.addView(livePreviewView,0,new FrameLayout.LayoutParams(MATCH,MATCH));
            Runnable failed=()->{
                if(preview!=livePreviewPlayer)return;
                stopLivePreview();
                message.setText("Önizleme açılamadı");
                message.setVisibility(View.VISIBLE);
            };
            preview.addListener(new Player.Listener(){
                @Override public void onRenderedFirstFrame(){
                    if(preview!=livePreviewPlayer)return;
                    timer.removeCallbacks(failed);
                    message.setVisibility(View.GONE);
                }
                @Override public void onPlayerError(PlaybackException error){timer.post(failed);}
                @Override public void onPlaybackStateChanged(int state){
                    if(state==Player.STATE_ENDED)timer.post(failed);
                }
            });
            livePreviewTimeout=failed;
            timer.postDelayed(failed,12000+SalonOptions.vlcCache(SalonOptions.buffer(preferences),true));
            preview.setMediaItem(MediaItem.fromUri(channel.url()));
            preview.setVolume(1f);
            preview.prepare();preview.play();
        }catch(RuntimeException|LinkageError error){
            stopLivePreview();message.setText("Önizleme kullanılamıyor");message.setVisibility(View.VISIBLE);
        }
    }
    private void stopLivePreview(){
        if(pendingLivePreview!=null){timer.removeCallbacks(pendingLivePreview);pendingLivePreview=null;}
        if(livePreviewTimeout!=null){timer.removeCallbacks(livePreviewTimeout);livePreviewTimeout=null;}
        var preview=livePreviewPlayer;livePreviewPlayer=null;
        var view=livePreviewView;livePreviewView=null;
        if(view!=null){
            view.setPlayer(null);
            if(view.getParent() instanceof android.view.ViewGroup parent)parent.removeView(view);
        }
        if(preview!=null)preview.release();
    }
    private String reminderKey(){return "programmeReminders."+historyKey();}
    private List<ProgrammeReminder> programmeReminders(){
        List<ProgrammeReminder> list=new ArrayList<>();
        if(source==null)return list;
        try{
            org.json.JSONArray data=new org.json.JSONArray(preferences.getString(reminderKey(),"[]"));
            for(int i=0;i<data.length();i++){
                org.json.JSONObject item=data.getJSONObject(i);
                list.add(new ProgrammeReminder(item.getString("channelId"),item.getString("channelName"),
                    item.getString("title"),item.getLong("startsAt")));
            }
        }catch(org.json.JSONException e){android.util.Log.w("SalonReminder","Invalid saved programme reminder");}
        return list;
    }
    private void saveProgrammeReminders(List<ProgrammeReminder> list){
        if(source==null)return;
        org.json.JSONArray data=new org.json.JSONArray();
        try{
            for(ProgrammeReminder r:list)data.put(new org.json.JSONObject().put("channelId",r.channelId())
                .put("channelName",r.channelName()).put("title",r.title()).put("startsAt",r.startsAt()));
            preferences.edit().putString(reminderKey(),data.toString()).apply();
        }catch(org.json.JSONException e){android.util.Log.w("SalonReminder","Could not save programme reminders");}
    }
    private void selectGuideProgramme(Library.Item channel,Library.Program programme){
        long now=System.currentTimeMillis();
        if(programme.start()<=now){
            if(now<programme.end())open(channel);
            return;
        }
        ProgrammeReminder reminder=new ProgrammeReminder(channel.id(),channel.title(),programme.title(),programme.start());
        boolean saved=programmeReminders().contains(reminder);
        new AlertDialog.Builder(this).setTitle(programme.title())
            .setMessage(channel.title()+" · "+clockFormat.format(new Date(programme.start()))
                +"\n\nBaşlamadan 5 dakika önce, başka kanal izlesen de hatırlat.")
            .setNegativeButton("Geri",null)
            .setPositiveButton(saved?"Hatırlatmayı Kaldır":"Hatırlat",(dialog,which)->{
                List<ProgrammeReminder> list=programmeReminders();
                if(saved)list.remove(reminder);
                else if(!list.contains(reminder))list.add(reminder);
                saveProgrammeReminders(list);
                Toast.makeText(this,saved?"Hatırlatma kaldırıldı.":"Program hatırlatıcısı kuruldu.",Toast.LENGTH_SHORT).show();
                timer.removeCallbacks(reminderCheck);timer.post(reminderCheck);
            }).show();
    }
    private void checkProgrammeReminders(){
        timer.removeCallbacks(reminderCheck);
        if(!foreground||source==null||isFinishing()||isDestroyed()||reminderAlert!=null)return;
        long now=System.currentTimeMillis();
        List<ProgrammeReminder> list=programmeReminders();
        boolean expired=list.removeIf(item->item.startsAt()<=now);
        list.sort(Comparator.comparingLong(ProgrammeReminder::startsAt));
        if(list.isEmpty()){if(expired)saveProgrammeReminders(list);return;}
        ProgrammeReminder next=list.get(0);
        long due=next.startsAt()-REMINDER_LEAD;
        if(now<due){
            if(expired)saveProgrammeReminders(list);
            timer.postDelayed(reminderCheck,Math.min(60000L,due-now));return;
        }
        list.remove(0);saveProgrammeReminders(list);
        showProgrammeReminder(next,now);
    }
    private void showProgrammeReminder(ProgrammeReminder reminder,long now){
        Library.Item channel=items(0).stream()
            .filter(item->item.title().equals(reminder.channelName())&&item.id().equals(reminder.channelId()))
            .findFirst().orElse(null);
        long minutes=Math.max(1,(reminder.startsAt()-now+59999)/60000);
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(reminder.title())
            .setMessage("Yaklaşık "+minutes+" dakika sonra · "+clockFormat.format(new Date(reminder.startsAt()))
                +"\n"+reminder.channelName()).setNegativeButton("Kapat",null);
        if(channel!=null)builder.setPositiveButton("Kanala Geç",(dialog,which)->open(channel));
        AlertDialog alert=builder.create();reminderAlert=alert;
        alert.setOnDismissListener(dialog->{
            if(reminderAlert==alert)reminderAlert=null;
            timer.post(reminderCheck);
        });
        alert.show();
        Window window=alert.getWindow();
        if(window!=null){
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setGravity(Gravity.BOTTOM|Gravity.START);
            window.setLayout(Math.min(dp(430),getResources().getDisplayMetrics().widthPixels-dp(32)),WRAP);
            WindowManager.LayoutParams placement=window.getAttributes();
            placement.x=dp(22);placement.y=dp(22);window.setAttributes(placement);
        }
    }
    private void guidePage(){
        String priorFocus=guideFocus;
        startPage("Yayın Rehberi",true);duringBack=guideFromHome?this::home:this::live;
        long now=System.currentTimeMillis(), half=1800000L;
        if(guideStart==0)guideStart=now/half*half;
        final long start=guideStart, end=start+half*5;
        List<Library.Item> channels=channelGenres.getOrDefault(liveFilter,items(0));
        List<Library.Item> displayed=new ArrayList<>();
        for(Library.Item channel:channels){
            for(Library.Program event:programs.getOrDefault(channel.id(),Collections.emptyList())){
                if(event.end()>start&&event.start()<end){displayed.add(channel);break;}
            }
            if(displayed.size()>=30)break;
        }
        if(displayed.isEmpty())displayed.addAll(channels.subList(0,Math.min(channels.size(),30)));
        LinearLayout hero=row();hero.setBackground(shape(0xff1a1819,0));hero.setPadding(dp(14),dp(9),dp(14),dp(9));
        ImageView art=new ImageView(this);art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        hero.addView(art,new LinearLayout.LayoutParams(dp(86),dp(69)));
        LinearLayout featured=column();featured.setPadding(dp(16),0,dp(12),0);
        featured.addView(text("YAYIN REHBERİ",12,AMBER,true));
        TextView main=text(guideLoading?"Yayın akışı yükleniyor…":"Canlı TV",25,WHITE,true);
        main.setSingleLine(true);main.setEllipsize(android.text.TextUtils.TruncateAt.END);
        featured.addView(main);
        TextView details=text("",14,GRAY,false);details.setSingleLine(true);featured.addView(details);
        hero.addView(featured,new LinearLayout.LayoutParams(0,WRAP,1));
        FrameLayout previewVideo=new FrameLayout(this);previewVideo.setBackground(shape(0xff0c0b0f,0));previewVideo.setClipToOutline(true);
        TextView previewStatus=text("Önizleme açılıyor…",12,GRAY,true);previewStatus.setGravity(Gravity.CENTER);
        previewVideo.addView(previewStatus,new FrameLayout.LayoutParams(MATCH,MATCH));
        int previewHeight=Math.min(122,Math.max(80,Math.round(getResources().getDisplayMetrics().widthPixels/getResources().getDisplayMetrics().density)/7));
        LinearLayout.LayoutParams previewSlot=new LinearLayout.LayoutParams(dp(previewHeight*16/9),dp(previewHeight));
        previewSlot.rightMargin=dp(10);hero.addView(previewVideo,previewSlot);
        Library.Item[] previewed={null};
        LinearLayout tools=column();
        tools.addView(guideAction("Şimdiye Dön",()->{guideStart=0;guidePage();}));gap(tools,4);
        tools.addView(guideAction("Rehberi Güncelle",()->{refreshGuide();guidePage();}));
        gap(tools,4);tools.addView(guideAction("EPG Kaynağı",this::editGuideSource));
        hero.addView(tools,new LinearLayout.LayoutParams(dp(155),WRAP));
        body.addView(hero);gap(body,10);
        if(!guideStatus.isEmpty()){body.addView(text(guideStatus,13,GRAY,false));gap(body,6);}
        BiConsumer<Library.Item,Library.Program> preview=(channel,event)->{
            if(!channel.equals(previewed[0])){
                previewed[0]=channel;stopLivePreview();
                previewStatus.setText("Önizleme açılıyor…");previewStatus.setVisibility(View.VISIBLE);
                pendingLivePreview=()->{pendingLivePreview=null;startLivePreview(previewVideo,previewStatus,channel);};
                timer.postDelayed(pendingLivePreview,400);
            }
            if(lastGuideChannel!=channel || art.getTag()==null){art.setImageDrawable(null);poster(art,channel.image());}
            lastGuideChannel=channel;
            main.setText(event==null?channel.title():event.title());
            if(event==null){details.setText(channel.group());return;}
            String summary=channel.title()+"   ·   "+clockFormat.format(new Date(event.start()))+"–"+clockFormat.format(new Date(event.end()));
            for(Library.Program next:programs.getOrDefault(channel.id(),Collections.emptyList())){
                if(next.start()>=event.end()){summary+="   ·   Sırada: "+next.title();break;}
            }
            details.setText(summary);
        };
        LinearLayout filters=row();
        for(String name:channelGenres.keySet()){
            LinearLayout.LayoutParams chip=new LinearLayout.LayoutParams(WRAP,dp(35));chip.rightMargin=dp(6);
            filters.addView(guideAction(name,()->{liveFilter=name;guidePage();}),chip);
        }
        filters.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        TextClock date=new TextClock(this);
        date.setFormat24Hour("d MMMM · HH:mm");date.setFormat12Hour("d MMMM · HH:mm");
        date.setTextColor(WHITE);date.setTextSize(15);date.setTypeface(null,Typeface.BOLD);
        filters.addView(date,new LinearLayout.LayoutParams(WRAP,WRAP));
        body.addView(filters);gap(body,9);
        int rail=dp(146), scale=Math.max(dp(70),(getResources().getDisplayMetrics().widthPixels-dp(54)-rail)/5), width=scale*5;
        LinearLayout times=row();times.setBackgroundColor(0xff171618);
        TextView channelLabel=text("Kanal",14,GRAY,true);channelLabel.setPadding(dp(10),0,0,0);channelLabel.setGravity(Gravity.CENTER_VERTICAL);
        times.addView(channelLabel,new LinearLayout.LayoutParams(rail,dp(31)));
        FrameLayout ticks=new FrameLayout(this);
        for(int i=0;i<5;i++){
            TextView label=text(clockFormat.format(new Date(start+i*half)),14,GRAY,true);label.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams cell=new FrameLayout.LayoutParams(scale,MATCH);cell.leftMargin=i*scale;
            ticks.addView(label,cell);
        }
        times.addView(ticks,new LinearLayout.LayoutParams(width,dp(31)));body.addView(times);
        Library.Item first=displayed.isEmpty()?null:displayed.get(0);
        for(Library.Item channel:displayed)if(channel==lastGuideChannel){first=channel;break;}
        if(first!=null){
            Library.Program nowProgram=null;
            for(Library.Program event:programs.getOrDefault(first.id(),Collections.emptyList()))
                if(event.start()<=now&&now<event.end()){nowProgram=event;break;}
            preview.accept(first,nowProgram);
        }
        for(Library.Item channel:displayed){
            LinearLayout lane=row();
            TextView station=guideCell(channel.title(),0xff212023,()->open(channel));
            station.setTag("guide:channel:"+channel.url());
            station.setOnFocusChangeListener((view,focused)->{
                if(!focused)return;guideFocus=(String)view.getTag();
                Library.Program current=null;
                for(Library.Program show:programs.getOrDefault(channel.id(),Collections.emptyList())){
                    if(show.start()<=now&&now<show.end()){current=show;break;}
                }
                preview.accept(channel,current);
            });
            FrameLayout stationCell=new FrameLayout(this);
            station.setPadding(dp(43),0,dp(5),0);
            stationCell.addView(station,new FrameLayout.LayoutParams(MATCH,MATCH));
            TextView initials=text(SalonPlayback.initials(channel.title()),10,WHITE,true);
            initials.setGravity(Gravity.CENTER);initials.setBackground(shape(PANEL,0));
            ImageView logo=new ImageView(this);logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            poster(logo,channel.image());logo.setBackgroundColor(Color.TRANSPARENT);
            FrameLayout.LayoutParams logoSlot=new FrameLayout.LayoutParams(dp(29),dp(28),Gravity.CENTER_VERTICAL|Gravity.START);
            logoSlot.leftMargin=dp(8);
            stationCell.addView(initials,logoSlot);
            stationCell.addView(logo,new FrameLayout.LayoutParams(logoSlot));
            lane.addView(stationCell,new LinearLayout.LayoutParams(rail,dp(46)));
            FrameLayout blocks=new FrameLayout(this);blocks.setBackgroundColor(0xff19181a);
            lane.addView(blocks,new LinearLayout.LayoutParams(width,dp(46)));
            boolean has=false;int sequence=0;
            int[] palette={0xff4a3423,0xff263c50,0xff3b2e52,0xff27483f,0xff513041};
            for(Library.Program event:programs.getOrDefault(channel.id(),Collections.emptyList())){
                if(event.end()<=start||event.start()>=end)continue;
                int left=(int)((Math.max(start,event.start())-start)*scale/half);
                int right=(int)((Math.min(end,event.end())-start)*scale/half);
                if(right-left<=dp(3))continue;
                has=true;
                int fill=palette[(Math.floorMod(channel.title().hashCode(),palette.length)+sequence++)%palette.length];
                TextView chip=guideCell(event.title()+"\n"+clockFormat.format(new Date(event.start()))+"–"+clockFormat.format(new Date(event.end())),
                    fill,()->selectGuideProgramme(channel,event));
                chip.setTag("guide:programme:"+channel.url()+"#"+event.start());
                chip.setOnFocusChangeListener((view,focused)->{if(focused){guideFocus=(String)view.getTag();preview.accept(channel,event);}});
                FrameLayout.LayoutParams box=new FrameLayout.LayoutParams(right-left-dp(2),MATCH);box.leftMargin=left;
                blocks.addView(chip,box);
            }
            if(!has)blocks.addView(guideCell("Yayın bilgisi yok   ·   Canlı İzle",0xff222123,()->open(channel)),new FrameLayout.LayoutParams(MATCH,MATCH));

            body.addView(lane);gap(body,2);
        }
        if(channels.size()>displayed.size()){
            body.addView(button("Kanal Listesini Aç",false,()->{listPage("Kanal Listesi",channels);duringBack=this::live;}));
        }
        if(channels.isEmpty())body.addView(text("Bu kaynakta canlı kanal yok.",16,GRAY,false));
        View remembered=priorFocus==null?null:body.findViewWithTag(priorFocus);
        if(remembered!=null)remembered.requestFocus();
    }
    private View guideAction(String name,Runnable action){
        View control=button(name,false,action);
        control.setTag("guide:action:"+name);
        control.setOnFocusChangeListener((view,focused)->{if(focused)guideFocus=(String)view.getTag();});
        return control;
    }

    private TextView guideCell(String label,int color,Runnable action){
        TextView v=text(label,13,WHITE,true);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(dp(10),0,dp(6),0);
        v.setMaxLines(2);v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        selectable(v,color);v.setOnClickListener(view->action.run());return v;
    }
    private void open(Library.Item item){
        if(item.adult())pinGate(()->openUnlocked(item));else openUnlocked(item);
    }
    private void openUnlocked(Library.Item item){
        if(!item.url().isEmpty()){play(item);return;}
        Library.Source current=source;
        if(current==null)return;
        startPage("Diziler",false);filmHeader(compactFilms(),2);duringBack=()->browseMedia(2,true);
        body.addView(text("Bölümler yükleniyor…",20,WHITE,true));
        network.execute(()->{
            try{
                Map<Integer,List<Library.Item>> seasons=Library.episodes(current,item);
                runOnUiThread(()->{if(!isDestroyed()&&screen.equals("Diziler")&&source==current)episodePage(item,seasons,seasons.keySet().stream().findFirst().orElse(1));});
            }catch(Exception failure){
                runOnUiThread(()->Toast.makeText(this,"Bölümler alınamadı.",Toast.LENGTH_LONG).show());
            }
        });
    }
    private void episodePage(Library.Item item,Map<Integer,List<Library.Item>> seasons,int selected){
        startPage("Diziler",false);filmHeader(compactFilms(),2);duringBack=()->browseMedia(2,true);
        List<Library.Item> episodes=seasons.getOrDefault(selected,Collections.emptyList());
        browsePlaybackQueue=seasons.values().stream().flatMap(List::stream).collect(java.util.stream.Collectors.toList());
        returnToEpisodes=()->episodePage(item,seasons,selected);
        if(!episodes.isEmpty())hero(item,"Bölümü Aç",()->open(episodes.get(0)));
        else body.addView(text(title(item.title()),32,WHITE,true));
        addFavouriteAction(2,item);
        gap(body,12);LinearLayout bar=row();bar.addView(text("Sezonlar  ",20,WHITE,true));
        for(Integer season:seasons.keySet())bar.addView(button(season+". Sezon",season==selected,()->episodePage(item,seasons,season)));
        HorizontalScrollView horizontal=new HorizontalScrollView(this);horizontal.addView(bar);body.addView(horizontal);
        shelf(selected+". Sezon Bölümleri",episodes,true);
    }
    private List<Library.Item> browsePlaybackQueue=Collections.emptyList();
    private Runnable returnToEpisodes;
    private void play(Library.Item item){
        closeMultiScreen();
        stopLivePreview();cancelMediaPreview();updateLiveProgramme=null;
        if(item.kind()==0)rememberLive(item);
        release();
        if(SalonOptions.option(preferences,item.kind()==0?"liveEngine":"vodEngine",item.kind()==0?0:1,3)==2){
            if(SalonPlayback.launchExternal(this,item.url()))return;
            Toast.makeText(this,tr("Uyumlu harici oynatıcı bulunamadı. Uygulama içi oynatıcı kullanılacak."),Toast.LENGTH_LONG).show();
        }
        String back=screen;
        int mode=item.kind()==0?0:back.equals("Diziler")||item.kind()==2?2:1;
        List<Library.Item> queue=browsePlaybackQueue.contains(item)?browsePlaybackQueue:mode==1?items(1):Collections.emptyList();
        Runnable episodes=mode==2?returnToEpisodes:null;
        if(item.kind()!=0&&!back.equals("Tekrar İzle")){recent.remove(item);recent.add(0,item);if(recent.size()>8)recent.remove(8);}
        playing=item;
        long resume=item.kind()!=0&&source!=null?preferences.getLong(positionKey(item),0L):0;
        duringBack=()->{release();if(back.equals("Canlı TV"))live();else if(back.equals("Yayın Rehberi"))guidePage();else if(episodes!=null)episodes.run();else if(back.equals("Diziler"))catalog(2);else if(back.equals("Film Detayı"))showFilmDetail(item);else if(back.equals("Filmler"))catalog(1);else if(back.equals("Ekran Kayıtları"))screenRecordings();else if(back.equals("Tekrar İzle"))replayPage();else home();};
        List<Library.Program> schedule=programs.getOrDefault(item.id(),Collections.emptyList());
        player=new SalonPlayback(this,item,source,resume,schedule,mode,phoneMode(),brand(),compact->mediaTabs(mode,compact,true),
            this::togglePlaybackOrientation,
            this::onBackPressed,mode==0?items(0):List.of(),this::open,step->{
                if(mode==0){changeChannel(step);return;}
                int index=queue.indexOf(item);
                int adjacent=index+step;
                if(index>=0&&adjacent>=0&&adjacent<queue.size())open(queue.get(adjacent));
            },()->{release();guideFromHome=false;guidePage();},this::playerChannels,
            episodes==null?null:this::onBackPressed,this::poster,(view,path)->poster(view,path,3840),
            this::channelTitle,this::screenRecordingAction);
        setContentView(player.view());
        if(phoneMode())applyPlaybackOrientation();
        player.start();
    }
    private void applyPlaybackOrientation(){
        int orientation=preferences.getInt("phonePlaybackOrientation",1);
        setRequestedOrientation(switch(orientation){
            case 1 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            case 2 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            default -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        });
    }
    private void togglePlaybackOrientation(){
        if(!phoneMode())return;
        boolean landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        preferences.edit().putInt("phonePlaybackOrientation",landscape?2:1).apply();
        applyPlaybackOrientation();
    }
    private void closeMultiScreen(){
        if(multiScreen!=null){multiScreen.close();multiScreen=null;}
    }
    private void chooseMultiLayout(){chooseMultiLayout(screen);}
    private void chooseMultiLayout(String origin){
        if(items(0).isEmpty()){
            dashboardUnavailable("Çoklu Ekran","Bu kaynakta canlı kanal yok.");return;
        }
        SalonMultiScreen.Layout[] layouts=SalonMultiScreen.Layout.values();
        LinearLayout choices=column();
        choices.setPadding(dp(16),dp(5),dp(16),dp(10));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Çoklu Ekran Yerleşimi")
            .setView(choices).setNegativeButton("Vazgeç",null).create();
        for(int i=0;i<layouts.length;i+=3){
            LinearLayout line=row();
            choices.addView(line,new LinearLayout.LayoutParams(MATCH,dp(80)));
            for(int j=i;j<Math.min(i+3,layouts.length);j++){
                SalonMultiScreen.Layout layout=layouts[j];
                LinearLayout card=column();card.setGravity(Gravity.CENTER);card.setPadding(dp(6),0,dp(6),0);
                selectable(card,0xff262133);
                View diagram=new View(this){
                    final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
                    @Override protected void onDraw(Canvas canvas){
                        ink.setColor(AMBER);ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(dp(1));
                        for(RectF slot:layout.slots)canvas.drawRect(slot.left*getWidth()+dp(2),slot.top*getHeight()+dp(2),
                            slot.right*getWidth()-dp(2),slot.bottom*getHeight()-dp(2),ink);
                    }
                };
                card.addView(diagram,new LinearLayout.LayoutParams(dp(66),dp(35)));
                TextView name=text(layout.label,13,WHITE,true);name.setGravity(Gravity.CENTER);card.addView(name);
                card.setContentDescription(layout.label+" · "+layout.slots.length+" yayın");
                card.setOnClickListener(v->{dialog.dismiss();openMultiScreen(layout,origin);});
                LinearLayout.LayoutParams place=new LinearLayout.LayoutParams(0,MATCH,1);
                place.setMargins(dp(3),dp(3),dp(3),dp(3));line.addView(card,place);
            }
        }
        dialog.show();((LinearLayout)choices.getChildAt(0)).getChildAt(0).requestFocus();
    }
    private void openMultiScreen(SalonMultiScreen.Layout layout,String origin){
        startPage("Çoklu Ekran",false);
        duringBack=()->{if(origin.equals("Canlı TV"))live();else home();};
        LinearLayout controls=row();
        controls.addView(text("Çoklu Ekran",24,WHITE,true),new LinearLayout.LayoutParams(0,WRAP,1));
        controls.addView(button("Yerleşimi Değiştir",false,()->chooseMultiLayout(origin)));
        body.addView(controls);
        body.addView(text("OK: kanal seç veya değiştir · Ses: seçili kutu",13,GRAY,false));
        gap(body,8);
        multiScreen=new SalonMultiScreen(this,layout,pick->chooseChannel("Kanal Seç",null,pick),
            source==null?PlaylistOptions.DEFAULT_AGENT:source.options().userAgent());
        int height=Math.max(180,Math.round(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density)-129);
        body.addView(multiScreen.view(),new LinearLayout.LayoutParams(MATCH,dp(height)));
        multiScreen.focusFirst();
    }
    private void playerChannels(){chooseChannel("Kanal Listesi",playing,this::open);}
    private void chooseChannel(String heading,Library.Item selected,Consumer<Library.Item> action){
        List<Library.Item> channels=channelGenres.getOrDefault("Tüm Kanallar",items(0));
        if(channels.isEmpty()){dashboardUnavailable(heading,"Kanal bulunamadı.");return;}
        LinearLayout content=column();
        EditText query=new EditText(this);query.setSingleLine(true);query.setHint("Kanal ara");
        query.setTextColor(WHITE);query.setHintTextColor(GRAY);
        content.addView(query,new LinearLayout.LayoutParams(MATCH,WRAP));
        ListView list=new ListView(this);content.addView(list,new LinearLayout.LayoutParams(MATCH,dp(255)));
        List<Library.Item> visible=new ArrayList<>(channels);
        BaseAdapter adapter=new BaseAdapter(){
            @Override public int getCount(){return visible.size();}
            @Override public Object getItem(int position){return visible.get(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View previous,android.view.ViewGroup parent){return channelRow(visible.get(position));}
        };
        list.setAdapter(adapter);
        query.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence value,int start,int before,int count){
                String filter=value.toString().trim().toLowerCase(Locale.forLanguageTag("tr"));
                visible.clear();
                for(Library.Item channel:channels)if(channel.title().toLowerCase(Locale.forLanguageTag("tr")).contains(filter))visible.add(channel);
                adapter.notifyDataSetChanged();
            }
            @Override public void afterTextChanged(android.text.Editable value){}
        });
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(heading).setView(content)
            .setNegativeButton("Kapat",null).create();
        list.setOnItemClickListener((parent,view,position,id)->{Library.Item choice=visible.get(position);dialog.dismiss();action.accept(choice);});
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        list.requestFocus();list.setSelection(Math.max(0,channels.indexOf(selected)));
    }
    private void release(){if(player!=null){rememberPlayback();player.close();player=null;playing=null;if(phoneMode())applyDeviceOrientation();}}
    private static final String[] SETTING_NAMES={"Hesap ve Kaynaklar","Canlı TV ve Rehber","Video Ayarları","Görünüm","Ebeveyn Denetimi","Sistem","Yedekle ve Geri Yükle","Uygulama Güncellemesi"};
    private static final int[] SETTING_ART={R.drawable.settings_art_0,R.drawable.settings_art_1,
        R.drawable.settings_art_2,R.drawable.settings_art_3,R.drawable.settings_art_4,
        R.drawable.settings_art_5,R.drawable.settings_art_6,R.drawable.settings_art_7};
    private static final String[] SETTING_DESCRIPTIONS={"Xtream, M3U ve hesaplar",
        "XMLTV, yayın akışı ve hatırlatıcılar","Oynatıcı, görüntü ve altyazı",
        "Tema ve yazı boyutu","PIN ve yaş sınırı","Kayıtlar ve uygulama bilgisi",
        "Verileri dışa ve içe aktar","Sürümü denetle ve güncelle"};
    private SalonUpdate appUpdate;
    private SalonWeatherLocation weatherLocation;
    private static final String[] THEMES={"Salon Kehribar","Gece Mavisi","Yakut Kırmızısı","Neon Mor","Zümrüt Yeşili","Okyanus Turkuazı",
        "Kehribar / Turkuaz","Sarı / Lacivert","Turuncu / Mor","Kırmızı / Altın","Mercan / Camgöbeği","Pembe / Mavi",
        "Fuşya / Turkuaz","Mor / Limon","Lavanta / Mint","İndigo / Pembe","Mavi / Turuncu","Camgöbeği / Mor",
        "Turkuaz / Altın","Zümrüt / Mor","Yeşil / Mavi"};
    private static final int[][] THEME_COLORS={
        {BLACK,0xff29243d,0xffffc33d},{0xff0c214c,0xff1b4091,0xff59c5ff},
        {0xff330d19,0xff742039,0xffff5979},{0xff291049,0xff53258b,0xffd298ff},
        {0xff09291e,0xff14583f,0xff48ff9b},{0xff082c3b,0xff155368,0xff43efff},
        {0xff101925,0xff163654,0xffffbb28,0xff2ff8e0},{0xff101531,0xff192b59,0xffffe43c,0xff243caa},
        {0xff22152d,0xff3a234d,0xffffa332,0xffcc87ff},{0xff271719,0xff532125,0xffff6470,0xffffce59},
        {0xff17232e,0xff24434c,0xffff877b,0xff52e6ff},{0xff1b183b,0xff302c58,0xffff91da,0xff71bfff},
        {0xff221931,0xff403052,0xffff65d8,0xff4df8db},{0xff211938,0xff392754,0xffbb8bff,0xffd6ff63},
        {0xff192639,0xff2b4056,0xffd3acff,0xff8affd2},{0xff151c40,0xff252f64,0xffa2a7ff,0xffff91d3},
        {0xff101e35,0xff173760,0xff73b8ff,0xffffa659},{0xff191c39,0xff2a3058,0xff50f4ff,0xffd099ff},
        {0xff102920,0xff20443b,0xff51ffd1,0xffffd55c},{0xff1b242e,0xff304456,0xff59f3ae,0xffd294ff},
        {0xff132b32,0xff204552,0xffafff66,0xff76c1ff}
    };
    private int themeColor(int role){
        int theme=themeIndex();
        if(role==3&&THEME_COLORS[theme].length<4)return theme==0?FILM_CYAN:THEME_COLORS[theme][2];
        return THEME_COLORS[theme][role];
    }
    private int themeIndex(){return preferences==null?0:SalonOptions.option(preferences,"themeIndex",preferences.getBoolean("blueTheme",false)?1:0,THEMES.length);}
    private int catalogColor(int role,int original){return themeIndex()==0?original:themeColor(role);}
    int playbackAccent(int role,int original){return catalogColor(role,original);}
    private int secondaryInk(){
        int accent=catalogColor(3,FILM_CYAN);
        return Color.luminance(accent)<0.22f?mixColor(accent,WHITE,0.55f):accent;
    }
    private int[] tileColors(int dominant,int light,int dark){
        if(themeIndex()==0)return new int[]{light,dark};
        return new int[]{mixColor(themeColor(0),themeColor(dominant),0.53f),
            mixColor(themeColor(0),themeColor(dominant==2?3:2),0.34f)};
    }
    private int mixColor(int first,int second,float ratio){
        return Color.rgb(Math.round(Color.red(first)+(Color.red(second)-Color.red(first))*ratio),
            Math.round(Color.green(first)+(Color.green(second)-Color.green(first))*ratio),
            Math.round(Color.blue(first)+(Color.blue(second)-Color.blue(first))*ratio));
    }
    private CharSequence[] themeOptions(){
        CharSequence[] choices=new CharSequence[THEMES.length];
        for(int index=0;index<THEMES.length;index++){
            int[] palette=THEME_COLORS[index];
            boolean paired=palette.length>3;
            var label=new android.text.SpannableString((paired?"■  ■  ":"■  ")+THEMES[index]);
            label.setSpan(new android.text.style.ForegroundColorSpan(palette[2]),0,1,0);
            if(paired)label.setSpan(new android.text.style.ForegroundColorSpan(palette[3]),3,4,0);
            choices[index]=label;
        }
        return choices;
    }
    private void settings(){settings(0);}
    private void settings(int focus){
        startPage("Ayarlar",false);
        if(themeColor(0)==BLACK)page.setBackgroundColor(0xff10121a);
        body.addView(text("Ayarlar",30,WHITE,true));
        gap(body,12);
        boolean wide=getResources().getConfiguration().screenWidthDp>=600;
        LinearLayout cards=null;
        for(int i=0;i<SETTING_NAMES.length;i++){
            if(!wide||i==0||i==3||i==6){cards=row();body.addView(cards);gap(body,8);}
            int index=i;
            FrameLayout card=new FrameLayout(this);
            card.setContentDescription(tr(SETTING_NAMES[i]));
            card.setBackground(shape(0xff10202c,0xff4c8494));
            ImageView illustration=new ImageView(this);
            illustration.setImageResource(SETTING_ART[i]);
            illustration.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams artSlot=new FrameLayout.LayoutParams(dp(wide?106:88),MATCH,Gravity.LEFT|Gravity.CENTER_VERTICAL);
            artSlot.leftMargin=dp(6);
            card.addView(illustration,artSlot);
            LinearLayout caption=column();
            caption.setGravity(Gravity.CENTER_VERTICAL);
            TextView heading=text(tr(SETTING_NAMES[i]),wide?17:15,WHITE,true);
            heading.setMaxLines(2);
            caption.addView(heading);
            TextView detail=text(tr(SETTING_DESCRIPTIONS[i]),wide?11:10,0xffc8dce8,false);
            detail.setMaxLines(2);
            caption.addView(detail);
            FrameLayout.LayoutParams captionSlot=new FrameLayout.LayoutParams(MATCH,MATCH);
            captionSlot.leftMargin=dp(wide?120:100);
            captionSlot.rightMargin=dp(8);
            card.addView(caption,captionSlot);
            card.setFocusable(true);
            card.setForeground(plaqueFocus());
            LinearLayout.LayoutParams tile=new LinearLayout.LayoutParams(0,dp(wide?Math.max(84,(getResources().getConfiguration().screenHeightDp-145)/3):138),1);
            if(cards.getChildCount()>0)tile.leftMargin=dp(8);
            cards.addView(card,tile);
            card.setOnClickListener(v->settingsDetail(index));
            if(i==focus)card.requestFocus();
        }
    }
    private View settingAction(String title,Runnable action){
        View entry=button(title,false,action);
        selectable(entry,themeColor(1));
        if(phoneMode())entry.setFocusableInTouchMode(false);
        body.addView(entry,new LinearLayout.LayoutParams(MATCH,WRAP));
        gap(body,6);
        return entry;
    }
    private static final int UPDATE_SETTINGS=7, CLOCK_SETTINGS=8;
    private static final String BUFFER_INFO="Küçük arabellek yayını daha hızlı açar. Büyük arabellek bağlantı dalgalanmalarında daha fazla veri hazır tutar ve açılışı geciktirebilir.";
    private static final String WINDOW_INFO="Küçük ekranda görüntünün pencereye nasıl yerleşeceğini belirler.";
    private static final String DECODER_INFO="Donanım modları cihazın kod çözücülerini kullanır. Yazılım modları işlemciyi kullanır. Tünelleme, cihaz ve yayının desteğine bağlıdır.";
    private static final String SLEEP_INFO="Süre dolduğunda oynatma durur ve uygulama ana ekrana döner.";
    private static final String DNS_INFO="Hazır DNS adresini kopyalar ve Android ağ ayarlarını açar. Değişiklik Android ekranında kaydedilir.";
    private static final String SAVE_INFO="Ayarları, hesapları, favorileri ve izleme geçmişini bir JSON dosyasına kaydeder. Dosya giriş bilgilerini içerir. Video kayıtları dahil edilmez.";
    private static final String RESTORE_INFO="Seçilen yedek, mevcut ayarların ve hesapların üzerine yazılır. Yerel M3U dosyasının yeniden seçilmesi gerekebilir.";

    private AlertDialog.Builder explainedDialog(String title,String description){
        LinearLayout header=column();
        header.setPadding(dp(24),dp(18),dp(24),dp(7));
        header.addView(text(title,20,WHITE,true));
        TextView explanation=text(description,13,0xffcfd5e7,false);
        explanation.setPadding(0,dp(5),0,0);
        header.addView(explanation);
        return new AlertDialog.Builder(this).setCustomTitle(header);
    }
    private void settingChoice(int section,String title,String key,String[] options,int initial,String description){
        int selected=SalonOptions.option(preferences,key,initial,options.length);
        settingAction(tr(title)+"  ·  "+tr(options[selected]),()->{
            CharSequence[] choices=key.equals("themeIndex")?themeOptions():SalonLanguage.options(this,options);
            AlertDialog dialog=explainedDialog(title,description)
                .setSingleChoiceItems(choices,selected,(sheet,choice)->{
                    preferences.edit().putInt(key,choice).apply();sheet.dismiss();settingsDetail(section,key);
                }).setNegativeButton(tr("Vazgeç"),null).create();
            dialog.show();
            dialog.getListView().requestFocus();
            dialog.getListView().setSelection(selected);
        }).setTag(key);
    }
    private String sleepLabel(){
        long left=sleepUntil-SystemClock.elapsedRealtime();
        return left>0?((left+59999)/60000)+" "+tr("dk kaldı"):tr("Kapalı");
    }
    private void chooseSleepTimer(int section){
        explainedDialog("Uyku Zamanlayıcısı",SLEEP_INFO)
            .setItems(SalonLanguage.options(this,SalonOptions.SLEEP_LABELS),(dialog,choice)->{
                timer.removeCallbacks(sleepTimer);
                long delay=SalonOptions.SLEEP_MINUTES[choice]*60000L;
                sleepUntil=delay==0?0:SystemClock.elapsedRealtime()+delay;
                if(delay>0)timer.postDelayed(sleepTimer,delay);
                if(section>=0)settingsDetail(section,"sleepTimer");
            }).setNegativeButton(tr("Vazgeç"),null).show();
    }
    private void finishSleepTimer(){
        if(sleepUntil==0)return;
        long left=sleepUntil-SystemClock.elapsedRealtime();
        if(left>0){timer.postDelayed(sleepTimer,left);return;}
        sleepUntil=0;
        release();stopLivePreview();closeMultiScreen();
        if(isInPictureInPictureMode())finish();
        else if(source!=null)home();
        if(foreground)Toast.makeText(this,tr("Uyku zamanlayıcısı sona erdi."),Toast.LENGTH_SHORT).show();
    }
    private void chooseLanguage(int section){
        explainedDialog("Dil","Ana menü ve ayarların görüntüleme dilini değiştirir.").setSingleChoiceItems(SalonLanguage.NAMES,
            SalonLanguage.currentIndex(this),(dialog,choice)->{
                preferences.edit().putString("language",SalonLanguage.CODES[choice]).apply();
                dialog.dismiss();settingsDetail(section,"language");
            }).setNegativeButton(tr("Vazgeç"),null).show();
    }
    private void chooseDns(){
        String[] names={"Otomatik","Cloudflare · one.one.one.one","Google · dns.google","Quad9 · dns.quad9.net"};
        String[] hosts={"","one.one.one.one","dns.google","dns.quad9.net"};
        explainedDialog("DNS Değiştir",DNS_INFO)
            .setItems(SalonLanguage.options(this,names),(dialog,choice)->{
                if(choice>0){
                    android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
                    if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText("DNS",hosts[choice]));
                }
                new AlertDialog.Builder(this).setTitle(tr("DNS Değiştir"))
                    .setMessage(choice==0?tr("Android’de Özel DNS bölümünden Otomatik seçeneğini kaydet."):
                        tr("Android’de Özel DNS sağlayıcı adını seç ve bu adresi kaydet.")+"\n\n"+hosts[choice])
                    .setPositiveButton(tr("Ağ Ayarlarını Aç"),(sheet,button)->openDnsSettings())
                    .setNegativeButton(tr("Vazgeç"),null).show();
            }).setNegativeButton(tr("Vazgeç"),null).show();
    }
    private void openDnsSettings(){
        for(String action:new String[]{"android.settings.PRIVATE_DNS_SETTINGS",android.provider.Settings.ACTION_WIRELESS_SETTINGS}){
            try{startActivity(new Intent(action));return;}
            catch(ActivityNotFoundException|SecurityException ignored){}
        }
        Toast.makeText(this,tr("Android ağ ayarları açılamadı."),Toast.LENGTH_LONG).show();
    }
    private void confirmClearData(){
        new AlertDialog.Builder(this).setTitle(tr("Verileri Sil"))
            .setMessage(tr("Hesaplar, ayarlar, geçmiş ve yerel ekran kayıtları kalıcı olarak silinecek."))
            .setNegativeButton(tr("Vazgeç"),null)
            .setPositiveButton(tr("Tüm Verileri Sil"),(dialog,button)->{
                ActivityManager manager=getSystemService(ActivityManager.class);
                if(manager==null||!manager.clearApplicationUserData())
                    Toast.makeText(this,tr("Veriler silinemedi."),Toast.LENGTH_LONG).show();
            }).show();
    }
    private void pickBackup(boolean save){
        new AlertDialog.Builder(this)
            .setTitle(tr(save?"Uygulama Verilerini Kaydet":"Uygulama Verilerini Geri Yükle"))
            .setMessage(tr(save?SAVE_INFO:RESTORE_INFO))
            .setNegativeButton(tr("Vazgeç"),null)
            .setPositiveButton(tr("Dosya Seç"),(dialog,which)->openBackupPicker(save)).show();
    }
    private void openBackupPicker(boolean save){
        Intent picker=new Intent(save?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
            .setType(save?"application/json":"*/*").addCategory(Intent.CATEGORY_OPENABLE);
        if(save)picker.putExtra(Intent.EXTRA_TITLE,"ZORLUIPTV-yedek.json");
        try{startActivityForResult(picker,save?SAVE_BACKUP:RESTORE_BACKUP);}
        catch(ActivityNotFoundException error){Toast.makeText(this,tr("Dosya seçici açılamadı."),Toast.LENGTH_LONG).show();}
    }
    private void transferBackup(android.net.Uri uri,boolean save){
        network.execute(()->{
            try{
                if(save){
                    try(var output=getContentResolver().openOutputStream(uri,"wt")){
                        if(output==null)throw new java.io.IOException("Backup is not writable");
                        SalonBackup.write(preferences,output);
                    }
                    runOnUiThread(()->Toast.makeText(this,tr("Yedek kaydedildi."),Toast.LENGTH_SHORT).show());
                }else{
                    SharedPreferences.Editor restore;
                    try(var input=getContentResolver().openInputStream(uri)){
                        if(input==null)throw new java.io.IOException("Backup is not readable");
                        restore=SalonBackup.prepare(preferences,input);
                    }
                    runOnUiThread(()->confirmRestore(restore));
                }
            }catch(Exception error){
                runOnUiThread(()->Toast.makeText(this,tr("Yedek dosyası işlenemedi."),Toast.LENGTH_LONG).show());
            }
        });
    }
    private void confirmRestore(SharedPreferences.Editor restore){
        if(isFinishing()||isDestroyed())return;
        new AlertDialog.Builder(this).setTitle(tr("Uygulama Verilerini Geri Yükle"))
            .setMessage(tr("Yedek, mevcut hesapların ve ayarların üzerine yazılacak."))
            .setNegativeButton(tr("Vazgeç"),null).setPositiveButton(tr("Geri Yükle"),(dialog,button)->{
                if(restore.commit()){
                    Toast.makeText(this,tr("Yedek geri yüklendi."),Toast.LENGTH_SHORT).show();
                    recreate();
                }else Toast.makeText(this,tr("Yedek dosyası işlenemedi."),Toast.LENGTH_LONG).show();
            }).show();
    }
    private void settingsDetail(int section){settingsDetail(section,null);}
    private void settingsDetail(int section,String focus){
        int scrollPosition=focus!=null&&body!=null&&body.getParent() instanceof ScrollView scroll?scroll.getScrollY():0;
        startPage("Ayarlar",false);
        duringBack=section==CLOCK_SETTINGS?()->settingsDetail(3):()->settings(section);
        body.addView(text(section==CLOCK_SETTINGS?"Saat":SETTING_NAMES[section],28,WHITE,true));gap(body,12);
        switch(section){
            case 0 -> {
                if(source!=null)body.addView(text(source.displayName()+
                    (data.expires().isEmpty()?"":"  ·  Üyelik bitişi "+data.expires()),16,WHITE,false));
                settingAction("Kullanıcı Değiştir",this::chooseProfile);
                settingAction("Yeni Kaynak Ekle",this::setup);
                if(source!=null)settingAction("Listeyi Düzenle",()->form(!source.user().isEmpty(),source,false));
                if(source!=null)settingAction("Listeyi Güncelle",()->connect(source,false,null));
            }
            case 1 -> {
                settingAction("XMLTV Bağlantısı",()->editGuideSource(()->settingsDetail(section)));
                settingAction("Rehberi Güncelle",()->{
                    refreshGuide();
                    Toast.makeText(this,guideStatus,Toast.LENGTH_SHORT).show();
                });
                settingAction("Program Rehberi",this::guidePage);
                settingAction("Hatırlatıcılar",()->{
                    List<ProgrammeReminder> reminders=programmeReminders();
                    StringBuilder lines=new StringBuilder();
                    java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("dd.MM HH:mm",Locale.ROOT);
                    for(ProgrammeReminder event:reminders)lines.append(format.format(new Date(event.startsAt())))
                        .append(" · ").append(event.channelName()).append(" · ").append(event.title()).append('\n');
                    dashboardUnavailable("Hatırlatıcılar",lines.length()==0?"Program rehberinden hatırlatıcı ekleyebilirsin.":lines.toString().trim());
                });
            }
            case 2 -> {
                if(phoneMode())settingChoice(section,"Oynatma Yönü","phonePlaybackOrientation",
                    new String[]{"Otomatik","Yatay","Dikey"},1,"Telefonda video oynatılırken kullanılacak ekran yönünü seçer.");
                playbackEngineSetting("Canlı TV oynatıcısı","liveEngine",0);
                playbackEngineSetting("Film ve dizi oynatıcısı","vodEngine",1);
                settingChoice(section,"Arabellek Boyutu","bufferSize",SalonOptions.BUFFERS,2,BUFFER_INFO);
                settingChoice(section,"İleri ve Geri Sarma","seekStep",SalonOptions.SEEK_LABELS,0,"Film ve dizi oynatıcısında sarma düğmelerinin bir basışta atlayacağı süreyi belirler.");
                settingChoice(section,"Video Ölçeklendirme","defaultScale",SalonOptions.SCALES,0,"Tam ekranda videonun yerleşimini ve en boy oranını belirler.");
                settingChoice(section,"Pencere Modu","windowScale",SalonOptions.SCALES,0,WINDOW_INFO);
                settingChoice(section,"Video ve Ses İşleme","decoderMode",SalonOptions.DECODERS,SalonOptions.decoder(preferences),DECODER_INFO);
                TextView subtitles=(TextView)settingAction(subtitleLabel(),()->{});
                subtitles.setOnClickListener(view->{
                    boolean hidden=preferences.getBoolean("hideInitialSubtitles",false);
                    AlertDialog dialog=explainedDialog("Başlangıçta Altyazı","Bir film, dizi veya yayın açılırken altyazının otomatik seçilmesini ya da kapalı kalmasını belirler.")
                        .setSingleChoiceItems(SalonLanguage.options(this,new String[]{"Otomatik","Kapalı"}),hidden?1:0,(sheet,choice)->{
                            preferences.edit().putBoolean("hideInitialSubtitles",choice==1).apply();
                            subtitles.setText(subtitleLabel());sheet.dismiss();
                        }).setNegativeButton(tr("Vazgeç"),null).create();
                    dialog.setOnDismissListener(sheet->{if(!subtitles.isInTouchMode())subtitles.requestFocus();});
                    dialog.show();dialog.getListView().setSelection(hidden?1:0);
                });
                settingAction(tr("Uyku Zamanlayıcısı")+"  ·  "+sleepLabel(),()->chooseSleepTimer(section)).setTag("sleepTimer");
            }
            case 3 -> {
                settingChoice(section,"Tema","themeIndex",THEMES,preferences.getBoolean("blueTheme",false)?1:0,"Gösterilen renkler ana ekran, üst menü, içerik listeleri ve oynatıcıda kullanılır.");
                settingChoice(section,"Yazı Boyutu","textSize",SalonOptions.TEXT_SIZES,preferences.getBoolean("largeText",false)?3:2,"Menü ve oynatıcıdaki yazıların büyüklüğünü belirler.");
                settingChoice(section,"Bilgi Paneli Süresi","infoDuration",new String[]{"1 sn","3 sn","5 sn","7 sn"},2,"Oynatma denetimlerinin ve bilgi panelinin ne kadar sonra saklanacağını belirler.");
                settingChoice(section,"Kanal Numaralarını Göster","showChannelNumbers",new String[]{"Kapalı","Açık"},0,
                    "Kanal numaralarını canlı TV kartlarında ve oynatıcının kanal listesinde gösterir.");
                settingAction("Saat",()->settingsDetail(CLOCK_SETTINGS));
                settingAction(tr("Dil")+"  ·  "+SalonLanguage.currentName(this),()->chooseLanguage(section)).setTag("language");
            }
            case CLOCK_SETTINGS -> {
                String clockInfo="Bu içerik oynatılırken saatin hangi durumda görüneceğini belirler.";
                settingChoice(section,"Canlı TV Saati","clockLive",SalonOptions.CLOCK_MODES,2,clockInfo);
                settingChoice(section,"Film İzlerken Saat","clockFilm",SalonOptions.CLOCK_MODES,2,clockInfo);
                settingChoice(section,"Dizi İzlerken Saat","clockSeries",SalonOptions.CLOCK_MODES,2,clockInfo);
                settingChoice(section,"Saatin Konumu","clockPosition",SalonOptions.CLOCK_POSITIONS,0,"Oynatıcıdaki saatin yatay konumunu belirler.");
            }
            case 4 -> {
                settingAction("+18 Bölümünü Gizle  ·  "+(hideAdult()?"Açık":"Kapalı"),()->pinGate(()->{
                    preferences.edit().putBoolean("hideAdult",!hideAdult()).apply();settingsDetail(section,"hideAdult");
                })).setTag("hideAdult");
                settingAction("PIN’i Değiştir",()->{
                    if(preferences.getString("pinHash","").isEmpty())promptPin(true,null);
                    else pinGate(()->promptPin(true,null));
                });
            }
            case 5 -> {
                settingAction("Cihaz Modu  ·  "+(phoneMode()?"Telefon":"TV"),()->chooseDeviceMode(false));
                settingAction("Ekran Kayıtları",this::screenRecordings);
                settingAction("Yerel Dosya Aç",this::pickFile);
                settingAction("DNS Değiştir",this::chooseDns);
                settingAction("Verileri Sil",this::confirmClearData);
                settingAction("Uygulama Bilgisi",this::showAppInformation);
            }
            case 6 -> {
                settingAction("Uygulama Verilerini Kaydet",()->pickBackup(true));
                settingAction("Uygulama Verilerini Geri Yükle",()->pickBackup(false));
            }
            case UPDATE_SETTINGS -> {
                if(appUpdate==null)appUpdate=new SalonUpdate(this);
                body.addView(text("Kurulu sürüm  ·  "+installedVersion(),18,WHITE,true));
                gap(body,10);
                settingAction("Güncellemeyi Kontrol Et",appUpdate::check);
            }
        }
        settingAction("Geri",duringBack);
        View selected=focus==null?null:body.findViewWithTag(focus);
        if(selected==null)for(int i=0;i<body.getChildCount();i++){
            View child=body.getChildAt(i);
            if(child.isFocusable()){selected=child;break;}
        }
        if(selected!=null)selected.requestFocus();
        if(scrollPosition>0&&body.getParent() instanceof ScrollView scroll)scroll.post(()->scroll.scrollTo(0,scrollPosition));
    }
    private String subtitleLabel(){
        return tr("Başlangıçta Altyazı")+"  ·  "+tr(preferences.getBoolean("hideInitialSubtitles",false)?"Kapalı":"Otomatik");
    }
    private void playbackEngineSetting(String title,String key,int initial){
        String external="Harici oynatıcı";
        if(SalonPlayback.vlcAvailable()){
            settingChoice(2,title,key,new String[]{"VLC","ExoPlayer",external},initial,
                "Harici oynatıcı seçildiğinde Android, cihazda kurulu uyumlu uygulamaları gösterir.");
            return;
        }
        String[] choices={"ExoPlayer",external};
        int selected=preferences.getInt(key,initial)==2?1:0;
        settingAction(tr(title)+"  ·  "+tr(choices[selected]),()->{
            AlertDialog dialog=explainedDialog(title,"Bu TCL modelinde dahili oynatma için ExoPlayer kullanılır.")
                .setSingleChoiceItems(SalonLanguage.options(this,choices),selected,(sheet,choice)->{
                    preferences.edit().putInt(key,choice+1).apply();
                    sheet.dismiss();
                    settingsDetail(2,key);
                }).setNegativeButton(tr("Vazgeç"),null).show();
            dialog.getListView().requestFocus();
        }).setTag(key);
    }
    private void pinGate(Runnable action){promptPin(preferences.getString("pinHash","").isEmpty(),action);}
    private void promptPin(boolean create,Runnable after){
        EditText input=new EditText(this);input.setInputType(18);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(create?"Dört haneli PIN oluştur":"PIN’i Gir")
            .setView(input).setNegativeButton("Vazgeç",null).setPositiveButton("Tamam",null).create();
        dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(button->{
            String code=input.getText().toString();
            if(!code.matches("[0-9]{4}")){input.setError("Dört hane gir.");return;}
            String salt=preferences.getString("pinSalt","");
            if(create)salt=UUID.randomUUID().toString();
            String hash;
            try{hash=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                .digest((salt+code).getBytes(java.nio.charset.StandardCharsets.UTF_8)),android.util.Base64.NO_WRAP);}
            catch(Exception e){return;}
            if(create)preferences.edit().putString("pinHash",hash).putString("pinSalt",salt).apply();
            else if(!hash.equals(preferences.getString("pinHash",""))){input.setError("PIN yanlış.");return;}
            dialog.dismiss();if(after!=null)after.run();
        }));
        dialog.show();input.requestFocus();
    }
    private List<Library.Item> playbackChannels(){
        return browsePlaybackQueue.contains(playing)?browsePlaybackQueue:channelGenres.getOrDefault(liveFilter,items(0));
    }
    private void changeChannel(int step){
        List<Library.Item> channels=playbackChannels();
        if(channels.size()<2)return;
        int current=channels.indexOf(playing);
        if(current<0)current=step>0?-1:0;
        play(channels.get(Math.floorMod(current+step,channels.size())));
    }
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event){
        int key=event.getKeyCode();
        if(player!=null&&playing!=null){
            if(player.openChannelPanelWithOk(event)||player.navigateChannelPanel(event))return true;
            boolean up=key==android.view.KeyEvent.KEYCODE_CHANNEL_UP||key==android.view.KeyEvent.KEYCODE_DPAD_UP
                ||key==android.view.KeyEvent.KEYCODE_PAGE_UP||key==android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
            boolean down=key==android.view.KeyEvent.KEYCODE_CHANNEL_DOWN||key==android.view.KeyEvent.KEYCODE_DPAD_DOWN
                ||key==android.view.KeyEvent.KEYCODE_PAGE_DOWN||key==android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            boolean directional=key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN;
            if(playing.kind()==0&&(up||down)&&(!directional||!player.controlsVisible())){
                if(event.getAction()==android.view.KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0){
                    changeChannel(up?1:-1);
                }
                return true;
            }
            if(event.getAction()==android.view.KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0){
                if((key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER)&&player.revealControls())return true;
                if(key>=KeyEvent.KEYCODE_DPAD_UP&&key<=KeyEvent.KEYCODE_DPAD_CENTER)player.showControls();
                if(player.handleRemote(key))return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public void onBackPressed(){
        if(player!=null&&player.closeChannelPanel())return;
        if(duringBack!=null){Runnable back=duringBack;duringBack=null;back.run();}
        else if(source!=null&&!screen.equals("Anasayfa"))home();
        else confirmExit();
    }
    private void confirmExit(){
        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle(tr("Uygulamadan çıkılsın mı?"))
            .setNegativeButton(tr("Vazgeç"),null)
            .setPositiveButton(tr("Çıkış"),(window,which)->finish())
            .show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
    @Override protected void onStart(){
        super.onStart();
        foreground=true;
        timer.post(reminderCheck);
        schedulePlaylistRefresh();
        if(sleepUntil>0&&SystemClock.elapsedRealtime()>=sleepUntil)finishSleepTimer();
        if(multiScreen!=null)multiScreen.setSuspended(false);
        if(player!=null)player.restoreAfterBackground();
        else if("Canlı TV".equals(screen)&&body!=null)live();
        else if("Yayın Rehberi".equals(screen)&&body!=null)guidePage();
    }
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)images.evictAll();
    }
    @Override public void onPictureInPictureModeChanged(boolean active, android.content.res.Configuration configuration){
        super.onPictureInPictureModeChanged(active,configuration);
        if(player!=null)player.pictureInPictureChanged(active);
    }
    @Override protected void onStop(){super.onStop();if(multiScreen!=null)multiScreen.setSuspended(true);foreground=false;timer.removeCallbacks(reminderCheck);timer.removeCallbacks(playlistRefresh);if(reminderAlert!=null)reminderAlert.dismiss();releaseIntroSound();stopLivePreview();if(player!=null&&!isInPictureInPictureMode()){rememberPlayback();player.suspendForBackground();}}
    @Override protected void onDestroy(){if(appUpdate!=null)appUpdate.close();closeMultiScreen();stopLivePreview();cancelMediaPreview();previewMetadata.shutdownNow();dashboardFeeds.shutdownNow();releaseIntroSound();release();timer.removeCallbacksAndMessages(null);network.shutdownNow();guideWorker.shutdownNow();artwork.shutdownNow();if(weatherLocation!=null)weatherLocation.close();super.onDestroy();}
}

