package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.util.*;

/** External WEM streams in an Android AKPK sound bank. */
final class VoiceBank {
    private final byte[] original;
    private final List<Entry> entries;
    final List<Entry> clips;
    static final class Entry{
        final int pos,size,index,alignment;
        final long id;
        Entry bank;
        int didx=-1, data=-1;
        Entry(int p,int size,int index,int alignment,long id){this.pos=p;this.size=size;this.index=index;this.alignment=alignment;this.id=id;}
    }
    interface Words { int read(int offset)throws IOException; }

    // Parse the same directory for in-memory previews and file-backed imports.
    static final class Index {
        final List<Entry> entries=new ArrayList<>(),clips=new ArrayList<>();
        private static final int MAX_ENTRIES=131072;
        Index(int length,Words words)throws IOException{
            if(length<28||words.read(0)!=0x4b504b41)throw new IOException("语音包格式无效");
            int strings=words.read(12);
            if(strings<0||strings>length-28)throw new IOException("语音包索引损坏");
            int start=28+strings;
            for(int i=0;i<3;i++){
                int len=words.read(16+i*4);
                if(len==0)continue;
                if(len<4||start>length-len)throw new IOException("语音包索引损坏");
                int count=words.read(start);
                if(count<0||4L+20L*count!=len||count>MAX_ENTRIES-entries.size())
                    throw new IOException("语音包条目无效");
                for(int n=0;n<count;n++){
                    int off=start+4+n*20,align=words.read(off+4),size=words.read(off+8);
                    long pos=Integer.toUnsignedLong(words.read(off+12))*align;
                    if(align<=0||align>65536||size<0||pos<0||pos>length-size)
                        throw new IOException("语音包范围无效");
                    entries.add(new Entry((int)pos,size,off,align,Integer.toUnsignedLong(words.read(off))));
                }
                start+=len;
            }
            entries.sort(Comparator.comparingInt(e->e.pos));
            int end=start;
            for(Entry e:entries){
                if(e.pos<end)throw new IOException("语音数据重叠");
                end=e.pos+e.size;
                if(e.size>=12&&words.read(e.pos)==0x46464952&&words.read(e.pos+8)==0x45564157)clips.add(e);
            }
            for(Entry bank:entries){
                if(bank.size<8||words.read(bank.pos)!=0x44484b42)continue;
                int indexSize=0,pixelSize=0;
                for(int at=bank.pos;at<=bank.pos+bank.size-8;){
                    int size=words.read(at+4);
                    if(size<0||size>bank.pos+bank.size-at-8)throw new IOException("语音银行区块损坏");
                    int tag=words.read(at);
                    if(tag==0x58444944){bank.didx=at+8;indexSize=size;}
                    if(tag==0x41544144){bank.data=at+8;pixelSize=size;}
                    at+=8+size;
                }
                if(bank.didx<0&&bank.data<0)continue;
                if(bank.didx<0||bank.data<0||indexSize%12!=0||indexSize/12>MAX_ENTRIES-clips.size())
                    throw new IOException("内嵌语音索引损坏");
                for(int at=bank.didx;at<bank.didx+indexSize;at+=12){
                    int offset=words.read(at+4),size=words.read(at+8);
                    if(offset<0||size<12||offset>pixelSize-size)throw new IOException("内嵌语音范围无效");
                    int pos=bank.data+offset;
                    if(words.read(pos)!=0x46464952||words.read(pos+8)!=0x45564157)
                        throw new IOException("不支持的内嵌语音数据");
                    Entry clip=new Entry(pos,size,at,1,Integer.toUnsignedLong(words.read(at)));
                    clip.bank=bank;clips.add(clip);
                }
            }
        }
    }
    VoiceBank(byte[] data)throws IOException{
        original=data;
        Index index=new Index(data.length,p->read(data,p));
        entries=index.entries;
        clips=index.clips;
    }
    private static int read(byte[] data,int offset){return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(offset);}
    byte[] clip(int index){Entry e=clips.get(index);return Arrays.copyOfRange(original,e.pos,e.pos+e.size);}
    // Resolve event -> action -> sound -> media without copying HIRC objects or payloads.
    static Map<String,Long> eventMedia(List<Entry> entries,Words words,Collection<String> events)throws IOException{
        Map<Integer,int[]> objects=new HashMap<>();
        for(Entry entry:entries){
            int start=entry.pos,end=start+entry.size;
            if(entry.size<8||words.read(start)!=0x44484b42)continue;
            for(int k=start;k<=end-8;){
                int len=words.read(k+4);
                if(len<0||len>end-k-8)throw new IOException("语音事件数据损坏");
                if(words.read(k)==0x43524948&&len>=4){
                    int at=k+12,stop=k+8+len;
                    while(at<=stop-5){
                        int size=words.read(at+1);
                        if(size<4||size>stop-at-5)break;
                        if(objects.size()>=Index.MAX_ENTRIES)throw new IOException("语音事件数超出限制");
                        objects.put(words.read(at+5),new int[]{at+5,size});
                        at+=5+size;
                    }
                }
                k+=8+len;
            }
        }
        Map<String,Long> media=new LinkedHashMap<>();
        for(String event:events){
            int hash=0x811c9dc5;
            for(byte c:event.toLowerCase(Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8))hash=hash*16777619^(c&255);
            int[] e=objects.get(hash);
            if(e==null||e[1]<9)continue;
            int[] action=objects.get(words.read(e[0]+5));
            if(action==null||action[1]<10)continue;
            int[] sound=objects.get(words.read(action[0]+6));
            if(sound==null||sound[1]<13)continue;
            media.put(event,Integer.toUnsignedLong(words.read(sound[0]+9)));
        }
        return media;
    }
    Map<Integer,String> labels(Map<String,String> events)throws IOException{
        Map<Integer,String> result=new HashMap<>();
        for(Map.Entry<String,Long> event:eventMedia(entries,p->read(original,p),events.keySet()).entrySet()){
            for(int i=0;i<clips.size();i++)if(clips.get(i).id==event.getValue()){
                String previous=result.get(i),label=events.get(event.getKey());
                result.put(i,previous==null?label:Arrays.asList(previous.split(" / ")).contains(label)?previous:previous+" / "+label);
            }
        }
        return result;
    }
    private static void integer(ByteArrayOutputStream out,int value)throws IOException{out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());}
    private byte[] replaceEmbedded(Entry target,byte[] wem)throws IOException{
        Entry bank=target.bank;int index=-1,indexSize=0,pixels=-1;
        for(int at=bank.pos;at+8<=bank.pos+bank.size;at+=8+read(original,at+4)){if(read(original,at)==0x58444944){index=at+8;indexSize=read(original,at+4);}if(read(original,at)==0x41544144)pixels=at+8;}
        if(index<0||pixels<0)throw new IOException("内嵌语音银行缺少 DIDX/DATA");
        byte[] table=Arrays.copyOfRange(original,index,index+indexSize);ByteBuffer directory=ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN);ByteArrayOutputStream data=new ByteArrayOutputStream();
        for(int at=0;at<table.length;at+=12){int offset=directory.getInt(at+4),size=directory.getInt(at+8);while(data.size()%16!=0)data.write(0);directory.putInt(at+4,data.size());if(Integer.toUnsignedLong(directory.getInt(at))==target.id){directory.putInt(at+8,wem.length);data.write(wem);}else data.write(original,pixels+offset,size);}
        ByteArrayOutputStream result=new ByteArrayOutputStream();
        for(int at=bank.pos;at+8<=bank.pos+bank.size;at+=8+read(original,at+4)){int tag=read(original,at),size=read(original,at+4);integer(result,tag);byte[] changed=tag==0x58444944?table:tag==0x41544144?data.toByteArray():null;integer(result,changed==null?size:changed.length);if(changed==null)result.write(original,at+8,size);else result.write(changed);}
        return result.toByteArray();
    }
    static void verifyWem(int length,Words words)throws IOException{
        if(length<24||words.read(0)!=0x46464952||words.read(8)!=0x45564157||words.read(4)!=length-8)
            throw new IOException("请选择 Wwise WEM 文件");
        for(int at=12;at<=length-8;){
            int size=words.read(at+4);
            if(size<0||size>length-at-8)throw new IOException("语音区块损坏");
            if(words.read(at)==0x20746d66){
                if(size>=2&&at<=length-12&&(words.read(at+8)&65535)==65535)return;
                break;
            }
            at+=8+size+(size%2);
        }
        throw new IOException("语音需为 Wwise Vorbis 格式");
    }
    byte[] replace(int index,byte[] wem)throws IOException{
        verifyWem(wem.length,p->read(wem,p));
        Entry target=clips.get(index);
        byte[] bankBytes=target.bank==null?null:replaceEmbedded(target,wem);
        Entry packTarget=target.bank==null?target:target.bank;
        byte[] replacement=bankBytes==null?wem:bankBytes;
        int headerSize=entries.get(0).pos;
        long length=headerSize;
        for(Entry e:entries){
            length+=(e.alignment-length%e.alignment)%e.alignment;
            length+=e==packTarget?replacement.length:e.size;
            if(length>192L*1024*1024)throw new IOException("替换后的语音包超过 192 MB，请缩短音轨");
        }
        byte[] result;
        try{result=new byte[(int)length];}
        catch(OutOfMemoryError memory){throw new IOException("单条语音草稿过大，请缩短音轨",memory);}
        System.arraycopy(original,0,result,0,headerSize);
        ByteBuffer directory=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        int pos=headerSize;
        for(Entry e:entries){
            pos+=(e.alignment-pos%e.alignment)%e.alignment;
            directory.putInt(e.index+8,e==packTarget?replacement.length:e.size);directory.putInt(e.index+12,pos/e.alignment);
            int size=e==packTarget?replacement.length:e.size;
            System.arraycopy(e==packTarget?replacement:original,e==packTarget?0:e.pos,result,pos,size);pos+=size;
        }
        return result;
    }
}
