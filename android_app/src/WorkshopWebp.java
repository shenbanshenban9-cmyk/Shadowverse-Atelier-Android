package com.atelier.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Restore verified SV1 downloads. Uploads share the non-premultiplied decoder and row digest. */
final class WorkshopWebp {
    private static final String MARKER="atelier-webp.json",ANDROID="atelier-android.json";
    private static final String INDEX="(?:0|[1-9][0-9]?|[1-4][0-9]{2})";
    private static final int MIB=1024*1024,MAX_SIDE=4096,MAX_PIXELS=4*MIB;

    static final class DecodeFailure extends IOException {
        DecodeFailure(){super("当前设备无法无损还原卡图");}
    }
    interface Decoder {
        Image decode(InputStream input,String mime,int width,int height)throws IOException;
    }
    interface Image extends Closeable {
        void row(int[] pixels,int y);
        boolean png(OutputStream output)throws IOException;
        default boolean lossless(OutputStream output)throws IOException{return false;}
    }
    static final Decoder BITMAP=(input,mime,width,height)->{
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inScaled=false;
        opts.inPremultiplied=false;
        opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
        Bitmap bitmap=BitmapFactory.decodeStream(input,null,opts);
        if(bitmap==null)throw new DecodeFailure();
        if(bitmap.getWidth()!=width||bitmap.getHeight()!=height||!mime.equals(opts.outMimeType)
                ||bitmap.getConfig()!=Bitmap.Config.ARGB_8888||bitmap.isPremultiplied()){
            bitmap.recycle();
            throw new DecodeFailure();
        }
        return new Image(){
            public void row(int[] pixels,int y){bitmap.getPixels(pixels,0,width,0,y,width,1);}
            public boolean png(OutputStream output){return bitmap.compress(Bitmap.CompressFormat.PNG,100,output);}
            @SuppressWarnings("deprecation")
            public boolean lossless(OutputStream output){
                if(android.os.Build.VERSION.SDK_INT<29||bitmap.getColorSpace()==null||!bitmap.getColorSpace().isSrgb())
                    return false;
                if(android.os.Build.VERSION.SDK_INT==29)return bitmap.compress(Bitmap.CompressFormat.WEBP,100,output);
                return bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS,75,output);
            }
            public void close(){bitmap.recycle();}
        };
    };

    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("无损卡图的文件、尺寸或清单无效");
    }
    private static byte[] read(ZipFile zip,ZipEntry entry,int limit)throws IOException{
        require(entry!=null&&entry.getSize()>0&&entry.getSize()<=limit);
        byte[] bytes=new byte[(int)entry.getSize()];
        try(DataInputStream input=new DataInputStream(zip.getInputStream(entry))){
            input.readFully(bytes);
            require(input.read()==-1);
        }
        return bytes;
    }

    static void restore(File source,String platform,WorkshopHttp.Download job,Decoder decoder)throws Exception{
        File staged=null;
        try{
            try(ZipFile zip=new ZipFile(source)){
                ZipEntry marker=zip.getEntry(MARKER);
                if(marker==null)return;
                require(decoder!=null&&("pc".equals(platform)||"android".equals(platform)));
                staged=File.createTempFile("workshop-download-",".tmp",source.getParentFile());
                new WorkshopWebp(zip,job,decoder).unpack(staged,marker,"pc".equals(platform));
            }
            job.check();
            Files.move(staged.toPath(),source.toPath(),StandardCopyOption.REPLACE_EXISTING);
        }catch(JSONException e){
            throw new IOException("无损卡图的清单无效",e);
        }finally{
            if(staged!=null)Files.deleteIfExists(staged.toPath());
        }
    }

    private final ZipFile zip;
    private final WorkshopHttp.Download job;
    private final Decoder decoder;
    private final byte[] buffer=new byte[65536];
    private long total;

    private WorkshopWebp(ZipFile zip,WorkshopHttp.Download job,Decoder decoder){
        this.zip=zip;
        this.job=job;
        this.decoder=decoder;
    }
    private static final class Picture {
        final int width,height;
        final String rgba;
        Picture(JSONObject row)throws Exception{
            require(row.opt("width") instanceof Integer&&row.opt("height") instanceof Integer);
            width=row.getInt("width");height=row.getInt("height");
            rgba=row.getString("rgba");
            require(width>0&&height>0&&width<=MAX_SIDE&&height<=MAX_SIDE
                &&width*height<=MAX_PIXELS&&rgba.matches("[0-9a-f]{64}"));
        }
    }
    private void unpack(File output,ZipEntry marker,boolean pc)throws Exception{
        require(zip.size()<=513);
        JSONObject info=new JSONObject(new String(read(zip,marker,128*1024),"UTF-8"));
        JSONArray images=info.getJSONArray("images");
        require(Integer.valueOf(1).equals(info.opt("v"))&&images.length()>0&&images.length()<=500);
        String manifest=pc?"manifest":ANDROID;
        String imagePath=pc?"images/"+INDEX+"[.]png":"payload/"+INDEX;
        Map<String,Picture> pictures=new LinkedHashMap<>();
        long remainingPixels=256L*MIB;
        for(int i=0;i<images.length();i++){
            JSONObject row=images.getJSONObject(i);
            String path=row.getString("path");
            require(path.matches(imagePath)&&zip.getEntry(path)==null&&zip.getEntry(path+".webp")!=null);
            Picture picture=new Picture(row);
            require(pictures.put(path,picture)==null);
            remainingPixels-=(long)picture.width*picture.height;
            if(remainingPixels<0)throw new DecodeFailure();
        }
        Set<String> seen=new HashSet<>();
        long expanded=0,packed=0;
        for(Enumeration<? extends ZipEntry> it=zip.entries();it.hasMoreElements();){
            ZipEntry e=it.nextElement();
            String path=e.getName();
            require((e.getMethod()==ZipEntry.STORED||e.getMethod()==ZipEntry.DEFLATED)&&e.getCompressedSize()>=0
                &&(packed+=e.getCompressedSize())<=WorkshopHttp.ZIP_LIMIT);
            require(!e.isDirectory()&&seen.add(path)&&e.getSize()>=0&&e.getSize()<=(pc?128:64)*MIB
                &&(expanded+=e.getSize())<=256L*MIB+128*1024);
            if(path.equals(MARKER)||path.equals(manifest))continue;
            if(path.endsWith(".webp"))require(pictures.containsKey(path.substring(0,path.length()-5)));
            else require(pc?path.matches(imagePath)||path.matches(INDEX):path.matches("payload/[0-9]{1,3}"));
        }
        byte[] bytes=read(zip,zip.getEntry(manifest),4*MIB);
        String text=new String(bytes,"UTF-8");
        JSONObject pack=pc?null:new JSONObject(text);
        JSONArray rows=pc?new JSONArray(text):pack.getJSONArray("resources");
        require(rows.length()<=500);
        Map<String,JSONObject> owners=new HashMap<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            String path=row.optString(pc?"image":"file");
            if(!pictures.containsKey(path))continue;
            if(pc)require(path.equals("images/"+i+".png"));
            else require("image".equals(row.opt("kind"))&&row.getString("sha256").matches("[0-9a-f]{64}"));
            require(owners.put(path,row)==null);
        }
        require(owners.size()==pictures.size());
        try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(output)))){
            out.setLevel(Deflater.NO_COMPRESSION);
            for(Enumeration<? extends ZipEntry> it=zip.entries();it.hasMoreElements();){
                job.check();
                ZipEntry e=it.nextElement();
                String path=e.getName();
                if(path.equals(MARKER)||path.equals(manifest))continue;
                if(path.endsWith(".webp")){
                    String original=path.substring(0,path.length()-5);
                    String digest=restoreImage(e,pictures.get(original),original,output.getParentFile(),out);
                    if(!pc)owners.get(original).put("sha256",digest);
                }else{
                    try(InputStream in=zip.getInputStream(e)){
                        copy(in,e.getSize(),path,out,null);
                    }
                }
            }
            if(!pc)bytes=FoilRecipe.compactJson(pack);
            require(bytes.length<=4*MIB);
            copy(new ByteArrayInputStream(bytes),bytes.length,manifest,out,null);
        }
    }
    private void copy(InputStream in,long size,String name,ZipOutputStream out,MessageDigest digest)throws IOException{
        require((total+=size)<=256L*MIB);
        out.putNextEntry(new ZipEntry(name));
        for(int n;(n=in.read(buffer))!=-1;){
            job.check();
            require((size-=n)>=0);
            if(digest!=null)digest.update(buffer,0,n);
            out.write(buffer,0,n);
        }
        require(size==0);
        out.closeEntry();
    }

    private static int little(byte[] bytes,int i){
        return (bytes[i]&255)|((bytes[i+1]&255)<<8)|((bytes[i+2]&255)<<16)|(bytes[i+3]<<24);
    }
    private void decodeWebp(ZipEntry e,Picture p,File png)throws Exception{
        byte[] data=read(zip,e,5*p.width*p.height+65536);
        require(singleLossless(data,data.length,p.width,p.height));
        job.check();
        try(Image image=decoder.decode(new ByteArrayInputStream(data),"image/webp",p.width,p.height)){
            verifyPixels(image,p);
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(png))){
                if(!image.png(out))throw new DecodeFailure();
            }
        }
    }
    // Accept a single static VP8L chunk. Check dimensions before native allocation.
    static boolean singleLossless(byte[] header,long size,int width,int height)throws IOException{
        if(size<26||header.length<25||!new String(header,0,4,"US-ASCII").equals("RIFF")
                ||little(header,4)!=size-8||!new String(header,8,8,"US-ASCII").equals("WEBPVP8L")
                ||header[20]!=0x2f)return false;
        int length=little(header,16),bits=little(header,21);
        return length>=5&&20L+length+(length&1)==size&&(bits>>>29)==0
            &&(bits&16383)+1==width&&((bits>>>14)&16383)+1==height;
    }
    private String restoreImage(ZipEntry e,Picture p,String name,File directory,ZipOutputStream out)throws Exception{
        File png=File.createTempFile("workshop-download-",".tmp",directory);
        try{
            try{
                decodeWebp(e,p,png);
                job.check();
                if(png.length()==0||png.length()>64L*MIB)throw new DecodeFailure();
                // Some Android codecs round semi-transparent pixels or clear invisible RGB.
                // Recycle the WebP bitmap before independently decoding the saved PNG.
                try(InputStream in=new FileInputStream(png);Image image=decoder.decode(in,"image/png",p.width,p.height)){
                    verifyPixels(image,p);
                }
            }catch(RuntimeException|OutOfMemoryError unsupported){
                throw new DecodeFailure();
            }
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream input=new FileInputStream(png)){
                copy(input,png.length(),name,out,digest);
            }
            return WorkshopHttp.hex(digest.digest());
        }finally{Files.deleteIfExists(png.toPath());}
    }
    private void verifyPixels(Image image,Picture p)throws Exception{
        if(!p.rgba.equals(rgba(image,p.width,p.height,job)))throw new DecodeFailure();
    }
    static String rgba(Image image,int width,int height,WorkshopHttp.Download job)throws Exception{
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        int[] row=new int[width];
        byte[] rgba=new byte[width*4];
        for(int y=0;y<height;y++){
            if(job!=null)job.check();
            image.row(row,y);
            int pos=0;
            for(int pixel:row){
                rgba[pos++]=(byte)(pixel>>>16);
                rgba[pos++]=(byte)(pixel>>>8);
                rgba[pos++]=(byte)pixel;
                rgba[pos++]=(byte)(pixel>>>24);
            }
            hash.update(rgba);
        }
        return WorkshopHttp.hex(hash.digest());
    }
}
