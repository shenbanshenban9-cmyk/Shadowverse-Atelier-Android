package com.atelier.android;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.json.*;

/** Full applied resource payloads keyed by logical name, never by a mutable game hash. */
final class AppliedResources {
    final File root;
    AppliedResources(File files)throws IOException{root=new File(files,"applied-resources-v1.1");if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法保存变更配置");}
    JSONObject index()throws Exception{File f=new File(root,"index.json");return f.isFile()?new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8)):new JSONObject();}
    File blob(JSONObject row)throws Exception{String id=row.getString("blob");if(!id.matches("[a-f0-9]{32}"))throw new IOException("变更配置编号无效");return new File(root,id);}
    void record(String name,long seed,long owner,InputStream input)throws Exception{
        record(name,seed,owner,input,null);
    }
    void record(String name,long seed,long owner,InputStream input,String gameHash)throws Exception{
        recordBatch(batch->batch.record(name,seed,owner,input,gameHash));
    }
    interface RecordAction { void run(Batch batch)throws Exception; }
    // Publish all blobs and their metadata with one atomic index replacement. Old blobs
    // stay readable until the replacement succeeds, including on a late input error.
    synchronized void recordBatch(RecordAction action)throws Exception{
        Batch batch=new Batch();
        boolean committed=false;
        try{
            action.run(batch);
            if(batch.data!=null)save(batch.data);
            committed=true;
        }finally{
            if(committed){for(JSONObject old:batch.previous)discard(old);}
            else{for(File file:batch.created)file.delete();}
        }
    }
    final class Batch {
        private JSONObject data;
        private final List<File> created=new ArrayList<>();
        private final List<JSONObject> previous=new ArrayList<>();
        private final byte[] buffer=new byte[65536];
        private Batch(){}
        // Called only after a verified game write and durable version snapshot.
        // Remove detached entries in the same commit as the replacing blobs.
        void retire(JSONArray archived)throws Exception{
            for(int i=0;i<archived.length();i++){
                JSONObject saved=archived.getJSONObject(i);
                if(!saved.optBoolean("detached"))continue;
                if(data==null)data=index();
                String name=saved.getString("name");
                JSONObject active=data.optJSONObject(name);
                if(active==null)continue;
                for(String k:new String[]{"owner","seed","sha256","gameHash"})
                    if(!saved.optString(k,"").equals(active.optString(k,"")))
                        throw new IOException("模组记录已变化，未清除当前修改："+name);
                previous.add(active);data.remove(name);
            }
        }
        JSONObject record(String name,long seed,long owner,InputStream input,String gameHash)throws Exception{
            try(InputStream in=input){
                if(data==null)data=index();
                String id=UUID.randomUUID().toString().replace("-","");
                File f=new File(root,id);
                created.add(f);
                MessageDigest sha=MessageDigest.getInstance("SHA-256");
                try(FileOutputStream out=new FileOutputStream(f)){
                    int n;long total=0;
                    while((n=in.read(buffer))!=-1){
                        if((total+=n)>512L*1024*1024)throw new IOException("变更资源过大");
                        out.write(buffer,0,n);sha.update(buffer,0,n);
                    }
                    out.getFD().sync();
                }
                if(data.has(name))previous.add(data.optJSONObject(name));
                StringBuilder hex=new StringBuilder(64);
                for(byte b:sha.digest())hex.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
                JSONObject row=new JSONObject().put("blob",id).put("seed",Long.toString(seed))
                    .put("owner",Long.toString(owner)).put("sha256",hex.toString()).put("gameHash",gameHash);
                data.put(name,row);
                return row;
            }
        }
    }
    /** Compare catalog identities, never the edited blob SHA with the game's file identifier.
     * Earlier versions recorded only the seed. Do not guess a missing prior hash. */
    static final class Changes {
        int missing,changed;
        final Set<Long> owners=new TreeSet<>();
        void inspect(JSONObject row,long owner,String currentHash,long seed)throws Exception{
            // Home recovery has its own comparison and repair flow.
            if(owner==0||owner<0&&owner>-1000000000L)return;
            if(currentHash==null)missing++;
            else {
                String previous=row.optString("gameHash","");
                if((previous.isEmpty()||previous.equals(currentHash))&&
                        (!row.has("seed")||Long.toString(seed).equals(row.getString("seed"))))return;
                changed++;
            }
            owners.add(owner);
        }
        String summary(Map<Long,String> names){
            if(owners.isEmpty())return "";
            StringBuilder out=new StringBuilder().append(owners.size()).append(" 个模组需核对（")
                    .append(changed).append(" 项资源已变更，").append(missing).append(" 项不在当前索引中）。");
            int count=0;
            for(long id:owners){
                if(++count>3){out.append("…");break;}
                out.append("\n· ");
                if(id>0)out.append(names.getOrDefault(id,"卡牌")).append(" · ").append(id);
                else out.append("场地 ").append(-1000000000L-id);
            }
            return out.append("\n请核对卡面、语音或场地。停用、卸载或覆盖失效卡牌时，会保留新原件，旧修改可在「卡牌版本」中导出。").toString();
        }
    }
    // Reclaim immutable paused blobs in one index update. Keep the source alive until
    // both the new resource index and the edit journal have been committed.
    synchronized void reactivate(File folder,JSONArray rows)throws Exception{
        reactivate(folder,rows,Collections.emptySet());
    }
    synchronized void reactivate(File folder,JSONArray rows,Set<String> replaced)throws Exception{
        if(rows.length()==0&&replaced.isEmpty())return;
        JSONObject data=index();List<File> created=new ArrayList<>();
        List<JSONObject> previous=new ArrayList<>();
        for(String name:replaced){previous.add(data.optJSONObject(name));data.remove(name);}
        try{
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                String name=row.getString("name");
                if(data.has(name))throw new IOException("这项资源已有新修改，已保留停用版本");
                String id=UUID.randomUUID().toString().replace("-","");
                File f=new File(root,id);
                PausedMods.linkOrCopy(PausedMods.blob(folder,i),f);created.add(f);
                JSONObject meta=new JSONObject(row.toString()).put("blob",id);
                if(row.has("target"))meta.put("gameHash",row.getString("target"));
                meta.remove("name");meta.remove("target");meta.remove("baseline");
                data.put(name,meta);
            }
            save(data);
        }catch(Exception failure){for(File f:created)f.delete();throw failure;}
        for(JSONObject old:previous)discard(old);
    }
    synchronized void removeAll(Collection<String> paths)throws Exception{
        if(paths.isEmpty())return;
        JSONObject data=index();List<JSONObject> old=new ArrayList<>();
        for(String path:paths){old.add(data.optJSONObject(path));data.remove(path);}
        save(data);for(JSONObject previous:old)discard(previous);
    }
    synchronized void remove(String name)throws Exception{JSONObject data=index();JSONObject previous=data.optJSONObject(name);data.remove(name);save(data);discard(previous);}
    synchronized void clear()throws Exception{JSONObject data=index();save(new JSONObject());for(Iterator<String> it=data.keys();it.hasNext();)discard(data.optJSONObject(it.next()));}
    private void discard(JSONObject row){if(row!=null)try{blob(row).delete();}catch(Exception ignored){}}
    private void save(JSONObject data)throws Exception{File f=File.createTempFile("index-",".tmp",root);try{Files.write(f.toPath(),data.toString().getBytes(StandardCharsets.UTF_8));Files.move(f.toPath(),new File(root,"index.json").toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally{f.delete();}}
}
