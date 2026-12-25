package com.atelier.android;
import java.io.*;
import java.net.*;
import java.nio.*;
import javax.crypto.*;
import javax.crypto.spec.*;

final class ModLink {
    final String host,mode;final int port;final byte[] key=new byte[32];final byte[] nonce=new byte[8];
    int seq;
    ModLink(String code,boolean usb)throws Exception{
        String[] p=code.split("[|]");
        if(p.length!=5||!p[0].equals("ATELIER1")||!p[1].matches("[0-9.]{7,15}")||!p[3].matches("put|get")||!p[4].matches("[a-f0-9]{64}"))throw new IOException("无效工坊二维码");
        host=p[1];port=Integer.parseInt(p[2]);mode=p[3];
        if(usb?!host.equals("127.0.0.1"):!InetAddress.getByName(host).isSiteLocalAddress())throw new IOException("仅支持局域网连接");
        for(int i=0;i<32;i++)key[i]=(byte)Integer.parseInt(p[4].substring(2*i,2*i+2),16);
    }
    Cipher cipher(int mode)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,ByteBuffer.allocate(12).put(nonce).putInt(seq++).array()));
        return c;
    }
    void send(DataOutputStream out,byte[] data,int n)throws Exception{
        byte[] block=cipher(Cipher.ENCRYPT_MODE).doFinal(data,0,n);out.writeInt(n);out.write(block);out.flush();
    }
    byte[] read(DataInputStream in)throws Exception{
        int n=in.readInt();if(n<0||n>262144)throw new IOException("传输块过大");
        byte[] bytes=new byte[n+16];in.readFully(bytes);return cipher(Cipher.DECRYPT_MODE).doFinal(bytes);
    }
    // Use a fresh challenge for presence checks, separate from the one-shot file transfer.
    boolean pair()throws Exception{
        try(Socket socket=new Socket()){
            socket.connect(new InetSocketAddress(host,port),4500);
            socket.setSoTimeout(4500);
            DataInputStream in=new DataInputStream(socket.getInputStream());
            DataOutputStream out=new DataOutputStream(socket.getOutputStream());
            in.readFully(nonce);
            byte[] command=("pair:"+mode).getBytes("UTF-8");
            send(out,command,command.length);
            String reply=new String(read(in),"UTF-8");
            if("offer".equals(reply))return true;
            if(!"paired".equals(reply))throw new IOException("电脑未确认连接");
            return false;
        }
    }
    interface Commit{void save()throws Exception;}
    void transfer(File file,Commit commit)throws Exception{
        try(Socket socket=new Socket()){
            socket.connect(new InetSocketAddress(host,port),9000);socket.setSoTimeout(90000);
            DataInputStream in=new DataInputStream(socket.getInputStream());DataOutputStream out=new DataOutputStream(socket.getOutputStream());
            in.readFully(nonce);send(out,mode.getBytes("UTF-8"),3);
            if(mode.equals("get")){
                long total=0;
                try(OutputStream dst=new FileOutputStream(file)){
                    while(true){byte[] data=read(in);if(data.length==0)break;total+=data.length;if(total>2147483648L||seq>20000)throw new IOException("模组包过大");dst.write(data);}
                }
                commit.save();send(out,new byte[]{111,107},2);
            }else{
                byte[] block=new byte[262144];
                try(InputStream src=new FileInputStream(file)){int n;while((n=src.read(block))!=-1)send(out,block,n);}
                send(out,block,0);
                String receipt=new String(read(in),"UTF-8");
                if(receipt.equals("declined"))throw new IOException("电脑已取消接收或确认超时");
                if(!receipt.equals("ok"))throw new IOException("电脑未确认接收");
            }
        }
    }
}
