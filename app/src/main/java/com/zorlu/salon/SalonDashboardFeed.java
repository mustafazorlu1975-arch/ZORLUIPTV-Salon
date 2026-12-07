package com.zorlu.salon;

import android.text.Html;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SalonDashboardFeed {
    private static final Locale TURKISH=Locale.forLanguageTag("tr-TR");
    private static final Pattern MATCH_ROW=Pattern.compile(
        "(?is)<tr\\b[^>]*class=\"haftaninMaclariTr\"[^>]*>(.*?)</tr>");
    private static final Pattern SCORE=Pattern.compile("([0-9]+)\\s*-\\s*([0-9]+)");

    private SalonDashboardFeed(){}

    static String currency() throws Exception {
        String xml=read("https://www.tcmb.gov.tr/kurlar/today.xml");
        Matcher date=Pattern.compile("\\bTarih=\"([^\"]+)\"").matcher(xml);
        ArrayList<String> rates=new ArrayList<>();
        for(String code:new String[]{"USD","EUR","GBP","CHF"}){
            Matcher rate=Pattern.compile("(?s)<Currency\\b[^>]*CurrencyCode=\""+code+
                "\"[^>]*>(?:(?!</Currency>).)*?<ForexSelling>\\s*([0-9.]+)\\s*</ForexSelling>(?:(?!</Currency>).)*</Currency>")
                .matcher(xml);
            if(rate.find())rates.add(code+"/TL "+number(Double.parseDouble(rate.group(1)),4));
        }
        if(rates.isEmpty())return "Kur verisi alınamadı";
        return String.join("   •   ",rates)+"   •   TCMB günlük satış"+(date.find()?" "+date.group(1):"");
    }

    static String market() throws Exception {
        JSONObject response=new JSONObject(read("https://www.borsaistanbul.com/veriler.php?veriTuru=getPayChartData"));
        JSONArray indices=response.getJSONArray("data");
        ArrayList<String> quotes=new ArrayList<>();
        String timestamp="";
        for(String symbol:new String[]{"XU100","XU030","XUSIN","XUMAL","XUHIZ"}){
            for(int i=0;i<indices.length();i++){
                JSONObject index=indices.getJSONObject(i);
                if(!symbol.equals(index.optString("symbol")))continue;
                JSONArray metrics=index.getJSONArray("metrics");
                JSONObject latest=null;
                String time="";
                for(int j=0;j<metrics.length();j++){
                    JSONObject sample=metrics.getJSONObject(j);
                    if(sample.optString("createDatetime").compareTo(time)<=0)continue;
                    latest=sample;
                    time=sample.getString("createDatetime");
                }
                if(latest==null)break;
                String label=switch(symbol){
                    case "XU100"->"BIST 100";
                    case "XU030"->"BIST 30";
                    case "XUSIN"->"Sanayi";
                    case "XUMAL"->"Mali";
                    default->"Hizmetler";
                };
                quotes.add(label+" "+number(latest.getDouble("currentValue"),2));
                if(time.compareTo(timestamp)>0)timestamp=time;
                break;
            }
        }
        if(quotes.isEmpty())return "Endeks verisi alınamadı";
        String time=timestamp.length()>=16?timestamp.substring(8,10)+"."+timestamp.substring(5,7)
            +" "+timestamp.substring(11,16)+" • ":"";
        return String.join("   •   ",quotes)+"   •   "+time+"15 dk gecikmeli";
    }

    private static String number(double value,int digits){
        NumberFormat format=NumberFormat.getNumberInstance(TURKISH);
        format.setMinimumFractionDigits(digits);
        format.setMaximumFractionDigits(digits);
        return format.format(value);
    }

    static String scores() throws Exception {
        String html=read("https://www.tff.org/default.aspx?pageID=198");
        Matcher rows=MATCH_ROW.matcher(html);
        ArrayList<String> results=new ArrayList<>();
        while(rows.find()&&results.size()<9){
            String row=rows.group(1);
            Matcher score=SCORE.matcher(cell(row,"Skor"));
            if(!score.matches())continue;
            String home=cell(row,"Ev"), away=cell(row,"Deplasman");
            if(home.isEmpty()||away.isEmpty())continue;
            results.add(home+" "+score.group(1)+"–"+score.group(2)+" "+away);
        }
        return results.isEmpty()?"Süper Lig • Yayımlanmış sonuç yok":"Süper Lig  •  "+String.join("     |     ",results);
    }

    private static String cell(String row,String name){
        Matcher cell=Pattern.compile("(?is)<td\\b[^>]*class=\"haftaninMaclari"+name+"\"[^>]*>(.*?)</td>")
            .matcher(row);
        return cell.find()?Html.fromHtml(cell.group(1),Html.FROM_HTML_MODE_LEGACY).toString()
            .replaceAll("\\s+"," ").trim():"";
    }

    private static String read(String url) throws IOException {
        HttpURLConnection connection=(HttpURLConnection)new URL(url).openConnection();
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
}