package com.zorlu.salon;

import android.net.Uri;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

final class Library {
    private static final Pattern ADULT = Pattern.compile("(?iu)(18\\s*\\+|\\+\\s*18|\\b(adult|xxx|porn|erotik|yetişkin)\\b)");
    record Source(String address, String user, String password, String guide, String name,PlaylistOptions options) {
        Source(String address,String user,String password,String guide){this(address,user,password,guide,"");}
        Source(String address,String user,String password,String guide,String name){this(address,user,password,guide,name,PlaylistOptions.DEFAULTS);}
        String displayName(){
            if(!name.isBlank())return name.trim();
            if(address.startsWith("content:"))return "Yerel M3U";
            String type=user.isEmpty()?"M3U":"Xtream";
            try{
                String host=new URI(address).getHost();
                if(host!=null&&!host.isEmpty())return type+" · "+host;
            }catch(URISyntaxException ignored){}
            return type+" listesi";
        }
        Source named(String value){return new Source(address,user,password,guide,value.trim(),options);}
        boolean sameAccount(Source other){return other!=null&&address.equals(other.address)&&user.equals(other.user);}
        boolean sameConnection(Source other){
            return sameAccount(other)&&password.equals(other.password)&&guide.equals(other.guide)&&Objects.equals(options,other.options);
        }
        String defaultGuide(){
            return user.isEmpty()?"":Uri.parse(address).buildUpon().appendPath("xmltv.php")
                .appendQueryParameter("username",user).appendQueryParameter("password",password).toString();
        }
        String request(String action, String key, String value) {
            Uri.Builder uri = Uri.parse(address).buildUpon().appendEncodedPath("player_api.php")
                    .appendQueryParameter("username", user).appendQueryParameter("password", password);
            if (action != null) uri.appendQueryParameter("action", action);
            if (key != null) uri.appendQueryParameter(key, value);
            return uri.toString();
        }
        String stream(String route, String id, String ext) {
            return Uri.parse(address).buildUpon().appendPath(route).appendPath(user).appendPath(password)
                    .appendPath(id + "." + ext).build().toString();
        }
    }
    record Item(String title, String group, String image, String url, int kind, String id, long added, double rating,
                String archive, int archiveDays) {
        Item(String title, String group, String image, String url, int kind, String id, long added, double rating) {
            this(title,group,image,url,kind,id,added,rating,"",0);
        }
        boolean adult() {
            return ADULT.matcher(group).find() || ADULT.matcher(title).find();
        }
    }
    record Catalog(List<Item> items,String expires,List<String> guides,long updated) {
        Catalog(List<Item> items,String expires){this(items,expires,Collections.emptyList(),System.currentTimeMillis());}
    }
    record Program(String title, long start, long end) {}

    static InputStream stream(String address) throws Exception {
        return stream(address,PlaylistOptions.DEFAULT_AGENT);
    }
    static InputStream stream(String address,String agent) throws Exception {
        URL url = new URL(address);
        if (!url.getProtocol().equals("https") && !url.getProtocol().equals("http")) throw new IOException();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(9000);
        conn.setReadTimeout(16000);
        conn.setRequestProperty("User-Agent",agent);
        try {
            if (conn.getResponseCode() / 100 != 2) throw new IOException();
            return new FilterInputStream(conn.getInputStream()) {
                @Override public void close() throws IOException { try { super.close(); } finally { conn.disconnect(); } }
            };
        } catch (Exception error) { conn.disconnect(); throw error; }
    }
    static String read(String address) throws Exception {
        return read(address,PlaylistOptions.DEFAULT_AGENT);
    }
    static String read(String address,String agent) throws Exception {
        try (InputStream input = stream(address,agent); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[16384];
            for (int n; (n = input.read(bytes)) != -1;) {
                if (out.size() + n > 48 * 1024 * 1024) throw new IOException();
                out.write(bytes, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
    static Catalog load(Source source,java.util.function.Consumer<Catalog> onLiveReady) throws Exception {
        if(source.user().isEmpty())return m3uCatalog(read(source.address(),source.options().userAgent()),source.address(),source.options());
        JSONObject account=new JSONObject(read(source.request(null,null,null),source.options().userAgent()));
        JSONObject profile=account.getJSONObject("user_info");
        JSONObject server=account.optJSONObject("server_info");
        String zone=server==null?"":server.optString("timezone");
        if (profile.optInt("auth") != 1) throw new IOException();
        long end = profile.optLong("exp_date", 0);
        String expiry = end <= 0 ? "" : new java.text.SimpleDateFormat("dd.MM.yyyy", Locale.ROOT).format(new Date(end * 1000));
        List<Item> items = new ArrayList<>();
        JSONArray formats=profile.optJSONArray("allowed_output_formats");
        String preferred=source.options().format();
        String liveFormat=preferred.isEmpty()?"ts":preferred;
        if(formats!=null){
            boolean hasTs=false,hasHls=false;
            for(int i=0;i<formats.length();i++){
                hasTs|=formats.optString(i).equalsIgnoreCase("ts");
                hasHls|=formats.optString(i).equalsIgnoreCase("m3u8");
            }
            if(!hasTs&&hasHls)liveFormat="m3u8";
            else if(hasTs&&!hasHls)liveFormat="ts";
        }
        final String format=liveFormat;
        java.util.concurrent.ExecutorService requests=java.util.concurrent.Executors.newFixedThreadPool(3);
        try{
            List<java.util.concurrent.Future<List<Item>>> parts=new ArrayList<>();
            for(int i=0;i<3;i++){int kind=i;parts.add(requests.submit(()->loadSection(source,kind,format,zone)));}
            List<Item> live=parts.get(0).get();
            items.addAll(live);
            if(onLiveReady!=null&&!live.isEmpty())onLiveReady.accept(new Catalog(live,expiry));
            for(int i=1;i<parts.size();i++)items.addAll(parts.get(i).get());
        }finally{requests.shutdownNow();}
        if (items.isEmpty()) throw new IOException();
        return new Catalog(items,expiry);
    }
    private static List<Item> loadSection(Source source,int kind,String liveFormat,String zone){
        List<Item> items=new ArrayList<>();
            String type = new String[]{"live","vod","series"}[kind];
            Map<String,String> groups = new HashMap<>();
            try {
                JSONArray categories = new JSONArray(read(source.request("get_" + type + "_categories",null,null),source.options().userAgent()));
                for (int i=0;i<categories.length();i++) {
                    JSONObject o=categories.getJSONObject(i);
                    groups.put(o.optString("category_id"),o.optString("category_name"));
                }
            } catch(Exception ignored) {}
            try {
                JSONArray data = new JSONArray(read(source.request("get_" + type + (kind == 2 ? "" : "_streams"),null,null),source.options().userAgent()));
                for (int i=0;i<data.length();i++) {
                    JSONObject item=data.getJSONObject(i);
                    String id=item.optString(kind==2 ? "series_id" : "stream_id");
                    String title=item.optString("name");
                    if (id.isEmpty() || title.isEmpty()) continue;
                    String url = kind == 2 ? "" : source.stream(kind == 0 ? "live" : "movie", id,
                            kind == 0 ? liveFormat : item.optString("container_extension","mp4"));
                    String image=item.optString(kind==2 ? "cover" : "stream_icon");
                    String group=groups.getOrDefault(item.optString("category_id"),"");
                    int days=kind==0?item.optInt("tv_archive_duration",0):0;
                    boolean catchup=kind==0&&source.options().archiveType()!=1&&source.options().archiveType()!=3
                        &&item.optInt("tv_archive",0)==1&&days>0;
                    String archive=catchup?xtreamArchive(url,zone):"";
                    if(kind==0 && !item.optString("epg_channel_id").isEmpty()) id=item.optString("epg_channel_id");
                    items.add(new Item(title,group,image,url,kind,id,item.optLong("added",item.optLong("last_modified")),
                        item.optDouble("rating",0),archive,archive.isEmpty()?0:source.options().effectiveDays(days)));
                }
            } catch(Exception ignored) {}
        return items;
    }

    private static android.util.AtomicFile snapshot(android.content.Context context,Source source,boolean lead){
        var options=source.options();
        String variant=options.format().isEmpty()&&options.archiveType()==0&&options.archiveDays()==0?"":
            "\n"+options.format()+"/"+options.archiveType()+"/"+options.archiveDays();
        String key=UUID.nameUUIDFromBytes((source.address()+"\n"+source.user()+"\n"+source.password()+variant)
                .getBytes(StandardCharsets.UTF_8)).toString();
        return new android.util.AtomicFile(new File(context.getFilesDir(),(lead?"salon-live-":"salon-catalog-")+key));
    }
    static Catalog readCache(android.content.Context context,Source source,boolean lead){
        try(BufferedReader in=new BufferedReader(new InputStreamReader(snapshot(context,source,lead).openRead(),StandardCharsets.UTF_8))){
            JSONObject header=new JSONObject(in.readLine());
            List<Item> items=new ArrayList<>();
            for(String line;(line=in.readLine())!=null;){
                JSONArray row=new JSONArray(line);
                items.add(new Item(row.getString(0),row.getString(1),row.getString(2),row.getString(3),
                    row.getInt(4),row.getString(5),row.getLong(6),row.optDouble(7,0),row.optString(8,""),row.optInt(9,0)));
            }
            List<String> guides=new ArrayList<>();
            JSONArray addresses=header.optJSONArray("guides");
            if(addresses!=null)for(int i=0;i<addresses.length();i++)guides.add(addresses.getString(i));
            return items.isEmpty()?null:new Catalog(items,header.optString("expires"),guides,header.has("guides")?header.optLong("updated",0):0);
        }catch(Exception e){return null;}
    }
    static void deleteCache(android.content.Context context,Source source){
        snapshot(context,source,false).delete();
        snapshot(context,source,true).delete();
    }
    static boolean writeCache(android.content.Context context,Source source,Catalog data){
        if(!writeSnapshot(context,source,data,false))return false;
        writeLead(context,source,data);
        return true;
    }
    static void writeLead(android.content.Context context,Source source,Catalog data){
        Map<String,Item> unique=new LinkedHashMap<>();
        for(Item item:data.items()){
            if(item.kind()==0&&!item.adult())unique.putIfAbsent(item.title().trim().toLowerCase(Locale.ROOT),item);
            if(unique.size()==150)break;
        }
        if(!unique.isEmpty())writeSnapshot(context,source,new Catalog(new ArrayList<>(unique.values()),data.expires(),data.guides(),data.updated()),true);
    }
    private static boolean writeSnapshot(android.content.Context context,Source source,Catalog data,boolean lead){
        android.util.AtomicFile file=snapshot(context,source,lead);
        FileOutputStream out=null;
        try{
            out=file.startWrite();
            BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(out,StandardCharsets.UTF_8));
            writer.write(new JSONObject().put("updated",data.updated()).put("expires",data.expires())
                .put("guides",new JSONArray(data.guides())).toString());
            writer.newLine();
            for(Item item:data.items()){
                writer.write(new JSONArray().put(item.title()).put(item.group()).put(item.image()).put(item.url())
                    .put(item.kind()).put(item.id()).put(item.added()).put(Double.isFinite(item.rating())?item.rating():0)
                    .put(item.archive()).put(item.archiveDays()).toString());
                writer.newLine();
            }
            writer.flush();file.finishWrite(out);return true;
        }catch(Exception failure){if(out!=null)file.failWrite(out);return false;}
    }

    record MediaDetails(String year,String duration,int seasons,String summary,String image,String cover,String trailer,
                        String director,String cast,String genre,String language){}
    static MediaDetails mediaDetails(Source source,Item item) throws Exception {
        boolean series=item.kind()==2;
        JSONObject response=new JSONObject(read(source.request(series?"get_series_info":"get_vod_info",series?"series_id":"vod_id",item.id()),source.options().userAgent()));
        JSONObject details=response.optJSONObject("info");
        if(details==null)details=new JSONObject();
        JSONArray backgrounds=details.optJSONArray("backdrop_path");
        String image=backgrounds==null?details.optString("backdrop_path",""):backgrounds.optString(0,"");
        String cover=details.optString("movie_image",details.optString("cover_big",details.optString("cover","")));
        String date=details.optString("releasedate",details.optString("release_date",details.optString("year","")));
        Matcher year=Pattern.compile("(?:19|20)\\d{2}").matcher(date);
        long seconds=details.optLong("duration_secs",0);
        String duration=seconds>0?(seconds>=3600?seconds/3600+" sa ":"")+(seconds%3600/60)+" dk":details.optString("duration","");
        JSONObject episodes=response.optJSONObject("episodes");
        return new MediaDetails(year.find()?year.group():"",duration,episodes==null?0:episodes.length(),
            details.optString("plot",details.optString("description","")),image,cover,details.optString("youtube_trailer",""),
            details.optString("director",""),details.optString("cast",details.optString("actors","")),
            details.optString("genre",""),details.optString("language",""));
    }

    static Map<Integer,List<Item>> episodes(Source source, Item series) throws Exception {
        JSONObject root=new JSONObject(read(source.request("get_series_info","series_id",series.id()),source.options().userAgent()));
        JSONObject groups=root.getJSONObject("episodes");
        Map<Integer,List<Item>> seasons=new TreeMap<>();
        for (Iterator<String> keys=groups.keys();keys.hasNext();) {
            String key=keys.next();
            int season;
            try { season=Integer.parseInt(key); } catch(NumberFormatException ignored) { continue; }
            JSONArray data=groups.optJSONArray(key);
            if(data==null) continue;
            List<Item> items=new ArrayList<>();
            for(int i=0;i<data.length();i++){
                JSONObject item=data.getJSONObject(i);
                String id=item.optString("id");
                if(id.isEmpty()) continue;
                JSONObject info=item.optJSONObject("info");
                items.add(new Item(item.optString("title","Bölüm " + (i+1)),series.group(),
                        info==null ? series.image() : info.optString("movie_image",series.image()),
                        source.stream("series",id,item.optString("container_extension","mp4")),2,id,0,0));
            }
            seasons.put(season,items);
        }
        return seasons;
    }
    static Map<String,List<Program>> guide(String address,String agent,Set<String> channelIds,int pastDays) throws Exception {
        Map<String,List<Program>> output=new HashMap<>();
        if(address.isEmpty()) return output;
        long now=System.currentTimeMillis();
        java.text.SimpleDateFormat times=new java.text.SimpleDateFormat("yyyyMMddHHmmss Z",Locale.ROOT);
        java.text.SimpleDateFormat fallback=new java.text.SimpleDateFormat("yyyyMMddHHmmss",Locale.ROOT);
        try(InputStream raw=stream(address,agent); PushbackInputStream peek=new PushbackInputStream(raw,2)) {
            int a=peek.read(), b=peek.read();
            if(b!=-1)peek.unread(b);
            if(a!=-1)peek.unread(a);
            InputStream input=(a==31&&b==139)?new java.util.zip.GZIPInputStream(peek):peek;
            org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
            parser.setInput(input,null);
            String channel=null, title="";
            long start=0,end=0;
            for(int event=parser.getEventType();event!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;event=parser.next()){
                if(event==org.xmlpull.v1.XmlPullParser.START_TAG&&parser.getName().equals("programme")){
                    channel=parser.getAttributeValue(null,"channel");title="";
                    start=parseTime(parser.getAttributeValue(null,"start"),times,fallback);
                    end=parseTime(parser.getAttributeValue(null,"stop"),times,fallback);
                    if(!channelIds.contains(channel)||end<now-Math.max(7200000L,pastDays*86400000L)||start>now+172800000L)channel=null;
                }else if(event==org.xmlpull.v1.XmlPullParser.START_TAG&&parser.getName().equals("title")&&channel!=null&&title.isEmpty()){
                    title=parser.nextText();
                }else if(event==org.xmlpull.v1.XmlPullParser.END_TAG&&parser.getName().equals("programme")&&channel!=null){
                    if(!title.isEmpty()&&end>start)output.computeIfAbsent(channel,k->new ArrayList<>()).add(new Program(title,start,end));
                    channel=null;
                }
            }
        }
        for(List<Program> values:output.values())values.sort(Comparator.comparingLong(Program::start));
        return output;
    }
    private static long parseTime(String value,java.text.SimpleDateFormat times,java.text.SimpleDateFormat fallback){
        if(value==null)return 0;
        try{return (value.length()>=20?times:fallback).parse(value).getTime();}
        catch(java.text.ParseException invalid){return 0;}
    }

    static String replayUrl(Item channel,Program program,long now){
        String template=channel.archive();
        long start=program.start()/1000,end=program.end()/1000;
        Matcher xtream=XTREAM_START.matcher(template);
        if(xtream.find()){
            java.time.ZoneId zone=java.time.ZoneId.systemDefault();
            try{if(!xtream.group(1).isEmpty())zone=java.time.ZoneId.of(xtream.group(1));}
            catch(java.time.DateTimeException ignored){}
            String date=java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd:HH-mm",Locale.ROOT)
                .withZone(zone).format(java.time.Instant.ofEpochMilli(program.start()));
            template=xtream.replaceFirst(date).replace("{minutes}",Long.toString(Math.max(1,(end-start+59)/60)));
            return webUrl(template)?template:"";
        }
        var time=java.time.Instant.ofEpochMilli(program.start()).atZone(java.time.ZoneOffset.UTC);
        String url=template.replace("${start}",Long.toString(start)).replace("{utc}",Long.toString(start))
                .replace("{start}",Long.toString(start)).replace("{utcend}",Long.toString(end))
                .replace("{lutc}",Long.toString(now/1000)).replace("{end}",Long.toString(end))
                .replace("{duration}",Long.toString(end-start)).replace("{offset}",Long.toString(now/1000-start))
                .replace("{Y}",String.format(Locale.ROOT,"%04d",time.getYear()))
                .replace("{m}",String.format(Locale.ROOT,"%02d",time.getMonthValue()))
                .replace("{d}",String.format(Locale.ROOT,"%02d",time.getDayOfMonth()))
                .replace("{H}",String.format(Locale.ROOT,"%02d",time.getHour()))
                .replace("{M}",String.format(Locale.ROOT,"%02d",time.getMinute()))
                .replace("{S}",String.format(Locale.ROOT,"%02d",time.getSecond()));
        if(url.equals(template)||url.contains("{")||url.contains("}"))return "";
        return webUrl(url)?url:"";
    }
    private static final Pattern XTREAM_START=Pattern.compile("\\{xtream:([A-Za-z0-9_+/:-]*)\\}");
    private static final Pattern XTREAM_LIVE=Pattern.compile("^(https?://[^/?#]+(?:/[^/?#]+)*)/live/([^/?#]+)/([^/?#]+)/(\\d+)(?:\\.(?:ts|m3u8))?(?:[?#].*)?$",Pattern.CASE_INSENSITIVE);
    private static String xtreamArchive(String live,String zone){
        Matcher match=XTREAM_LIVE.matcher(live);
        if(!match.matches())return "";
        String timezone=zone.matches("[A-Za-z0-9_+/:-]{0,64}")?zone:"";
        return match.group(1)+"/timeshift/"+match.group(2)+"/"+match.group(3)+"/{minutes}/{xtream:"+timezone+"}/"+match.group(4)+".ts";
    }
    static boolean webUrl(String url){
        try{
            URI uri=new URI(url);
            return uri.getHost()!=null&&("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme()));
        }catch(java.net.URISyntaxException ignored){return false;}
    }
    private static final Pattern M3U_ATTRIBUTE=Pattern.compile("([\\w-]+)=\"([^\"]*)\"");
    private static final Pattern STREAM_VARIANT=Pattern.compile("\\.(ts|m3u8)(?=[?#]|$)",Pattern.CASE_INSENSITIVE);
    static Catalog m3uCatalog(String data,String address,PlaylistOptions options) throws Exception {
        List<Item> items=new ArrayList<>();
        Set<String> guides=new LinkedHashSet<>();
        String title="", group="", image="", id="", archive="", archiveMode="";
        int archiveDays=0;
        try(BufferedReader lines=new BufferedReader(new StringReader(data))){
        for(String raw;(raw=lines.readLine())!=null;){
            String line=raw.trim();
            if(line.startsWith("\ufeff"))line=line.substring(1);
            if(line.startsWith("#EXTM3U")){
                Matcher header=M3U_ATTRIBUTE.matcher(line);
                while(header.find())if(header.group(1).equalsIgnoreCase("x-tvg-url")||header.group(1).equalsIgnoreCase("url-tvg")){
                    for(String value:header.group(2).split(","))try{
                        String candidate=address==null?value.trim():new URI(address).resolve(value.trim()).toString();
                        if(webUrl(candidate))guides.add(candidate);
                    }catch(Exception ignored){}
                }
            }else if(line.startsWith("#EXTINF:")){
                Matcher m=M3U_ATTRIBUTE.matcher(line); group=""; image=""; id="";archive="";archiveMode="";archiveDays=0;
                int end=0;
                while(m.find()){
                    end=m.end();
                    switch(m.group(1)){
                        case "group-title" -> group=m.group(2);
                        case "tvg-logo" -> image=m.group(2);
                        case "tvg-id" -> id=m.group(2);
                        case "catchup-source" -> archive=m.group(2).trim();
                        case "catchup" -> archiveMode=m.group(2);
                        case "catchup-days", "timeshift" -> {
                            try { archiveDays=Math.max(archiveDays,Integer.parseInt(m.group(2).trim())); }
                            catch (NumberFormatException ignored) {}
                        }
                    }
                }
                int comma=line.indexOf(',', end);
                title=comma<0 ? "" : line.substring(comma+1).trim();
            }else if(!title.isEmpty() && !line.isEmpty() && !line.startsWith("#")){
                try{
                    String link=address==null?line:new URI(address).resolve(line).toString();
                    String low=link.toLowerCase(Locale.ROOT);
                    if(low.startsWith("http://")||low.startsWith("https://")){
                        int kind=low.contains("/series/") ? 2 : low.matches(".*(/movie/|\\.(mp4|mkv)(\\?.*)?$).*") ? 1 : 0;
                        if(options.archiveType()==3||archiveMode.equalsIgnoreCase("none"))archive="";
                        else if(options.archiveType()==2||(options.archiveType()==0&&archive.isEmpty()&&archiveMode.equalsIgnoreCase("xc")))
                            archive=archiveDays>0||archiveMode.equalsIgnoreCase("xc")?xtreamArchive(link,""):"";
                        else if(archiveMode.equalsIgnoreCase("append")&&!archive.isEmpty())archive=link+archive;
                        if(kind==0&&!archive.isEmpty()&&!XTREAM_START.matcher(archive).find())try{
                            archive=new URI(link).resolve(archive.replace("{","%7B").replace("}","%7D"))
                                    .toString().replace("%7B","{").replace("%7D","}");
                        }catch(java.net.URISyntaxException|IllegalArgumentException invalid){archive="";}
                        items.add(new Item(title,group,image,link,kind,id,0,0,archive,archive.isEmpty()?0:options.effectiveDays(archiveDays)));
                    }
                }catch(Exception ignored){}
                title="";
            }
        }
        }
        if(items.isEmpty()) throw new IOException();
        return new Catalog(preferVariants(items,options.format()),"",new ArrayList<>(guides),System.currentTimeMillis());
    }
    private static List<Item> preferVariants(List<Item> items,String preferred){
        if(preferred.isEmpty())return items;
        List<Item> result=new ArrayList<>();
        Map<String,Integer> families=new HashMap<>();
        for(Item item:items){
            Matcher variant=STREAM_VARIANT.matcher(item.url());
            if(item.kind()!=0||!variant.find()){result.add(item);continue;}
            String extension=variant.group(1);
            String key=item.title()+"\n"+item.group()+"\n"+(item.id().isBlank()?variant.replaceFirst(""):item.id());
            Integer index=families.putIfAbsent(key,result.size());
            if(index==null)result.add(item);
            else if(extension.equalsIgnoreCase(preferred)){
                Matcher existing=STREAM_VARIANT.matcher(result.get(index).url());
                if(!existing.find()||!existing.group(1).equalsIgnoreCase(preferred))result.set(index,item);
            }
        }
        return result;
    }
}





