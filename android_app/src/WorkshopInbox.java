package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Workshop downloads persist only as a verified conversion in the private inbox. */
final class WorkshopInbox {
    interface Convert {void run(File source,File target)throws Exception;}
    interface Inspect {JSONObject read(File file)throws Exception;}

    // Serialize startup cleanup and downloads across Activity recreation.
    static synchronized void cleanup(File cache,File inbox)throws IOException{
        for(File directory:new File[]{cache,inbox}){
            String pattern=directory==cache?"workshop-(download|bank)-[0-9-]+[.]tmp":"workshop-import-[0-9-]+[.]tmp";
            File[] files=directory.listFiles((dir,name)->name.matches(pattern));
            if(files!=null)for(File file:files)if(file.isFile())Files.deleteIfExists(file.toPath());
        }
    }

    static synchronized boolean receive(File cache,File inbox,Convert job)throws Exception{
        File target=File.createTempFile("workshop-import-",".tmp",inbox);
        try{
            File source=File.createTempFile("workshop-download-",".tmp",cache);
            try{job.run(source,target);}finally{Files.deleteIfExists(source.toPath());}
            if(target.length()==0)throw new IOException("卡牌创意工坊转换结果为空");
            File[] files=inbox.listFiles((dir,name)->name.matches("[a-f0-9-]{36}[.]zip"));
            if(files==null)throw new IOException("待导入目录不可读");
            String digest=null;
            for(File file:files)if(file.length()==target.length()&&file.isFile()){
                if(digest==null)digest=PausedMods.digest(new FileInputStream(target));
                if(digest.equals(PausedMods.digest(new FileInputStream(file))))return false;
            }
            Files.move(target.toPath(),new File(inbox,UUID.randomUUID()+".zip").toPath(),StandardCopyOption.ATOMIC_MOVE);
            return true;
        }finally{Files.deleteIfExists(target.toPath());}
    }

    static int collectTransfers(File inbox,Inspect inspect,List<File> transfers)throws Exception{
        File[] files=inbox.listFiles((dir,name)->name.matches("[a-f0-9-]{36}[.]zip"));
        if(files==null)throw new IOException("待导入目录不可读");
        int count=0;
        for(File file:files){
            JSONObject pack=inspect.read(file);
            if(pack.optBoolean("workshop"))continue;
            count+=pack.getInt("count");
            transfers.add(file);
        }
        return count;
    }
}
