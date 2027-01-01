package com.zorlu.salon;

import android.content.Context;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

final class SalonLanguage {
    static final String[] CODES={"tr","en","de","es","fr","ar","ru"};
    static final String[] NAMES={"Türkçe","English","Deutsch","Español","Français","العربية","Русский"};
    private static Map<String,String[]> translations;
    private SalonLanguage(){}

    static int currentIndex(Context context){
        String code=context.getSharedPreferences("salon",Context.MODE_PRIVATE).getString("language","tr");
        for(int i=0;i<CODES.length;i++)if(CODES[i].equals(code))return i;
        return 0;
    }
    static String currentName(Context context){return NAMES[currentIndex(context)];}
    static String[] options(Context context,String[] values){
        String[] translated=new String[values.length];
        for(int i=0;i<values.length;i++)translated[i]=text(context,values[i]);
        return translated;
    }
    static String text(Context context,String value){
        int language=currentIndex(context);
        if(language==0||value.isEmpty())return value;
        Map<String,String[]> dictionary=dictionary(context);
        String[] row=dictionary.get(value);
        if(row!=null)return row[language];
        int separator=value.indexOf("  ·  ");
        if(separator>0)return text(context,value.substring(0,separator))+"  ·  "+text(context,value.substring(separator+5));
        return value;
    }
    private static synchronized Map<String,String[]> dictionary(Context context){
        if(translations!=null)return translations;
        Map<String,String[]> result=new HashMap<>();
        try(var input=context.getAssets().open("ui-languages.tsv");
            var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))){
            for(String line;(line=reader.readLine())!=null;){
                String[] values=line.split("\t",-1);
                if(values.length==CODES.length)result.put(values[0],values);
            }
        }catch(java.io.IOException error){
            android.util.Log.w("SalonLanguage","Could not load UI translations",error);
        }
        translations=result;
        return result;
    }
}
