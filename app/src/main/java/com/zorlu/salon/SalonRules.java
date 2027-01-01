package com.zorlu.salon;
import java.util.Locale;

final class SalonRules {
    static String base(String title){
        return title.trim().toLowerCase(Locale.ROOT)
            .replaceFirst("(?i)(?:[\\s_\\-|(\\[]+(?:[248]k|(?:full\\s*|u|f)?hd|sd|(?:360|480|540|576|720|1080|1440|2160)p?)[)\\]]?)+$","").trim();
    }
    static boolean commercial(String title){
        return title.trim().matches("(?iu)^(?:reklam(?:lar| arası| kuşağı)?|advertisement|commercial break)(?:\\s*[-:•].*)?$");
    }
    static int period(int hour){return hour/6;}
    static int step(int index,int delta,int count){return count==0?-1:Math.floorMod(index+delta,count);}
}