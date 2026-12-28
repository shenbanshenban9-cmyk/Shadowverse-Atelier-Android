package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Synthetic Android import and rollback stress. Pass -Datelier.stress.extended=true for 2048 mods. */
public final class ModBatchStressTest {
    private static final int COUNT=Boolean.getBoolean("atelier.stress.extended")?2048:512;
    private static final int PAUSE=64,WRITES=96;
    private static final long BASE=11000000L,SEED=9007199254740993L;
    private static String name(int i){return (i%4==0?"sound/Android/":"Card/Textures/")+(BASE+i);}
    private static String hash(int i){return "AB1234567890"+(BASE+i);}
    private static byte[] data(int i,int length){
        byte[] payload=new byte[length];new Random(i).nextBytes(payload);return payload;
    }
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    private static void catalog(File root)throws Exception{
        AppliedResources applied=new AppliedResources(root);
        long start=System.nanoTime();
        applied.recordBatch(batch->{
            for(int i=0;i<COUNT;i++){
                JSONObject row=batch.record(name(i),SEED+i,BASE+i,new ByteArrayInputStream(data(i,4096)),hash(i));
                if(i%4==0)row.put("media",new JSONArray().put(i));
            }
        });
        long millis=(System.nanoTime()-start)/1_000_000;
        JSONObject index=applied.index();
        check(index.length()==COUNT,"catalog size");
        Path manifest=applied.root.toPath().resolve("index.json");
        byte[] before=Files.readAllBytes(manifest);
        try{
            applied.recordBatch(batch->{
                for(int i=0;i<COUNT-1;i++)
                    batch.record(name(i),i,BASE+i,new ByteArrayInputStream(data(i,128)),hash(i));
                check(Arrays.equals(before,Files.readAllBytes(manifest)),"published before last item");
                batch.record(name(COUNT-1),0,BASE+COUNT-1,new InputStream(){
                    public int read()throws IOException{throw new IOException("interrupted");}
                },hash(COUNT-1));
            });
            throw new AssertionError("late interruption accepted");
        }catch(IOException expected){check("interrupted".equals(expected.getMessage()),"wrong interruption");}
        check(Arrays.equals(before,Files.readAllBytes(manifest)),"old index lost");
        check(applied.root.list().length==COUNT+1,"abandoned blobs");
        AppliedResources.Changes changes=new AppliedResources.Changes();
        for(int i=0;i<COUNT;i++){
            JSONObject row=index.getJSONObject(name(i));
            check(Long.parseLong(row.getString("seed"))==SEED+i,"seed precision");
            if(i%4==0)check(row.getJSONArray("media").getInt(0)==i,"voice metadata");
            check(Arrays.equals(data(i,4096),Files.readAllBytes(applied.blob(row).toPath())),"lost old bytes");
            changes.inspect(row,BASE+i,i%8==0?null:hash(i),SEED+i+(i%8==1?1:0));
        }
        check(changes.changed==COUNT/8&&changes.missing==COUNT/8&&changes.owners.size()==COUNT/4,"changed catalog");
        CardBackups backups=new CardBackups(new File(root,"backup"));
        Map<Long,Set<String>> owners=new LinkedHashMap<>();
        String shared=hash(COUNT);
        backups.capture(shared,new byte[]{1,2,3});
        for(int i=0;i<COUNT;i++)owners.put(BASE+i,Collections.singleton(shared));
        backups.record(owners);
        check(Arrays.equals(new byte[]{1,2,3},backups.capture(shared,new byte[]{9})),"original overwritten");
        ModLibrary library=new ModLibrary(root);
        JSONObject stats=library.stats(backups,id->id,Files.createDirectory(root.toPath().resolve("cache")).toFile());
        JSONArray sizes=stats.getJSONArray("items");
        check(sizes.length()==COUNT&&stats.getLong("backupTotal")==3,"shared backup duplicated");
        for(int i=0;i<COUNT;i++)check(sizes.getJSONObject(i).getLong("bytes")==4096,"wrong size");

        PausedMods paused=new PausedMods(root);
        JSONArray visible=new JSONArray();
        Set<String> names=new HashSet<>();
        for(int i=0;i<PAUSE;i++){
            long owner=BASE+i;
            JSONObject item=new JSONObject().put("name","Batch "+i).put("key",Long.toString(owner))
                .put("group","cards").put("tags",new JSONArray().put("卡面"));
            JSONObject row=index.getJSONObject(name(i)).put("name",name(i)).put("target",hash(i));
            paused.save(owner,new JSONObject().put("item",item).put("resources",new JSONArray().put(row)),applied,null,null);
            visible.put(item);names.add(name(i));
        }
        paused.append(visible,null);
        check(visible.length()==2*PAUSE,"inactive mods hidden");
        for(int i=PAUSE;i<2*PAUSE;i++)check(visible.getJSONObject(i).getBoolean("conflict"),"missing conflict");
        applied.removeAll(names);
        check(applied.index().length()==COUNT-PAUSE,"batch removal");
        for(int i=0;i<PAUSE;i++){
            long owner=BASE+i;
            JSONArray rows=paused.read(owner).getJSONArray("resources");
            applied.reactivate(paused.folder(owner),rows);
            if(i==0){
                try{applied.reactivate(paused.folder(owner),rows);throw new AssertionError("silent overwrite");}
                catch(IOException expected){check(expected.getMessage().contains("已有新修改"),"wrong conflict");}
            }
            paused.forget(owner);
        }
        JSONObject restored=applied.index();
        check(restored.length()==COUNT,"missing resumed mods");
        for(int i=0;i<PAUSE;i++)check(Arrays.equals(data(i,4096),
            Files.readAllBytes(applied.blob(restored.getJSONObject(name(i))).toPath())),"reactivation changed bytes");
        applied.recordBatch(batch->{
            for(int i=0;i<COUNT;i++)
                batch.record(name(i),i,BASE+i,new ByteArrayInputStream(data(i,32)),hash(i));
        });
        check(applied.root.list().length==COUNT+1,"obsolete blobs retained");
        check(applied.index().getJSONObject(name(COUNT-1)).getLong("seed")==COUNT-1,"last item");
        System.out.println("PASS "+COUNT+" mods x 4 KiB import index ("+millis+" ms), last-item failure, shared backups, "
            +PAUSE+" conflicts and resumes, "+changes.owners.size()+" catalog changes");
    }
    private static String path(int i){return "dat/AB/"+hash(i);}
    private static byte[] replacement(int i){return data(-i-1,i%2==0?65539:21);}
    private static void transaction(Path game)throws Exception{
        Path dat=Files.createDirectories(game.resolve("dat/AB"));
        Path meta=Files.write(game.resolve("meta"),data(42,23));
        String fingerprint=PausedMods.digest(Files.newInputStream(meta));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)){
            for(int i=0;i<WRITES;i++){
                Files.write(game.resolve(path(i)),data(i,i+1));
                zip.putNextEntry(new ZipEntry(path(i)));zip.write(replacement(i));zip.closeEntry();
            }
        }
        byte[] payload=bytes.toByteArray();
        Path last=game.resolve(path(WRITES-1));
        byte[] concurrent=data(-1,WRITES);
        InputStream changed=new ByteArrayInputStream(payload){
            @Override public void close()throws IOException{
                Files.write(last,concurrent);
                super.close();
            }
        };
        try{
            ResourceTransaction.apply(game.toFile(),changed,fingerprint,WRITES);
            throw new AssertionError("concurrent write lost");
        }catch(IOException expected){check(expected.getMessage().contains("游戏资源正在变化"),"wrong race");}
        for(int i=0;i<WRITES;i++)check(Arrays.equals(Files.readAllBytes(game.resolve(path(i))),
            i==WRITES-1?concurrent:data(i,i+1)),"partial rollback "+i);
        check(dat.toFile().list().length==WRITES,"rollback left temp files");
        check(ResourceTransaction.apply(game.toFile(),new ByteArrayInputStream(payload),fingerprint,WRITES)==WRITES,"retry");
        for(int i=0;i<WRITES;i++)check(Arrays.equals(replacement(i),Files.readAllBytes(game.resolve(path(i)))),"retry bytes");
        check(dat.toFile().list().length==WRITES,"commit left temp files");
        System.out.println("PASS concurrent change on file 96, rollback of 95 commits and successful full retry");
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory(Paths.get(args[0]).toRealPath(),"mod-stress-");
        catalog(root.toFile());
        transaction(root.resolve("game"));
    }
}
