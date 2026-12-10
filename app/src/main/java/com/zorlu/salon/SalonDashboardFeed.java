package com.zorlu.salon;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SalonDashboardFeed {
    private static final Locale TURKISH=Locale.forLanguageTag("tr-TR");
    private static final String RESULTS_URL="https://statisticsv2.iddaa.com/live-results?sportId=1&date=";
    private static final String NO_LIVE="Devam Eden Maçlar • Şu anda maç yok";
    private static final String NO_FINISHED="Biten Maçlar • Yayımlanmış sonuç yok";

    private SalonDashboardFeed(){}

    static String market() {
        String index="BIST 100 —", currency="USD —  EUR —";
        try {
        JSONObject response=new JSONObject(read("https://www.borsaistanbul.com/veriler.php?veriTuru=getPayChartData"));
        JSONArray indices=response.getJSONArray("data");
        for(int i=0;i<indices.length();i++){
            JSONObject indexData=indices.getJSONObject(i);
            if(!"XU100".equals(indexData.optString("symbol")))continue;
            JSONArray metrics=indexData.getJSONArray("metrics");
            JSONObject latest=null;
            for(int j=0;j<metrics.length();j++){
                JSONObject sample=metrics.getJSONObject(j);
                if(latest==null||sample.getString("createDatetime").compareTo(latest.getString("createDatetime"))>0)
                    latest=sample;
            }
            if(latest==null)break;
            NumberFormat format=NumberFormat.getNumberInstance(TURKISH);
            format.setMinimumFractionDigits(2);
            format.setMaximumFractionDigits(2);
            index="BIST 100 "+format.format(latest.getDouble("currentValue"));
            break;
        }
        } catch(Exception ignored) {}
        try {
            String rates=read("https://www.tcmb.gov.tr/kurlar/today.xml");
            currency="USD "+exchangeRate(rates,"USD")+"  EUR "+exchangeRate(rates,"EUR");
        } catch(Exception ignored) {}
        return index+"\n"+currency;
    }

    private static String exchangeRate(String xml,String code) throws Exception {
        Matcher currency=Pattern.compile("(?s)<Currency[^>]*Kod=\""+code+"\"[^>]*>(.*?)</Currency>").matcher(xml);
        if(!currency.find())throw new IOException("Kur bulunamadı");
        Matcher sale=Pattern.compile("<ForexSelling>([0-9.,]+)</ForexSelling>").matcher(currency.group(1));
        if(!sale.find())throw new IOException("Kur bulunamadı");
        NumberFormat format=NumberFormat.getNumberInstance(TURKISH);
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return format.format(Double.parseDouble(sale.group(1).replace(',','.')));
    }

    static String scores() throws Exception {
        return iddaaScores()[1];
    }

    private static String[] iddaaScores() throws Exception {
        SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd",TURKISH);
        date.setTimeZone(TimeZone.getTimeZone("Europe/Istanbul"));
        JSONObject response=new JSONObject(read(RESULTS_URL+date.format(new Date())));
        if(!response.optBoolean("isSuccess"))throw new IOException("İddaa sonuçları alınamadı");
        JSONObject data=response.getJSONObject("data"), scoreMap=data.optJSONObject("sc");
        JSONArray events=data.getJSONArray("events");
        ArrayList<String> live=new ArrayList<>(), finished=new ArrayList<>();
        for(int i=0;i<events.length();i++){
            JSONObject event=events.getJSONObject(i);
            int phase=event.optInt("phase",0);
            if(phase!=1&&phase!=2)continue;
            JSONObject score=scoreMap==null?null:scoreMap.optJSONObject(String.valueOf(event.optLong("eventId")));
            if(score==null)continue;
            JSONObject home=score.optJSONObject("ht"), away=score.optJSONObject("at");
            String homeName=event.optString("homeTeam"), awayName=event.optString("awayTeam");
            if(home==null||away==null||home.isNull("r")||away.isNull("r")
                ||homeName.isBlank()||awayName.isBlank())continue;
            String result=homeName+" "+home.getInt("r")+"–"+away.getInt("r")+" "+awayName;
            if(phase==1&&live.size()<8)live.add(result);
            if(phase==2&&finished.size()<8)finished.add(result);
        }
        return new String[]{live.isEmpty()?NO_LIVE:"Devam Eden Maçlar • "+String.join("   |   ",live),
            finished.isEmpty()?NO_FINISHED:"İddaa Bülteninde Biten Maçlar • "+String.join("   |   ",finished)};
    }

    private static String read(String url) throws IOException {
        HttpURLConnection connection=(HttpURLConnection)new URL(url).openConnection();
        connection.setRequestProperty("User-Agent","Mozilla/5.0 (Android TV; Zorlu IPTV)");
        if(url.contains("iddaa.com"))connection.setRequestProperty("Origin","https://www.iddaa.com");
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(6000);
        try(InputStream input=connection.getInputStream()){
            String type=connection.getContentType();
            Matcher charset=Pattern.compile("(?i)charset=([a-z0-9_-]+)").matcher(type==null?"":type);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] buffer=new byte[8192];
            int size;
            while((size=input.read(buffer))!=-1){
                if(bytes.size()+size>4_000_000)throw new IOException("Veri yanıtı çok büyük");
                bytes.write(buffer,0,size);
            }
            return new String(bytes.toByteArray(),Charset.forName(charset.find()?charset.group(1):"UTF-8"));
        }finally{
            connection.disconnect();
        }
    }

    static String liveScores() {
        try {
            return iddaaScores()[0];
        } catch (Exception ignored) {
            return "Canlı Skor • Veri alınamadı";
        }
    }

    static String combinedScores() {
        try {
            String[] sections=iddaaScores();
            return sections[0]+"\n"+sections[1];
        } catch (Exception ignored) {
            return "Devam Eden Maçlar • Veri alınamadı\nBiten Maçlar • Veri alınamadı";
        }
    }
}
