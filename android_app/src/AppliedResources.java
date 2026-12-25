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
    synchronized void record(String name,long seed,long owner,InputStream input)throws Exception{
        String id=UUID.randomUUID().toString().replace("-","");File f=new File(root,id);
        try{MessageDigest sha=MessageDigest.getInstance("SHA-256");try(InputStream in=input;FileOutputStream out=new FileOutputStream(f)){byte[] buffer=new byte[65536];int n;long total=0;while((n=in.read(buffer))!=-1){total+=n;if(total>512L*1024*1024)throw new IOException("变更资源过大");out.write(buffer,0,n);sha.update(buffer,0,n);}out.getFD().sync();}
            JSONObject data=index();JSONObject previous=data.optJSONObject(name);StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));data.put(name,new JSONObject().put("blob",id).put("seed",Long.toString(seed)).put("owner",Long.toString(owner)).put("sha256",hex));save(data);discard(previous);
        }catch(Exception e){f.delete();throw e;}
    }
    // Reclaim immutable paused blobs in one index update. Keep the source alive until
    // both the new resource index and the edit journal have been committed.
    synchronized void reactivate(File folder,JSONArray rows)throws Exception{
        if(rows.length()==0)return;
        JSONObject data=index();List<File> created=new ArrayList<>();
        try{
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                String name=row.getString("name");
                if(data.has(name))throw new IOException("这项资源已有新修改，已保留停用版本");
                String id=UUID.randomUUID().toString().replace("-","");
                File f=new File(root,id);
                PausedMods.linkOrCopy(PausedMods.blob(folder,i),f);created.add(f);
                JSONObject meta=new JSONObject(row.toString()).put("blob",id);
                meta.remove("name");meta.remove("target");meta.remove("baseline");
                data.put(name,meta);
            }
            save(data);
        }catch(Exception failure){for(File f:created)f.delete();throw failure;}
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
    synchronized void metadata(String name,String key,Object value)throws Exception{JSONObject index=index();index.getJSONObject(name).put(key,value);save(index);}
    private void save(JSONObject data)throws Exception{File f=File.createTempFile("index-",".tmp",root);try{Files.write(f.toPath(),data.toString().getBytes(StandardCharsets.UTF_8));Files.move(f.toPath(),new File(root,"index.json").toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally{f.delete();}}
}
