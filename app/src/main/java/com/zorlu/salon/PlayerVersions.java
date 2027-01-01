package com.zorlu.salon;

import java.io.IOException;
import java.util.regex.Pattern;

final class PlayerVersions {
    private static final Pattern STABLE=Pattern.compile("<version>\\s*([0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6})\\s*</version>");
    static long rank(String v){
        long rank=0;
        for(String part:v.split("\\."))rank=rank*1000000+Long.parseLong(part);
        return rank;
    }
    static String latest(String xml)throws IOException{
        var versions=STABLE.matcher(xml);
        String best=null;
        while(versions.find()){
            String v=versions.group(1);
            if(best==null||rank(v)>rank(best))best=v;
        }
        if(best==null)throw new IOException("No stable version");
        return best;
    }
}
