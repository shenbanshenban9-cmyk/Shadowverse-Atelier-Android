package com.atelier.android;
import android.content.Context;
import android.util.Base64;
import android.graphics.BitmapFactory;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

final class ResourceUpdates {
    private final Context context;
    private final File root;
    private volatile JSONObject state=new JSONObject(),active=new JSONObject(),candidate;
    private static final int LIMIT=6291456;
    ResourceUpdates(Context c){context=c;root=new File(c.getFilesDir(),"resources.json");}
    String version(){return active.optString("sequence","内置")+"  "+active.optString("note");}
    boolean previous(){return state.optJSONObject("old")!=null;}
    String pack(Long key,String fallback,boolean global){
        JSONObject p=active.optJSONObject("packs");JSONObject cn=p==null?null:p.optJSONObject(global?"global":"cn");
        return cn==null?fallback:cn.optString(""+key,fallback);
    }
    String tint(){return active.optString("tint","");}
    String cover(int i){JSONObject covers=active.optJSONObject("covers");return covers==null?"":covers.optString("tile"+i+".webp","");}
    JSONObject verify(JSONObject packet,boolean fresh)throws Exception{
        if(packet==null)throw new IOException("资源包不存在");
        byte[] data=Base64.decode(packet.getString("data"),Base64.DEFAULT);String sig=packet.getString("signature");
        if(data.length>4194304||!sig.matches("[a-f0-9]{128}"))throw new IOException("无效资源包");
        File tmp=File.createTempFile("verify-",".bin",context.getCacheDir());
        try{
            Files.write(tmp.toPath(),data);
            Process proc=new ProcessBuilder(new File(context.getApplicationInfo().nativeLibraryDir,"libatelier_wemtool.so").getAbsolutePath(),"verify-resources",tmp.getPath(),sig).start();
            if(proc.waitFor()!=0)throw new IOException("更新签名无效，已保留当前资源");
        }finally{tmp.delete();}
        JSONObject p=new JSONObject(new String(data,"UTF-8"));
        if(p.getInt("schema")!=1||p.getInt("api")!=1||!p.getString("platform").equals("windows")||p.getInt("sequence")<=0)throw new IOException("不支持的资源版本");
        if(fresh&&p.getLong("expires")<=System.currentTimeMillis()/1000)throw new IOException("资源包已过期");
        if(fresh&&p.getInt("sequence")<=state.optInt("highest",0))throw new IOException("已检查，没有更高版本");
        if(!p.optString("tint","#ffffff").matches("#([d-fD-F][0-9a-fA-F]){3}"))throw new IOException("配色无效");
        JSONObject covers=p.optJSONObject("covers");
        if(covers!=null)for(Iterator<String> it=covers.keys();it.hasNext();){
            String k=it.next();if(!k.matches("tile[012][.]webp"))throw new IOException("未知封面");
            byte[] bytes=Base64.decode(covers.getString(k),Base64.DEFAULT);
            BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,b);
            if(!"image/webp".equals(b.outMimeType)||b.outWidth<=0||b.outHeight<=0||Math.max(b.outWidth,b.outHeight)>2048)throw new IOException("封面无效");
        }
        return p;
    }
    synchronized void load(){
        if(!root.isFile())return;
        try{if(root.length()>3L*LIMIT)return;state=new JSONObject(new String(Files.readAllBytes(root.toPath()),"UTF-8"));active=verify(state.optJSONObject("now"),false);}
        catch(Exception e){try{active=verify(state.optJSONObject("old"),false);state.put("now",state.remove("old"));}catch(Exception ignored){active=new JSONObject();}}
    }
    synchronized String check(InputStream in)throws Exception{
        candidate=null;
        ByteArrayOutputStream buf=new ByteArrayOutputStream();byte[] b=new byte[16384];int n;
        while((n=in.read(b))!=-1){if(buf.size()+n>LIMIT)throw new IOException("资源包过大");buf.write(b,0,n);}
        JSONObject packet=new JSONObject(buf.toString("UTF-8"));JSONObject p=verify(packet,true);candidate=packet;
        return "资源版本 "+p.getInt("sequence")+"\n"+p.getString("note");
    }
    String online()throws Exception{
        byte[] data=AppUpdates.fetch(AppUpdates.RESOURCES,LIMIT);
        synchronized(this){
            candidate=null;
            if(data==null)return null;
            JSONObject packet=new JSONObject(new String(data,"UTF-8"));
            JSONObject p=verify(packet,false);
            if(p.getInt("sequence")<=state.optInt("highest",0))return null;
            if(p.getLong("expires")<=System.currentTimeMillis()/1000)throw new IOException("资源包已过期");
            candidate=packet;
            return "资源 r"+p.getInt("sequence")+" · "+p.getString("note");
        }
    }
    synchronized void apply(int mode)throws Exception{
        JSONObject packet=mode==1?candidate:mode==2?state.optJSONObject("old"):null;
        JSONObject next=mode==0?new JSONObject():verify(packet,mode==1);
        JSONObject save=new JSONObject().put("now",packet).put("highest",Math.max(state.optInt("highest"),next.optInt("sequence")));
        if(mode==1)save.put("old",state.optJSONObject("now"));
        File f=File.createTempFile("hot-",".tmp",root.getParentFile());
        try{Files.write(f.toPath(),save.toString().getBytes("UTF-8"));Files.move(f.toPath(),root.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
        finally{f.delete();}
        active=next;state=save;candidate=null;
    }
}
