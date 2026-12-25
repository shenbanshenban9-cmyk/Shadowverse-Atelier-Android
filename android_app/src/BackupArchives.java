package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Only Atelier automatic archives. Never consider MODs, exports, or internal originals. */
final class BackupArchives {
    static boolean supported(String name){
        return name!=null && name.matches("影之工坊-(?:(?:背景|主界面|主战者)备份-[0-9]+-|(?:自动|配置导入|游戏更新恢复)备份-)(?:[0-9]{13}|[0-9]{8}-[0-9]{6}-[0-9]{3}|[a-f0-9]{32})(?:-[0-9]{13})?(?: \\([0-9]+\\))?[.]zip");
    }
    static boolean recognized(String name){return supported(name)||OriginalStore.volume(name);}
    interface Document {
        String name();
        String identity();
        File open() throws Exception;
        void release(File copy);
        boolean remove() throws Exception;
    }
    static final class Local implements Document {
        final File file;
        Local(File f){file=f;}
        public String name(){return file.getName();}
        public String identity(){return file.getPath();}
        public File open()throws IOException{
            if(!file.equals(file.getCanonicalFile())||!file.isFile()||!recognized(name()))throw new IOException("备份文件已变化");
            return file;
        }
        public void release(File f){}
        public boolean remove()throws Exception{return supported(name()) && open().delete();}
    }
    static List<Document> folder(File root)throws IOException{
        if(!root.isDirectory())return Collections.emptyList();
        File[] files=root.listFiles();
        if(files==null)throw new IOException("无法读取备份目录");
        List<Document> docs=new ArrayList<>();
        for(File f:files)if(recognized(f.getName())&&f.isFile()&&f.equals(f.getCanonicalFile()))docs.add(new Local(f));
        return docs;
    }
    static final class Archive {
        Document doc;
        long size;
        final Map<String,Long> compressed=new HashMap<>();
        final TreeMap<String,String> data=new TreeMap<>();
        String fingerprint()throws Exception{return signature(data);}
    }
    static String hex(byte[] value){
        StringBuilder s=new StringBuilder();
        for(byte b:value)s.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
        return s.toString();
    }
    static String signature(Map<String,String> entries)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        for(Map.Entry<String,String> item:new TreeMap<>(entries).entrySet())
            sha.update((item.getKey()+"\0"+item.getValue()+"\n").getBytes(StandardCharsets.UTF_8));
        return hex(sha.digest());
    }
    static final long MAX=2147483648L;
    static Archive inspect(Document doc)throws Exception{
        if(!supported(doc.name()))throw new IOException("不是自动备份");
        File f=doc.open();
        try{
            Archive a=new Archive();a.doc=doc;a.size=f.length();
            if(a.size<22||a.size>MAX)throw new IOException("备份大小异常");
            byte[] buf=new byte[65536];
            try(ZipFile zip=new ZipFile(f)){
                if(zip.size()==0||zip.size()>8192||zip.getComment()!=null)throw new IOException("备份格式未知");
                Enumeration<? extends ZipEntry> it=zip.entries();
                long total=0;
                while(it.hasMoreElements()){
                    ZipEntry entry=it.nextElement();String path=entry.getName();
                    if(!path.equals("backup.json")&&(!path.matches("dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}")||!path.substring(4,6).equals(path.substring(7,9))))throw new IOException("含有其他文件");
                    if(entry.isDirectory()||a.data.containsKey(path)||entry.getSize()<=0||entry.getSize()>MAX-total)throw new IOException("重复或无效的条目");
                    MessageDigest hash=MessageDigest.getInstance("SHA-256");
                    CRC32 crc=new CRC32();long count=0;
                    try(InputStream in=zip.getInputStream(entry)){
                        int got;while((got=in.read(buf))!=-1){
                            count+=got;if(count>entry.getSize())throw new IOException("文件已损坏");
                            hash.update(buf,0,got);crc.update(buf,0,got);
                        }
                    }
                    if(count!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("文件校验失败");
                    a.compressed.put(path,entry.getCompressedSize());total+=count;a.data.put(path,hex(hash.digest()));
                }
            }
            if(a.data.size()==(a.data.containsKey("backup.json")?1:0)||a.size!=f.length())throw new IOException("没有有效的原件");
            return a;
        }finally{doc.release(f);}
    }
}
