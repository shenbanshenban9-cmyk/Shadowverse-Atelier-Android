package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.JSONObject;

/** Android runtime test. All data is confined to a disposable fixture folder. */
public final class HomeRecoveryDeviceTest {
    static void check(boolean yes,String reason){if(!yes)throw new AssertionError(reason);}
    public static void main(String[] args)throws Exception{
        Path root=Paths.get(args[0]).toRealPath(),scratch=Files.createTempDirectory(root,"profile-");
        Path key=scratch.resolve("bundle.bin");
        try(ZipFile apk=new ZipFile(args[1]);InputStream in=apk.getInputStream(apk.getEntry("assets/bundle.bin"))){
            Files.copy(in,key);
        }
        HomeRecoveryTest.main(new String[]{root.toString(),key.toString()});
        Map<String,String> names=new HashMap<>();
        for(String line:Files.readAllLines(root.resolve("resources.tsv"))){
            String[] row=line.split("\\t");names.put(row[0],row[1]);
        }
        long id=HomeRecoveryTest.ID,donor=HomeRecoveryTest.DONOR;
        String art=HomeRecoveryTest.ART,hash=names.get(art);
        byte[] raw=Files.readAllBytes(root.resolve(names.get("Master/mastermemory.bytes")));
        EditJournal log=new EditJournal(scratch.toFile());
        CardBackups backup=new CardBackups(scratch.resolve("originals").toFile());
        AppliedResources applied=new AppliedResources(scratch.toFile());
        log.home(id,donor,false);
        JSONObject prior=log.read();
        check(prior.getJSONObject("homes").getLong(""+id)==donor,"logical donor");
        MasterTable original=new MasterTable(raw),next=new MasterTable(raw);
        check(EditJournal.replay(prior,next,original)==1,"edit count");
        check(next.homeMessages(id).equals(original.homeMessages(donor)),"wrong donor subtitles");
        EditJournal.restore(prior,next,original);
        check(next.homeMessages(id).equals(original.homeMessages(id)),"wrong original subtitles");
        String oldHash="ABCDEFGHIJKLMNOPQRSTUV1234";
        backup.capture(oldHash,new byte[]{1,2,3});
        backup.record(Collections.singletonMap(-id,Collections.singleton(oldHash)));
        check(!backup.contains(hash),"should not use stale file");
        HomeRecovery.Source source=new HomeRecovery.Source(){
            public String filename(String n){return names.get(n);}
            public InputStream current(String n)throws Exception{return Files.newInputStream(root.resolve(names.get(n)));}
            public InputStream backup(String n)throws Exception{return backup.contains(names.get(n))?backup.open(names.get(n)):null;}
        };
        HomeRecovery.Check now=HomeRecovery.inspect(source,id,art,"old-applied","");
        check(now.original,"re-downloaded file");
        backup.captureFrom(hash,source.current(art),now.sha);
        backup.record(Collections.singletonMap(-id,Collections.singleton(hash)));
        check(backup.hashes(-id).containsAll(Arrays.asList(oldHash,hash)),"versioned backups");
        applied.record(art,123,-id,source.current(art));
        check(applied.index().getJSONObject(art).getLong("owner")==-id,"owner");
        applied.removeAll(Collections.singleton(art));log.home(id,0,true);
        check(log.read().getJSONObject("homes").length()==0&&applied.index().length()==0,"uninstall");
        check(EditJournal.replay(log.read(),next,original)==0,"uninstalled home reactivated");
        check(Arrays.equals(new byte[]{1,2,3},backup.read(oldHash)),"damaged old backup");
        System.out.println("PASS device journal, old and new backups, restore, no resurrection");
    }
}
