package com.zorlu.salon;

import android.app.AlertDialog;
import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

final class SalonWeatherLocation {
    static final int LOCATION_REQUEST=431;
    private static final long FRESH=30*60*1000L;
    private final SalonActivity activity;
    private final SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final LocationManager location;
    private CancellationSignal pendingLocation;
    private android.location.LocationListener legacyListener;
    private SalonWeatherPanel panel;
    private boolean closed;

    SalonWeatherLocation(SalonActivity activity,SharedPreferences prefs){
        this.activity=activity;
        this.prefs=prefs;
        location=activity.getSystemService(LocationManager.class);
    }

    void attach(SalonWeatherPanel view){panel=view;resume();}
    void close(){closed=true;panel=null;stopLocation();timer.removeCallbacksAndMessages(null);worker.shutdownNow();}

    void options(){
        String mode=prefs.getBoolean("weatherAuto",false)?"Açık":"Kapalı";
        new AlertDialog.Builder(activity).setTitle("Hava Durumu ve Konum · "+mode)

            .setItems(new String[]{"Konum Açık · Konumu Bul","Konum Kapalı · Şehir Seç","Şehir Belirle"},(dialog,index)->{
                if(index==0){
                    if(activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
                        activity.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION},LOCATION_REQUEST);
                    else locate();
                }else{
                    if(index==1) setManual();
                    cityInput();
                }
            }).setNegativeButton("Kapat",null).show();
    }

    private void setManual(){
        stopLocation();
        if(prefs.getBoolean("weatherAuto",false))save(prefs.getString("weatherManualName","Elazığ"),
            prefs.getString("weatherManualLat","38.68"),prefs.getString("weatherManualLon","39.22"),false);
    }

    void permission(boolean granted){if(granted)locate();else locationUnavailable();}
    void resume(){
        if(!prefs.getBoolean("weatherAuto",false))return;
        if(activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            setManual();return;
        }
        if(panel!=null && System.currentTimeMillis()-prefs.getLong("weatherLocationAt",0)>FRESH
            && pendingLocation==null && legacyListener==null)locate(false);
    }

    private void locationUnavailable(){
        setManual();
        new AlertDialog.Builder(activity).setTitle("Konum bulunamadı")
            .setMessage("Cihaz konumu kapalı veya kullanılamıyor. Şehrini elle seçebilirsin.")
            .setPositiveButton("Şehir Seç",(d,i)->cityInput()).setNegativeButton("Kapat",null).show();
    }

    private void stopLocation(){
        if(pendingLocation!=null){pendingLocation.cancel();pendingLocation=null;}
        if(legacyListener!=null){location.removeUpdates(legacyListener);legacyListener=null;}
    }

    private void locate(){locate(true);}
    private void locate(boolean interactive){
        stopLocation();
        try{
            if(location==null || !location.isProviderEnabled(LocationManager.NETWORK_PROVIDER)){
                if(interactive)locationUnavailable();return;
            }
            String provider=LocationManager.NETWORK_PROVIDER;
            Location last=location.getLastKnownLocation(provider);
            if(last!=null && SystemClock.elapsedRealtimeNanos()-last.getElapsedRealtimeNanos()<FRESH*1000000L){
                useLocation(last);return;
            }
            if(android.os.Build.VERSION.SDK_INT>=30){
                CancellationSignal signal=new CancellationSignal();pendingLocation=signal;
                location.getCurrentLocation(provider,signal,activity.getMainExecutor(),value->{
                    if(closed||pendingLocation!=signal)return;
                    pendingLocation=null;
                    if(value!=null)useLocation(value);else if(interactive)locationUnavailable();
                });
                timer.postDelayed(()->{if(pendingLocation==signal){stopLocation();if(interactive)locationUnavailable();}},12000);
            }else{
                final android.location.LocationListener listener=new android.location.LocationListener(){
                    public void onLocationChanged(Location value){if(legacyListener==this){stopLocation();useLocation(value);}}
                    public void onStatusChanged(String provider,int status,android.os.Bundle extras){}
                    public void onProviderEnabled(String provider){}
                    public void onProviderDisabled(String provider){}
                };
                legacyListener=listener;
                location.requestSingleUpdate(provider,listener,Looper.getMainLooper());
                timer.postDelayed(()->{if(legacyListener==listener){stopLocation();if(interactive)locationUnavailable();}},12000);
            }
        }catch(RuntimeException ex){stopLocation();if(interactive)locationUnavailable();}
    }

    private void useLocation(Location value){
        prefs.edit().putLong("weatherLocationAt",System.currentTimeMillis()).apply();
        save("Cihaz Konumu",String.format(Locale.ROOT,"%.2f",value.getLatitude()),
            String.format(Locale.ROOT,"%.2f",value.getLongitude()),true);
    }

    private void cityInput(){
        EditText input=new EditText(activity);
        input.setSingleLine();input.setHint("Örn. Elazığ, Ankara, Berlin");
        new AlertDialog.Builder(activity).setTitle("Şehir Belirle").setView(input)
            .setPositiveButton("Ara",(d,i)->search(input.getText().toString().trim()))
            .setNegativeButton("Vazgeç",null).show();
    }

    private void search(String query){
        if(query.length()<2){Toast.makeText(activity,"En az iki harf yaz.",Toast.LENGTH_SHORT).show();return;}
        worker.execute(()->{
            JSONArray results=null;
            try{
                results=new JSONObject(Library.read("https://geocoding-api.open-meteo.com/v1/search?count=6&language=tr&name="
                    +URLEncoder.encode(query,"UTF-8"))).optJSONArray("results");
            }catch(Exception ignored){}
            JSONArray matches=results;
            activity.runOnUiThread(()->{
                if(closed||activity.isFinishing())return;
                if(matches==null||matches.length()==0){
                    new AlertDialog.Builder(activity).setMessage("Şehir bulunamadı veya bağlantı kurulamadı.")
                        .setPositiveButton("Tekrar Ara",(d,i)->cityInput()).setNegativeButton("Kapat",null).show();
                    return;
                }
                String[] labels=new String[matches.length()];
                for(int i=0;i<labels.length;i++){
                    JSONObject city=matches.optJSONObject(i);
                    labels[i]=city.optString("name")+" · "+city.optString("admin1")+" · "+city.optString("country");
                }
                new AlertDialog.Builder(activity).setTitle("Şehir Seç").setItems(labels,(d,i)->{
                    stopLocation();
                    JSONObject city=matches.optJSONObject(i);
                    save(city.optString("name"),Double.toString(city.optDouble("latitude")),
                        Double.toString(city.optDouble("longitude")),false);
                }).setNegativeButton("Vazgeç",null).show();
            });
        });
    }

    private void save(String name,String latitude,String longitude,boolean automatic){
        if(prefs.getBoolean("weatherAuto",false)==automatic && Float.parseFloat(latitude)==prefs.getFloat("wxLat",38.68f)
            && Float.parseFloat(longitude)==prefs.getFloat("wxLon",39.22f) && name.equals(prefs.getString("wxCity","Elazığ")))return;
        SharedPreferences.Editor editor=prefs.edit().putBoolean("weatherAuto",automatic).putString("wxCity",name)
            .putFloat("wxLat",Float.parseFloat(latitude)).putFloat("wxLon",Float.parseFloat(longitude)).remove("weatherForecast").remove("weatherTime");
        if(!automatic)editor.putString("weatherManualName",name).putString("weatherManualLat",latitude).putString("weatherManualLon",longitude);
        editor.apply();
        if(panel!=null)panel.reload();
    }
}
