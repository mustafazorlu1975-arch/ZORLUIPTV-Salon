package com.zorlu.salon;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ana ekran paneli: saat, tarih, şehir, sıcaklık ve yedi günlük tahmin.
 * Arka plan havaya göre değişir ve hareket eder (güneş, ay, bulut, yağmur, kar, sis, fırtına).
 * Hava verisi Open-Meteo'dan gelir (anahtar gerekmez). Konum şu anahtarlardan okunur:
 * wxCity, wxLat, wxLon (varsayılan Elazığ).
 */
public class SalonWeatherPanel extends View {
    private static final int CLEAR = 0, PARTLY = 1, CLOUDY = 2, FOG = 3, RAIN = 4, SNOW = 5, STORM = 6;
    private static final long REFRESH_MS = 30 * 60 * 1000L, RETRY_MS = 60 * 1000L;
    private static final int PARTICLES = 36;
    private static final int FORECAST_DAYS = 7;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SalonWeather");
        t.setDaemon(true);
        return t;
    });

    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float density;
    private final android.graphics.Bitmap foregroundCloud;
    private final android.graphics.Bitmap[] weatherScenes=new android.graphics.Bitmap[8];
    private static final int[] WEATHER_SCENE_IDS={R.drawable.weather_scene_0,R.drawable.weather_scene_1,
        R.drawable.weather_scene_2,R.drawable.weather_scene_3,R.drawable.weather_scene_4,
        R.drawable.weather_scene_5,R.drawable.weather_scene_6,R.drawable.weather_scene_7};
private static android.graphics.Bitmap decodeSampledResource(android.content.res.Resources res, int resId, int reqWidth, int reqHeight) {
    final android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
    opts.inJustDecodeBounds = true;
    android.graphics.BitmapFactory.decodeResource(res, resId, opts);
    int inSampleSize = 1;
    if (opts.outHeight > reqHeight || opts.outWidth > reqWidth) {
        final int halfHeight = opts.outHeight / 2;
        final int halfWidth = opts.outWidth / 2;
        while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
            inSampleSize *= 2;
        }
    }
    opts.inJustDecodeBounds = false;
    opts.inSampleSize = inSampleSize;
    opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
    return android.graphics.BitmapFactory.decodeResource(res, resId, opts);
}
    private final Paint backgroundArt=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF sceneryBounds=new android.graphics.RectF();
    private final Paint art=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF cloudTarget=new RectF();
    private final Path moonLight=new Path();
    private ZoneId locationZone=ZoneId.systemDefault();
    private long animationStart=SystemClock.uptimeMillis();
    private LocalDateTime sunrise,sunset;
    private Shader sunGlow, readabilityShade;
    private int effectsWidth,effectsHeight;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF box2 = new RectF();
    private final Path clip = new Path();
    private final Locale turkish = Locale.forLanguageTag("tr");
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.forLanguageTag("tr"));
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("EEEE, d MMMM", Locale.forLanguageTag("tr"));
    private final java.time.format.DateTimeFormatter dayFormat =
        java.time.format.DateTimeFormatter.ofPattern("EEE",turkish);
    private final Random random = new Random(7);
    private final float[] px = new float[PARTICLES];
    private final float[] py = new float[PARTICLES];
    private final float[] ps = new float[PARTICLES];
    private final float[] pv = new float[PARTICLES];

    private int condition = CLEAR;
    private boolean day = true;
    private int temperature;
    private boolean hasData, loading, attached;
    private String label = "Yükleniyor…";
    private String city;
    private int forecastCount;
    private final LocalDate[] forecastDays = new LocalDate[FORECAST_DAYS];
    private final int[] forecastCodes = new int[FORECAST_DAYS];
    private final int[] forecastMax = new int[FORECAST_DAYS];
    private final int[] forecastMin = new int[FORECAST_DAYS];
    private long lastFetch;
    private Shader background;
    private int shaderKey = -1, shaderW, shaderH;
    private long cachedMinute = -1;
    private String cachedTime = "", cachedDate = "";

    private final Runnable refresh = () -> load(false);

    public SalonWeatherPanel(Context context, SharedPreferences preferences) {
        super(context);
        foregroundCloud=decodeSampledResource(getResources(),R.drawable.weather_foreground_cloud,640,360);
        for(int index=0;index<weatherScenes.length;index++)
            weatherScenes[index]=decodeSampledResource(getResources(),WEATHER_SCENE_IDS[index],480,320);
        prefs = preferences;
        density = context.getResources().getDisplayMetrics().density;
        setFocusable(true);
        setClickable(true);
        city = prefString("wxCity", "Elazığ");
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        day = hour >= 6 && hour < 19;
        for (int i = 0; i < PARTICLES; i++) {
            px[i] = random.nextFloat();
            py[i] = random.nextFloat();
            ps[i] = 0.6f + random.nextFloat();
            pv[i] = 0.6f + random.nextFloat() * 0.8f;
        }
        restoreCache();
    }

    /** Konum değişince çağrılır (şehir/enlem/boylam ayarlarını yeniden okur ve veriyi yeniler). */
    public void reload() {
        city = prefString("wxCity", "Elazığ");
        hasData = false;
        forecastCount = 0;
        sunrise = null;
        sunset = null;
        lastFetch = 0;
        label = "Yükleniyor…";
        ui.removeCallbacks(refresh);
        load(true);
        invalidate();
    }

    public String getCity() {
        return city;
    }

    // ---------------------------------------------------------------- ayarlar

    private float prefFloat(String key, float fallback) {
        try {
            return prefs == null ? fallback : prefs.getFloat(key, fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    private String prefString(String key, String fallback) {
        try {
            return prefs == null ? fallback : prefs.getString(key, fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    private String cacheKey() {
        return "seven-day:" + prefFloat("wxLat", 38.68f) + "," + prefFloat("wxLon", 39.22f);
    }

    private void restoreCache() {
        String saved = prefString("wxJson", "");
        if (saved.isEmpty() || !cacheKey().equals(prefString("wxFor", ""))) return;
        if (apply(saved)) lastFetch = prefs == null ? 0 : prefs.getLong("wxAt", 0);
    }

    // ---------------------------------------------------------------- veri

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        animationStart=SystemClock.uptimeMillis();
        load(false);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        ui.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }

    private void load(boolean force) {
        if (!attached || loading) return;
        long age = System.currentTimeMillis() - lastFetch;
        if (!force && hasData && age >= 0 && age < REFRESH_MS) {
            ui.removeCallbacks(refresh);
            ui.postDelayed(refresh, REFRESH_MS - age);
            return;
        }
        loading = true;
        final float lat = prefFloat("wxLat", 38.68f);
        final float lon = prefFloat("wxLon", 39.22f);
        final String key = cacheKey();
        WORKER.execute(() -> {
            String body = null;
            try {
                body = read("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset"
                        + "&forecast_days=" + (FORECAST_DAYS+1) + "&timezone=auto");
            } catch (Exception failure) {
                Log.w("SalonWeather", "Fetch failed: " + failure.getClass().getSimpleName());
            }
            final String result = body;
            ui.post(() -> {
                loading = false;
                if (!attached) return;
                if(!key.equals(cacheKey())){load(true);return;}
                boolean ok = result != null && key.equals(cacheKey()) && apply(result);
                if (ok) {
                    lastFetch = System.currentTimeMillis();
                    if (prefs != null) {
                        prefs.edit().putString("wxJson", result).putString("wxFor", key)
                                .putLong("wxAt", lastFetch).apply();
                    }
                } else if (!hasData) {
                    label = "Veri alınamadı";
                }
                ui.removeCallbacks(refresh);
                ui.postDelayed(refresh, ok ? REFRESH_MS : RETRY_MS);
                invalidate();
            });
        });
    }

    private static String read(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > 200000) throw new IOException("Yanıt çok büyük");
            }
            return out.toString("UTF-8");
        } finally {
            connection.disconnect();
        }
    }

    private boolean apply(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONObject current = root.getJSONObject("current");
            int code = current.getInt("weather_code");
            int dayFlag = current.optInt("is_day", day ? 1 : 0);
            try{locationZone=ZoneId.of(root.optString("timezone"));}catch(java.time.DateTimeException ignored){}
            int temp = (int) Math.round(current.getDouble("temperature_2m"));
            JSONObject daily = root.getJSONObject("daily");
            JSONArray times = daily.getJSONArray("time");
            JSONArray codes = daily.getJSONArray("weather_code");
            JSONArray max = daily.getJSONArray("temperature_2m_max");
            JSONArray min = daily.getJSONArray("temperature_2m_min");
            int rows = Math.min(Math.min(times.length(), codes.length()), Math.min(max.length(), min.length()));
            int count = Math.max(0, Math.min(FORECAST_DAYS, rows - 1));
            LocalDate[] days = new LocalDate[count];
            int[] fc = new int[count], fx = new int[count], fn = new int[count];
            for (int i = 0; i < count; i++) {
                days[i] = LocalDate.parse(times.getString(i + 1));
                fc[i] = codes.getInt(i + 1);
                fx[i] = (int) Math.round(max.getDouble(i + 1));
                fn[i] = (int) Math.round(min.getDouble(i + 1));
            }
            sunrise = solarTime(daily.optJSONArray("sunrise"));
            sunset = solarTime(daily.optJSONArray("sunset"));
            int nextCondition=conditionOf(code);
            if(condition!=nextCondition||day!=(dayFlag==1))animationStart=SystemClock.uptimeMillis();
            condition = nextCondition;
            label = labelOf(code);
            temperature = temp;
            day = dayFlag == 1;
            hasData = true;
            forecastCount = count;
            System.arraycopy(days, 0, forecastDays, 0, count);
            System.arraycopy(fc, 0, forecastCodes, 0, count);
            System.arraycopy(fx, 0, forecastMax, 0, count);
            System.arraycopy(fn, 0, forecastMin, 0, count);
            java.util.TimeZone clockZone=java.util.TimeZone.getTimeZone(locationZone.getId());
            timeFormat.setTimeZone(clockZone);
            dateFormat.setTimeZone(clockZone);
            cachedMinute=-1;
            setContentDescription(city + ", " + temp + " derece, " + label);
            return true;
        } catch (Exception failure) {
            Log.w("SalonWeather", "Parse failed: " + failure.getClass().getSimpleName());
            return false;
        }
    }

    private static LocalDateTime solarTime(JSONArray times){
        if(times==null||times.isNull(0))return null;
        try{return LocalDateTime.parse(times.getString(0));}
        catch(Exception ignored){return null;}
    }

    private static int conditionOf(int code) {
        if (code == 0) return CLEAR;
        if (code == 1 || code == 2) return PARTLY;
        if (code == 3) return CLOUDY;
        if (code == 45 || code == 48) return FOG;
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return RAIN;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return SNOW;
        if (code >= 95 && code <= 99) return STORM;
        return CLOUDY;
    }

    private static String labelOf(int code) {
        if (code == 0) return "Açık";
        if (code == 1) return "Az bulutlu";
        if (code == 2) return "Parçalı bulutlu";
        if (code == 3) return "Bulutlu";
        if (code == 45 || code == 48) return "Sisli";
        if (code >= 51 && code <= 57) return "Çiseleme";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "Yağmurlu";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "Karlı";
        if (code >= 95 && code <= 99) return "Gök gürültülü";
        return "Bulutlu";
    }

    private static String symbolOf(int code) {
        switch (conditionOf(code)) {
            case CLEAR: return "☀";
            case PARTLY: return "⛅";
            case CLOUDY: return "☁";
            case FOG: return "≋";
            case RAIN: return "☂";
            case SNOW: return "❄";
            default: return "⚡";
        }
    }

    // ---------------------------------------------------------------- çizim

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float radius = h * 0.16f;
        box.set(0, 0, w, h);
        refreshDaylight();
        ensureBackground(w, h);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(background);
        canvas.drawRoundRect(box, radius, radius, fill);
        fill.setShader(null);
        int saved = canvas.save();
        clip.reset();
        clip.addRoundRect(box, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        drawWeather(canvas,w,h,elapsedSeconds());
        drawTexts(canvas,w,h);
        canvas.restoreToCount(saved);
        if (isFocused()) {
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(2.5f * density);
            fill.setColor(0xFFFFFFFF);
            fill.setAlpha(255);
            float inset = 1.5f * density;
            box2.set(inset, inset, w - inset, h - inset);
            canvas.drawRoundRect(box2, radius, radius, fill);
            fill.setStyle(Paint.Style.FILL);
        }
        if (attached && isShown()) postInvalidateDelayed(hasWindowFocus() && android.animation.ValueAnimator.areAnimatorsEnabled()?33:1000);
    }

    private void ensureBackground(int w, int h) {
        int key = condition * 2 + (day ? 1 : 0);
        if (key == shaderKey && w == shaderW && h == shaderH && background != null) return;
        int top, bottom;
        switch (condition) {
            case CLEAR:
                top = day ? 0xFF1E88E5 : 0xFF0B1B3A; bottom = day ? 0xFF64B5F6 : 0xFF243B6B; break;
            case PARTLY:
                top = day ? 0xFF3A86D0 : 0xFF14264A; bottom = day ? 0xFF8CB8E0 : 0xFF31496F; break;
            case FOG:
                top = day ? 0xFF78909C : 0xFF37474F; bottom = day ? 0xFFB0BEC5 : 0xFF607D8B; break;
            case RAIN:
                top = day ? 0xFF37506B : 0xFF1B2733; bottom = day ? 0xFF5A7C99 : 0xFF334A5E; break;
            case SNOW:
                top = day ? 0xFF6C8FB0 : 0xFF2C3E55; bottom = day ? 0xFFC5D9EA : 0xFF5B7390; break;
            case STORM:
                top = day ? 0xFF2B2F4A : 0xFF15172A; bottom = day ? 0xFF4B4F73 : 0xFF2D2F4D; break;
            default:
                top = day ? 0xFF5F7A91 : 0xFF2A3440; bottom = day ? 0xFF8EA3B5 : 0xFF46515E; break;
        }
        background = new LinearGradient(0, 0, w * 0.35f, h, top, bottom, Shader.TileMode.CLAMP);
        shaderKey = key;
        shaderW = w;
        shaderH = h;
    }

    private void refreshDaylight(){
        if(sunrise==null||sunset==null)return;
        LocalDateTime now=LocalDateTime.now(locationZone);
        if(!now.toLocalDate().equals(sunrise.toLocalDate()))return;
        boolean daylight=!now.isBefore(sunrise)&&now.isBefore(sunset);
        if(day!=daylight){
            day=daylight;
            animationStart=SystemClock.uptimeMillis();
        }
    }

    private float elapsedSeconds(){
        if(!hasWindowFocus()||!android.animation.ValueAnimator.areAnimatorsEnabled())return 0f;
        return (SystemClock.uptimeMillis()-animationStart)/1000f;
    }

    private static int sceneIndex(int mood,boolean daylight){
        int type=switch(mood){
            case RAIN,STORM -> 1;
            case FOG,CLOUDY -> 2;
            case SNOW -> 3;
            default -> 0;
        };
        return type+(daylight?0:4);
    }

    private void drawLandscape(Canvas canvas,int mood,boolean daylight,float left,float top,float right,float bottom){
        android.graphics.Bitmap scene=weatherScenes[sceneIndex(mood,daylight)];
        if(scene==null)return;
        sceneryBounds.set(left,top,right,bottom);
        canvas.drawBitmap(scene,null,sceneryBounds,backgroundArt);
    }

    private void drawWeather(Canvas canvas,int w,int h,float elapsed){
        drawLandscape(canvas,condition,day,0,0,w,h);
        float skyHeight=h*.67f;
        if(w!=effectsWidth||h!=effectsHeight){
            effectsWidth=w;
            effectsHeight=h;
            sunGlow=new RadialGradient(w*.22f,h*.13f,h*.46f,
                new int[]{0x8bfff0bd,0x25ffe3a0,0x00ffe3a0},null,Shader.TileMode.CLAMP);
            readabilityShade=new LinearGradient(0,0,w*.67f,0,0xa0091423,0x00091423,Shader.TileMode.CLAMP);
        }
        if(day&&(condition==CLEAR||condition==PARTLY)){
            fill.setColor(0xffffffff);
            fill.setShader(sunGlow);
            fill.setAlpha((int)(170+32*Math.sin(elapsed*.42)));
            canvas.drawRect(0,0,w,skyHeight,fill);
            fill.setShader(null);
        }
        int sky=canvas.save();
        canvas.clipRect(0,0,w,skyHeight);
        if(condition!=CLEAR&&condition!=FOG)drawCloudLayers(canvas,w,skyHeight,elapsed);
        if(condition==FOG)fog(canvas,w,(int)skyHeight,elapsed);
        if(condition==RAIN||condition==STORM)rain(canvas,w,(int)skyHeight,elapsed);
        if(condition==SNOW)snow(canvas,w,(int)skyHeight,elapsed);
        canvas.restoreToCount(sky);
        fill.setColor(0xffffffff);
        fill.setShader(readabilityShade);
        canvas.drawRect(0,0,w,skyHeight,fill);
        fill.setShader(null);
    }

    private void drawCloudLayers(Canvas canvas,int w,float skyHeight,float elapsed){
        if(foregroundCloud==null)return;
        art.setColorFilter(day?null:new android.graphics.LightingColorFilter(0xff758bab,0));
        for(int layer=0;layer<2;layer++){
            float width=w*(layer==0?.63f:.44f);
            float height=skyHeight*(layer==0?.72f:.54f);
            float speed=w*(layer==0?.011f:.019f);
            float stride=(w+width)*.58f;
            float cycle=stride*2;
            float top=skyHeight*(layer==0?-.18f:.06f);
            int opacity=condition==PARTLY?90:day?172:145;
            art.setAlpha(layer==0?opacity:opacity*2/3);
            for(int cloud=0;cloud<2;cloud++){
                float offset=width*(layer==0?.62f:.27f)+cloud*stride;
                float left=(offset+elapsed*speed)%cycle-width;
                cloudTarget.set(left,top,left+width,top+height);
                canvas.drawBitmap(foregroundCloud,null,cloudTarget,art);
            }
        }
        art.setAlpha(255);
        art.setColorFilter(null);
    }

    private void cloud(Canvas c, float cx, float cy, float s, int color) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(color);
        fill.setAlpha(255);
        c.drawCircle(cx - s * 0.45f, cy + s * 0.05f, s * 0.34f, fill);
        c.drawCircle(cx, cy - s * 0.12f, s * 0.48f, fill);
        c.drawCircle(cx + s * 0.5f, cy + s * 0.05f, s * 0.36f, fill);
        box2.set(cx - s * 0.8f, cy + s * 0.05f, cx + s * 0.86f, cy + s * 0.42f);
        c.drawRoundRect(box2, s * 0.2f, s * 0.2f, fill);
    }

    private void fog(Canvas canvas,int w,int h,float elapsed){
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(day?0xffdbe9f0:0xff9daec7);
        for(int i=0;i<4;i++){
            float width=w*(.60f+i*.09f);
            float left=(w*.10f*i+elapsed*w*(.011f+i*.003f))%(w+width)-width*.52f;
            float y=h*(.22f+i*.15f);
            for(int band=0;band<5;band++){
                float feather=h*band*.017f;
                fill.setAlpha(5+i*2);
                box2.set(left-feather,y-feather,left+width+feather,y+h*.075f+feather);
                canvas.drawOval(box2,fill);
            }
        }
    }

    private void rain(Canvas canvas,int w,int h,float elapsed){
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setColor(0xffd2eaff);
        for(int i=0;i<PARTICLES;i++){
            float length=h*(.055f+.09f*ps[i]);
            float phase=(py[i]+elapsed*pv[i]*.75f)%1f;
            float y=phase*(h+length)-length;
            float x=px[i]*(w+length)-y*.25f;
            ink.setStrokeWidth(Math.max(.6f,density*.75f*ps[i]));
            ink.setAlpha((int)(90*ps[i]*Math.sin(Math.PI*phase)));
            canvas.drawLine(x,y,x-length*.25f,y+length,ink);
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setStrokeCap(Paint.Cap.BUTT);
    }

    private void snow(Canvas canvas,int w,int h,float elapsed){
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xffeff7ff);
        for(int i=0;i<PARTICLES;i++){
            float phase=(py[i]+elapsed*pv[i]*.13f)%1f;
            float radius=density*(.6f+ps[i]*.9f);
            float y=phase*(h+radius*2)-radius;
            float sway=(float)Math.sin(elapsed*.9f*pv[i]+i)*density*5f;
            float x=px[i]*w+y*.15f+sway;
            fill.setAlpha((int)(135*ps[i]*Math.sin(Math.PI*phase)));
            canvas.drawCircle(x,y,radius,fill);
        }
    }

    // ---------------------------------------------------------------- yazılar

    private String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.substring(0, 1).toUpperCase(turkish) + s.substring(1);
    }

    private float fit(String s, float size, float maxWidth, boolean bold) {
        ink.setStyle(Paint.Style.FILL);
        ink.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        ink.setTextSize(size);
        float width = ink.measureText(s);
        return width > maxWidth && width > 0 ? size * maxWidth / width : size;
    }

    private void write(Canvas c, String s, float x, float y, float size, boolean bold, Paint.Align align, int alpha) {
        write(c,s,x,y,size,bold,align,alpha,0xffffffff);
    }

    private void write(Canvas c,String s,float x,float y,float size,boolean bold,Paint.Align align,int alpha,int color){
        ink.setStyle(Paint.Style.FILL);
        ink.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        ink.setTextSize(size);
        ink.setTextAlign(align);
        ink.setColor(color);
        ink.setAlpha(alpha);
        ink.setShadowLayer(size * 0.12f, 0, size * 0.05f, 0x66000000);
        c.drawText(s, x, y, ink);
        ink.clearShadowLayer();
        ink.setTextAlign(Paint.Align.LEFT);
    }

    private void drawTexts(Canvas c, int w, int h) {
        float u = h / 100f;
        float pad = h * 0.17f;
        long now = System.currentTimeMillis();
        long minute = now / 60000L;
        if (minute != cachedMinute) {
            cachedMinute = minute;
            Date d = new Date(now);
            cachedTime = timeFormat.format(d);
            cachedDate = capitalize(dateFormat.format(d));
        }
        float leftMax=w*.48f;
        write(c,city,pad,17*u,fit(city,13*u,leftMax,true),true,Paint.Align.LEFT,255,0xffa9f4ee);
        write(c,cachedTime,pad,39*u,fit(cachedTime,25*u,leftMax,false),false,Paint.Align.LEFT,255,0xff77dcff);
        write(c,cachedDate,pad,53*u,fit(cachedDate,10*u,w*.24f,false),false,Paint.Align.LEFT,255,0xffffd893);
        float currentX=w*.29f;
        String degrees=hasData?temperature+"°C":"—";
        write(c,degrees,currentX,30*u,fit(degrees,21*u,w*.13f,true),true,Paint.Align.LEFT,255,hasData?temperatureColor(temperature):0xffe6eef7);
        write(c,label,currentX,48*u,fit(label,11*u,w*.34f,false),false,Paint.Align.LEFT,255);
        float split=64*u;
        fill.setColor(0x44000000);
        c.drawRect(0,split,w,h,fill);

        float cell=w/(float)FORECAST_DAYS;
        for(int i=0;i<forecastCount;i++){
            float left=cell*i,mid=left+cell*.5f;
            drawLandscape(c,conditionOf(forecastCodes[i]),true,left,split,left+cell,h);
            fill.setColor(0x8805111f);
            c.drawRect(left,split,left+cell,h,fill);
            if(i>0){
                fill.setColor(0x80b6c5da);
                c.drawRect(left,split,left+density*.5f,h,fill);
            }
            String name=capitalize(dayFormat.format(forecastDays[i]));
            String range=forecastMax[i]+"°/"+forecastMin[i]+"°";
            write(c,name,mid,77*u,fit(name,9*u,cell*.9f,true),true,Paint.Align.CENTER,255);
            drawForecastIcon(c,mid,85*u,9*u,forecastCodes[i],i);
            float size=fit(range,9*u,cell*.9f,false);
            write(c,forecastMax[i]+"°",mid-3*u,98*u,size,true,Paint.Align.RIGHT,255,temperatureColor(forecastMax[i]));
            write(c,"/",mid,98*u,size,false,Paint.Align.CENTER,200);
            write(c,forecastMin[i]+"°",mid+3*u,98*u,size,true,Paint.Align.LEFT,255,temperatureColor(forecastMin[i]));
        }
    }
    private void drawForecastIcon(Canvas canvas,float x,float y,float size,int code,int index){
        float phase=android.animation.ValueAnimator.areAnimatorsEnabled()?
            (SystemClock.uptimeMillis()%1600)/1600f:0f;
        int mood=conditionOf(code);
        boolean clear=mood==CLEAR,partly=mood==PARTLY;
        if(clear||partly){
            fill.setColor(0xffffcb46);
            canvas.drawCircle(x-size*.4f,y-size*.28f,size*(.54f+.06f*(float)Math.sin(phase*6.28f)),fill);
        }
        if(!clear){
            cloudTarget.set(x-size*1.28f,y-size*.52f,x+size*1.28f,y+size*.48f);
            art.setColorFilter(null);
            if(foregroundCloud!=null)canvas.drawBitmap(foregroundCloud,null,cloudTarget,art);
            else cloud(canvas,x,y,size,0xff7894ba);
        }
        if(mood==STORM){
            moonLight.rewind();
            moonLight.moveTo(x+.21f*size,y+.22f*size);moonLight.lineTo(x-.24f*size,y+.68f*size);
            moonLight.lineTo(x+.10f*size,y+.62f*size);moonLight.lineTo(x-.12f*size,y+size);
            moonLight.lineTo(x+.58f*size,y+.47f*size);moonLight.lineTo(x+.24f*size,y+.51f*size);
            moonLight.close();
            fill.setColor(0xff67a7ff);canvas.drawPath(moonLight,fill);
        }
        if(mood==RAIN||mood==SNOW||mood==STORM){
            fill.setColor(mood==SNOW?0xffdef4ff:mood==STORM?0xffaeafff:0xff57c8ff);
            fill.setStrokeWidth(Math.max(1,size*.18f));
            for(int i=0;i<3;i++){
                float dx=x+(i-1)*size*.54f,dy=y+size*(.37f+((phase+index*.17f+i*.25f)%1)*.4f);
                if(mood==SNOW)canvas.drawCircle(dx,dy,size*.13f,fill);
                else canvas.drawLine(dx,dy,dx-size*.2f,dy+size*.3f,fill);
            }
        }
    }
    private static int temperatureColor(int degrees){
        if(degrees<=0)return 0xff8cceff;
        if(degrees<10)return 0xff69e1ee;
        if(degrees<20)return 0xffb6ec91;
        if(degrees<27)return 0xffffdc75;
        if(degrees<33)return 0xffffa360;
        return 0xffff7477;
    }


}
