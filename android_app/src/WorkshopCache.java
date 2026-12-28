package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Content-addressed public images only. Always authorize the list before reusing any bytes. */
final class WorkshopCache {
    private static final String PREFIX="data:image/webp;base64,";
    private static final int LIMIT=72*1024, MAX_IMAGES=384;
    private static final long DAY=86400000L;
    private final File root,images;
    WorkshopCache(File cache){root=cache;images=new File(root,"workshop-thumbs-v1");}

    private static boolean regular(File f){
        return Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS);
    }
    private File[] tiles(){
        if(!Files.isDirectory(images.toPath(),LinkOption.NOFOLLOW_LINKS))return new File[0];
        File[] all=images.listFiles(f->f.getName().matches("[0-9a-f]{64}\\.webp")&&regular(f));
        return all==null?new File[0]:all;
    }
    String hints(){
        File[] files=tiles();
        Map<File,Long> times=new HashMap<>();
        for(File f:files)times.put(f,f.lastModified());
        Arrays.sort(files,(a,b)->Long.compare(times.get(b),times.get(a)));
        StringBuilder value=new StringBuilder("1");
        for(int i=0;i<files.length;i++){
            if(i<24)value.append('.').append(files[i].getName(),0,64);
            if(i>=MAX_IMAGES)files[i].delete();
        }
        return value.toString();
    }
    private static boolean valid(String hash,byte[] data)throws Exception{
        if(data.length<12||data.length>LIMIT||!hash.matches("[a-f0-9]{64}")||
           !"RIFF".equals(new String(data,0,4,"US-ASCII"))||!"WEBP".equals(new String(data,8,4,"US-ASCII")))return false;
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);
        for(int i=0;i<32;i++)if((digest[i]&255)!=Integer.parseInt(hash.substring(i*2,i*2+2),16))return false;
        return true;
    }
    void remember(String hash,String url){
        if(!url.startsWith(PREFIX)||url.length()>100000||!hash.matches("[0-9a-f]{64}"))return;
        File tmp=null;
        try{
            byte[] data=Base64.getDecoder().decode(url.substring(PREFIX.length()));
            if(!valid(hash,data))return;
            if(!images.exists())images.mkdirs();
            if(!Files.isDirectory(images.toPath(),LinkOption.NOFOLLOW_LINKS))return;
            tmp=File.createTempFile("tile-",".tmp",images);
            Files.write(tmp.toPath(),data);
            Files.move(tmp.toPath(),new File(images,hash+".webp").toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }catch(Exception ignored){/* Disk cache is optional. */}
        finally{if(tmp!=null)tmp.delete();}
    }
    JSONObject attach(JSONObject page){
        JSONArray rows=page.optJSONArray("items");
        if(rows==null)return page;
        int remaining=440*1024;
        for(int i=0;i<rows.length();i++){
            JSONObject item=rows.optJSONObject(i);
            if(item==null||!"approved".equals(item.optString("status")))continue;
            String hash=item.optString("thumbHash");
            if(!hash.matches("[a-f0-9]{64}"))continue;
            if(item.has("thumbUrl")){remember(hash,item.optString("thumbUrl"));continue;}
            File file=new File(images,hash+".webp");
            if(!Files.isDirectory(images.toPath(),LinkOption.NOFOLLOW_LINKS)||!regular(file))continue;
            if(file.length()>LIMIT){file.delete();continue;}
            if(file.length()>remaining)continue;
            try{
                byte[] data=Files.readAllBytes(file.toPath());
                if(valid(hash,data)){
                    item.put("thumbUrl",PREFIX+Base64.getEncoder().encodeToString(data));
                    remaining-=data.length;
                }else file.delete();
            }catch(Exception ignored){/* Fall back to individual authorized preview requests. */}
        }
        return page;
    }
    // The cache root also holds unsaved edits. Never remove whole directories or arbitrary ZIPs.
    long[] manage(int clear){
        long[] sizes=new long[4];
        for(File f:tiles())account(f,0,clear,sizes);
        File[] files=root.listFiles();
        long cutoff=System.currentTimeMillis()-DAY;
        if(files!=null)for(File f:files){
            String n=f.getName();
            if(n.matches("(?:web-)?thumb-[a-zA-Z0-9_-]+\\.png"))account(f,0,clear,sizes);
            else if(f.lastModified()<cutoff){
                if(n.matches("workshop-(?:download|upload)-[0-9-]+\\.tmp"))account(f,1,clear,sizes);
                else if(n.matches("(?:workshop-bank-|preview-)[0-9-]+\\.tmp|(?:workshop-voice-|leader-voice-|wave-|clip-|preview-)[0-9-]+\\.(?:ogg|wem)"))account(f,2,clear,sizes);
            }
        }
        return sizes;
    }
    private static void account(File f,int group,int clear,long[] sizes){
        if(!regular(f))return;
        long bytes=f.length();
        if(clear==group&&f.delete())sizes[3]+=bytes;
        else sizes[group]+=bytes;
    }
}
