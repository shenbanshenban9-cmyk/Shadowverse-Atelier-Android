package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Local to one game profile. Only edited files are retained, never another copy of the backups. */
final class PausedMods {
    private final File root;
    private final String version;
    private final long card;
    PausedMods(File channel){root=new File(channel,"disabled-mods-v1");version=null;card=0;}
    /** Immutable named snapshots use precisely the same validated format as a suspended mod. */
    PausedMods(File channel,long card,String version)throws IOException{
        File versions=new File(channel,"mod-versions-v1");
        if(card<=0||version==null||!version.matches("[0-9a-f]{32}")||Files.isSymbolicLink(versions.toPath()))
            throw new IOException("卡牌版本无效");
        root=new File(versions,Long.toString(card));this.card=card;this.version=version;
    }
    File folder(long owner)throws IOException{
        if(owner==0||owner==Long.MIN_VALUE||version!=null&&owner!=card||Files.isSymbolicLink(root.toPath()))
            throw new IOException("模组编号无效");
        File dir=new File(root,version==null?Long.toString(owner):version);
        if(Files.isSymbolicLink(dir.toPath()))throw new IOException("停用存档路径无效");
        return dir;
    }
    static File blob(File folder,int n){return new File(folder,"edit-"+n);}
    static String digest(InputStream source)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=source){
            byte[] buf=new byte[65536];int n;long count=0;
            while((n=in.read(buf))!=-1){
                if((count+=n)>512L*1024*1024)throw new IOException("模组资源过大");
                sha.update(buf,0,n);
            }
        }
        StringBuilder text=new StringBuilder();
        for(byte b:sha.digest())text.append(String.format(Locale.ROOT,"%02x",b&255));
        return text.toString();
    }
    static void linkOrCopy(File from,File to)throws IOException{
        if(!from.isFile()||Files.isSymbolicLink(from.toPath()))throw new IOException("缺少保存的修改");
        // AppliedResources blobs are immutable. A new edit always gets a fresh UUID.
        try{Files.createLink(to.toPath(),from.toPath());}
        catch(IOException|UnsupportedOperationException e){Files.copy(from.toPath(),to.toPath());}
    }
    private static void discard(File dir)throws IOException{
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files){
            if(!f.getName().matches("edit-[0-9]+|cover\\.png|stage\\.png|paused\\.json")||f.isDirectory())
                throw new IOException("停用目录包含未知文件，已保留");
        }
        if(files!=null)for(File f:files)Files.deleteIfExists(f.toPath());
        Files.deleteIfExists(dir.toPath());
    }
    void forget(long owner)throws IOException{
        File f=folder(owner);
        if(!f.isDirectory())throw new IOException("停用记录不存在，请刷新");
        discard(f);
    }
    private static JSONObject readAt(File f,long owner)throws Exception{
        File info=new File(f,"paused.json");
        if(info.length()<2||info.length()>4194304||Files.isSymbolicLink(info.toPath()))throw new IOException("停用记录不完整");
        JSONObject pack=new JSONObject(new String(Files.readAllBytes(info.toPath()),StandardCharsets.UTF_8));
        JSONObject row=pack.getJSONObject("item");
        if(pack.getInt("version")!=1||!Long.toString(owner).equals(row.getString("key"))
             ||!row.has("name")||!row.has("tags")||!row.has("group")||pack.getJSONArray("resources").length()>2048)
            throw new IOException("停用记录无效，未修改游戏");
        return pack;
    }
    JSONObject read(long owner)throws Exception{return readAt(folder(owner),owner);}
    void save(long owner,JSONObject pack,AppliedResources source,File stage,byte[] preview)throws Exception{
        save(owner,pack,source,stage,preview,null);
    }
    void save(long owner,JSONObject pack,AppliedResources source,File stage,byte[] preview,File paused)throws Exception{
        File dest=folder(owner);
        if(dest.exists())throw new IOException("已有同一资源的停用版本，请先处理该记录");
        Files.createDirectories(root.toPath());
        File tmp=Files.createTempDirectory(root.toPath(),"building-").toFile();
        try{
            JSONArray rows=pack.getJSONArray("resources");
            for(int i=0;i<rows.length();i++){
                JSONObject entry=rows.getJSONObject(i);
                File target=blob(tmp,i);
                linkOrCopy(paused==null?source.blob(entry):blob(paused,i),target);
                if(!entry.getString("sha256").equals(digest(new FileInputStream(target))))
                    throw new IOException("模组暂存校验失败，未停用");
            }
            if(preview!=null&&preview.length>0)Files.write(new File(tmp,"cover.png").toPath(),preview);
            else if(paused!=null&&new File(paused,"cover.png").isFile())
                linkOrCopy(new File(paused,"cover.png"),new File(tmp,"cover.png"));
            if(stage!=null&&stage.isFile()){
                File image=new File(tmp,"stage.png");
                Files.copy(stage.toPath(),image.toPath());
                pack.put("stageDigest",digest(new FileInputStream(image)));
            }
            try(FileOutputStream file=new FileOutputStream(new File(tmp,"paused.json"))){
                file.write(pack.put("version",1).toString().getBytes(StandardCharsets.UTF_8));file.getFD().sync();
            }
            readAt(tmp,owner);
            Files.move(tmp.toPath(),dest.toPath());
        }finally{if(tmp.exists())discard(tmp);}
    }
    void append(JSONArray items,Set<Long> only)throws Exception{
        Set<String> active=new HashSet<>();
        for(int i=0;i<items.length();i++)active.add(items.getJSONObject(i).put("enabled",true).getString("key"));
        File[] dirs;
        if(only==null)dirs=root.listFiles();
        else{
            dirs=new File[only.size()];int i=0;
            for(long key:only)dirs[i++]=new File(root,Long.toString(key));
        }
        if(dirs==null)return;
        for(File dir:dirs){
            if(!dir.isDirectory()||!dir.getName().matches("-?[1-9][0-9]{0,17}")||Files.isSymbolicLink(dir.toPath()))continue;
            String key=dir.getName();long owner=Long.parseLong(key);
            JSONObject row;
            try{row=read(owner).getJSONObject("item");}
            catch(Exception broken){
                int leader=LeaderEngine.id(owner);
                String kind=owner>0?"cards":leader!=0?"leaders":owner<=-1000000000L?"stages":"homes";
                row=new JSONObject().put("group",kind).put("key",key).put("id",leader!=0?leader:owner<=-1000000000L?-1000000000L-owner:Math.abs(owner))
                    .put("tags",new JSONArray()).put("name","停用记录异常 · "+key).put("modified",0).put("damaged",true);
            }
            if(active.contains(key))row.put("key","paused-"+key).put("conflict",true);
            if(new File(dir,"cover.png").isFile())row.put("cover","https://atelier.invalid/paused/"+key+"?v="+dir.lastModified());
            row.put("storedKey",key).put("enabled",false).put("index",items.length());
            items.put(row);
        }
    }
}
