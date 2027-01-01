package com.zorlu.salon;

import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class SalonBackup {
    private static final int MAX_BYTES=4*1024*1024;
    private static final String FORMAT="com.zorlu.salon.settings";
    private static final Set<String> INTEGERS=Set.of("scoreSize","scoreFade","scoreSpeed","scoreFont","ringColor","ringWidth","introMute","lowPower","autoNext","showScores","showMarket","autoDownloadAppUpdates","autoPlayerCheck","favOrder","themeIndex","defaultScale","liveEngine","vodEngine",
        "phonePlaybackOrientation","textSize","windowScale","decoderMode","seekStep","bufferSize","infoDuration",
        "clockLive","clockFilm","clockSeries","clockPosition","liveQuality","vodQuality","showChannelNumbers");
    private static final Set<String> BOOLEANS=Set.of("homeTools","homeStats","homeResume","goalAlerts","blueTheme","defaultHardwareDecode","hideAdult",
        "hideInitialSubtitles","largeText");
    private static final Set<String> STRINGS=Set.of("teams","address","user","password","guide","deviceMode",
        "profiles","pinHash","pinSalt","language","listName","playlistOptions");
    private SalonBackup(){}

    private static String type(String key){
        if(key.equals("scoreX")||key.equals("scoreY"))return "ratio";
        if(INTEGERS.contains(key))return "int";
        if(BOOLEANS.contains(key))return "bool";
        if(STRINGS.contains(key)||key.startsWith("epg.")||key.startsWith("programmeReminders.")||key.startsWith("playlistDraft."))return "text";
        if(key.equals("watchMarket")||key.startsWith("favourites."))return "set";
        if(key.startsWith("recentLive."))return "text";
        if(key.startsWith("history."))return key.indexOf('.',8)>=0?"long":"text";
        return "";
    }
    static void write(SharedPreferences preferences,OutputStream output) throws Exception {
        JSONObject entries=new JSONObject();
        for(var entry:preferences.getAll().entrySet()){
            String type=type(entry.getKey());
            if(type.isEmpty())continue;
            Object value=entry.getValue();
            entries.put(entry.getKey(),value instanceof Set<?> set?new JSONArray(set):value);
        }
        byte[] bytes=new JSONObject().put("format",FORMAT).put("version",1)
            .put("preferences",entries).toString(2).getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES)throw new java.io.IOException("Backup is too large");
        output.write(bytes);
    }
    static android.content.SharedPreferences.Editor prepare(SharedPreferences preferences,InputStream input) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] block=new byte[8192];
        for(int count;(count=input.read(block))!=-1;){
            if(bytes.size()+count>MAX_BYTES)throw new java.io.IOException("Backup is too large");
            bytes.write(block,0,count);
        }
        JSONObject document=new JSONObject(new String(bytes.toByteArray(),StandardCharsets.UTF_8));
        if(!FORMAT.equals(document.getString("format"))||document.getInt("version")!=1)
            throw new java.io.IOException("Unsupported backup");
        JSONObject entries=document.getJSONObject("preferences");
        SharedPreferences.Editor restore=preferences.edit();
        for(String key:preferences.getAll().keySet())if(!type(key).isEmpty())restore.remove(key);
        for(Iterator<String> keys=entries.keys();keys.hasNext();){
            String key=keys.next();
            Object raw=entries.get(key);
            switch(type(key)){
                case "ratio" -> {if(!(raw instanceof Number n)||!(n.doubleValue()>=0&&n.doubleValue()<=1))throw invalid();restore.putFloat(key,n.floatValue());}
                case "int" -> {if(!(raw instanceof Integer))throw invalid();restore.putInt(key,entries.getInt(key));}
                case "long" -> {if(!(raw instanceof Integer||raw instanceof Long))throw invalid();restore.putLong(key,entries.getLong(key));}
                case "bool" -> {if(!(raw instanceof Boolean))throw invalid();restore.putBoolean(key,entries.getBoolean(key));}
                case "text" -> {if(!(raw instanceof String))throw invalid();restore.putString(key,entries.getString(key));}
                case "set" -> {
                    JSONArray array=entries.getJSONArray(key);
                    Set<String> values=new HashSet<>();
                    for(int i=0;i<array.length();i++){
                        if(!(array.get(i) instanceof String))throw invalid();
                        values.add(array.getString(i));
                    }
                    restore.putStringSet(key,values);
                }
                default -> {}
            }
        }
        return restore;
    }
    private static java.io.IOException invalid(){return new java.io.IOException("Invalid preference type");}
}

