package com.zorlu.salon;

import java.io.*;
import java.net.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

final class RemoteLink {
    static final int PORT=43147;
    private static final SecureRandom random=new SecureRandom();
    static String code(){return String.valueOf(10000000+random.nextInt(90000000));}
    static InetAddress address(String ip)throws IOException{
        if(!ip.matches("[0-9]{1,3}([.][0-9]{1,3}){3}"))throw new IOException();
        InetAddress a=InetAddress.getByName(ip);
        if(!(a instanceof Inet4Address)||!a.isSiteLocalAddress())throw new IOException();
        return a;
    }
    static byte[] sign(String code,byte[] nonce,int command)throws GeneralSecurityException{
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
        mac.update(nonce);mac.update((byte)command);return mac.doFinal();
    }
    static void send(Socket socket,String code,int command)throws Exception{
        socket.setSoTimeout(2000);
        DataInputStream in=new DataInputStream(socket.getInputStream());
        byte[] nonce=new byte[16];in.readFully(nonce);
        OutputStream out=socket.getOutputStream();
        out.write(command);out.write(sign(code,nonce,command));
        if(in.read()!=1)throw new IOException();
    }
    static int receive(Socket socket,String code)throws Exception{
        socket.setSoTimeout(1800);
        byte[] nonce=new byte[16];random.nextBytes(nonce);
        socket.getOutputStream().write(nonce);
        DataInputStream in=new DataInputStream(socket.getInputStream());
        int command=in.readUnsignedByte();
        byte[] tag=new byte[32];in.readFully(tag);
        boolean ok=command<11&&MessageDigest.isEqual(tag,sign(code,nonce,command));
        socket.getOutputStream().write(ok?1:0);
        return ok?command:-1;
    }
}
