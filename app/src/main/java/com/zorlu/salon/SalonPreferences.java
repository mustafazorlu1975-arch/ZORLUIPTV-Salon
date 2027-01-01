package com.zorlu.salon;

import java.util.*;

final class SalonPreferences {
    static String folded(String text){
        return java.text.Normalizer.normalize(text.replace('ı','i'),java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}+","").toLowerCase(Locale.ROOT).trim();
    }
    static boolean follows(String teams,String name){
        String club=folded(name);
        for(String token:teams.split("[,;]")){
            String value=folded(token);
            if(!value.isEmpty()&&club.contains(value))return true;
        }
        return false;
    }
    static boolean scored(Integer previous,int current){
        return previous!=null&&current>previous;
    }
    static <T> List<T> order(List<T> list,int mode,java.util.function.Function<T,String> title){
        if(mode==1||mode==2){
            Comparator<T> sort=Comparator.comparing(title,java.text.Collator.getInstance(Locale.forLanguageTag("tr-TR")));
            list.sort(mode==1?sort:sort.reversed());
        }else if(mode==3)Collections.reverse(list);
        return list;
    }
}
