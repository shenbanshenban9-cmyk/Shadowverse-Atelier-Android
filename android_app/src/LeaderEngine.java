package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.json.*;

/** No game paths cross JNI. A disposable snapshot is the only writable native input. */
final class LeaderEngine {
    static final String MASTER="Master/mastermemory.bytes";
    static final long OWNER_BASE=-2000000000L;
    static long owner(int id){return OWNER_BASE-id;}
    static int id(long owner){return owner<OWNER_BASE&&owner>=OWNER_BASE-999999?(int)(OWNER_BASE-owner):0;}
    static class Entry {
        final String path,hash;
        final long seed;
        Entry(String path,String hash,long seed){this.path=path;this.hash=hash;this.seed=seed;}
    }
    interface Source {
        InputStream open(String hash)throws Exception;
        byte[] original(String hash)throws Exception;
    }
    private static native byte[] execute(byte[] request);
    private final File root, library;
    private final Map<String,? extends Entry> entries;
    private final Map<String,List<String>> deps;
    private final Source source;
    private static final String[] PREFIXES={
        "UI/Deck/utx_tex_deck_set_leader_","UI/ClassChar/","UI/LeaderSkinFrame/","UI/BattleLeaderSkinBG/",
        "UI/LeaderSkinThumbnail/","UI/LeaderSkinHologram/","Prefabs/LeaderSkin/","Battle/Textures/LeaderSkin",
        "Battle/Timeline/Evolve_","Battle/Timeline/Excite_","Battle/Timeline/skin_class_",
        "Battle/Effect/Prefab/cmn_high_evo_","Battle/Effect/Prefab/skn_class_","sound/Android/d/"
    };
    private static boolean relevant(String key){
        for(String prefix:PREFIXES)if(key.startsWith(prefix))return true;
        return false;
    }
    static boolean ownedArtwork(String key,int id){
        return relevant(key)&&!key.startsWith("sound/")&&belongs(key,id);
    }
    private static boolean belongs(String key,int id){
        if(key.startsWith("sound/"))return key.endsWith("/dx_btl_"+id+".pck");
        String token="_"+id;
        int p=key.indexOf(token);
        return p>=0&&(p+token.length()==key.length()||key.charAt(p+token.length())=='_');
    }
    static String picture(int id,int slot)throws IOException{
        switch(slot){
            case 0:return "UI/ClassChar/utx_btn_leader_skin_"+id;
            case 1:return "UI/Deck/utx_tex_deck_set_leader_"+id;
            case 2:return "UI/Deck/utx_tex_deck_set_leader_"+id+"_char";
            case 3:return "UI/ClassChar/utx_pict_leader_"+id+"_00";
            case 4:return "UI/LeaderSkinFrame/utx_base_btl_leader_"+id;
            case 5:return "UI/BattleLeaderSkinBG/utx_base_btl_leader_"+id+"_bg";
            case 6:return "UI/LeaderSkinFrame/utx_base_btl_evo_frame_"+id+"_active";
            case 7:return "UI/LeaderSkinFrame/utx_base_btl_evo_frame_"+id+"_super_active";
            default:throw new IOException("未知主战者图片");
        }
    }
    LeaderEngine(File root,File library,Map<String,? extends Entry> entries,Map<String,List<String>> deps,Source source){
        this.root=root;this.library=library;this.entries=entries;this.deps=deps;this.source=source;
    }
    static void erase(File file){
        if(!Files.isSymbolicLink(file.toPath())&&file.isDirectory()){
            File[] children=file.listFiles();if(children!=null)for(File f:children)erase(f);
        }
        file.delete();
    }
    static byte[] digest(InputStream in)throws Exception{
        try(InputStream data=in){MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] b=new byte[65536];int n;
            while((n=data.read(b))!=-1)sha.update(b,0,n);
            return sha.digest();}
    }
    final class Job implements AutoCloseable {
        private final File stage,current,baseline;
        private final Map<String,byte[]> before=new LinkedHashMap<>();
        private final Map<String,Entry> byHash=new LinkedHashMap<>();
        private final Set<String> allowed=new HashSet<>();
        private final JSONArray rows=new JSONArray();
        Job()throws IOException{
            stage=Files.createTempDirectory(root.toPath(),"leader-job-").toFile();
            current=new File(stage,"current");baseline=new File(stage,"original/0");
            if(!current.mkdirs()||!baseline.mkdirs()||!new File(stage,"session").mkdir()){close();throw new IOException("无法创建主战者临时目录");}
        }
        @Override public void close(){erase(stage);}
        File file(String hash){return new File(current,hash);}
        private void add(String key,boolean copy,boolean writable,byte[] input,boolean original)throws Exception{
            Entry entry=entries.get(key);if(entry==null)return;
            String hash=entry.hash;
            if(!hash.matches("[A-Za-z0-9]{16,128}"))throw new IOException("资源标识无效");
            rows.put(new JSONArray().put(key).put(hash).put(entry.seed));
            if(writable)allowed.add(hash);
            if(!copy||byHash.containsKey(hash))return;
            File dest=file(hash);
            if(input!=null)Files.write(dest.toPath(),input);
            else try(InputStream stream=source.open(hash)){Files.copy(stream,dest.toPath());}
            catch(IOException e){
                if(key.endsWith(".pck")){dest.delete();return;}
                throw new IOException("请在游戏中下载完整资源，缺少 "+key,e);
            }
            byHash.put(hash,entry);
            if(original){
                byte[] raw=source.original(hash);
                if(raw!=null)Files.write(new File(baseline,hash).toPath(),raw);
            }
            if(writable)before.put(hash,digest(new FileInputStream(dest)));
        }
        byte[] run(JSONObject req,byte[] master)throws Exception{
            return Files.readAllBytes(process(req,master).toPath());
        }
        private File process(JSONObject req,byte[] master)throws Exception{
            String op=req.getString("op");
            int id=req.optInt("id",req.optInt("target",0));
            int donor=req.optBoolean("classic")?1001:req.optInt("donor",0);
            boolean apply=op.equals("leader-apply"),restore=op.equals("leader-restore"),edit=apply||restore;
            boolean replay=op.equals("leader-replay"),list=op.equals("leader-list");
            boolean original=req.optBoolean("original")||edit||replay;
            if(edit&&(id<=0||id>999999||apply&&donor<=0))throw new IOException("无效的主战者编号");
            if(list||edit||replay||op.equals("leader-detail"))add(MASTER,true,edit||replay,master,original);
            if(apply)add("shader",true,false,null,false);
            if(edit||list||replay){
                Set<String> required=new LinkedHashSet<>(),targets=new HashSet<>();
                for(String key:entries.keySet()){
                    if(!relevant(key))continue;
                    if(list||replay){add(key,false,false,null,false);continue;}
                    if(belongs(key,id)){required.add(key);targets.add(key);}
                    if(apply&&belongs(key,donor))required.add(key);
                }
                if(apply){
                    Deque<String> pending=new ArrayDeque<>(required);
                    while(!pending.isEmpty()){
                        for(String key:deps.getOrDefault(pending.removeFirst(),Collections.emptyList())){
                            if(!"shader".equals(key)&&required.add(key))pending.add(key);
                        }
                    }
                }
                for(String key:required)add(key,true,targets.contains(key),null,original);
            }else if(op.equals("leader-picture"))add(picture(id,req.getInt("slot")),true,false,null,original);
            else if(op.equals("leader-spine")){
                boolean vs=req.optInt("variant")==1;
                add("Prefabs/LeaderSkin/"+(vs?"vs_":"class_")+id,true,false,null,original);
                if(!vs)add("Battle/Timeline/Evolve_"+id,true,false,null,original);
            }else if(op.equals("leader-detail")||op.equals("leader-wav")){
                for(String lang:new String[]{"Japanese(JP)","English(US)"})
                    add("sound/Android/d/"+lang+"/dx_btl_"+id+".pck",true,false,null,original);
            }
            req.put("assets",rows).put("stage",stage.getAbsolutePath()).put("library",library.getAbsolutePath());
            byte[] error=execute(req.toString().getBytes(StandardCharsets.UTF_8));
            if(error==null||error.length!=0)throw new IOException(error==null?"主战者引擎异常":new String(error,StandardCharsets.UTF_8));
            return new File(stage,"response");
        }
        Map<String,Entry> changes()throws Exception{
            Map<String,Entry> result=new LinkedHashMap<>();
            for(String hash:before.keySet()){
                if(!allowed.contains(hash)||Arrays.equals(before.get(hash),digest(new FileInputStream(file(hash)))))continue;
                result.put(hash,byHash.get(hash));
            }
            return result;
        }
        void verify(String hash)throws Exception{
            if(!before.containsKey(hash)||!Arrays.equals(before.get(hash),digest(source.open(hash))))
                throw new IOException("游戏资源已变化，请重新读取游戏目录");
        }
    }
    // Linux keeps the open file readable after unlink. A 4K Spine JSON can be
    // tens of megabytes, so stream it directly to WebView without a Java copy.
    InputStream stream(JSONObject req)throws Exception{
        try(Job job=new Job()){return new FileInputStream(job.process(req,null));}
    }
    byte[] read(JSONObject req)throws Exception{
        try(Job job=new Job()){return job.run(req,null);}
    }
    byte[] replay(byte[] master,JSONObject plans,boolean restore)throws Exception{
        if(plans==null||plans.length()==0)return master;
        try(Job job=new Job()){
            job.run(new JSONObject().put("op","leader-replay").put("records",plans).put("restore",restore),master);
            return Files.readAllBytes(job.file(entries.get(MASTER).hash).toPath());
        }
    }
}
