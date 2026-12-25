package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import static com.atelier.android.BackupArchives.*;

/**
 * Append-only, content-addressed ZIP volumes. The SHA-256 of the UTF-8
 * index is in the filename. Each line is snapshot TAB original path TAB
 * SHA-256. A volume can reference immutable objects in earlier volumes.
 * backup.json is itself an object, so even legacy manifests round-trip.
 */
final class OriginalStore {
    private static final String PREFIX="影之工坊-原件库-";
    private static final String INDEX="index-v1.tsv";
    private static final int INDEX_LIMIT=16*1024*1024;
    static boolean volume(String name){
        return name!=null && name.matches(PREFIX+"[a-f0-9]{64}[.]zip");
    }
    interface Write { void run(OutputStream stream)throws Exception; }
    interface Directory {
        List<Document> list()throws Exception;
        Document publish(String name,Write write)throws Exception;
    }
    static Directory directory(File root){
        return new Directory(){
            public List<Document> list()throws Exception{return folder(root);}
            public Document publish(String name,Write write)throws Exception{
                if(!volume(name))throw new IOException("原件库名称无效");
                if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法创建备份目录");
                File tmp=File.createTempFile(".originals-",".tmp",root),dest=new File(root,name);
                try{
                    try(FileOutputStream out=new FileOutputStream(tmp)){
                        write.run(out);
                        out.getFD().sync();
                    }
                    Files.move(tmp.toPath(),dest.toPath());
                    return new Local(dest);
                }finally{tmp.delete();}
            }
        };
    }
    static final class Report {
        int count,duplicates,skipped;
        long bytes;
        String token="";
    }
    private final Directory dir;
    private final Map<String,Document> objects=new HashMap<>();
    private final TreeMap<String,TreeMap<String,String>> records=new TreeMap<>();
    private final List<Document> legacy=new ArrayList<>();
    private final TreeMap<String,String> inventory=new TreeMap<>();

    OriginalStore(Directory dir)throws Exception{
        this.dir=dir;
        Set<String> ids=new HashSet<>();
        for(Document doc:dir.list()){
            if(!ids.add(doc.identity()))continue;
            if(volume(doc.name()))readVolume(doc);
            else if(supported(doc.name()))legacy.add(doc);
        }
        for(Map<String,String> paths:records.values())
            if(!objects.keySet().containsAll(paths.values()))throw new IOException("原件库缺少分卷，请将备份目录内的原件库文件放在一起");
    }
    private static String key(byte[] index)throws Exception{
        return PREFIX+hex(MessageDigest.getInstance("SHA-256").digest(index))+".zip";
    }
    private static void require(boolean valid)throws IOException{
        if(!valid)throw new IOException("原件库校验未通过，已停止操作。请检查备份目录中的分卷是否完整");
    }
    private static boolean pathValid(String path){
        return path.equals("backup.json") || (path.matches("dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}")&&path.regionMatches(4,path,7,2));
    }
    private void readVolume(Document doc)throws Exception{
        File f=doc.open();
        try(ZipFile zip=new ZipFile(f)){
            require(f.length()<=MAX && zip.size()<=65535);
            ZipEntry idx=zip.getEntry(INDEX);
            require(idx!=null && idx.getSize()>0 && idx.getSize()<=INDEX_LIMIT);
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            transfer(zip,idx,buf,null,INDEX_LIMIT);
            byte[] bytes=buf.toByteArray();
            require(key(bytes).equals(doc.name()));
            Set<String> expected=new HashSet<>();
            for(String line:new String(bytes,StandardCharsets.UTF_8).split("\n")){
                String[] fields=line.split("\t",-1);
                require(fields.length==3 && supported(fields[0]) && pathValid(fields[1]) && fields[2].matches("[a-f0-9]{64}"));
                Map<String,String> paths=records.computeIfAbsent(fields[0],k->new TreeMap<>());
                require(paths.put(fields[1],fields[2])==null && paths.size()<=8192);
                expected.add(fields[2]);
            }
            Enumeration<? extends ZipEntry> it=zip.entries();
            boolean seen=false;
            while(it.hasMoreElements()){
                ZipEntry e=it.nextElement();
                if(INDEX.equals(e.getName())){require(!seen);seen=true;continue;}
                require(e.getName().startsWith("objects/") && e.getSize()>0 && e.getSize()<=MAX);
                String hash=e.getName().substring(8);
                require(expected.contains(hash)&&objects.put(hash,doc)==null);
            }
            inventory.put(doc.identity(),doc.name());
        }finally{doc.release(f);}
    }
    private static long transfer(ZipFile zip,ZipEntry entry,OutputStream out,String expected,long limit)throws Exception{
        require(entry!=null && entry.getSize()>0 && entry.getSize()<=limit);
        CRC32 crc=new CRC32();
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        long count=0;
        byte[] buffer=new byte[65536];
        try(InputStream in=zip.getInputStream(entry)){
            int n;
            while((n=in.read(buffer))!=-1){
                count+=n;require(count<=entry.getSize());
                sha.update(buffer,0,n);crc.update(buffer,0,n);
                if(out!=null)out.write(buffer,0,n);
            }
        }
        require(count==entry.getSize() && crc.getValue()==entry.getCrc() &&
                (expected==null || expected.equals(hex(sha.digest()))));
        return count;
    }
    // Do not close the caller's file descriptor before flush/sync.
    private static ZipOutputStream zipOutput(OutputStream stream){
        return new ZipOutputStream(new BufferedOutputStream(new FilterOutputStream(stream){
            @Override public void close()throws IOException{flush();}
            @Override public void write(byte[] b,int offset,int length)throws IOException{out.write(b,offset,length);}
        },65536));
    }
    // Read each volume once per operation, even over a document provider.
    private void stream(Map<String,String> paths,ZipOutputStream out)throws Exception{
        Map<Document,List<String>> grouped=new LinkedHashMap<>();
        for(String path:paths.keySet()){
            Document doc=objects.get(paths.get(path));require(doc!=null);
            grouped.computeIfAbsent(doc,k->new ArrayList<>()).add(path);
        }
        long remaining=out==null?Long.MAX_VALUE:MAX;
        for(Map.Entry<Document,List<String>> group:grouped.entrySet()){
            Document doc=group.getKey();
            File f=doc.open();
            try(ZipFile zip=new ZipFile(f)){
                for(String path:group.getValue()){
                    String hash=paths.get(path);
                    if(out!=null)out.putNextEntry(new ZipEntry(path));
                    remaining-=transfer(zip,zip.getEntry("objects/"+hash),out,hash,remaining);
                    if(out!=null)out.closeEntry();
                }
            }finally{doc.release(f);}
        }
    }
    String[] names(){return records.descendingKeySet().toArray(new String[0]);}
    void export(String name,OutputStream target)throws Exception{
        Map<String,String> paths=records.get(name);
        require(paths!=null && paths.size()>(paths.containsKey("backup.json")?1:0));
        try(ZipOutputStream out=zipOutput(target)){stream(paths,out);}
    }

    /** The pending ZIP is private staging and is never a candidate for deletion here. */
    static Archive pending(String name,File input)throws Exception{
        return inspect(new Document(){
            public String identity(){return input.getPath();}
            public String name(){return name;}
            public File open(){return input;}
            public void release(File f){}
            public boolean remove(){return false;}
        });
    }
    private static String category(String name){
        return name.substring(0,name.indexOf("备份-")+3)
                + (name.matches("影之工坊-(主界面|主战者|背景).*")?name.split("-")[2]+"-":"");
    }
    boolean save(Archive incoming)throws Exception{
        String kind=category(incoming.doc.name());
        for(Map.Entry<String,TreeMap<String,String>> record:records.entrySet()){
            if(category(record.getKey()).equals(kind) && record.getValue().equals(incoming.data)){
                stream(incoming.data,null);
                return false;
            }
        }
        append(Collections.singletonList(incoming));
        return true;
    }
    private long append(List<Archive> batch)throws Exception{
        StringBuilder lines=new StringBuilder();
        Set<String> names=new HashSet<>();
        Map<String,String> reused=new HashMap<>();
        for(Archive a:batch){
            String name=a.doc.name();
            if(records.containsKey(name)){require(records.get(name).equals(a.data));continue;}
            require(names.add(name));
            for(Map.Entry<String,String> part:a.data.entrySet()){
                String hash=part.getValue();
                lines.append(name).append('\t').append(part.getKey()).append('\t').append(hash).append('\n');
                if(objects.containsKey(hash))reused.put(hash,hash);
            }
        }
        if(lines.length()==0)return 0;
        stream(reused,null);
        byte[] index=lines.toString().getBytes(StandardCharsets.UTF_8);
        require(index.length<=INDEX_LIMIT);
        String label=key(index);
        Document volume=dir.publish(label,dest->{
            Set<String> written=new HashSet<>();
            try(ZipOutputStream zip=zipOutput(dest)){
                zip.putNextEntry(new ZipEntry(INDEX));zip.write(index);zip.closeEntry();
                for(Archive a:batch){
                    File f=a.doc.open();
                    try(ZipFile source=new ZipFile(f)){
                        for(Map.Entry<String,String> part:a.data.entrySet()){
                            String hash=part.getValue();
                            if(objects.containsKey(hash)||!written.add(hash))continue;
                            zip.putNextEntry(new ZipEntry("objects/"+hash));
                            transfer(source,source.getEntry(part.getKey()),zip,hash,MAX);
                            zip.closeEntry();
                        }
                    }finally{a.doc.release(f);}
                }
            }
        });
        require(volume.name().equals(label));
        readVolume(volume);
        Map<String,String> verify=new HashMap<>();
        for(Archive a:batch){
            require(a.data.equals(records.get(a.doc.name())));
            for(String hash:a.data.values())if(!reused.containsKey(hash))verify.put(hash,hash);
        }
        stream(verify,null);
        File saved=volume.open();
        try{return saved.length();}finally{volume.release(saved);}
    }
    Report migrate(String token)throws Exception{
        Report result=new Report();
        List<Archive> verified=new ArrayList<>();
        Set<String> seen=new HashSet<>(objects.keySet());
        Set<String> labels=new HashSet<>();
        for(Document doc:legacy){
            Archive a;
            try{a=inspect(doc);}catch(Exception invalid){result.skipped++;continue;}
            if(!labels.add(doc.name()) || (records.containsKey(doc.name()) && !records.get(doc.name()).equals(a.data))){
                result.skipped++;continue;
            }
            verified.add(a);
            inventory.put(doc.identity(),doc.name()+" "+a.size+" "+a.fingerprint());
            for(Map.Entry<String,String> part:a.data.entrySet()){
                if(!seen.add(part.getValue())){
                    if(!part.getKey().equals("backup.json"))result.duplicates++;
                    result.bytes+=a.compressed.get(part.getKey());
                }
            }
        }
        result.count=verified.size();
        result.token=signature(inventory);
        if(token==null)return result;
        if(!token.equals(result.token))throw new IOException("目录内容已变化，请重新扫描");
        List<Archive> batch=new ArrayList<>();
        long size=0,newBytes=0;
        int entries=0;
        for(Archive a:verified){
            if(!batch.isEmpty() && (size+a.size>512L*1024*1024 || entries+a.data.size()>16384)){
                newBytes+=append(batch);batch.clear();size=0;entries=0;
            }
            batch.add(a);size+=a.size;entries+=a.data.size();
        }
        if(!batch.isEmpty())newBytes+=append(batch);
        // Reopen through the actual provider. Require every legacy record and
        // verify every referenced byte before retiring ANY original archive.
        OriginalStore check=new OriginalStore(dir);
        Map<String,String> hashes=new TreeMap<>();
        for(Archive a:verified){
            require(a.data.equals(check.records.get(a.doc.name())));
            for(String hash:a.data.values())hashes.put(hash,hash);
        }
        check.stream(hashes,null);
        result.count=0;result.bytes=-newBytes;
        for(Archive a:verified){
            try{
                Archive current=inspect(a.doc);
                if(a.size==current.size && a.data.equals(current.data) && a.doc.remove()){
                    result.count++;result.bytes+=a.size;continue;
                }
            }catch(Exception changed){/* preserve unknown or concurrently changed archives */}
            result.skipped++;
        }
        return result;
    }
}
