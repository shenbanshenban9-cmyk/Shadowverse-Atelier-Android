package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Arguments: a read-only master fixture and a scratch directory. No game access. */
public final class DatArchiveTest {
    private static final String MAIN="aa00000000000000",ART="bc12345678900000",OTHER="de12345678900000";
    private static final String TEXTURE="Card/Textures/example",SECOND="Card/Textures/unselected";
    private static void check(boolean value,String what){if(!value)throw new AssertionError(what);}
    private static byte[] member(ZipFile zip,String hash)throws Exception{
        ZipEntry entry=zip.getEntry("dat/"+hash.substring(0,2)+"/"+hash);
        check(entry!=null,"missing dat file "+hash);
        try(DataInputStream in=new DataInputStream(zip.getInputStream(entry))){
            byte[] b=new byte[(int)entry.getSize()];in.readFully(b);return b;
        }
    }
    public static void main(String[] args)throws Exception{
        File scratch=Files.createTempDirectory(new File(args[1]).toPath(),"dat-check-").toFile();
        byte[] base=Files.readAllBytes(new File(args[0]).toPath());
        MasterTable original=new MasterTable(base),installed=new MasterTable(base);
        Map<Long,float[]> fields=original.fieldDefaults();
        List<Long> cards=new ArrayList<>(),resources=new ArrayList<>();
        for(long id:original.cardKeys.keySet()){
            if(original.modOwner(id)!=id||original.name(id).isEmpty())continue;
            if(!cards.isEmpty()&&!Collections.disjoint(original.resourcesFor(cards.get(0)),original.resourcesFor(id)))continue;
            for(long r:original.resourcesFor(id))if(fields.containsKey(r)){
                cards.add(id);resources.add(r);break;
            }
            if(cards.size()==2)break;
        }
        check(cards.size()==2,"two independent cards needed");
        for(int n=0;n<2;n++){
            installed.rename(cards.get(n),"测试改名"+n);
            installed.setResourceField(resources.get(n),0,new float[]{1.14f,1.13f,.21f,-.18f});
        }
        EditJournal journal=new EditJournal(scratch);
        JSONObject edits=journal.snapshot(installed);
        CardBackups originals=new CardBackups(new File(scratch,"originals"));
        originals.capture(MAIN,base);
        AppliedResources store=new AppliedResources(scratch);
        Map<String,LeaderEngine.Entry> assets=new LinkedHashMap<>();
        assets.put(LeaderEngine.MASTER,new LeaderEngine.Entry(LeaderEngine.MASTER,MAIN,0));
        assets.put(TEXTURE,new LeaderEngine.Entry(TEXTURE,ART,Long.MAX_VALUE));
        assets.put(SECOND,new LeaderEngine.Entry(SECOND,OTHER,2));
        byte[] art={10,3,4,5},other={7,5,3};
        store.record(TEXTURE,Long.MAX_VALUE,cards.get(0),new ByteArrayInputStream(art));
        store.record(SECOND,2,cards.get(1),new ByteArrayInputStream(other));
        DatArchive pack=new DatArchive(assets,new MasterTable(installed.encode()),originals,store,
            name->new ByteArrayInputStream(TEXTURE.equals(name)?art:other),
            (bytes,j)->{throw new AssertionError("unexpected leader");});
        File file=new File(scratch,"中文包.zip");
        Set<Long> one=Collections.singleton(cards.get(0));
        check(pack.write(file,one,edits)==2,"single count");
        try(ZipFile zip=new ZipFile(file)){
            check(zip.size()==2,"unexpected files");
            check(Arrays.equals(member(zip,ART),art),"edited image");
            MasterTable saved=new MasterTable(member(zip,MAIN));
            for(int n=0;n<2;n++){
                MasterTable expected=n==0?installed:original;
                check(saved.name(cards.get(n)).equals(expected.name(cards.get(n))),"name "+n);
                check(Arrays.equals(saved.resourceField(resources.get(n),0,false),
                    expected.resourceField(resources.get(n),0,false)),"field "+n);
            }
        }
        check(pack.write(file,new HashSet<>(cards),edits)==3,"shared master deduplication");
        check(pack.write(file,one,new JSONObject())==1,"image only");
        store.remove(TEXTURE);
        check(pack.write(file,one,edits)==1,"text and field only");
        try{pack.write(file,one,new JSONObject());throw new AssertionError("empty export");}
        catch(IOException expected){check(expected.getMessage().contains("生效资源"),"empty reason");}
        other[0]++;
        try{pack.write(file,new HashSet<>(cards),edits);throw new AssertionError("stale export");}
        catch(IOException expected){check(expected.getMessage().contains("资源已发生变化"),"stale reason");}
        check(Arrays.equals(base,originals.read(MAIN)),"untouched original");
        System.out.println("dat ZIP selection, paths, name, field, split, deduplication and stale data passed: "+cards);
    }
}
