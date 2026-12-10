package com.zorlu.salon;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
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
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ana ekran paneli: saat, tarih, şehir, sıcaklık, 3 günlük tahmin.
 * Arka plan havaya göre değişir ve hareket eder (güneş, ay, bulut, yağmur, kar, sis, fırtına).
 * Hava verisi Open-Meteo'dan gelir (anahtar gerekmez). Konum şu anahtarlardan okunur:
 * wxCity, wxLat, wxLon (varsayılan Elazığ).
 */
public class SalonWeatherPanel extends View {
    private static final int CLEAR = 0, PARTLY = 1, CLOUDY = 2, FOG = 3, RAIN = 4, SNOW = 5, STORM = 6;
    private static final long REFRESH_MS = 30 * 60 * 1000L, RETRY_MS = 60 * 1000L;
    private static final int PARTICLES = 36;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SalonWeather");
        t.setDaemon(true);
        return t;
    });

    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float density;
    private final android.graphics.Bitmap cloudscape,foregroundCloud,sceneReference;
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
    private final android.graphics.Rect sceneryCrop=new android.graphics.Rect();
    private final android.graphics.RectF sceneryBounds=new android.graphics.RectF();
    private final Paint art=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF cloudTarget=new RectF();
    private final Paint cloudMask=new Paint();
    private LinearGradient edgeFade;
    private int edgeFadeWidth;
    private final Path moonLight=new Path();
    private java.time.ZoneId locationZone=java.time.ZoneId.systemDefault();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF box2 = new RectF();
    private final Path clip = new Path();
    private final Locale turkish = Locale.forLanguageTag("tr");
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.forLanguageTag("tr"));
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("EEEE, d MMMM", Locale.forLanguageTag("tr"));
    private final SimpleDateFormat dayFormat = new SimpleDateFormat("EEE", Locale.forLanguageTag("tr"));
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
    private final long[] forecastDays = new long[4];
    private final int[] forecastCodes = new int[4];
    private final int[] forecastMax = new int[4];
    private final int[] forecastMin = new int[4];
    private long lastFetch;
    private Shader background;
    private int shaderKey = -1, shaderW, shaderH;
    private long cachedMinute = -1;
    private String cachedTime = "", cachedDate = "";

    private final Runnable refresh = () -> load(false);

    public SalonWeatherPanel(Context context, SharedPreferences preferences) {
        super(context);
        cloudscape=decodeSampledResource(getResources(),R.drawable.weather_cloudscape,960,540);
        foregroundCloud=decodeSampledResource(getResources(),R.drawable.weather_foreground_cloud,640,360);
        sceneReference=decodeSampledResource(getResources(),R.drawable.weather_scene_reference,960,540);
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
        return "four-day:" + prefFloat("wxLat", 38.68f) + "," + prefFloat("wxLon", 39.22f);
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
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                        + "&forecast_days=5&timezone=auto");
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
            try{locationZone=java.time.ZoneId.of(root.optString("timezone"));}catch(java.time.DateTimeException ignored){}
            int temp = (int) Math.round(current.getDouble("temperature_2m"));
            JSONObject daily = root.getJSONObject("daily");
            JSONArray times = daily.getJSONArray("time");
            JSONArray codes = daily.getJSONArray("weather_code");
            JSONArray max = daily.getJSONArray("temperature_2m_max");
            JSONArray min = daily.getJSONArray("temperature_2m_min");
            int rows = Math.min(Math.min(times.length(), codes.length()), Math.min(max.length(), min.length()));
            int count = Math.max(0, Math.min(4, rows - 1));
            SimpleDateFormat parse = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            long[] days = new long[4];
            int[] fc = new int[4], fx = new int[4], fn = new int[4];
            for (int i = 0; i < count; i++) {
                Date d = parse.parse(times.getString(i + 1));
                days[i] = d == null ? 0 : d.getTime();
                fc[i] = codes.getInt(i + 1);
                fx[i] = (int) Math.round(max.getDouble(i + 1));
                fn[i] = (int) Math.round(min.getDouble(i + 1));
            }
            condition = conditionOf(code);
            label = labelOf(code);
            temperature = temp;
            day = dayFlag == 1;
            hasData = true;
            forecastCount = count;
            System.arraycopy(days, 0, forecastDays, 0, 4);
            System.arraycopy(fc, 0, forecastCodes, 0, 4);
            System.arraycopy(fx, 0, forecastMax, 0, 4);
            System.arraycopy(fn, 0, forecastMin, 0, 4);
            setContentDescription(city + ", " + temp + " derece, " + label);
            return true;
        } catch (Exception failure) {
            Log.w("SalonWeather", "Parse failed: " + failure.getClass().getSimpleName());
            return false;
        }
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
        ensureBackground(w, h);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(background);
        canvas.drawRoundRect(box, radius, radius, fill);
        fill.setShader(null);
        int saved = canvas.save();
        clip.reset();
        clip.addRoundRect(box, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        if(cloudscape!=null){
            int sceneType=condition==RAIN||condition==STORM?1:condition==FOG||condition==CLOUDY?2:condition==SNOW?3:0;
            android.graphics.Bitmap weatherScene=weatherScenes[(day?0:4)+sceneType];
            if(weatherScene!=null){
                sceneryCrop.set(0,0,weatherScene.getWidth(),weatherScene.getHeight());
                sceneryBounds.set(0,0,w,h);
                backgroundArt.setColorFilter(null);
                backgroundArt.setAlpha(255);
                canvas.drawBitmap(weatherScene,sceneryCrop,sceneryBounds,backgroundArt);
            }else{
            sceneryCrop.set(0,0,(int)(cloudscape.getWidth()*.49f),(int)(cloudscape.getHeight()*.78f));
            sceneryBounds.set(0,0,w,h);
            int month=java.time.ZonedDateTime.now(locationZone).getMonthValue();
            int seasonColor=month<=2||month==12?0xffadc8ef:month<=5?0xffa7ddb5:month<=8?0xffffdc9f:0xffedba89;
            int color=day?seasonColor:0xff789bc9;
            if(condition==SNOW)color=day?0xffe4efff:0xff98bde8;
            else if(condition==STORM)color=0xff8997b7;
            else if(condition==RAIN)color=day?0xffa4b6c9:0xff7593b4;
            backgroundArt.setColorFilter(new android.graphics.LightingColorFilter(color,day?0x00121008:0x00000714));
            backgroundArt.setAlpha(condition==CLEAR?170:255);
            boolean wet=condition==RAIN||condition==STORM;
            if(sceneReference!=null&&(wet||!day||condition==SNOW)){
                int sw=sceneReference.getWidth(),sh=sceneReference.getHeight();
                // Crop only the landscape area of the approved artwork. The clock and labels are drawn live.
                if(wet)sceneryCrop.set(sw*465/1672,sh*175/941,sw*821/1672,sh*345/941);
                else sceneryCrop.set(sw*1285/1672,sh*193/941,sw*1629/1672,sh*347/941);
                canvas.drawBitmap(sceneReference,sceneryCrop,sceneryBounds,backgroundArt);
            }else canvas.drawBitmap(cloudscape,sceneryCrop,sceneryBounds,backgroundArt);
            }
        }
        if(!day&&condition!=STORM&&condition!=RAIN&&condition!=SNOW)drawMoon(canvas,w,h);
        if(foregroundCloud!=null&&condition!=CLEAR){
            float t=hasWindowFocus()&&android.animation.ValueAnimator.areAnimatorsEnabled()?SystemClock.uptimeMillis()/1000f:0f;
            canvas.save();
            canvas.clipRect(w*.39f,0,w,h*.68f);
            int cloudLayer=canvas.saveLayer(w*.39f,0,w,h*.68f,null);
            if(edgeFadeWidth!=w){
                edgeFadeWidth=w;
                edgeFade=new LinearGradient(w*.39f,0,w*.49f,0,0x00ffffff,0xffffffff,Shader.TileMode.CLAMP);
                cloudMask.setShader(edgeFade);
                cloudMask.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
            }
            art.setColorFilter(day?null:new android.graphics.LightingColorFilter(0xffa7bbdf,0x00000513));
            // Clouds enter and leave at the edges of the clipped sky. Each layer drifts once, in the same direction.
            for(int layer=0;layer<2;layer++){
                float width=w*(layer==0?.56f:.42f);
                float stride=width*.76f;
                float travel=(t*(layer==0?.012f:.020f)*w+stride*(layer==0?.57f:.15f))%stride;
                float top=h*(layer==0?-.07f:.13f);
                art.setAlpha(layer==0?220:112);
                for(int tile=-2;tile<=2;tile++){
                    float left=w*.39f+tile*stride+travel;
                    cloudTarget.set(left,top,left+width,top+h*(layer==0?.62f:.45f));
                    canvas.drawBitmap(foregroundCloud,null,cloudTarget,art);
                }
            }
            art.setAlpha(255);
            canvas.drawRect(w*.39f,0,w,h*.68f,cloudMask);
            canvas.restoreToCount(cloudLayer);
            canvas.restore();
            canvas.save();
            canvas.translate(w*.45f,0);
            int sceneWidth=(int)(w*.55f),sceneHeight=(int)(h*.68f);
            if(condition==RAIN||condition==STORM)rain(canvas,sceneWidth,sceneHeight,t);
            if(condition==SNOW)snow(canvas,sceneWidth,sceneHeight,t);
            if(condition==FOG)fog(canvas,sceneWidth,sceneHeight,t);
            canvas.restore();
        }else{
            canvas.save();
            canvas.translate(w*.47f,0);
            drawScene(canvas,(int)(w*.55f),(int)(h*.68f));
            canvas.restore();
        }
        canvas.restoreToCount(saved);
        drawTexts(canvas, w, h);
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
        if (attached && isShown()) postInvalidateDelayed(hasWindowFocus() && android.animation.ValueAnimator.areAnimatorsEnabled()?50:1000);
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

    private void drawScene(Canvas c, int w, int h) {
        float t = SystemClock.uptimeMillis() / 1000f;
        int light = day ? 0xFFEAF2FA : 0xFF6B7888;
        int dark = day ? 0xFF9AA9B8 : 0xFF4A5666;
        switch (condition) {
            case CLEAR:
                skyBody(c, w, h, t, 0.16f);
                break;
            case PARTLY:
                skyBody(c, w, h, t, 0.15f);
                drift(c, w, h, t, 1, light);
                break;
            case CLOUDY:
                drift(c, w, h, t, 3, light);
                break;
            case FOG:
                fog(c, w, h, t);
                break;
            case RAIN:
                drift(c, w, h, t, 2, dark);
                rain(c, w, h, t);
                break;
            case SNOW:
                drift(c, w, h, t, 1, light);
                snow(c, w, h, t);
                break;
            default:
                drift(c, w, h, t, 2, dark);
                rain(c, w, h, t);
                float phase = t % 6f;
                if (phase < 0.18f) {
                    fill.setColor(0xFFFFFFFF);
                    fill.setAlpha((int) (110 * (1f - phase / 0.18f)));
                    c.drawRect(0, 0, w, h, fill);
                }
                break;
        }
    }

    private void skyBody(Canvas c, int w, int h, float t, float size) {
        if (day) {
            sun(c, w * 0.84f, h * 0.30f, h * size, t);
        } else {
            stars(c, w, h, t);
            moon(c, w * 0.84f, h * 0.30f, h * size * 0.85f);
        }
    }

    private void sun(Canvas c, float cx, float cy, float r, float t) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFD54A);
        fill.setAlpha(40);
        c.drawCircle(cx, cy, r * 2.0f, fill);
        fill.setAlpha(70);
        c.drawCircle(cx, cy, r * 1.5f, fill);
        fill.setColor(0xFFFFE082);
        fill.setAlpha(255);
        c.drawCircle(cx, cy, r, fill);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeWidth(r * 0.14f);
        ink.setColor(0xFFFFE082);
        ink.setAlpha(170);
        float spin = t * 18f;
        for (int i = 0; i < 12; i++) {
            double a = Math.toRadians(spin + i * 30);
            float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
            c.drawLine(cx + cs * r * 1.3f, cy + sn * r * 1.3f, cx + cs * r * 1.7f, cy + sn * r * 1.7f, ink);
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setStrokeCap(Paint.Cap.BUTT);
    }

    private void moon(Canvas c, float cx, float cy, float r) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFF3C4);
        fill.setAlpha(40);
        c.drawCircle(cx, cy, r * 1.8f, fill);
        fill.setAlpha(255);
        c.drawCircle(cx, cy, r, fill);
        fill.setColor(0xFFE6D9A2);
        c.drawCircle(cx - r * 0.3f, cy - r * 0.2f, r * 0.22f, fill);
        c.drawCircle(cx + r * 0.35f, cy + r * 0.3f, r * 0.16f, fill);
    }

    private void stars(Canvas c, int w, int h, float t) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        for (int i = 0; i < 14; i++) {
            float a = 0.4f + 0.6f * (0.5f + 0.5f * (float) Math.sin(t * 1.6f + i * 1.7f));
            fill.setAlpha((int) (255 * a));
            c.drawCircle(px[i] * w * 0.9f, py[i] * h * 0.8f, Math.max(1f, density * 0.9f * ps[i]), fill);
        }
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

    private void drift(Canvas c, int w, int h, float t, int count, int color) {
        for (int i = 0; i < count; i++) {
            float span = 1.5f;
            float x = (((t * 0.012f * (1f + i * 0.4f) + i * 0.5f) % span) - 0.25f) * w;
            float y = h * (0.22f + 0.22f * i);
            float s = h * (0.55f + 0.1f * i);
            cloud(c, x, y, s, color);
        }
    }

    private void fog(Canvas c, int w, int h, float t) {
        fill.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 4; i++) {
            float x = w * (-0.1f + 0.12f * (float) Math.sin(t * 0.25f + i * 1.3f));
            float y = h * (0.12f + 0.22f * i);
            box2.set(x, y, x + w * 1.1f, y + h * 0.10f);
            fill.setColor(0xFFFFFFFF);
            fill.setAlpha(48);
            c.drawRoundRect(box2, h * 0.05f, h * 0.05f, fill);
        }
    }

    private void rain(Canvas c, int w, int h, float t) {
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(Math.max(1f, density * 1.4f));
        ink.setColor(0xFFCDE8FF);
        ink.setAlpha(190);
        float len = h * 0.12f;
        for (int i = 0; i < PARTICLES; i++) {
            float y = ((py[i] + t * pv[i] * 0.9f) % 1f) * (h + len) - len;
            float x = px[i] * w - y * 0.12f;
            c.drawLine(x, y, x - len * 0.15f, y + len, ink);
        }
        ink.setStyle(Paint.Style.FILL);
    }

    private void snow(Canvas c, int w, int h, float t) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(225);
        for (int i = 0; i < PARTICLES; i++) {
            float y = ((py[i] + t * pv[i] * 0.10f) % 1f) * h;
            float x = px[i] * w + (float) Math.sin(t * pv[i] + i) * density * 7f;
            c.drawCircle(x, y, density * 1.7f * ps[i], fill);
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
        String weatherLabel=label+" · "+(day?"Gündüz":"Gece");
        write(c,weatherLabel,currentX,48*u,fit(weatherLabel,11*u,w*.35f,false),false,Paint.Align.LEFT,255);
        float split=68*u;
        fill.setColor(0x44000000);
        c.drawRect(0,split,w,h,fill);

        for(int i=0;i<forecastCount;i++){
            float cell=w/4f,mid=cell*(i+.5f);
            String name=capitalize(dayFormat.format(new Date(forecastDays[i])));
            String range=forecastMax[i]+"° / "+forecastMin[i]+"°";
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

    private void drawMoon(Canvas canvas,int w,int h){
        java.time.ZonedDateTime local=java.time.ZonedDateTime.now(locationZone);
        double age=(local.toEpochSecond()-947182440L)/86400.0/29.53059;
        double phase=age-Math.floor(age);
        double transit=(12+24*phase)%24;
        double hour=local.getHour()+local.getMinute()/60.0;
        double distance=Math.abs(((hour-transit+36)%24)-12);
        double lit=(1-Math.cos(phase*2*Math.PI))/2;
        if(distance>=5.5||lit<.04)return;
        float x=w*.82f,y=h*.23f,r=h*.12f;
        fill.setColor(0x33364163);canvas.drawCircle(x,y,r,fill);
        moonLight.rewind();
        float side=phase<.5?1:-1;
        for(int i=0;i<=24;i++){
            double angle=Math.PI*i/24;
            float py=y-r*(float)Math.cos(angle),px=x+side*r*(float)Math.sin(angle);
            if(i==0)moonLight.moveTo(px,py);else moonLight.lineTo(px,py);
        }
        for(int i=24;i>=0;i--){
            double angle=Math.PI*i/24;
            moonLight.lineTo(x+side*(float)(1-2*lit)*r*(float)Math.sin(angle),y-r*(float)Math.cos(angle));
        }
        moonLight.close();fill.setColor(0xffe0ebff);canvas.drawPath(moonLight,fill);
    }
}
