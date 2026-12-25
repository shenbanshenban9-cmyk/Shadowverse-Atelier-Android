package com.atelier.android;

import java.io.*;
import java.net.URL;
import java.util.concurrent.FutureTask;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class AppUpdates {
    static final String REPO="shenbanshenban9-cmyk/Shadowverse-Atelier-Android";
    static final String LATEST="https://api.github.com/repos/"+REPO+"/releases/latest";
    static final String RESOURCES="https://raw.githubusercontent.com/shenbanshenban9-cmyk/Shadowverse-Atelier/main/updates/windows/stable.json";

    static final class Release {
        final String version,url;
        Release(String tag,String v,String file) {
            version=v;
            url="https://github.com/"+REPO+"/releases/download/"+tag+"/"+file;
        }
    }
    static final class Result {
        Release program;
        String resource,issues="";
        boolean available(){return program!=null||resource!=null;}
        String summary(boolean manual){
            String text=program==null?"":"影之工坊 v"+program.version+" 可下载，下载后请手动安装。";
            if(resource!=null)text+=(text.isEmpty()?"":"\n\n")+resource;
            if(manual&&!issues.isEmpty())text+=(text.isEmpty()?"":"\n\n")+issues.trim();
            return text.isEmpty()?"检查完成，暂无程序或资源更新。":text;
        }
    }
    static long number(String s) throws IOException {
        if(!s.matches("[0-9]{1,6}\\.[0-9]{1,6}(?:\\.[0-9]{1,6})?"))throw new IOException("无效版本号");
        String[] fields=s.split("\\.");
        return Long.parseLong(fields[0])*1000000000000L+Long.parseLong(fields[1])*1000000L+
                (fields.length==3?Long.parseLong(fields[2]):0);
    }
    static Release parse(JSONObject release,String local)throws Exception{
        if(release==null||release.optBoolean("draft")||release.optBoolean("prerelease"))return null;
        String tag=release.getString("tag_name"),v=tag.startsWith("v")?tag.substring(1):tag;
        if(number(v)<=number(local))return null;
        String name="Shadowverse-Atelier-Android-v"+v+".apk";
        JSONArray files=release.getJSONArray("assets");
        for(int n=0;n<files.length();n++){
            JSONObject a=files.getJSONObject(n);
            if(name.equals(a.optString("name"))&&"uploaded".equals(a.optString("state"))&&a.optLong("size")>0)
                return new Release(tag,v,name);
        }
        throw new IOException("未找到对应 APK");
    }
    static byte[] fetch(String url,int limit)throws Exception{
        HttpsURLConnection c=(HttpsURLConnection)new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setConnectTimeout(8000);c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent","Shadowverse-Atelier-Android");
        try{
            int status=c.getResponseCode();
            if(status==404)return null;
            if(status!=200)throw new IOException("服务器响应 "+status);
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[16384];int n;
                while((n=in.read(buf))!=-1){
                    if(out.size()+n>limit)throw new IOException("更新响应过大");
                    out.write(buf,0,n);
                }
                return out.toByteArray();
            }
        }finally{c.disconnect();}
    }
    static Result check(String local,ResourceUpdates resources){
        Result result=new Result();
        FutureTask<Release> program=new FutureTask<>(()->{
            byte[] data=fetch(LATEST,2<<20);
            return data==null?null:parse(new JSONObject(new String(data,"UTF-8")),local);
        });
        new Thread(program,"atelier-release").start();
        try{result.resource=resources.online();}
        catch(Exception e){result.issues+="资源更新检查失败，请检查连接或资源签名。\n";}
        try{result.program=program.get();}
        catch(Exception e){result.issues+="程序版本检查失败，请稍后重试。";}
        return result;
    }
}
