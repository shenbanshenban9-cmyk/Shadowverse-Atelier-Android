package com.atelier.android;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Match a logical home to this game's originals. A previous generation's
 * filename and an old backup directory alone cannot identify a current edit. */
final class HomeRecovery {
    private static final String BASE32="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    static final String PREFIX="Prefabs/UI/HomeIllustration/hi_";

    interface Source {
        String filename(String name)throws Exception;
        InputStream current(String name)throws Exception;
        InputStream backup(String name)throws Exception; // null if never changed on this build
    }
    static final class Signature {
        final String content,sha;
        Signature(InputStream stream)throws Exception{
            MessageDigest id=MessageDigest.getInstance("MD5"),digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=stream){
                byte[] bytes=new byte[65536];int n;long total=0;
                while((n=in.read(bytes))!=-1){
                    if((total+=n)>512L*1024*1024)throw new IOException("主界面资源过大");
                    id.update(bytes,0,n);digest.update(bytes,0,n);
                }
                if(total==0)throw new IOException("主界面资源为空");
            }
            content=contentId(id.digest());
            StringBuilder text=new StringBuilder();
            for(byte b:digest.digest())text.append(String.format(Locale.ROOT,"%02x",b&255));
            sha=text.toString();
        }
    }
    // The game uses unpadded base32 for illustration content IDs. Sound banks
    // are versioned independently and must use their own saved fingerprints.
    static boolean matchesPicture(InputStream in,String expected)throws Exception{
        return new Signature(in).content.equals(expected);
    }
    private static String contentId(byte[] bytes){
        StringBuilder text=new StringBuilder();
        int bits=0,value=0;
        for(byte b:bytes){
            value=(value<<8)|(b&255);bits+=8;
            while(bits>=5){bits-=5;text.append(BASE32.charAt((value>>>bits)&31));}
        }
        if(bits>0)text.append(BASE32.charAt((value<<(5-bits))&31));
        return text.toString();
    }
    static boolean sound(String name,long id){
        return name.startsWith("sound/Android/d/")&&name.endsWith("/dx_home_"+id+".pck");
    }
    static final class Check {
        final boolean original;
        final String sha;
        Check(boolean original,String sha){this.original=original;this.sha=sha;}
    }
    static Check inspect(Source files,long id,String name,String applied,String baseline)throws Exception{
        boolean image=name.equals(PREFIX+id)||HomeResources.preview(name,id);
        if(!image&&!sound(name,id))throw new IOException("主界面 "+id+" 的资源记录与编号不符");
        String hash=files.filename(name);
        Signature current=new Signature(files.current(name));
        InputStream saved=files.backup(name);
        Signature original=saved==null?null:new Signature(saved);
        if(original!=null&&(image?!original.content.equals(hash):!baseline.isEmpty()&&!original.sha.equals(baseline)))
            throw new IOException("主界面 "+id+" 原始备份校验失败，请检查当前版本的备份");
        boolean official=image?current.content.equals(hash)
            :current.sha.equals(original!=null?original.sha:baseline);
        if(official)return new Check(true,current.sha);
        if(original==null)
            throw new IOException("主界面 "+id+(image?" 画面":" 点击语音")+" 缺少当前版本的原件，请先在游戏内修复资源或重新下载");
        if(!applied.isEmpty()&&!current.sha.equals(applied))
            throw new IOException("主界面 "+id+" 已有其他修改，未覆盖，请确认后重新导入模组");
        return new Check(false,current.sha);
    }
    static final class Plan {
        final long id,donor;
        final Map<String,Check> files=new LinkedHashMap<>();
        Plan(long id,long donor){this.id=id;this.donor=donor;}
        boolean pending(){
            for(Check item:files.values())if(item.original)return true;
            return false;
        }
        // Prepare the missing parts only. The caller owns the files and sends
        // them together with the master table in one game write transaction.
        void rebuild(File cache,HomeResources.Source source,VoiceImport voices,
                     VoiceImport.Input originals,Map<String,File> changes)throws Exception{
            if(id<=0||donor<=0||id==donor)throw new IOException("主界面 "+id+" 的替换来源无效");
            for(Map.Entry<String,Check> item:files.entrySet()){
                if(!item.getValue().original)continue;
                String name=item.getKey();
                if(name.equals(PREFIX+id)||HomeResources.preview(name,id)){
                    byte[] data=name.equals(PREFIX+id)?HomeResources.replacement(source,id,donor)
                        :HomeResources.replacementPreview(source,name,id,donor);
                    File tmp=File.createTempFile("recover-home-",".dat",cache);
                    changes.put(name,tmp);
                    try(OutputStream out=new FileOutputStream(tmp)){out.write(data);}
                }else{
                    String other=name.replace("/dx_home_"+id+".pck","/dx_home_"+donor+".pck");
                    if(voices.home(changes,originals,name,other,id,donor)==0)
                        throw new IOException("主界面 "+id+" 没有可匹配的点击语音");
                }
            }
        }
    }
}
