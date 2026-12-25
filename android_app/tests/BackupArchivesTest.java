package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public final class BackupArchivesTest {
    static File zip(File root,String name,String... pairs)throws Exception{
        File f=new File(root,"影之工坊-"+name+".zip");
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(f))){
            for(int i=0;i<pairs.length;i+=2){
                out.putNextEntry(new ZipEntry(pairs[i]));out.write(pairs[i+1].getBytes("UTF-8"));out.closeEntry();
            }
        }
        return f;
    }
    static void check(boolean yes){if(!yes)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory(Paths.get(args[0]),"test-archives-").toFile();
        String a="dat/AB/AB12345678901234",b="dat/CD/CD12345678901234";
        try{
            File keeper=zip(root,"背景备份-2-1234567890123",a,"first",b,"second");
            File copy=zip(root,"背景备份-2-1234567890124",b,"second",a,"first");
            File sub=zip(root,"主界面备份-4-1234567890123",a,"first");
            File different=zip(root,"自动备份-20250101-120000-000",a,"other");
            File manifest=zip(root,"配置导入备份-1234567890123",a,"first","backup.json","metadata");
            File other=zip(root,"MOD-20250101-120000",a,"first");
            File corrupt=zip(root,"背景备份-2-1234567890125",a,"first");
            try(RandomAccessFile file=new RandomAccessFile(corrupt,"rw")){file.setLength(file.length()-14);}
            OriginalStore.Directory dir=OriginalStore.directory(root);
            OriginalStore.Report plan=new OriginalStore(dir).migrate(null);
            check(plan.count==5&&plan.skipped==1&&plan.duplicates==4&&sub.isFile()&&copy.isFile());
            zip(root,"主界面备份-4-1234567890123",a,"third");
            try{new OriginalStore(dir).migrate(plan.token);throw new AssertionError();}catch(IOException expected){}
            check(sub.isFile()&&copy.isFile());
            plan=new OriginalStore(dir).migrate(null);
            Map<String,Map<String,String>> expected=new TreeMap<>();
            for(BackupArchives.Document doc:dir.list())if(!doc.name().equals(corrupt.getName()))
                expected.put(doc.name(),BackupArchives.inspect(doc).data);
            check(new OriginalStore(dir).migrate(plan.token).count==5);
            check(!sub.exists()&&!different.exists()&&!manifest.exists()&&other.exists()&&corrupt.exists()&&!keeper.exists()&&!copy.exists());
            OriginalStore store=new OriginalStore(dir);
            check(store.migrate(null).count==0&&store.names().length==5);
            File restore=new File(root,"restore.zip");
            for(String name:store.names()){
                try(OutputStream out=new FileOutputStream(restore)){store.export(name,out);}
                check(expected.get(name).equals(OriginalStore.pending(name,restore).data));
            }
            File p=zip(root,"自动备份-20250101-120001-000",a,"other");
            BackupArchives.Archive draft=OriginalStore.pending(p.getName(),p);
            check(!store.save(draft));
            p=zip(root,"自动备份-20250101-120001-000",a,"second",b,"new");
            draft=OriginalStore.pending(p.getName(),p);
            check(store.save(draft));
            check(p.delete());
            store=new OriginalStore(dir);
            check(store.names().length==6);
            try(OutputStream out=new FileOutputStream(restore)){store.export(p.getName(),out);}
            check(draft.data.equals(OriginalStore.pending(p.getName(),restore).data));
            int objects=0;
            for(File file:root.listFiles())if(OriginalStore.volume(file.getName())){
                try(ZipFile zip=new ZipFile(file)){objects+=zip.size()-1;}
            }
            check(objects==6); // first, second, third, other, metadata, new
            String recovery="影之工坊-游戏更新恢复备份-1798216585181.zip";
            check(BackupArchives.supported(recovery));
            check(!BackupArchives.supported("../"+recovery));
            check(!BackupArchives.supported(recovery.replace("恢复","")));
            check(!BackupArchives.supported(recovery.replace("1798216585181","123")));
            File staged=zip(root,"draft",a,"master",b,"home");
            BackupArchives.Archive recoveryDraft=OriginalStore.pending(recovery,staged);
            check(store.save(recoveryDraft));
            OriginalStore reopened=new OriginalStore(dir);
            check(!reopened.save(OriginalStore.pending(recovery.replace("5181","5182"),staged)));
            try(OutputStream out=new FileOutputStream(restore)){reopened.export(recovery,out);}
            check(recoveryDraft.data.equals(OriginalStore.pending(recovery,restore).data));
            zip(root,"draft","../unsafe","invalid");
            try{OriginalStore.pending(recovery,staged);throw new AssertionError();}catch(IOException expectedError){}
            File lost=Arrays.stream(root.listFiles()).filter(f->OriginalStore.volume(f.getName())).findFirst().get();
            File legacy=zip(root,"自动备份-20250101-120002-000",b,"new");
            try(RandomAccessFile f=new RandomAccessFile(lost,"rw")){f.setLength(6);}
            try{new OriginalStore(dir);throw new AssertionError();}catch(IOException ok){}
            check(legacy.isFile());
            // An interrupted provider write must never retire the only copy.
            File interrupted=Files.createTempDirectory(root.toPath(),"interrupted").toFile();
            try{
                File archive=zip(interrupted,"自动备份-20250101-120003-000",a,"first",b,"second");
                OriginalStore.Directory local=OriginalStore.directory(interrupted);
                OriginalStore.Directory broken=new OriginalStore.Directory(){
                    public List<BackupArchives.Document> list()throws Exception{return local.list();}
                    public BackupArchives.Document publish(String name,OriginalStore.Write writer)throws Exception{
                        BackupArchives.Document doc=local.publish(name,writer);
                        try(RandomAccessFile file=new RandomAccessFile(doc.open(),"rw")){file.setLength(12);}
                        return doc;
                    }
                };
                OriginalStore failed=new OriginalStore(broken);
                try{failed.migrate(failed.migrate(null).token);throw new AssertionError();}catch(IOException ok){}
                check(archive.isFile()&&BackupArchives.inspect(new BackupArchives.Local(archive)).data.size()==2);
                for(File file:interrupted.listFiles())if(OriginalStore.volume(file.getName()))Files.delete(file.toPath());
                // A crash after publishing but before deleting the original
                // is recoverable without another copy of the shared data.
                new OriginalStore(local).save(OriginalStore.pending(archive.getName(),archive));
                OriginalStore retry=new OriginalStore(local);
                OriginalStore.Report resume=retry.migrate(null);
                check(resume.duplicates==2 && resume.count==1);
                check(retry.migrate(resume.token).count==1);
                check(interrupted.listFiles().length==1 && new OriginalStore(local).migrate(null).count==0);
            }finally{
                for(File file:interrupted.listFiles())Files.delete(file.toPath());
                Files.delete(interrupted.toPath());
            }
            System.out.println("PASS game update recovery, resource dedup, changes, round trips, incremental volumes, corrupt and unrelated file exclusion");
        }finally{for(File item:root.listFiles())Files.delete(item.toPath());Files.delete(root.toPath());}
    }
}
