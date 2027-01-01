package com.zorlu.salon;

import android.content.Context;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import org.json.JSONObject;

record PlaylistOptions(String format,String customAgent,boolean enabled,int updateHours,int archiveType,
                       int archiveDays,boolean loadEpg,boolean allEpg) {
    static final String DEFAULT_AGENT="ZORLUIPTV-Salon";
    static final String[] FORMATS={"MPEG-TS (.ts)","HLS (.m3u8)"};
    static final String[] UPDATES={"Elle","6 saatte bir","12 saatte bir","Her gün","3 günde bir","Haftada bir"};
    static final int[] HOURS={0,6,12,24,72,168};
    static final String[] ARCHIVES={"Otomatik","M3U arşiv bağlantısı","Xtream arşivi","Kapalı"};
    static final String[] DURATIONS={"Otomatik","1 gün","2 gün","3 gün","7 gün","14 gün"};
    static final int[] DAYS={0,1,2,3,7,14};
    static final PlaylistOptions DEFAULTS=new PlaylistOptions("","",true,24,0,0,true,true);

    PlaylistOptions {
        if(!"ts".equals(format)&&!"m3u8".equals(format))format="";
        if(customAgent==null||customAgent.length()>256||customAgent.chars().anyMatch(c->c<32||c>126))customAgent="";
        if(indexOf(HOURS,updateHours)<0)updateHours=24;
        if(archiveType<0||archiveType>=ARCHIVES.length)archiveType=0;
        if(indexOf(DAYS,archiveDays)<0)archiveDays=0;
    }
    static int indexOf(int[] values,int value){
        for(int i=0;i<values.length;i++)if(values[i]==value)return i;
        return -1;
    }
    String userAgent(){return customAgent.isBlank()?DEFAULT_AGENT:customAgent;}
    long refreshInterval(){return updateHours*3600000L;}
    int effectiveDays(int sourceDays){return archiveDays==0?sourceDays:sourceDays>0?Math.min(archiveDays,sourceDays):archiveDays;}
    static PlaylistOptions from(JSONObject json){
        if(json==null)return DEFAULTS;
        return new PlaylistOptions(json.optString("format"),json.optString("agent"),json.optBoolean("enabled",true),
            json.optInt("hours",24),json.optInt("archiveType",0),json.optInt("archiveDays",0),
            json.optBoolean("loadEpg",true),json.optBoolean("allEpg",true));
    }
    JSONObject json() throws org.json.JSONException {
        return new JSONObject().put("format",format).put("agent",customAgent).put("enabled",enabled)
            .put("hours",updateHours).put("archiveType",archiveType).put("archiveDays",archiveDays)
            .put("loadEpg",loadEpg).put("allEpg",allEpg);
    }
    static DefaultMediaSourceFactory mediaFactory(Context context,Library.Source source){
        var http=new DefaultHttpDataSource.Factory().setUserAgent(source==null?DEFAULT_AGENT:source.options().userAgent());
        return new DefaultMediaSourceFactory(new DefaultDataSource.Factory(context,http));
    }
}
