package com.zorlu.salon;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

final class SalonUpdate {
    static final int INSTALL_PERMISSION=430;
    private static final String TITLE="Uygulama Güncellemesi";
    private static final String REPO="mustafazorlu1975-arch/ZORLUIPTV-Salon";
    private static final String LATEST="https://api.github.com/repos/"+REPO+"/releases/latest";
    // The existing TCL installation uses the legacy TV signing certificate.
    private static final String LEGACY_CERT="7f7fb531668ab3390b140cd26f87df3a71bc5f8b0436f9c0030e6a6881fcf507";
    private static final long MAX_APK=512L*1024*1024;
    private static final Pattern VERSION=Pattern.compile("v?([0-9]{1,6})\\.([0-9]{1,6})\\.([0-9]{1,6})");
    private static final String APK_TYPE="application/vnd.android.package-archive";
    private static final Set<String> ASSET_HOSTS=new HashSet<>(Arrays.asList(
        "github.com","release-assets.githubusercontent.com","objects.githubusercontent.com"));
    private record Release(String version,String url,long size,String digest) {}

    private final SalonActivity activity;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private ProgressDialog progress;
    private Future<?> job;
    private File installerFile;
    private boolean closed;

    SalonUpdate(SalonActivity activity){this.activity=activity;}

    void checkAtStartup(Runnable ready,boolean autoDownload){
        if(progress!=null||closed)return;
        ProgressDialog dialog=progress("Yeni sürüm kontrol ediliyor…",false,true);
        job=worker.submit(()->{
            Release release=null;
            try{release=latest(installed());}
            catch(Exception failure){android.util.Log.w("SalonUpdate","Startup check failed",failure);}
            Release available=release;
            finish(dialog,()->{
                if(available==null){ready.run();return;}
                if(autoDownload){
                    ready.run();
                    download(available);
                    return;
                }
                new AlertDialog.Builder(activity).setTitle(tr("Yeni Güncelleme Var"))
                    .setMessage(tr("Yeni sürüm")+" "+available.version())
                    .setNegativeButton(tr("Sonra Güncelle"),(sheet,button)->ready.run())
                    .setPositiveButton(tr("Güncelle"),(sheet,button)->{
                        ready.run();
                        download(available);
                    }).setOnCancelListener(sheet->ready.run()).show();
            });
        });
    }

    private static String playerVersion(String host,String path)throws IOException{
        var c=open("https://"+host+path+"/maven-metadata.xml",Collections.singleton(host),"*/*");
        try(var in=c.getInputStream()){
            var bytes=new ByteArrayOutputStream();
            byte[] buf=new byte[4096];
            for(int n;(n=in.read(buf))!=-1;){
                if(bytes.size()+n>524288)throw new IOException("Metadata too large");
                bytes.write(buf,0,n);
            }
            return PlayerVersions.latest(bytes.toString("UTF-8"));
        }finally{c.disconnect();}
    }
    void autoPlayers(){
        var prefs=activity.getSharedPreferences("salon",0);
        if(closed||prefs.getInt("autoPlayerCheck",0)!=1)return;
        long now=System.currentTimeMillis(),last=prefs.getLong("playerCheckedAt",0);
        if(now>=last&&now-last<86400000L)return;
        prefs.edit().putLong("playerCheckedAt",now).apply();
        worker.submit(()->inspectPlayers(null));
    }
    void checkPlayers(){
        if(closed||progress!=null)return;
        var dialog=progress("Oynatıcı sürümleri denetleniyor…",false);
        job=worker.submit(()->inspectPlayers(dialog));
    }
    private void inspectPlayers(ProgressDialog dialog){
        String[][] sources={
            {"Media3",BuildConfig.MEDIA3_VERSION,"dl.google.com","/dl/android/maven2/androidx/media3/media3-exoplayer"},
            {"LibVLC",BuildConfig.VLC_VERSION,"repo.maven.apache.org","/maven2/org/videolan/android/libvlc-all"}};
        StringBuilder report=new StringBuilder(),updates=new StringBuilder();
        for(String[] s:sources){
            if(Thread.currentThread().isInterrupted())return;
            report.append(s[0]).append(" ").append(s[1]);
            try{
                String v=playerVersion(s[2],s[3]);
                if(PlayerVersions.rank(v)>PlayerVersions.rank(s[1])){
                    report.append(" → ").append(v);
                    updates.append(s[0]).append(" ").append(v).append(" ");
                }else report.append(" · Güncel");
            }catch(Exception e){report.append(" · Denetlenemedi");}
            report.append("\n");
        }
        if(dialog==null){
            if(updates.length()>0)activity.runOnUiThread(()->{
                if(!closed&&!activity.isFinishing()&&!activity.isDestroyed()&&activity.getSharedPreferences("salon",0).getInt("autoPlayerCheck",0)==1)
                    android.widget.Toast.makeText(activity,"Yeni oynatıcı sürümü: "+updates,android.widget.Toast.LENGTH_LONG).show();
            });
        }else finish(dialog,()->new AlertDialog.Builder(activity).setTitle("Oynatıcı sürümleri")
            .setMessage(report+"\nYeni bileşenler uyumluluk testinden sonra uygulama güncellemesine eklenir.")
            .setPositiveButton(tr("Güncellemeyi Kontrol Et"),(d,w)->check())
            .setNegativeButton(tr("Kapat"),null).show());
    }
    void check(){
        if(progress!=null)return;
        ProgressDialog dialog=progress("Yeni sürüm kontrol ediliyor…",false);
        job=worker.submit(()->{
            try{
                PackageInfo installed=installed();
                Release release=latest(installed);
                finish(dialog,()->{
                    if(release==null){message("Uygulaman güncel. Kurulu sürüm "+installed.versionName+".");return;}
                    new AlertDialog.Builder(activity).setTitle(tr(TITLE))
                        .setMessage(tr("Yeni sürüm")+" "+release.version()+" · "+
                            String.format(Locale.getDefault(),"%.1f MB",release.size()/1048576.0))
                        .setNegativeButton(tr("Sonra Güncelle"),null)
                        .setPositiveButton(tr("Güncelle"),(sheet,button)->download(release)).show();
                });
            }catch(Exception failure){
                android.util.Log.w("SalonUpdate","Release check failed",failure);
                finish(dialog,()->message(failure instanceof NoCompatibleRelease
                    ?"Bu kurulum için imza uyumlu bir güncelleme paketi henüz yayımlanmadı."
                    :"Güncelleme kontrol edilemedi. Bağlantıyı kontrol edip tekrar dene."));
            }
        });
    }

    private Release latest(PackageInfo current) throws Exception{
        byte[] raw;
        HttpURLConnection connection=open(LATEST,Collections.singleton("api.github.com"),"application/vnd.github+json");
        try(var input=connection.getInputStream();var output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];
            for(int count;(count=input.read(buffer))!=-1;){
                if(Thread.currentThread().isInterrupted())throw new IOException("Release check cancelled");
                if(output.size()+count>2*1024*1024)throw new IOException("Release response exceeds the size limit");
                output.write(buffer,0,count);
            }
            raw=output.toByteArray();
        }finally{connection.disconnect();}

        JSONObject release=new JSONObject(new String(raw,StandardCharsets.UTF_8));
        String tag=release.getString("tag_name");
        if(compareVersions(tag,current.versionName)<=0)return null;
        String version=tag.startsWith("v")?tag.substring(1):tag;
        Signature[] currentSigners=signers(current);
        boolean legacy=currentSigners!=null&&currentSigners.length==1&&LEGACY_CERT.equals(
            hex(MessageDigest.getInstance("SHA-256").digest(currentSigners[0].toByteArray())));
        String name="ZORLUIPTV-"+version+(legacy?"-Mevcut-Kurulum":"")+".apk";
        String url="https://github.com/"+REPO+"/releases/download/"+tag+"/"+name;
        var assets=release.getJSONArray("assets");
        for(int i=0;i<assets.length();i++){
            JSONObject asset=assets.getJSONObject(i);
            if(!name.equals(asset.optString("name"))||!"uploaded".equals(asset.optString("state")))continue;
            long size=asset.getLong("size");
            String digest=asset.optString("digest");
            if(size<=0||size>MAX_APK||!digest.matches("sha256:[0-9a-fA-F]{64}")||
                !url.equals(asset.optString("browser_download_url")))throw new IOException("Invalid APK metadata");
            return new Release(version,url,size,digest.substring(7));
        }
        throw new NoCompatibleRelease();
    }

    private static final class NoCompatibleRelease extends IOException {}

    static int compareVersions(String left,String right) throws IOException{
        var a=VERSION.matcher(left);
        var b=VERSION.matcher(right);
        if(!a.matches()||!b.matches())throw new IOException("Invalid release version");
        for(int i=1;i<=3;i++){
            int comparison=Integer.compare(Integer.parseInt(a.group(i)),Integer.parseInt(b.group(i)));
            if(comparison!=0)return comparison;
        }
        return 0;
    }

    private void download(Release release){
        if(progress!=null)return;
        ProgressDialog dialog=progress("Güncelleme indiriliyor…",true);
        job=worker.submit(()->{
            try{
                File file=downloadFile(release,percent->activity.runOnUiThread(()->{
                    if(progress==dialog)dialog.setProgress(percent);
                }));
                finish(dialog,()->{
                    installerFile=file;
                    new AlertDialog.Builder(activity).setTitle(tr(TITLE))
                        .setMessage(tr("Güncelleme doğrulandı. Kurulumu Android ekranında onayla."))
                        .setNegativeButton(tr("Daha Sonra"),null)
                        .setPositiveButton(tr("Kur"),(sheet,button)->requestInstall()).show();
                });
            }catch(Exception failure){
                android.util.Log.w("SalonUpdate","Update download failed",failure);
                finish(dialog,()->message("Güncelleme indirilemedi veya doğrulanamadı. Tekrar dene."));
            }
        });
    }

    private File downloadFile(Release release,IntConsumer report) throws Exception{
        File directory=new File(activity.getCacheDir(),"updates");
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create update directory");
        File temporary=File.createTempFile("update-",".apk",directory);
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            HttpURLConnection connection=open(release.url(),ASSET_HOSTS,"application/octet-stream");
            long received=0;
            int progress=-1;
            try(var input=connection.getInputStream();var output=new FileOutputStream(temporary)){
                byte[] buffer=new byte[65536];
                for(int count;(count=input.read(buffer))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new IOException("Download cancelled");
                    received+=count;
                    if(received>release.size())throw new IOException("APK larger than declared");
                    output.write(buffer,0,count);
                    digest.update(buffer,0,count);
                    int percent=(int)(100*received/release.size());
                    if(percent!=progress){report.accept(percent);progress=percent;}
                }
            }finally{connection.disconnect();}

            if(received!=release.size()||!release.digest().equalsIgnoreCase(hex(digest.digest())))throw new IOException("APK digest mismatch");
            PackageInfo current=installed();
            PackageInfo update=activity.getPackageManager().getPackageArchiveInfo(temporary.getAbsolutePath(),signatureFlag());
            if(update==null||!current.packageName.equals(update.packageName)||
                versionCode(update)<=versionCode(current)||!release.version().equals(update.versionName)||
                !sameSigners(current,update))throw new IOException("APK package or signature mismatch");
            if(Thread.currentThread().isInterrupted())throw new IOException("Download cancelled");
            File ready=new File(directory,"ZORLUIPTV-Guncelleme.apk");
            if(!temporary.renameTo(ready))throw new IOException("Cannot stage verified APK");
            activity.snapshotForUpdate();
            return ready;
        }finally{
            if(temporary.isFile())temporary.delete();
        }
    }

    private static HttpURLConnection open(String address,Set<String> hosts,String accept) throws IOException{
        URL url=new URL(address);
        for(int redirect=0;redirect<6;redirect++){
            if(!"https".equals(url.getProtocol())||!hosts.contains(url.getHost())||url.getUserInfo()!=null||
                (url.getPort()!=-1&&url.getPort()!=443))throw new IOException("Unexpected update host");
            var connection=(HttpURLConnection)url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("User-Agent","ZORLUIPTV Android Updater");
            connection.setRequestProperty("Accept",accept);
            final int status;
            try{status=connection.getResponseCode();}
            catch(IOException error){connection.disconnect();throw error;}
            if(status==200)return connection;
            String location=connection.getHeaderField("Location");
            connection.disconnect();
            if(status<300||status>=400||location==null)throw new IOException("Update server returned HTTP "+status);
            url=new URL(url,location);
        }
        throw new IOException("Too many update redirects");
    }

    private PackageInfo installed() throws PackageManager.NameNotFoundException{
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(),signatureFlag());
    }

    private static int signatureFlag(){
        return Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
    }
    private static long versionCode(PackageInfo info){
        return Build.VERSION.SDK_INT>=28?info.getLongVersionCode():info.versionCode;
    }
    private static Signature[] signers(PackageInfo info){
        if(Build.VERSION.SDK_INT>=28)return info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
        return info.signatures;
    }
    private static String hex(byte[] bytes){
        StringBuilder value=new StringBuilder(bytes.length*2);
        for(byte item:bytes){
            value.append(Character.forDigit((item&0xff)>>>4,16));
            value.append(Character.forDigit(item&15,16));
        }
        return value.toString();
    }
    private static boolean sameSigners(PackageInfo first,PackageInfo second){
        Signature[] a=signers(first),b=signers(second);
        return a!=null&&b!=null&&a.length>0&&a.length==b.length&&
            new HashSet<>(Arrays.asList(a)).equals(new HashSet<>(Arrays.asList(b)));
    }

    private void requestInstall(){
        if(installerFile==null||!installerFile.isFile()){message("Kurulum dosyası bulunamadı. Güncellemeyi tekrar indir.");return;}
        if(activity.getPackageManager().canRequestPackageInstalls()){launchInstaller();return;}
        new AlertDialog.Builder(activity).setTitle(tr(TITLE))
            .setMessage(tr("Android’de ZORLUIPTV için bu kaynaktan yüklemeye izin ver, ardından geri dön."))
            .setNegativeButton(tr("Vazgeç"),null)
            .setPositiveButton(tr("Android Ayarları"),(sheet,button)->{
                try{
                    activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package",activity.getPackageName(),null)),INSTALL_PERMISSION);
                }catch(RuntimeException error){launchInstaller();}
            }).show();
    }

    void installAfterPermission(){
        if(installerFile==null)return;
        if(activity.getPackageManager().canRequestPackageInstalls())launchInstaller();
        else message("Android yükleme izni verilmedi.");
    }

    private void launchInstaller(){
        try{
            Uri uri=FileProvider.getUriForFile(activity,activity.getPackageName()+".updates",installerFile);
            activity.startActivity(new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri,APK_TYPE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(RuntimeException error){message("Android kurulum ekranı açılamadı.");}
    }

    private ProgressDialog progress(String label,boolean download){return progress(label,download,false);}
    private ProgressDialog progress(String label,boolean download,boolean required){
        ProgressDialog dialog=new ProgressDialog(activity);
        dialog.setTitle(tr(TITLE));
        dialog.setMessage(tr(label));
        if(download){dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);dialog.setMax(100);}
        else dialog.setIndeterminate(true);
        dialog.setCancelable(!required);
        if(!required)dialog.setButton(AlertDialog.BUTTON_NEGATIVE,tr("Vazgeç"),(sheet,button)->cancel());
        dialog.setOnCancelListener(sheet->cancel());
        progress=dialog;
        dialog.show();
        return dialog;
    }

    private void cancel(){
        if(job!=null){job.cancel(true);job=null;}
        if(progress!=null){progress.dismiss();progress=null;}
    }

    private void finish(ProgressDialog dialog,Runnable action){
        activity.runOnUiThread(()->{
            if(closed||progress!=dialog||activity.isFinishing()||activity.isDestroyed())return;
            progress=null;
            job=null;
            dialog.dismiss();
            action.run();
        });
    }

    private String tr(String value){return SalonLanguage.text(activity,value);}
    private void message(String value){
        new AlertDialog.Builder(activity).setTitle(tr(TITLE)).setMessage(tr(value)).setPositiveButton(tr("Kapat"),null).show();
    }
    void close(){closed=true;cancel();worker.shutdownNow();}
}

