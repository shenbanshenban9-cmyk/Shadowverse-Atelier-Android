package com.atelier.android;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Build an optional transport ZIP from the already verified, private, portable draft. */
final class WorkshopUpload {
    static final String CODEC="webp-lossless-v1";
    private static final int MIB=1024*1024;
    static final int DRAFT_LIMIT=257*MIB;
    private static final String MANIFEST="atelier-android.json";
    private final WorkshopWebp.Decoder decoder;
    private final byte[] buffer=new byte[65536];
    private final JSONArray converted=new JSONArray();
    private long remaining=48L*MIB;

    private WorkshopUpload(WorkshopWebp.Decoder decoder){this.decoder=decoder;}

    /** Null means send the verified original. Never retry a POST after a transport error. */
    static File prepare(File draft,WorkshopWebp.Decoder decoder){
        File wire=null;
        boolean keep=false;
        try(ZipFile zip=new ZipFile(draft)){
            if(zip.size()>511||draft.length()>DRAFT_LIMIT)return null;
            ZipEntry manifest=zip.getEntry(MANIFEST);
            if(manifest==null||manifest.getSize()<1||manifest.getSize()>4*MIB)return null;
            Map<String,String> images=images(zip,manifest);
            if(images.isEmpty())return null;
            File dir=draft.getParentFile();
            if(dir==null||dir.getUsableSpace()<draft.length()+24*MIB)return null;
            wire=File.createTempFile("workshop-upload-",".tmp",dir);
            WorkshopUpload pack=new WorkshopUpload(decoder);
            if(!pack.write(zip,wire,images)||wire.length()>=draft.length())return null;
            keep=true;
            return wire;
        }catch(Exception|OutOfMemoryError ignored){
            // Compression is optional even on devices with low memory or a limited bitmap codec.
            keep=false;
            return null;
        }finally{
            if(!keep&&wire!=null)wire.delete();
        }
    }
    private static Map<String,String> images(ZipFile zip,ZipEntry manifest)throws Exception{
        byte[] data=new byte[(int)manifest.getSize()];
        try(DataInputStream in=new DataInputStream(zip.getInputStream(manifest))){in.readFully(data);}
        JSONArray resources=new JSONObject(new String(data,"UTF-8")).getJSONArray("resources");
        Map<String,String> images=new HashMap<>();
        for(int i=0;i<resources.length();i++){
            JSONObject row=resources.getJSONObject(i);
            if("image".equals(row.opt("kind")))images.put(row.getString("file"),row.getString("sha256"));
        }
        return images;
    }
    private boolean write(ZipFile zip,File wire,Map<String,String> images)throws Exception{
        File webp=File.createTempFile("workshop-upload-",".tmp",wire.getParentFile());
        try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(wire)))){
            for(Enumeration<? extends ZipEntry> it=zip.entries();it.hasMoreElements();){
                ZipEntry entry=it.nextElement();
                String path=entry.getName();
                if(images.containsKey(path)&&remaining>0&&entry.getCompressedSize()>384&&entry.getSize()<=17*MIB){
                    JSONObject result;
                    try{result=encode(zip,entry,webp,images.get(path));}
                    catch(WorkshopWebp.DecodeFailure unsupported){result=null;}
                    if(result!=null){
                        converted.put(result);
                        ZipEntry dst=entry(path+".webp");
                        CRC32 crc=new CRC32();
                        try(InputStream in=new FileInputStream(webp)){
                            for(int n;(n=in.read(buffer))!=-1;)crc.update(buffer,0,n);
                        }
                        dst.setMethod(ZipEntry.STORED);
                        dst.setSize(webp.length());
                        dst.setCompressedSize(webp.length());
                        dst.setCrc(crc.getValue());
                        try(InputStream in=new FileInputStream(webp)){copy(in,out,dst,webp.length());}
                        continue;
                    }
                }
                try(InputStream in=zip.getInputStream(entry)){copy(in,out,entry(path),entry.getSize());}
            }
            if(converted.length()==0)return false;
            byte[] index=new JSONObject().put("v",1).put("images",converted).toString().getBytes("UTF-8");
            if(index.length>128*1024)return false;
            copy(new ByteArrayInputStream(index),out,entry("atelier-webp.json"),index.length);
            return true;
        }finally{webp.delete();}
    }
    private static ZipEntry entry(String name){
        ZipEntry e=new ZipEntry(name);
        e.setTime(315532800000L);
        return e;
    }
    private void copy(InputStream in,ZipOutputStream out,ZipEntry dst,long left)throws IOException{
        out.putNextEntry(dst);
        for(int n;(n=in.read(buffer))!=-1;){
            if((left-=n)<0)throw new IOException("投稿内容长度不符");
            out.write(buffer,0,n);
        }
        if(left!=0)throw new IOException("投稿内容长度不符");
        out.closeEntry();
    }
    private JSONObject encode(ZipFile zip,ZipEntry entry,File webp,String sha)throws Exception{
        // Only standard static 8-bit RGB/RGBA PNGs. Android's own encoder emits the
        // default sRGB intent and full-precision sBIT. Keep all other metadata in PNG.
        int w,h;
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(
                new DigestInputStream(zip.getInputStream(entry),digest)))){
            if(in.readLong()!=0x89504e470d0a1a0aL||in.readInt()!=13||in.readInt()!=0x49484452)return null;
            w=in.readInt();h=in.readInt();
            if(w<1||w>4096||h<1||h>4096||w*h>4*MIB||w*h>remaining||in.read()!=8)return null;
            int color=in.read();
            if((color!=2&&color!=6)||in.read()!=0||in.read()!=0||in.read()!=0)return null;
            in.readInt();
            boolean srgb=false,bits=false,data=false;
            while(true){
                int length=in.readInt();
                int type=in.readInt();
                if(type==0x49454e44&&length==0&&data){in.readInt();break;}
                if(!data&&!srgb&&type==0x73524742&&length==1&&in.read()==0){
                    srgb=true;in.readInt();continue;
                }
                if(!data&&!bits&&type==0x73424954&&length==(color==2?3:4)){
                    for(int i=0;i<length;i++)if(in.read()!=8)return null;
                    bits=true;in.readInt();continue;
                }
                if(type!=0x49444154||length<0||length>entry.getSize())return null;
                data=true;
                while(length>0){
                    int n=in.read(buffer,0,Math.min(length,buffer.length));
                    if(n<1)return null;
                    length-=n;
                }
                in.readInt();
            }
            if(in.read()!=-1||!WorkshopHttp.hex(digest.digest()).equals(sha))return null;
        }
        remaining-=w*h;
        String rgba;
        try(InputStream in=zip.getInputStream(entry);
            WorkshopWebp.Image image=decoder.decode(in,"image/png",w,h);
            OutputStream out=new BufferedOutputStream(new FileOutputStream(webp))){
            rgba=WorkshopWebp.rgba(image,w,h,null);
            if(!image.lossless(out))return null;
        }
        if(!singleFrame(webp)||webp.length()+384>=entry.getCompressedSize())return null;
        // Release the original bitmap before independently checking the encoded pixels.
        try(InputStream raw=new BufferedInputStream(new FileInputStream(webp))){
            raw.mark(25);
            byte[] header=new byte[25];
            new DataInputStream(raw).readFully(header);
            if(!WorkshopWebp.singleLossless(header,webp.length(),w,h))return null;
            raw.reset();
            try(WorkshopWebp.Image image=decoder.decode(raw,"image/webp",w,h)){
                if(!rgba.equals(WorkshopWebp.rgba(image,w,h,null)))return null;
            }
        }
        return new JSONObject().put("path",entry.getName()).put("width",w).put("height",h).put("rgba",rgba);
    }

    // Some Android encoders wrap a freshly generated VP8L in VP8X + a default ICCP.
    // Keep only that frame, then check dimensions and every pixel from the bare frame.
    private boolean singleFrame(File webp)throws IOException{
        try(RandomAccessFile file=new RandomAccessFile(webp,"rw")){
            if(file.length()<26||file.readInt()!=0x52494646||Integer.reverseBytes(file.readInt())!=file.length()-8
                    ||file.readInt()!=0x57454250)return false;
            int type=file.readInt();
            if(type==0x5650384c)return true; // VP8L
            if(type!=0x56503858||Integer.reverseBytes(file.readInt())!=10
                    ||(file.readUnsignedByte()&~0x10)!=0x20)return false;
            file.seek(30);
            if(file.readInt()!=0x49434350)return false; // ICCP
            int profile=Integer.reverseBytes(file.readInt());
            long pos=38L+profile+(profile&1),left=file.length()-pos;
            if(profile<128||left<14||file.readInt()!=profile)return false;
            file.seek(38+16);
            if(file.readInt()!=0x52474220)return false; // RGB profile from our sRGB-only encoder.
            file.seek(38+36);
            if(file.readInt()!=0x61637370)return false; // ICC signature
            file.seek(pos);
            if(file.readInt()!=0x5650384c)return false;
            file.seek(4);
            file.writeInt(Integer.reverseBytes((int)(left+4)));
            long output=12;
            while(left>0){
                int n=(int)Math.min(buffer.length,left);
                file.seek(pos);
                file.readFully(buffer,0,n);
                file.seek(output);
                file.write(buffer,0,n);
                pos+=n;output+=n;left-=n;
            }
            file.setLength(output);
            return true;
        }
    }
}
