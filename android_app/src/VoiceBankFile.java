package com.atelier.android;

import java.io.*;
import java.util.*;
import com.atelier.android.VoiceBank.Entry;

/** Bounded-memory AKPK editing for imports and applied-resource bookkeeping. */
final class VoiceBankFile implements Closeable {
    static final int LIMIT=192*1024*1024;
    private static final int CHUNK=64*1024;
    private static final byte[] ZEROS=new byte[4096];
    private final File file;
    private final RandomAccessFile input;
    private final VoiceBank.Index index;
    private final Map<Long,Entry> clips=new LinkedHashMap<>();
    private final byte[] buffer=new byte[CHUNK];

    VoiceBankFile(File source)throws IOException{
        file=source;
        input=new RandomAccessFile(file,"r");
        try{
            long size=input.length();
            if(size>LIMIT)throw new IOException("语音包超过 192 MB");
            index=new VoiceBank.Index((int)size,new Reader(input));
            for(Entry e:index.clips)clips.put(e.id,e);
        }catch(IOException|RuntimeException|Error failure){
            input.close();
            throw failure;
        }
    }
    @Override public void close()throws IOException{input.close();}

    /** Directory identifiers only. Standalone RIFF entries use their ID for both columns. */
    long[][] previewKeys(int limit)throws IOException{
        if(index.clips.size()>limit)throw new IOException("语音目录超出预览限制");
        long[][] result=new long[index.clips.size()][2];
        int i=0;
        for(Entry clip:index.clips){
            result[i][0]=clip.bank==null?clip.id:clip.bank.id;
            result[i++][1]=clip.id;
        }
        return result;
    }

    /** Cache adjacent table words instead of invoking a file read for every byte. */
    private static final class Reader implements VoiceBank.Words{
        private final RandomAccessFile in;
        private final byte[] block=new byte[8192];
        private int start=-1,available;
        Reader(RandomAccessFile file){in=file;}
        @Override public int read(int offset)throws IOException{
            if(start<0||offset<start||offset-start>available-4){
                in.seek(offset);
                available=(int)Math.min(block.length,in.length()-offset);
                if(available<4)throw new EOFException("语音包数据不完整");
                in.readFully(block,0,available);
                start=offset;
            }
            int j=offset-start;
            return (block[j]&255)|((block[j+1]&255)<<8)|((block[j+2]&255)<<16)|(block[j+3]<<24);
        }
    }
    private Entry require(long id)throws IOException{
        Entry e=clips.get(id);
        if(e==null)throw new IOException("当前语音包缺少音轨 "+id+"，未写入游戏");
        return e;
    }
    void checkClips(Collection<Long> ids)throws IOException{
        Set<Long> seen=new HashSet<>(),wanted=new HashSet<>(ids);
        for(Entry e:index.clips)if(wanted.contains(e.id)&&!seen.add(e.id))
            throw new IOException("当前语音包包含同编号的多条音轨，无法唯一匹配 "+e.id);
        for(long id:ids)require(id);
    }
    byte[] previewClip(long id,int limit)throws IOException{
        checkClips(Collections.singleton(id));
        Entry clip=require(id);
        if(clip.size<1||clip.size>limit)throw new IOException("语音片段大小超过预览限制");
        byte[] data=new byte[clip.size];
        input.seek(clip.pos);
        input.readFully(data);
        return data;
    }
    void exportClip(long id,OutputStream out)throws IOException{
        Entry clip=require(id);
        input.seek(clip.pos);
        for(int left=clip.size;left>0;){
            int n=Math.min(left,buffer.length);
            input.readFully(buffer,0,n);out.write(buffer,0,n);left-=n;
        }
    }
    private static final class Part{
        final File file;
        final int offset,size;
        Part(File file,int offset,int size){this.file=file;this.offset=offset;this.size=size;}
        Part(File file,Entry e){this(file,e.pos,e.size);}
        void validate()throws IOException{
            try(RandomAccessFile in=new RandomAccessFile(file,"r")){
                Reader reader=new Reader(in);
                VoiceBank.verifyWem(size,at->reader.read(at+offset));
            }
        }
    }
    static void validate(File source)throws IOException{
        try(VoiceBankFile bank=new VoiceBankFile(source)){
            if(bank.index.entries.isEmpty())throw new IOException("语音包没有资源");
        }
    }
    private Map<String,Long> lines(String prefix)throws IOException{
        List<String> events=new ArrayList<>();
        for(int n=1;n<=32;n++)events.add(prefix+n);
        return VoiceBank.eventMedia(index.entries,new Reader(input),events);
    }
    static int home(File current,File donor,long targetId,long donorId,File result)throws IOException{
        try(VoiceBankFile source=new VoiceBankFile(donor);VoiceBankFile dest=new VoiceBankFile(current)){
            String from="Play_dx_home_"+donorId+"_",to="Play_dx_home_"+targetId+"_";
            Map<String,Long> src=source.lines(from),dst=dest.lines(to);
            Map<Entry,Part> changes=new IdentityHashMap<>();
            for(int n=1;n<=32;n++){
                Entry a=source.clips.get(src.get(from+n)),b=dest.clips.get(dst.get(to+n));
                if(a!=null&&b!=null)changes.put(b,new Part(donor,a));
            }
            if(changes.isEmpty())throw new IOException("主界面语音事件格式不兼容，已取消写入");
            dest.write(changes,result);
            return changes.size();
        }
    }
    static void merge(File current,File donor,Collection<Long> ids,File result)throws IOException{
        try(VoiceBankFile source=new VoiceBankFile(donor);VoiceBankFile dest=new VoiceBankFile(current)){
            Map<Entry,Part> replacements=new IdentityHashMap<>();
            for(long id:ids)replacements.put(dest.require(id),new Part(donor,source.require(id)));
            dest.write(replacements,result);
        }
    }
    static void replace(File current,Map<Long,File> tracks,File result)throws IOException{
        try(VoiceBankFile dest=new VoiceBankFile(current)){
            Map<Entry,Part> replacements=new IdentityHashMap<>();
            for(Map.Entry<Long,File> track:tracks.entrySet()){
                File clip=track.getValue();
                if(clip.length()>LIMIT)throw new IOException("音轨文件过大");
                replacements.put(dest.require(track.getKey()),new Part(clip,0,(int)clip.length()));
            }
            dest.write(replacements,result);
        }
    }
    static List<Long> changes(File old,File saved)throws IOException{
        try(VoiceBankFile before=new VoiceBankFile(old);VoiceBankFile after=new VoiceBankFile(saved)){
            List<Long> changed=new ArrayList<>();
            for(Entry clip:after.index.clips){
                Entry prev=before.clips.get(clip.id);
                if(prev==null||!after.same(clip,before,prev))changed.add(clip.id);
            }
            return changed;
        }
    }
    private boolean same(Entry here,VoiceBankFile other,Entry there)throws IOException{
        if(here.size!=there.size)return false;
        input.seek(here.pos);
        other.input.seek(there.pos);
        for(int left=here.size;left>0;){
            int n=Math.min(left,buffer.length);
            input.readFully(buffer,0,n);other.input.readFully(other.buffer,0,n);
            for(int i=0;i<n;i++)if(buffer[i]!=other.buffer[i])return false;
            left-=n;
        }
        return true;
    }
    private static void checkLength(long n)throws IOException{
        if(n<0||n>LIMIT)throw new IOException("替换后的语音包超过 192 MB，请缩短音轨");
    }
    private static void integer(RandomAccessFile out,int value)throws IOException{
        out.writeInt(Integer.reverseBytes(value));
    }
    private static int padding(long pos,int alignment){
        return (int)((alignment-pos%alignment)%alignment);
    }
    private static void pad(RandomAccessFile out,long origin,int alignment)throws IOException{
        int n=padding(out.getFilePointer()-origin,alignment);
        checkLength(out.getFilePointer()+n);
        while(n>0){int size=Math.min(n,ZEROS.length);out.write(ZEROS,0,size);n-=size;}
    }
    private void copy(RandomAccessFile src,int start,int length,RandomAccessFile out)throws IOException{
        checkLength(out.getFilePointer()+length);
        src.seek(start);
        for(int left=length;left>0;){
            int n=Math.min(left,buffer.length);
            src.readFully(buffer,0,n);
            out.write(buffer,0,n);
            left-=n;
        }
    }
    private void copy(Entry e,Map<Entry,Part> changes,RandomAccessFile out)throws IOException{
        Part part=changes.get(e);
        if(part==null)copy(input,e.pos,e.size,out);
        else try(RandomAccessFile src=new RandomAccessFile(part.file,"r")){
            copy(src,part.offset,part.size,out);
        }
    }
    private void embedded(Entry bank,List<Entry> clips,Map<Entry,Part> changes,RandomAccessFile out)throws IOException{
        int dataLength=0;
        for(Entry clip:clips){
            dataLength+=padding(dataLength,16);
            dataLength+=changes.containsKey(clip)?changes.get(clip).size:clip.size;
            checkLength(dataLength);
        }
        // Keep BKHD/HIRC and other chunks intact, including banks with DATA before DIDX.
        int cursor=bank.pos;
        Reader words=new Reader(input);
        for(;cursor<=bank.pos+bank.size-8;){
            int size=words.read(cursor+4);
            if(cursor+8==bank.didx){
                copy(input,cursor,8,out);
                int offset=0;
                for(Entry clip:clips){
                    offset+=padding(offset,16);
                    int bytes=changes.containsKey(clip)?changes.get(clip).size:clip.size;
                    integer(out,(int)clip.id);integer(out,offset);integer(out,bytes);
                    offset+=bytes;
                }
            }else if(cursor+8==bank.data){
                copy(input,cursor,4,out);integer(out,dataLength);
                long origin=out.getFilePointer();
                for(Entry clip:clips){pad(out,origin,16);copy(clip,changes,out);}
            }else copy(input,cursor,size+8,out);
            cursor+=size+8;
        }
        copy(input,cursor,bank.pos+bank.size-cursor,out);
    }
    private void write(Map<Entry,Part> changes,File result)throws IOException{
        if(result.length()!=0||result.getCanonicalFile().equals(file.getCanonicalFile()))
            throw new IOException("语音临时文件冲突");
        Map<Entry,List<Entry>> banks=new IdentityHashMap<>();
        for(Map.Entry<Entry,Part> change:changes.entrySet()){
            change.getValue().validate();
            Entry bank=change.getKey().bank;
            if(bank!=null)banks.computeIfAbsent(bank,k->new ArrayList<>());
        }
        for(Entry clip:index.clips)if(banks.containsKey(clip.bank))banks.get(clip.bank).add(clip);
        try(RandomAccessFile out=new RandomAccessFile(result,"rw")){
            if(changes.isEmpty()){
                copy(input,0,(int)input.length(),out);
                return;
            }
            copy(input,0,index.entries.get(0).pos,out);
            for(Entry entry:index.entries){
                pad(out,0,entry.alignment);
                long pos=out.getFilePointer();
                if(banks.containsKey(entry))embedded(entry,banks.get(entry),changes,out);
                else copy(entry,changes,out);
                long end=out.getFilePointer();
                checkLength(end);
                out.seek(entry.index+8L);
                integer(out,(int)(end-pos));integer(out,(int)(pos/entry.alignment));
                out.seek(end);
            }
            out.setLength(out.getFilePointer());
        }
        try(VoiceBankFile checked=new VoiceBankFile(result)){
            if(checked.index.clips.size()!=index.clips.size())throw new IOException("重建后的语音索引不完整");
            for(Map.Entry<Entry,Part> patch:changes.entrySet()){
                Entry clip=checked.require(patch.getKey().id);
                if(clip.size!=patch.getValue().size)throw new IOException("重建后的音轨尺寸异常");
            }
        }
    }
}
