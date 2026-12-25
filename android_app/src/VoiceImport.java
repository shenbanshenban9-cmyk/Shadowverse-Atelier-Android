package com.atelier.android;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Owns only scratch files. Prepared outputs transfer to the normal import transaction. */
final class VoiceImport implements AutoCloseable {
    interface Input { InputStream open(String key)throws Exception; }
    private static final class Group {
        File bank;
        Collection<Long> media;
        final Map<Long,File> clips=new LinkedHashMap<>();
    }
    private final Map<String,Group> groups=new LinkedHashMap<>();
    private final Set<File> scratch=new HashSet<>();
    private final File cache;
    private long total;
    VoiceImport(File cache){this.cache=cache;}

    private File temp()throws IOException{
        File file=File.createTempFile("voice-import-",".tmp",cache);
        scratch.add(file);
        return file;
    }
    private void discard(File f){if(f.delete())scratch.remove(f);}
    @Override public void close(){
        for(File f:scratch)f.delete();
        scratch.clear();
    }
    private File spool(InputStream source,long limit,MessageDigest sha)throws IOException{
        if(source==null)throw new IOException("无法读取语音包");
        try(InputStream in=source){
            File f=temp();
            try(OutputStream out=new FileOutputStream(f)){
                byte[] buf=new byte[65536];
                long length=0;
                for(int n;(n=in.read(buf))!=-1;){
                    length+=n;
                    if(length>limit)throw new IOException("语音资源大小超出限制");
                    out.write(buf,0,n);
                    if(sha!=null)sha.update(buf,0,n);
                }
                if(length==0)throw new IOException("语音资源为空");
            }
            return f;
        }
    }
    private File extract(ZipFile zip,String member,int limit,String expected)throws Exception{
        ZipEntry e=zip.getEntry(member);
        if(e==null||e.isDirectory()||e.getSize()<=0||e.getSize()>limit)
            throw new IOException("ZIP 语音配置项无效");
        total+=e.getSize();
        if(total>2L*1024*1024*1024)throw new IOException("配置包过大");
        MessageDigest sha=expected==null?null:MessageDigest.getInstance("SHA-256");
        File f=spool(zip.getInputStream(e),e.getSize(),sha);
        if(e.getSize()!=f.length())throw new IOException("语音文件长度不符");
        if(sha!=null){
            StringBuilder hex=new StringBuilder(64);
            for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
            if(!expected.contentEquals(hex))throw new IOException("语音资源校验失败");
        }
        return f;
    }
    long bank(String key,ZipFile zip,String member,String expected,Collection<Long> media)throws Exception{
        if(groups.containsKey(key))throw new IOException("配置语音包重复");
        Group group=new Group();
        group.bank=extract(zip,member,VoiceBankFile.LIMIT,expected);
        group.media=media;
        groups.put(key,group);
        return group.bank.length();
    }
    long clip(String key,long media,ZipFile zip,String member,String expected)throws Exception{
        if(media<0||media>0xffffffffL)throw new IOException("语音轨道编号无效");
        Group group=groups.computeIfAbsent(key,k->new Group());
        if(group.bank!=null)throw new IOException("语音包与音轨重复");
        File patch=extract(zip,member,expected==null?32*1024*1024:VoiceBankFile.LIMIT,expected);
        File old=group.clips.put(media,patch);
        if(old!=null)discard(old);
        return patch.length();
    }
    int home(Map<String,File> output,Input original,String target,String donor,long targetId,long donorId)throws Exception{
        File base=spool(original.open(target),VoiceBankFile.LIMIT,null);
        if(donor==null){VoiceBankFile.validate(base);output.put(target,base);return 0;}
        File source=spool(original.open(donor),VoiceBankFile.LIMIT,null);
        File result=temp();
        int count=VoiceBankFile.home(base,source,targetId,donorId,result);
        discard(base);discard(source);
        output.put(target,result);
        return count;
    }
    void prepare(Map<String,File> pending,Input current)throws Exception{
        for(Map.Entry<String,Group> item:groups.entrySet()){
            String name=item.getKey();
            Group group=item.getValue();
            if(pending.containsKey(name))throw new IOException("配置资源重复："+name);
            File output;
            if(group.bank!=null&&group.media==null){
                VoiceBankFile.validate(group.bank);
                output=group.bank;
            }else{
                File base=spool(current.open(name),VoiceBankFile.LIMIT,null);
                output=temp();
                if(group.bank!=null)VoiceBankFile.merge(base,group.bank,group.media,output);
                else VoiceBankFile.replace(base,group.clips,output);
                discard(base);
                if(group.bank!=null)discard(group.bank);
                for(File clip:group.clips.values())discard(clip);
            }
            pending.put(name,output);
            scratch.remove(output);
        }
        groups.clear();
    }
}
