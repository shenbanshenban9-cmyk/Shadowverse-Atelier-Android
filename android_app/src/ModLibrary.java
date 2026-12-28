package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.LongUnaryOperator;
import org.json.*;

/** Per-channel local presets and card history. Snapshot blobs are immutable, never game paths. */
final class ModLibrary {
    private static final int MAX_DATA=4<<20;
    private final File channel,archive,metadata;
    ModLibrary(File channel)throws IOException{
        this.channel=channel;
        archive=new File(channel,"mod-versions-v1");
        metadata=new File(channel,"mod-library.json");
        if(Files.isSymbolicLink(archive.toPath())||Files.isSymbolicLink(metadata.toPath()))
            throw new IOException("模组库路径无效");
    }
    private File ownerDir(long key)throws IOException{
        File folder=new File(archive,Long.toString(key));
        if(key<=0||Files.isSymbolicLink(folder.toPath()))throw new IOException("无效卡牌编号");
        return folder;
    }
    private static void replace(File file,String value)throws IOException{
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_DATA)throw new IOException("分组和方案不能超过 4 MiB");
        File temp=File.createTempFile("library-",".tmp",file.getParentFile());
        try{
            try(FileOutputStream out=new FileOutputStream(temp)){out.write(bytes);out.getFD().sync();}
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp.toPath());}
    }
    void write(JSONObject data)throws Exception{replace(metadata,data.toString());}
    private static long bytes(File file){
        return Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)?file.length():0;
    }
    private static long folderBytes(File folder){
        long size=0;
        if(Files.isSymbolicLink(folder.toPath()))return 0;
        File[] files=folder.listFiles();
        if(files!=null)for(File file:files)size+=bytes(file);
        return size;
    }
    private static File[] dirs(File folder,String pattern){
        File[] result=folder.listFiles(f->f.getName().matches(pattern)
                &&Files.isDirectory(f.toPath(),LinkOption.NOFOLLOW_LINKS));
        return result==null?new File[0]:result;
    }
    private File[] snapshots(long key)throws IOException{return dirs(ownerDir(key),"[0-9a-f]{32}");}
    private JSONObject metadata()throws Exception{
        if(metadata.exists()&&(bytes(metadata)<2||bytes(metadata)>MAX_DATA))
            throw new IOException("分组与方案文件异常，已保留原文件");
        return metadata.exists()?new JSONObject(new String(Files.readAllBytes(metadata.toPath()),StandardCharsets.UTF_8)):new JSONObject();
    }
    JSONObject read()throws Exception{
        JSONObject data=metadata();
        JSONArray archived=new JSONArray();
        for(File card:dirs(archive,"[1-9][0-9]{0,17}")){
            long key=Long.parseLong(card.getName());
            File[] rows=snapshots(key);
            Arrays.sort(rows,Comparator.comparingLong(File::lastModified).reversed());
            for(File version:rows){
                try{
                    JSONObject item=new PausedMods(channel,key,version.getName()).read(key).getJSONObject("item");
                    archived.put(new JSONObject().put("key",card.getName()).put("name",item.getString("name"))
                        .put("id",key).put("group","cards"));
                    break;
                }catch(Exception ignored){/* An invalid copy must not hide the rest of the library. */}
            }
        }
        return new JSONObject().put("data",data).put("archived",archived);
    }
    private String pointer(long key)throws IOException{
        File f=new File(ownerDir(key),"previous");
        if(bytes(f)!=32)return "";
        String id=new String(Files.readAllBytes(f.toPath()),StandardCharsets.US_ASCII);
        return id.matches("[0-9a-f]{32}")?id:"";
    }
    void markPrevious(long key,String id)throws Exception{
        new PausedMods(channel,key,id).read(key);
        replace(new File(ownerDir(key),"previous"),id);
    }
    void remove(long key,String id)throws Exception{
        PausedMods mods=new PausedMods(channel,key,id);
        JSONArray presets=metadata().optJSONArray("presets");
        if(presets!=null)for(int i=0;i<presets.length();i++){
            JSONArray entries=presets.getJSONObject(i).getJSONArray("entries");
            for(int j=0;j<entries.length();j++){
                JSONObject entry=entries.getJSONObject(j);
                if(Long.toString(key).equals(entry.optString("key"))&&id.equals(entry.optString("version")))
                    throw new IOException("此版本正在搭配方案中使用，请先修改方案");
            }
        }
        boolean previous=id.equals(pointer(key));
        mods.forget(key);
        if(previous)Files.deleteIfExists(new File(ownerDir(key),"previous").toPath());
    }
    JSONObject versions(long key)throws Exception{
        List<JSONObject> entries=new ArrayList<>();
        String previous=pointer(key),available="";
        for(File dir:snapshots(key)){
            String id=dir.getName();
            JSONObject info=new JSONObject().put("id",id).put("bytes",folderBytes(dir));
            try{
                JSONObject pack=new PausedMods(channel,key,id).read(key);
                info.put("name",pack.getString("label")).put("time",pack.getLong("time"))
                    .put("tags",pack.getJSONObject("item").getJSONArray("tags"));
                if(pack.optBoolean("detached"))info.put("detached",true);
                if(bytes(new File(dir,"cover.png"))>0)
                    info.put("cover","https://atelier.invalid/mod-version/"+key+"/"+id);
                if(id.equals(previous)&&!pack.optBoolean("detached"))available=id;
            }catch(Exception bad){
                info.put("name","存档异常").put("damaged",true).put("time",0).put("tags",new JSONArray());
            }
            entries.add(info);
        }
        entries.sort((a,b)->Long.compare(b.optLong("time"),a.optLong("time")));
        return new JSONObject().put("versions",new JSONArray(entries)).put("previousId",available);
    }
    InputStream cover(long key,String id)throws Exception{
        File image=new File(new PausedMods(channel,key,id).folder(key),"cover.png");
        if(bytes(image)<1||image.length()>2<<20)throw new IOException("没有可用的版本预览");
        return new FileInputStream(image);
    }
    // Compare only semantic content. Blob file names are regenerated every time a version is enabled.
    private static String fingerprint(JSONObject pack)throws Exception{
        SortedMap<String,String> files=new TreeMap<>();
        JSONArray rows=pack.getJSONArray("resources");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            files.put(row.getString("name"),row.getString("target")+":"+row.getString("sha256")+":"+row.getString("baseline"));
        }
        String text=new JSONArray().put(pack.getString("master")).put(new JSONObject(files))
            .put(pack.getJSONObject("edits")).put(pack.optJSONObject("installed")).toString();
        return PausedMods.digest(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    static boolean same(JSONObject a,JSONObject b)throws Exception{
        return a.getString("server").equals(b.getString("server"))&&fingerprint(a).equals(fingerprint(b));
    }
    String store(long key,String label,boolean automatic,JSONObject pack,AppliedResources applied,byte[] preview,File paused)throws Exception{
        if(!"cards".equals(pack.getJSONObject("item").getString("group"))||key<=0)
            throw new IOException("请选择卡牌模组");
        label=label.trim();
        if(label.isEmpty())label=pack.getJSONObject("item").getString("name");
        if(label.length()>160)throw new IOException("版本名称过长");
        String id=UUID.randomUUID().toString().replace("-","");
        if(automatic){
            String fingerprint=fingerprint(pack);
            // Reuse a byte-identical auto snapshot without ever replacing a manually named version.
            id=fingerprint.substring(0,32);
            PausedMods history=new PausedMods(channel,key,id);
            if(history.folder(key).exists()){
                JSONObject old=history.read(key);
                if(!fingerprint.equals(old.optString("fingerprint"))||!fingerprint.equals(fingerprint(old)))
                    throw new IOException("旧版本存档异常，请先核对");
                JSONArray rows=old.getJSONArray("resources");
                for(int i=0;i<rows.length();i++){
                    File blob=PausedMods.blob(history.folder(key),i);
                    if(bytes(blob)==0||!PausedMods.digest(new FileInputStream(blob)).equals(rows.getJSONObject(i).getString("sha256")))
                        throw new IOException("自动存档校验失败，未覆盖当前版本");
                }
                return id;
            }
            pack.put("fingerprint",fingerprint);
        }
        pack.put("label",label).put("time",System.currentTimeMillis());
        new PausedMods(channel,key,id).save(key,pack,applied,null,preview,paused);
        return id;
    }
    String savePaused(long key,String label,boolean automatic)throws Exception{
        PausedMods paused=new PausedMods(channel);
        return store(key,label,automatic,paused.read(key),null,null,paused.folder(key));
    }
    private static final class Sizes{
        long bytes,history,backup;
        final Set<String> originals=new HashSet<>();
    }
    JSONObject stats(CardBackups backups,LongUnaryOperator owner,File cache)throws Exception{
        return stats(backups,owner,Collections.emptyMap(),cache);
    }
    JSONObject stats(CardBackups backups,LongUnaryOperator owner,Map<Long,Long> fields,File cache)throws Exception{
        Map<Long,Sizes> totals=new LinkedHashMap<>();
        AppliedResources applied=new AppliedResources(channel);
        JSONObject index=applied.index();
        for(Iterator<String> it=index.keys();it.hasNext();){
            JSONObject row=index.getJSONObject(it.next());long key=owner.applyAsLong(row.getLong("owner"));
            if(key!=0)totals.computeIfAbsent(key,k->new Sizes()).bytes+=bytes(applied.blob(row));
        }
        JSONObject edits=new EditJournal(channel).read();
        for(String name:new String[]{"homes","leaders","stages","names","fields"}){
            JSONObject section=edits.optJSONObject(name);
            if(section==null)continue;
            for(Iterator<String> it=section.keys();it.hasNext();){
                String key=it.next();long n=Long.parseLong(key);
                long id="fields".equals(name)?fields.getOrDefault(n,0L):
                    "homes".equals(name)?-n:"leaders".equals(name)?LeaderEngine.owner((int)n):
                    "stages".equals(name)?-1000000000L-n:owner.applyAsLong(n);
                if(id==0)continue;
                Sizes row=totals.computeIfAbsent(id,k->new Sizes());
                row.bytes+=section.get(key).toString().getBytes(StandardCharsets.UTF_8).length;
                if("stages".equals(name))row.bytes+=bytes(new File(channel,"stage-"+n+".png"));
            }
        }
        File disabled=new File(channel,"disabled-mods-v1");
        if(!Files.isSymbolicLink(disabled.toPath()))for(File folder:dirs(disabled,"-?[1-9][0-9]{0,17}"))
            totals.computeIfAbsent(Long.parseLong(folder.getName()),k->new Sizes()).bytes+=folderBytes(folder);
        for(File folder:dirs(archive,"[1-9][0-9]{0,17}")){
            long key=Long.parseLong(folder.getName());
            Sizes row=totals.computeIfAbsent(key,k->new Sizes());
            for(File snapshot:snapshots(key))row.history+=folderBytes(snapshot);
        }
        Map<String,Long> hashes=new HashMap<>();
        long backupTotal=0;
        for(Map.Entry<Long,Set<String>> item:backups.byOwner().entrySet()){
            long key=owner.applyAsLong(item.getKey());
            Sizes row=key==0?null:totals.computeIfAbsent(key,k->new Sizes());
            for(String hash:item.getValue()){
                if(!hashes.containsKey(hash)){
                    long size=bytes(backups.originalFile(hash));
                    hashes.put(hash,size);backupTotal+=size;
                }
                if(row!=null&&row.originals.add(hash))row.backup+=hashes.get(hash);
            }
        }
        long[] sizes=new WorkshopCache(cache).manage(-1);
        JSONArray items=new JSONArray();
        for(Map.Entry<Long,Sizes> entry:totals.entrySet()){
            Sizes row=entry.getValue();
            items.put(new JSONObject().put("key",entry.getKey().toString()).put("bytes",row.bytes)
                    .put("backup",row.backup).put("versions",row.history));
        }
        return new JSONObject().put("items",items).put("backupTotal",backupTotal).put("cache",sizes[0]+sizes[1]+sizes[2]);
    }
}
