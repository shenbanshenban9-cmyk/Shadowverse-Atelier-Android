package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Runs with the host Android JSON jar and the compiled Atelier classes. */
public final class CardBackupsTest {
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory(Paths.get(args[0]).toRealPath(),"originals-");
        String first="AA0000000000000000",second="BB0000000000000000";
        CardBackups backups=new CardBackups(root.toFile());
        try{
            try{backups.capture(first,new byte[0]);throw new AssertionError("empty accepted");}
            catch(IOException expected){}
            backups.capture(first,new byte[]{1});
            if(!Arrays.equals(backups.capture(first,new byte[]{2}),new byte[]{1}))
                throw new AssertionError("original changed");
            backups.captureFrom(second,new ByteArrayInputStream(new byte[]{3}),null);
            Map<Long,Set<String>> rows=new LinkedHashMap<>();
            for(long id=1;id<=500;id++)rows.put(id,Collections.singleton(first));
            backups.record(rows);
            backups.record(Collections.singletonMap(500L,Collections.singleton(second)));
            if(backups.owners().size()!=500||backups.hashes(499).size()!=1
                    ||!backups.hashes(500).equals(new HashSet<>(Arrays.asList(first,second))))
                throw new AssertionError("owner index mismatch");
            Files.write(root.resolve(first),new byte[0]);
            try{backups.capture(first,new byte[]{2});throw new AssertionError("damaged original reused");}
            catch(IOException expected){}
            if(Files.size(root.resolve(first))!=0)throw new AssertionError("damaged backup overwritten");
            System.out.println("PASS first copy, empty and damaged originals, merge 500 owners");
        }finally{
            for(String file:Arrays.asList(first,second,"cards.json"))Files.deleteIfExists(root.resolve(file));
            Files.delete(root);
        }
    }
}
