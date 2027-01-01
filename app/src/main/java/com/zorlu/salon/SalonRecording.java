package com.zorlu.salon;

import android.app.*;
import android.content.*;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class SalonRecording extends Service {
    static final String STOP="com.zorlu.salon.STOP_RECORDING";
    static final String RESULT="projectionResult", CONSENT="projectionConsent", TITLE="title";
    private static volatile boolean running;
    private static final String NOTIFICATIONS="salon-screen-recording";
    private HandlerThread thread;
    private Handler worker;
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaRecorder recorder;
    private File temporary, output;
    private boolean started, ended;
    private SalonRecordingAudio audio;
    private long videoBegan;

    static boolean active(){return running;}
    static File directory(Context context){return new File(context.getFilesDir(),"recordings");}

    @Override public void onCreate(){
        super.onCreate();
        thread=new HandlerThread("SalonScreenRecorder");
        thread.start();worker=new Handler(thread.getLooper());
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(NOTIFICATIONS,"Ekran Kaydı",NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(intent.getAction())){
            worker.post(()->finishRecording(true));return START_NOT_STICKY;
        }
        if(running)return START_NOT_STICKY;
        Intent stop=new Intent(this,SalonRecording.class).setAction(STOP);
        PendingIntent action=PendingIntent.getService(this,1,stop,PendingIntent.FLAG_IMMUTABLE);
        Notification notice=new Notification.Builder(this,NOTIFICATIONS)
            .setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("ZORLUIPTV ekran kaydı")
            .setContentText("Kayıt devam ediyor").setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Kaydı Durdur",action).build()).build();
        startForeground(412,notice);
        running=true;
        worker.post(()->startRecording(intent));
        return START_NOT_STICKY;
    }
    @SuppressWarnings("deprecation")
    private void startRecording(Intent request){
        try{
            Intent consent=request.getParcelableExtra(CONSENT);
            if(consent==null)throw new IllegalArgumentException("Missing screen capture consent");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(
                request.getIntExtra(RESULT,Activity.RESULT_CANCELED),consent);
            if(projection==null)throw new IllegalStateException("Screen capture unavailable");
            projection.registerCallback(new MediaProjection.Callback(){
                @Override public void onStop(){finishRecording(true);}
            },worker);
            var metrics=getResources().getDisplayMetrics();
            int width=metrics.widthPixels,height=metrics.heightPixels;
            double scale=Math.min(1,1280.0/Math.max(width,height));
            width=Math.max(2,((int)(width*scale)/2)*2);
            height=Math.max(2,((int)(height*scale)/2)*2);
            File folder=directory(this);
            if(!folder.isDirectory()&&!folder.mkdirs())throw new java.io.IOException("Cannot create recordings directory");
            String label=request.getStringExtra(TITLE);
            String safe=label==null?"Ekran":label.replaceAll("[^\\p{L}\\p{N} ._-]","_").trim();
            if(safe.isEmpty())safe="Ekran";
            safe=safe.substring(0,Math.min(36,safe.length()));
            String stamp=new SimpleDateFormat("yyyy-MM-dd HH-mm-ss-SSS",Locale.ROOT).format(new Date());
            output=new File(folder,safe+" · "+stamp+".mp4");
            temporary=new File(folder,output.getName()+".part");
            recorder=new MediaRecorder();
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(temporary.getAbsolutePath());
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width,height);
            recorder.setVideoFrameRate(25);
            recorder.setVideoEncodingBitRate(3500000);
            recorder.setOnErrorListener((instance,what,extra)->worker.post(()->finishRecording(false)));
            recorder.prepare();
            display=projection.createVirtualDisplay("ZORLUIPTV",width,height,metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,recorder.getSurface(),null,worker);
            if(display==null)throw new IllegalStateException("Virtual display unavailable");
            recorder.start();started=true;videoBegan=System.nanoTime();
            if(Build.VERSION.SDK_INT>=29&&checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED){
                try{audio=new SalonRecordingAudio(projection,new File(folder,output.getName()+".aac.part"));audio.start();}
                catch(RuntimeException error){Log.w("SalonRecording","Could not start playback audio capture",error);}
            }
            notifyUser("Ekran kaydı başladı.");
            Log.i("SalonRecording","Recording started");
        }catch(Exception failure){
            Log.w("SalonRecording","Recording start failed",failure);
            finishRecording(false);
        }
    }
    private void finishRecording(boolean save){
        if(ended)return;
        ended=true;
        boolean valid=started&&save;
        if(recorder!=null&&started){
            try{recorder.stop();}catch(RuntimeException error){valid=false;Log.w("SalonRecording","Recording could not be finalized",error);}
        }
        boolean hasAudio=audio!=null&&audio.stop();
        if(display!=null){display.release();display=null;}
        if(recorder!=null){recorder.release();recorder=null;}
        if(projection!=null){projection.stop();projection=null;}
        boolean withAudio=valid&&hasAudio&&audio.mux(temporary,output,videoBegan);
        boolean saved=withAudio||(valid&&temporary!=null&&temporary.length()>0&&temporary.renameTo(output));
        if(temporary!=null&&temporary.exists())temporary.delete();
        if(audio!=null){audio.cleanup();audio=null;}
        running=false;
        if(saved)Log.i("SalonRecording",withAudio?"Recording saved with playback audio":"Recording saved without playback audio");
        notifyUser(saved?(withAudio?"Sesli ekran kaydı kaydedildi.":"Ekran kaydı sessiz olarak kaydedildi."):"Ekran kaydı kaydedilemedi.");
        new Handler(Looper.getMainLooper()).post(()->{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
    }
    private void notifyUser(String message){
        new Handler(Looper.getMainLooper()).post(()->Toast.makeText(this,message,Toast.LENGTH_SHORT).show());
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onDestroy(){
        worker.post(()->{if(!ended)finishRecording(true);thread.quitSafely();});
        super.onDestroy();
    }
}