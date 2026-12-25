package com.atelier.android;

import java.io.*;
import android.content.SharedPreferences;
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
        final String version,url,notes;
        final long size;
        final String digest;
        final String[] routes;
        Release(String tag,String v,String file) {
            this(tag,v,file,"",0,"");
        }
        Release(String tag,String v,String file,String body,long bytes,String hash) {
            version=v;
            size=bytes;
            digest=hash;
            notes=UpdateNotes.parse(ApkDownload.CONFIG.matcher(body).replaceAll(""));
            url="https://github.com/"+REPO+"/releases/download/"+tag+"/"+file;
            routes=ApkDownload.routes(body,url);
        }
    }
    static final class Result {
        private static final String SKIP_PROGRAM="updates.ignoredProgram";
        private static final String SKIP_RESOURCE="updates.ignoredResource";
        Release program;
        int sequence;
        String resource,issues="";
        boolean available(){return program!=null||resource!=null;}
        void ignore(SharedPreferences prefs){
            SharedPreferences.Editor edit=prefs.edit();
            if(program!=null)edit.putString(SKIP_PROGRAM,program.version);
            if(resource!=null&&sequence>0)edit.putInt(SKIP_RESOURCE,sequence);
            edit.apply();
        }
        Result forPrompt(SharedPreferences prefs,boolean manual){
            if(manual)return this;
            Result result=new Result();
            if(program!=null&&!program.version.equals(prefs.getString(SKIP_PROGRAM,"")))result.program=program;
            if(resource!=null&&sequence!=prefs.getInt(SKIP_RESOURCE,-1)){
                result.resource=resource;
                result.sequence=sequence;
            }
            return result;
        }
        String summary(boolean manual){
            String text=program==null?"":"影之工坊 v"+program.version+"\n\n"+
                (program.notes.isEmpty()?"此版本未附更新说明。":program.notes);
            if(resource!=null)text+=(text.isEmpty()?"":"\n\n")+resource;
            if(manual&&!issues.isEmpty())text+=(text.isEmpty()?"":"\n\n")+issues.trim();
            return text.isEmpty()?"检查完成，暂无程序或资源更新。":text;
        }
    }
    private static int[] versionParts(String value) throws IOException {
        if(value==null||!value.matches("[0-9]{1,6}(?:\\.[0-9]{1,6}){1,3}"))throw new IOException("无效版本号");
        String[] fields=value.split("\\.");
        int[] parts=new int[4];
        for(int i=0;i<fields.length;i++)parts[i]=Integer.parseInt(fields[i]);
        return parts;
    }
    static int compareVersions(String first,String second) throws IOException {
        int[] a=versionParts(first),b=versionParts(second);
        for(int i=0;i<a.length;i++)if(a[i]!=b[i])return Integer.compare(a[i],b[i]);
        return 0;
    }
    static Release parse(JSONObject release,String local)throws Exception{
        if(release==null||release.optBoolean("draft")||release.optBoolean("prerelease"))return null;
        String tag=release.getString("tag_name"),v=tag.startsWith("v")?tag.substring(1):tag;
        if(compareVersions(v,local)<=0)return null;
        String name="Shadowverse-Atelier-Android-v"+v+".apk";
        JSONArray files=release.getJSONArray("assets");
        for(int n=0;n<files.length();n++){
            JSONObject a=files.getJSONObject(n);
            if(name.equals(a.optString("name"))&&"uploaded".equals(a.optString("state"))&&a.optLong("size")>0)
                return new Release(tag,v,name,release.isNull("body")?"":release.optString("body",""),
                        a.getLong("size"),a.optString("digest",""));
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
        try{
            JSONObject offer=resources.online();
            if(offer!=null){
                result.sequence=offer.getInt("sequence");
                result.resource="资源 r"+result.sequence+" · "+offer.getString("note");
            }
        }
        catch(Exception e){result.issues+="资源更新检查失败，请检查连接或资源签名。\n";}
        try{result.program=program.get();}
        catch(Exception e){result.issues+="程序版本检查失败，请稍后重试。";}
        return result;
    }
}
