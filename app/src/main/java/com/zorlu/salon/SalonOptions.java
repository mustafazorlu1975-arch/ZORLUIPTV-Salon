package com.zorlu.salon;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Rational;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo;
import java.util.Comparator;
import java.util.stream.Collectors;

final class SalonOptions {
    static final String[] SCALES={"Sığdır","Doldur","Zoom","Orijinal","4:3","16:9","21:9"};
    static final String[] BUFFERS={"En küçük","Küçük","Orta","Büyük","Çok büyük"};
    static final String[] DECODERS={"Sadece donanım","Donanım tercih et","Sadece donanım (multimedya tünelleme)",
        "Donanım tercih et (multimedya tünelleme)","Sadece yazılım","Yazılım tercih et"};
    static final String[] TEXT_SIZES={"En küçük","Küçük","Normal","Orta","Büyük","Çok büyük"};
    static final String[] SEEK_LABELS={"10 saniye","20 saniye","30 saniye","45 saniye","1 dakika"};
    static final int[] SEEK_SECONDS={10,20,30,45,60};
    static final int[] INFO_SECONDS={1,3,5,7};
    static final int[] SLEEP_MINUTES={0,15,30,45,60,90,120};
    static final String[] SLEEP_LABELS={"Kapalı","15 dakika","30 dakika","45 dakika","1 saat","1 saat 30 dakika","2 saat"};
    static final String[] CLOCK_MODES={"Kapalı","Her zaman","Bilgi paneli göründüğünde"};
    static final String[] CLOCK_POSITIONS={"Sağda","Solda","Ortada"};
    private static final float[] TEXT_FACTORS={0.80f,0.90f,1f,1.08f,1.16f,1.25f};
    private static final int[] MAX_BUFFER_MS={5000,15000,35000,55000,90000};
    private static final int[] VLC_CACHE_MS={300,600,1050,2500,5000};

    private SalonOptions(){}

    static int option(SharedPreferences preferences,String key,int fallback,int count){
        int value=preferences.getInt(key,fallback);
        return value>=0&&value<count?value:fallback;
    }
    static float textFactor(SharedPreferences preferences){
        if(preferences==null)return 1f;
        return TEXT_FACTORS[option(preferences,"textSize",preferences.getBoolean("largeText",false)?3:2,TEXT_FACTORS.length)];
    }
    static int decoder(SharedPreferences preferences){
        return option(preferences,"decoderMode",preferences.getBoolean("defaultHardwareDecode",true)?1:4,DECODERS.length);
    }
    static int buffer(SharedPreferences preferences){return option(preferences,"bufferSize",2,BUFFERS.length);}
    static int vlcCache(int level,boolean live){return live?VLC_CACHE_MS[level]:VLC_CACHE_MS[level]*2;}
    static DefaultLoadControl loadControl(int level){return loadControl(level,false);}
    static DefaultLoadControl loadControl(int level,boolean live){
        int max=MAX_BUFFER_MS[level];
        return new DefaultLoadControl.Builder()
            .setBufferDurationsMs(max/2,max,live?Math.min(500,VLC_CACHE_MS[level]):VLC_CACHE_MS[level],VLC_CACHE_MS[level]*2)
            .setPrioritizeTimeOverSizeThresholds(level>=3).build();
    }
    static boolean tunneling(int decoder){return decoder==2||decoder==3;}
    static boolean strictHardware(int decoder){return decoder==0||decoder==2;}
    static DefaultRenderersFactory renderers(Context context,int decoder){
        int extensionMode=switch(decoder){
            case 0,2 -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF;
            case 4,5 -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER;
            default -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON;
        };
        return new DefaultRenderersFactory(context).setEnableDecoderFallback(true)
            .setExtensionRendererMode(extensionMode)
            .setMediaCodecSelector((mime,secure,tunnel)->{
                var codecs=MediaCodecSelector.DEFAULT.getDecoderInfos(mime,secure,tunnel);
                if(strictHardware(decoder))
                    return codecs.stream().filter(codec->codec.hardwareAccelerated).collect(Collectors.toList());
                if(decoder==4)return codecs.stream().filter(codec->codec.softwareOnly).collect(Collectors.toList());
                return codecs.stream().sorted(decoder==5
                    ?Comparator.comparing(codec->!codec.softwareOnly)
                    :Comparator.comparing(codec->!codec.hardwareAccelerated)).collect(Collectors.toList());
            });
    }
    static DefaultTrackSelector trackSelector(Context context,int decoder,boolean hideSubtitles){
        DefaultTrackSelector selector=decoder==2?new RequiredTunnelSelector(context):new DefaultTrackSelector(context);
        selector.setParameters(selector.buildUponParameters().setTunnelingEnabled(tunneling(decoder))
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,hideSubtitles));
        return selector;
    }
    private static final class RequiredTunnelSelector extends DefaultTrackSelector {
        RequiredTunnelSelector(Context context){super(context);}
        @Override protected void selectAllTracks(ExoTrackSelection.Definition[] tracks,MappedTrackInfo info,
            int[][][] supports,int[] adaptation,Parameters parameters) throws ExoPlaybackException {
            super.selectAllTracks(tracks,info,supports,adaptation,parameters);
            boolean audio=false,video=false;
            for(int renderer=0;renderer<tracks.length;renderer++){
                var selection=tracks[renderer];
                if(selection==null)continue;
                int type=info.getRendererType(renderer);
                if(type!=androidx.media3.common.C.TRACK_TYPE_VIDEO&&type!=androidx.media3.common.C.TRACK_TYPE_AUDIO)continue;
                int group=info.getTrackGroups(renderer).indexOf(selection.group);
                for(int track:selection.tracks){
                    if(RendererCapabilities.getTunnelingSupport(supports[renderer][group][track])
                        !=RendererCapabilities.TUNNELING_SUPPORTED)throw unsupportedTunnel();
                }
                if(type==androidx.media3.common.C.TRACK_TYPE_VIDEO)video=true;else audio=true;
            }
            if(!audio||!video)throw unsupportedTunnel();
            return;
        }
        private ExoPlaybackException unsupportedTunnel(){
            return ExoPlaybackException.createForUnexpected(new IllegalStateException("Multimedya tünelleme desteklenmiyor"));
        }
    }
    static Rational aspect(int scale){
        return switch(scale){
            case 4 -> new Rational(4,3);
            case 5 -> new Rational(16,9);
            case 6 -> new Rational(21,9);
            default -> null;
        };
    }
}
