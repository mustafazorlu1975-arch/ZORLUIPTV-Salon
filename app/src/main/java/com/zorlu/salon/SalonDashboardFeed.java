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
import java.util.HashMap;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SalonDashboardFeed {
    private static final Locale TURKISH=Locale.forLanguageTag("tr-TR");
    private static final String RESULTS_URL="https://statisticsv2.iddaa.com/live-results?sportId=1&date=";
    private static final String[] INDEX_CODES={"XU100","XU030","XUSIN","XUMAL","XUHIZ"};
    static final String[] INDEX_LABELS={"BIST 100","BIST 30","BIST Sınai","BIST Mali","BIST Hizmetler"};
    static final String[] CURRENCIES={"USD","EUR","GBP","CHF","JPY","CAD","AUD","CNY","SAR","AED","SEK","NOK","DKK"};
    private static final String MARKET_UNAVAILABLE="Borsa verisi alınamadı\nDöviz kurları alınamadı";
    private static final String SEPARATOR="    •    ";
    private static final Pattern CLUB_SUFFIX=Pattern.compile(
        "(?iu)(?: +(?:spor +kulübü|futbol +kulübü|sports +club|football +club|futbol(?= +A\\.?Ş\\.?$)|A\\.?Ş\\.?|S\\.?K\\.?|F\\.?K\\.?|J\\.?K\\.?|F\\.?C\\.?|S\\.?C\\.?))+$");
    private static final Pattern LOCATION_TAIL=Pattern.compile("(?iu) +(?:de la|de los|de las|del|de|da|do|das|dos) +\\p{L}.*$");
    private static final Pattern GENERIC_CLUB_NAME=Pattern.compile(
        "(?iu)(?:club|atlético|athletic|centro|central|deportivo|nacional|racing|real|sport|sporting|universidad|universitario|uni[oó]n|united|city|fc|cf|ac)(?: +(?:club|atlético|athletic|deportivo|real|sporting|fc|cf|ac))*");
    private static final int MAX_TEAM_NAME=20;

    private SalonDashboardFeed(){}

    static String market(java.util.Set<String> chosen) {
        String[] rows=MARKET_UNAVAILABLE.split("\n",2);
        try {
            rows[0]=marketIndices(read("https://www.borsaistanbul.com/veriler.php?veriTuru=getPayChartData"),chosen);
        } catch(Exception ignored) {}
        try {
            rows[1]=exchangeRates(read("https://www.tcmb.gov.tr/kurlar/today.xml"),chosen);
        } catch(Exception ignored) {}
        if(rows[0].isEmpty()||rows[1].isEmpty()){
            String[] parts=(rows[0]+rows[1]).split(SEPARATOR,2);
            return parts[0]+"\n"+(parts.length>1?parts[1]:"Takip listem");
        }
        return String.join("\n",rows);
    }

    private static String marketIndices(String json,java.util.Set<String> chosen) throws Exception {
        JSONArray indices=new JSONObject(json).getJSONArray("data");
        HashMap<String,Double> values=new HashMap<>();
        for(int i=0;i<indices.length();i++){
            JSONObject index=indices.getJSONObject(i);
            JSONArray metrics=index.getJSONArray("metrics");
            String latestTime="";
            double latestValue=Double.NaN;
            for(int j=0;j<metrics.length();j++){
                JSONObject sample=metrics.getJSONObject(j);
                String time=sample.optString("createDatetime");
                double value=sample.optDouble("currentValue");
                if(Double.isFinite(value)&&value>0&&time.compareTo(latestTime)>0){
                    latestTime=time;
                    latestValue=value;
                }
            }
            if(Double.isFinite(latestValue))values.put(index.getString("symbol"),latestValue);
        }
        ArrayList<String> quotes=new ArrayList<>();
        for(int i=0;i<INDEX_CODES.length;i++){
            if(!chosen.isEmpty()&&!chosen.contains(INDEX_LABELS[i]))continue;
            Double value=values.get(INDEX_CODES[i]);
            if(value!=null)quotes.add(INDEX_LABELS[i]+" "+formatQuote(value,2));
        }
        if(quotes.isEmpty()&&!chosen.isEmpty()&&java.util.Collections.disjoint(chosen,java.util.Arrays.asList(INDEX_LABELS)))return "";
        if(quotes.isEmpty())throw new IOException("Endeks bulunamadı");
        return String.join(SEPARATOR,quotes);
    }

    private static String exchangeRates(String xml,java.util.Set<String> chosen) throws Exception {
        ArrayList<String> quotes=new ArrayList<>();
        for(String code:CURRENCIES){
            if(!chosen.isEmpty()&&!chosen.contains(code))continue;
            Matcher currency=Pattern.compile("(?s)<Currency\\b[^>]*CurrencyCode=\""+code+"\"[^>]*>(.*?)</Currency>").matcher(xml);
            if(!currency.find())continue;
            String row=currency.group(1);
            Matcher sale=Pattern.compile("<ForexSelling>\\s*([0-9.,]+)\\s*</ForexSelling>").matcher(row);
            Matcher unit=Pattern.compile("<Unit>\\s*([0-9]+)\\s*</Unit>").matcher(row);
            if(!sale.find()||!unit.find())continue;
            int amount=Integer.parseInt(unit.group(1));
            double value=Double.parseDouble(sale.group(1).replace(',','.'))/amount;
            if(Double.isFinite(value)&&value>0)quotes.add(code+" "+formatQuote(value,value<1?4:2));
        }
        if(quotes.isEmpty()&&!chosen.isEmpty()&&java.util.Collections.disjoint(chosen,java.util.Arrays.asList(CURRENCIES)))return "";
        if(quotes.isEmpty())throw new IOException("Kur bulunamadı");
        Matcher date=Pattern.compile("<Tarih_Date\\b[^>]*Tarih=\"([^\"]+)\"").matcher(xml);
        if(date.find())quotes.add("TCMB "+date.group(1));
        return String.join(SEPARATOR,quotes);
    }

    private static String formatQuote(double value,int digits){
        NumberFormat format=NumberFormat.getNumberInstance(TURKISH);
        format.setMinimumFractionDigits(digits);
        format.setMaximumFractionDigits(digits);
        return format.format(value);
    }

    static String scores() throws Exception {
        return iddaaScores()[1];
    }

    private static String[] iddaaScores() throws Exception {return iddaaScores("",v->{});}
    private static final HashMap<String,Integer> goals=new HashMap<>();
    private static String[] iddaaScores(String teams,java.util.function.Consumer<String> notifyGoal) throws Exception {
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
            boolean homeFollow=SalonPreferences.follows(teams,homeName);
            boolean awayFollow=SalonPreferences.follows(teams,awayName);
            if(!teams.isBlank()&&!homeFollow&&!awayFollow)continue;
            String homeLabel=shortTeamName(homeName), awayLabel=shortTeamName(awayName);
            if(homeLabel.equalsIgnoreCase(awayLabel)){
                homeLabel=homeName.trim();
                awayLabel=awayName.trim();
            }
            String result=homeLabel+" "+home.getInt("r")+"–"+away.getInt("r")+" "+awayLabel;
            if(!teams.isBlank()){
                String key=event.optLong("eventId")+":"+homeName+":"+awayName;
                int h=home.getInt("r"),a=away.getInt("r");
                Integer oldHome=goals.put(key+":h",h),oldAway=goals.put(key+":a",a);
                if(phase==1&&oldHome==null&&cachedScores!=null&&lastScore>0)notifyGoal.accept("Başladı · "+result);
                
                if((homeFollow&&SalonPreferences.scored(oldHome,h))||(awayFollow&&SalonPreferences.scored(oldAway,a)))notifyGoal.accept("Gol · "+result);
            }
            if(phase==1&&live.size()<8)live.add(result);
            if(phase==2&&finished.size()<8)finished.add(result);
        }
        return new String[]{live.isEmpty()?"Şu anda maç yok":String.join(SEPARATOR,live),
            finished.isEmpty()?"Yayımlanmış sonuç yok":String.join(SEPARATOR,finished)};
    }

    static String shortTeamName(String name){
        String normalized=name.replaceAll("[\\s\\p{Zs}]+"," ").trim();
        String shortName=CLUB_SUFFIX.matcher(normalized).replaceFirst("");
        Matcher location=LOCATION_TAIL.matcher(shortName);
        if(location.find()){
            String core=shortName.substring(0,location.start());
            if(!GENERIC_CLUB_NAME.matcher(core).matches())shortName=core;
        }
        if(shortName.codePointCount(0,shortName.length())<=MAX_TEAM_NAME)return shortName;
        int end=shortName.offsetByCodePoints(0,MAX_TEAM_NAME-1);
        int lastSpace=shortName.lastIndexOf(' ',end);
        if(lastSpace>=end/2)end=lastSpace;
        return shortName.substring(0,end)+"…";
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
            return "Veri alınamadı";
        }
    }

    static String cachedScores;
    private static long lastScore;
    private static String filter="";
    static synchronized String combinedScores(String teams,java.util.function.Consumer<String> notifyGoal) {
        if(!filter.equals(teams)){filter=teams;goals.clear();cachedScores=null;}
        long now=android.os.SystemClock.elapsedRealtime();
        if(cachedScores!=null && now-lastScore<30000)return cachedScores;
        lastScore=now;
        return cachedScores=loadScores(teams,notifyGoal);
    }
    private static String loadScores(String teams,java.util.function.Consumer<String> notifyGoal) {
        try {
            String[] sections=iddaaScores(teams,notifyGoal);
            return sections[0]+"\n"+sections[1];
        } catch (Exception ignored) {
            return "Veri alınamadı\nVeri alınamadı";
        }
    }
}
