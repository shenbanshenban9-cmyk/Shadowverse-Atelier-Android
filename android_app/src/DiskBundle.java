package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Disk-backed UnityFS reader. Scenes can contain a single uncompressed block larger than the heap. */
final class DiskBundle implements Closeable {
    private static final int BUFFER=64*1024, MAX_BLOCK=16*1024*1024;
    private static final long MAX_DATA=1024L*1024*1024;
    static final class Part{String name;long offset,size;int flags;}
    final List<Part> parts=new ArrayList<>();
    private final File file;
    final RandomAccessFile data;
    final byte[] prefix;
    final int headerEnd;

    DiskBundle(InputStream source,byte[] key,long seed,File cache)throws IOException{
        File temp=null;
        RandomAccessFile opened=null;
        boolean complete=false;
        try{
            try(DataInputStream in=new DataInputStream(new BufferedInputStream(decrypt(source,key,seed),BUFFER))){
                if(key==null||key.length==0)throw new IOException("缺少资源密钥");
                ByteArrayOutputStream header=new ByteArrayOutputStream();
                if(!"UnityFS".equals(string(in,header)))throw new IOException("不支持的资源包格式");
                int version=in.readInt();
                if(version<6||version>8)throw new IOException("不支持的资源包版本");
                new DataOutputStream(header).writeInt(version);
                string(in,header);
                string(in,header);
                prefix=header.toByteArray();
                long fileSize=in.readLong();
                int packed=in.readInt(),plain=in.readInt(),flags=in.readInt();
                int end=prefix.length+20;
                headerEnd=version>=7?BundleArchive.align(end,16):end;
                if(fileSize<headerEnd||fileSize>2*MAX_DATA||packed<0||packed>fileSize-headerEnd
                        ||packed>MAX_BLOCK||plain<0||plain>MAX_BLOCK)throw new IOException("资源目录越界");
                skip(in,headerEnd-end);
                boolean tail=(flags&128)!=0;
                int beforeData=headerEnd+(tail?0:packed);
                int padding=(flags&512)!=0?BundleArchive.align(beforeData,16)-beforeData:0;
                long payload=fileSize-headerEnd-packed-padding;
                if(payload<0)throw new IOException("资源区块越界");
                file=temp=File.createTempFile("unity-blocks-",".bin",cache);
                data=opened=new RandomAccessFile(file,"rw");
                byte[] buffer=new byte[BUFFER];
                if(tail){
                    // Asset and backup streams may not be seekable. Spool only the payload,
                    // decrypting in original file order including the padding and directory.
                    skip(in,padding);
                    File spool=File.createTempFile("unity-payload-",".bin",cache);
                    try{
                        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(spool))){
                            copy(in,out,payload,buffer);
                        }
                        byte[] directory=block(in,packed,plain,flags&63);
                        try(DataInputStream blocks=new DataInputStream(new BufferedInputStream(new FileInputStream(spool),BUFFER))){
                            expand(directory,blocks,payload,buffer);
                        }
                    }finally{Files.deleteIfExists(spool.toPath());}
                }else{
                    byte[] directory=block(in,packed,plain,flags&63);
                    skip(in,padding);
                    expand(directory,in,payload,buffer);
                }
                if(in.read()!=-1)throw new IOException("资源包长度不符");
            }
            complete=true;
        }finally{
            if(!complete){
                try{if(opened!=null)opened.close();}
                finally{if(temp!=null)Files.deleteIfExists(temp.toPath());}
            }
        }
    }

    private static InputStream decrypt(InputStream source,byte[] key,long seed){
        return new FilterInputStream(source){
            long pos;
            private int mask(long i){
                return (key[(int)((i>>>3)%key.length)]^(byte)(seed>>>(8*(i&7))))&255;
            }
            @Override public int read()throws IOException{
                int b=super.read();
                if(b>=0){if(pos>=256)b^=mask(pos);pos++;}
                return b;
            }
            @Override public int read(byte[] b,int off,int len)throws IOException{
                int n=super.read(b,off,len);
                for(int j=0;j<n;j++,pos++)if(pos>=256)b[off+j]^=mask(pos);
                return n;
            }
        };
    }

    private void expand(byte[] directory,DataInputStream in,long payload,byte[] buffer)throws IOException{
        DataInputStream meta=new DataInputStream(new ByteArrayInputStream(directory));
        skip(meta,16);
        int count=meta.readInt();
        if(count<1||count>65536||count>meta.available()/10)throw new IOException("资源区块计数异常");
        int[] sizes=new int[count],compressed=new int[count],modes=new int[count];
        long total=0,stored=0;
        int maxPacked=0,maxPlain=0;
        for(int i=0;i<count;i++){
            int size=sizes[i]=meta.readInt(),packed=compressed[i]=meta.readInt();
            int method=modes[i]=meta.readUnsignedShort()&63;
            if(size<0||packed<0||(total+=size)>MAX_DATA||(stored+=packed)>payload)
                throw new IOException("资源区块越界");
            if(method==0&&size!=packed)throw new IOException("未压缩区块长度不符");
            if(method!=0&&method!=2&&method!=3)throw new IOException("不支持的区块压缩格式");
            if(method!=0){
                if(packed>MAX_BLOCK||size>MAX_BLOCK)throw new IOException("资源区块过大");
                maxPacked=Math.max(maxPacked,packed);
                maxPlain=Math.max(maxPlain,size);
            }
        }
        if(stored!=payload)throw new IOException("资源包长度不符");
        int nodes=meta.readInt();
        if(nodes<1||nodes>65536||nodes>meta.available()/21)throw new IOException("资源目录异常");
        Set<String> names=new HashSet<>();
        TreeMap<Long,Long> ranges=new TreeMap<>();
        for(int i=0;i<nodes;i++){
            Part p=new Part();
            p.offset=meta.readLong();p.size=meta.readLong();p.flags=meta.readInt();p.name=string(meta,null);
            if(p.offset<0||p.size<0||p.offset>total-p.size||!names.add(p.name))
                throw new IOException("资源目录条目无效");
            if(p.size>0){
                Map.Entry<Long,Long> prev=ranges.floorEntry(p.offset);
                Long next=ranges.ceilingKey(p.offset);
                if((prev!=null&&prev.getValue()>p.offset)||(next!=null&&next<p.offset+p.size))
                    throw new IOException("资源条目重叠");
                ranges.put(p.offset,p.offset+p.size);
            }
            parts.add(p);
        }
        // The directory gives exact bounds up front. Reuse this pair for the entire
        // expansion, but keep very large uncompressed blocks on the streaming path.
        byte[] packed=maxPacked<=buffer.length?buffer:new byte[maxPacked];
        byte[] plain=new byte[maxPlain];
        for(int i=0;i<count;i++){
            if(modes[i]==0)copy(in,data,sizes[i],buffer);
            else{
                in.readFully(packed,0,compressed[i]);
                MasterTable.unpackLz4(packed,0,compressed[i],plain,sizes[i]);
                data.write(plain,0,sizes[i]);
            }
        }
        if(data.length()!=total)throw new IOException("展开资源长度不一致");
    }

    private static void copy(DataInputStream in,DataOutput out,long remaining,byte[] buffer)throws IOException{
        while(remaining>0){
            int n=(int)Math.min(buffer.length,remaining);
            in.readFully(buffer,0,n);
            out.write(buffer,0,n);
            remaining-=n;
        }
    }
    private static String string(DataInputStream in,ByteArrayOutputStream header)throws IOException{
        ByteArrayOutputStream s=new ByteArrayOutputStream();
        int b;
        while((b=in.readUnsignedByte())!=0){
            if(s.size()>=4096)throw new IOException("资源名称过长");
            s.write(b);
        }
        if(header!=null){s.writeTo(header);header.write(0);}
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(s.toByteArray())).toString();
    }
    // Never skip over bytes in the underlying stream, as the cipher uses absolute offsets.
    private static void skip(DataInputStream in,int n)throws IOException{for(int i=0;i<n;i++)in.readByte();}
    private static byte[] block(DataInputStream in,int packed,int plain,int method)throws IOException{
        if(packed<0||plain<0||packed>MAX_BLOCK||plain>MAX_BLOCK)throw new IOException("资源区块过大");
        if(method==0&&packed!=plain)throw new IOException("未压缩区块长度不符");
        if(method!=0&&method!=2&&method!=3)throw new IOException("不支持的区块压缩格式");
        byte[] bytes=new byte[packed];
        in.readFully(bytes);
        if(method==0)return bytes;
        return MasterTable.unpackLz4(bytes,0,plain);
    }
    SerializedAssets metadata(Part part)throws IOException{
        if(part.size<48)throw new IOException("资源元数据不完整");
        data.seek(part.offset);byte[] header=new byte[48];data.readFully(header);long size=ByteBuffer.wrap(header).getLong(32);
        if(size<48||size>MAX_BLOCK||size>part.size)throw new IOException("资源元数据过大");byte[] bytes=new byte[(int)size];data.seek(part.offset);data.readFully(bytes);return new SerializedAssets(bytes,part.size);
    }
    private void seekObject(Part part,SerializedAssets.Entry entry)throws IOException{
        if(entry.start<0||entry.length<0||entry.length>MAX_BLOCK||entry.start>part.size-entry.length)throw new IOException("资源对象过大或越界");
        data.seek(part.offset+entry.start);
    }
    byte[] object(Part part,SerializedAssets.Entry entry)throws IOException{
        seekObject(part,entry);
        byte[] bytes=new byte[entry.length];data.readFully(bytes);return bytes;
    }
    // A prefilter only. A hit may be unrelated data, so callers still check the typed field.
    boolean contains(Part part,SerializedAssets.Entry entry,byte[] pattern,byte[] scratch)throws IOException{
        seekObject(part,entry);
        if(pattern.length==0||pattern.length>scratch.length)throw new IllegalArgumentException("无效筛选长度");
        int keep=0,remaining=entry.length;
        while(remaining>0){
            int n=Math.min(remaining,scratch.length-keep);
            data.readFully(scratch,keep,n);
            remaining-=n;
            int end=keep+n;
            for(int i=0;i<=end-pattern.length;i++){
                if(scratch[i]!=pattern[0])continue;
                int j=1;
                while(j<pattern.length&&scratch[i+j]==pattern[j])j++;
                if(j==pattern.length)return true;
            }
            keep=Math.min(pattern.length-1,end);
            System.arraycopy(scratch,end-keep,scratch,0,keep);
        }
        return false;
    }
    public void close()throws IOException{try{data.close();}finally{Files.deleteIfExists(file.toPath());}}
}
