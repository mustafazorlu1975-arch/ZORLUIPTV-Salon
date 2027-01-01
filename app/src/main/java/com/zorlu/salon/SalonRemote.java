package com.zorlu.salon;

import android.app.*;
import android.widget.*;
import android.view.KeyEvent;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

final class SalonRemote {
    private final Activity host;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private AlertDialog activePad;
    private volatile ServerSocket server;
    private volatile int generation;
    // Android navigation events only. RemoteLink verifies the session before dispatch.
    private static final int[] ANDROID_BUTTON_CODES = {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN,
        KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE
    };
    SalonRemote(Activity activity){host=activity;}
    void close(){
        generation++;
        if(activePad!=null){AlertDialog a=activePad;activePad=null;a.dismiss();}
        ServerSocket old=server;server=null;
        if(old!=null)try{old.close();}catch(Exception ignored){}
    }
    void shutdown(){close();worker.shutdownNow();}
    private void note(String text){
        host.runOnUiThread(()->{if(!host.isDestroyed())Toast.makeText(host,text,Toast.LENGTH_LONG).show();});
    }
    void open(boolean phone){
        if(phone){controls();return;}
        if(server!=null){close();note("Telefon bağlantısı kapandı");return;}
        int id=++generation;
        worker.execute(()->listen(id));
    }
    private ImageView pairingImage(String ip,String pin){
        ImageView image=new ImageView(host);
        try{
            var bits=new com.google.zxing.qrcode.QRCodeWriter().encode("SALON "+ip+" "+pin,com.google.zxing.BarcodeFormat.QR_CODE,360,360);
            int[] pixels=new int[360*360];
            for(int y=0;y<360;y++)for(int x=0;x<360;x++)pixels[y*360+x]=bits.get(x,y)?0xff000000:0xffffffff;
            image.setImageBitmap(android.graphics.Bitmap.createBitmap(pixels,360,360,android.graphics.Bitmap.Config.ARGB_8888));
            image.setAdjustViewBounds(true);
            image.setMaxHeight(Math.min(host.getResources().getDisplayMetrics().heightPixels/3,360));
        }catch(Exception ignored){image.setVisibility(android.view.View.GONE);}
        return image;
    }
    private void listen(int id){
        try{
            InetAddress local=null;
            for(NetworkInterface iface:Collections.list(NetworkInterface.getNetworkInterfaces())){
                if(!iface.isUp()||iface.isLoopback())continue;
                for(InetAddress a:Collections.list(iface.getInetAddresses()))
                    if(a instanceof Inet4Address&&a.isSiteLocalAddress()){local=a;break;}
                if(local!=null)break;
            }
            if(local==null){note("Yerel ağ bulunamadı");return;}
            String ip=local.getHostAddress(),pin=RemoteLink.code();
            try(ServerSocket socket=new ServerSocket(RemoteLink.PORT,3,local)){
                if(generation!=id)return;
                server=socket;
                socket.setSoTimeout(1500);
                host.runOnUiThread(()->{
                    if(generation!=id||host.isDestroyed())return;
                    new AlertDialog.Builder(host).setTitle("Telefonla kontrol").setView(pairingImage(ip,pin))
                        .setMessage("QR metnini tarayıp TV kumandasındaki adres alanına yapıştırın.\nTV adresi  "+ip+"\nOturum kodu  "+pin+
                        "\nYalnızca güvenilir yerel ağda kullanın. 30 dakika sonra veya uygulamadan çıkınca kapanır. Kapatmak için bu seçeneğe yeniden basın.")
                        .setPositiveButton("Tamam",null).setNegativeButton("Bağlantıyı kapat",(d,w)->close()).show();
                });
                long until=android.os.SystemClock.elapsedRealtime()+1800000;
                int errors=0;
                while(generation==id&&errors<5&&android.os.SystemClock.elapsedRealtime()<until){
                    Socket accepted;
                    try{accepted=socket.accept();}catch(SocketTimeoutException e){continue;}
                    try(Socket peer=accepted){
                        if(!peer.getInetAddress().isSiteLocalAddress()){errors++;continue;}
                        int key=RemoteLink.receive(peer,pin);
                        if(key<0){errors++;continue;}
                        host.runOnUiThread(()->{
                            if(id!=generation||!host.hasWindowFocus())return;
                            host.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,ANDROID_BUTTON_CODES[key]));
                            host.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,ANDROID_BUTTON_CODES[key]));
                        });
                    }catch(Exception e){errors++;}
                }
                if(id==generation)note("Kumanda oturumu kapandı");
            }
        }catch(Exception e){if(id==generation)note("Yerel ağ bağlantısı açılamadı");}
        finally{if(id==generation)server=null;}
    }
    private void controls(){
        LinearLayout box=new LinearLayout(host);box.setOrientation(LinearLayout.VERTICAL);
        EditText ip=new EditText(host),pin=new EditText(host);
        ip.setHint("TV adresi veya QR metni");pin.setHint("8 haneli oturum kodu");pin.setInputType(18);
        box.addView(ip);box.addView(pin);
        ScrollView scroll=new ScrollView(host);scroll.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("TV kumandası • Aynı yerel ağ").setView(scroll)
            .setPositiveButton("Kumandayı aç",null).setNegativeButton("Kapat",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                String raw=ip.getText().toString().trim();
                String[] parts=raw.split("\\s+");
                boolean qr=parts.length==3&&parts[0].equals("SALON");
                InetAddress addr=RemoteLink.address(qr?parts[1]:raw);
                String code=qr?parts[2]:pin.getText().toString();
                if(!code.matches("[0-9]{8}"))throw new IllegalArgumentException();
                dialog.dismiss();pad(addr,code);
            }catch(Exception e){note("TV adresini ve kodu kontrol edin");}
        });
    }
    private void pad(InetAddress addr,String pin){
        LinearLayout box=new LinearLayout(host);box.setOrientation(LinearLayout.VERTICAL);
        String[] labels={"▲","◀","OK","▶","▼","Geri","Oynat / Duraklat","Geri kanal","Zap","Maç","Salon 5"};
        int id=++generation;
        for(int[] group:new int[][]{{0},{1,2,3},{4},{5,6},{7,8},{9,10}}){
            LinearLayout row=new LinearLayout(host);box.addView(row);
            for(int key:group){
                Button b=new Button(host);b.setText(labels[key]);
                row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
                b.setOnClickListener(v->worker.execute(()->{
                    if(id!=generation)return;
                    try(Socket socket=new Socket()){
                        socket.connect(new InetSocketAddress(addr,RemoteLink.PORT),1800);
                        RemoteLink.send(socket,pin,key);
                    }catch(Exception e){note("TV bağlantısı, adres veya kod hatalı");}
                }));
            }
        }
        ScrollView scroll=new ScrollView(host);scroll.addView(box);
        AlertDialog pad=new AlertDialog.Builder(host).setView(scroll).setNegativeButton("Kapat",null).show();
        pad.setOnDismissListener(d->close());
        activePad=pad;
    }
}
