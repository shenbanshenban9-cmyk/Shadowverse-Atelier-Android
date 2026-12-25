package com.atelier.android;

import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.*;
import java.nio.file.Files;
import javax.net.ssl.HttpsURLConnection;

public final class ApkDownloadTest {
    static class Reply extends HttpsURLConnection {
        final byte[] data;
        final String location;
        Reply(URL url,byte[] data,String location){super(url);this.data=data;this.location=location;}
        public int getResponseCode(){return location==null?200:302;}
        public String getHeaderField(String key){return location;}
        public long getContentLengthLong(){return data.length;}
        public InputStream getInputStream(){return new ByteArrayInputStream(data);}
        public void connect(){}
        public void disconnect(){}
        public boolean usingProxy(){return false;}
        public String getCipherSuite(){return "";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
    }
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        String file="Shadowverse-Atelier-Android-v1.2.3.1.apk";
        byte[] data="test data".getBytes("UTF-8");
        String digest="sha256:"+BackupArchives.hex(MessageDigest.getInstance("SHA-256").digest(data));
        AppUpdates.Release r=new AppUpdates.Release("v1.2.3.1","1.2.3.1",file,
                "修复备份\n<!-- atelier-mirrors: https://one.example/ https://two.example/ https://three.example/ -->",data.length,digest);
        check(!r.notes.contains("example")&&r.routes.length==4);
        check(ApkDownload.routes("<!-- atelier-mirrors: -->",r.url).length==1);
        check(ApkDownload.routes("<!-- atelier-mirrors: http://bad.example/ https://a@b.com/ -->",r.url).length==1);
        check(ApkDownload.routes("",r.url).length==3);
        File dest=File.createTempFile("update-test-",".tmp",new File(args[0]));
        try{
            List<String> seen=new ArrayList<>();
            new ApkDownload(url->{
                seen.add(url.getHost());
                switch(url.getHost()){
                    case "one.example":return new Reply(url,new byte[1],null);
                    case "two.example":return new Reply(url,new byte[data.length],null);
                    case "three.example":return new Reply(url,data,"http://insecure.example/");
                    case "github.com":return new Reply(url,data,"https://release-assets.githubusercontent.com/test");
                    default:return new Reply(url,data,null);
                }
            }).download(r,dest,(i,p)->{});
            check(Arrays.equals(data,Files.readAllBytes(dest.toPath())));
            check(seen.equals(Arrays.asList("one.example","two.example","three.example","github.com","release-assets.githubusercontent.com")));
            ApkDownload cancel=new ApkDownload(url->new Reply(url,data,null));
            try{cancel.download(r,dest,(i,p)->cancel.cancel());throw new AssertionError();}catch(InterruptedIOException expected){}
            check(!dest.exists());
            try{new ApkDownload(url->new Reply(url,new byte[1],null)).download(r,dest,(i,p)->{});throw new AssertionError();}
            catch(IOException expected){check(!dest.exists());}
            System.out.println("PASS mirror override, invalid size, SHA-256 mismatch, HTTPS, redirects, fallback, cancel, cleanup");
        }finally{dest.delete();}
    }
}
