package com.atelier.android;

import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.*;
import javax.imageio.ImageIO;
import org.json.*;
import static com.atelier.android.WorkshopHttpTest.*;
import static com.atelier.android.WorkshopWebpDeviceTest.*;

/** Verify the entire upload path with a loopback service. Only the Android codec is substituted. */
public final class WorkshopUploadTest {
    private static final byte[] PNG=Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAHUlEQVR4AQESAO3/AW83hQDRK8IBAAxNPYr+LJX/NP8GyhJfargAAAAASUVORK5CYII=");
    private static final String MARKER="atelier-webp.json",MANIFEST="atelier-android.json";
    private static String sha(byte[] bytes)throws Exception{
        return WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static void chunk(DataOutputStream out,String name,byte[] body)throws IOException{
        CRC32 crc=new CRC32();
        byte[] type=name.getBytes("US-ASCII");
        crc.update(type);crc.update(body);
        out.writeInt(body.length);out.write(type);out.write(body);out.writeInt((int)crc.getValue());
    }
    // Split out empty, valid IDATs to exercise the savings threshold with a tiny exact RGBA fixture.
    private static byte[] png(boolean annotated)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(data);
        out.write(PNG,0,33);
        if(annotated)chunk(out,"tEXt","Author\0sample".getBytes("UTF-8"));
        for(int n=0;n<125;n++)chunk(out,"IDAT",new byte[0]);
        out.write(PNG,33,PNG.length-33);
        return data.toByteArray();
    }
    private static byte[] androidFrame(boolean bad)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(data);
        int n=128+8+18+WEBP.length;
        out.writeBytes("RIFF");out.writeInt(Integer.reverseBytes(n-8));out.writeBytes("WEBPVP8X");
        out.writeInt(Integer.reverseBytes(10));out.writeByte(0x30);out.write(new byte[9]);
        out.writeBytes("ICCP");out.writeInt(Integer.reverseBytes(128));
        out.writeInt(128);out.write(new byte[12]);out.writeBytes("RGB ");out.write(new byte[16]);
        out.writeBytes(bad?"fail":"acsp");out.write(new byte[88]);
        out.write(WEBP,12,WEBP.length-12);
        return data.toByteArray();
    }
    private static void archive(File file)throws Exception{
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(file))){
            JSONArray resources=new JSONArray();
            for(int i=0;i<2;i++){
                byte[] png=png(i==1);
                String path="payload/"+i;
                ZipEntry e=new ZipEntry(path);
                CRC32 crc=new CRC32();crc.update(png);
                e.setMethod(ZipEntry.STORED);e.setSize(png.length);e.setCrc(crc.getValue());
                zip.putNextEntry(e);zip.write(png);zip.closeEntry();
                resources.put(new JSONObject().put("kind","image").put("file",path).put("sha256",sha(png)));
            }
            byte[] audio={3,1,4};
            put(zip,"payload/2",audio);
            resources.put(new JSONObject().put("kind","voice").put("file","payload/2").put("sha256",sha(audio)));
            put(zip,MANIFEST,new JSONObject().put("resources",resources).toString().getBytes("UTF-8"));
        }
    }
    private static WorkshopWebp.Decoder codec(String mode){
        return (input,mime,w,h)->{
            require(w==2&&h==2);
            boolean webp=mime.equals("image/webp");
            if(webp)require(Arrays.equals(input.readAllBytes(),WEBP));
            else require(Arrays.equals(input.readAllBytes(),png(false)));
            BufferedImage image=ImageIO.read(new ByteArrayInputStream(PNG));
            if(webp&&mode.equals("loss"))image.setRGB(0,0,0); // Only hidden RGB differs.
            return new WorkshopWebp.Image(){
                public void row(int[] row,int y){image.getRGB(0,y,w,1,row,0,w);}
                public boolean png(OutputStream out){throw new AssertionError();}
                public boolean lossless(OutputStream out)throws IOException{
                    if(mode.equals("unsupported"))return false;
                    if(mode.equals("oom"))throw new OutOfMemoryError("simulated");
                    if(mode.equals("wrapped")||mode.equals("badProfile"))out.write(androidFrame(mode.equals("badProfile")));
                    else out.write(mode.equals("invalid")?new byte[64]:WEBP);
                    return true;
                }
                public void close(){image.flush();}
            };
        };
    }
    private static void verify(byte[] wire)throws Exception{
        Map<String,byte[]> entries=new HashMap<>();
        try(ZipInputStream in=new ZipInputStream(new ByteArrayInputStream(wire))){
            for(ZipEntry e;(e=in.getNextEntry())!=null;)entries.put(e.getName(),in.readAllBytes());
        }
        require(entries.size()==5&&Arrays.equals(entries.get("payload/0.webp"),WEBP));
        require(Arrays.equals(entries.get("payload/1"),png(true))&&Arrays.equals(entries.get("payload/2"),new byte[]{3,1,4}));
        JSONObject index=new JSONObject(new String(entries.get(MARKER),"UTF-8"));
        require(index.getInt("v")==1&&index.getJSONArray("images").length()==1);
        JSONObject image=index.getJSONArray("images").getJSONObject(0);
        require(image.getString("path").equals("payload/0")&&image.getString("rgba").equals(RGBA)
            &&image.getInt("width")==2&&image.getInt("height")==2);
        JSONObject manifest=new JSONObject(new String(entries.get(MANIFEST),"UTF-8"));
        require(manifest.getJSONArray("resources").getJSONObject(0).getString("sha256").equals(sha(png(false))));
    }
    private static void loopback(File source,byte[] original)throws Exception{
        Queue<byte[]> posts=new ConcurrentLinkedQueue<>();
        Queue<String> options=new ConcurrentLinkedQueue<>();
        HttpServer http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/v1/mods",exchange->{
            String result="{}";
            if(exchange.getRequestMethod().equals("GET"))result=options.remove();
            else posts.add(exchange.getRequestBody().readAllBytes());
            byte[] response=result.getBytes("UTF-8");
            exchange.sendResponseHeaders(200,response.length);
            try(OutputStream out=exchange.getResponseBody()){out.write(response);}
        });
        http.start();
        try{
            WorkshopSession session=new WorkshopSession();session.save("ws1_"+WorkshopHttp.createToken());
            WorkshopHttp api=new WorkshopHttp("http://127.0.0.1:"+http.getAddress().getPort(),
                WorkshopHttp.createToken(),"","",session);
            for(String mode:new String[]{"legacy","future","enabled","wrapped","badProfile","loss","unsupported","oom","invalid"}){
                JSONObject caps=new JSONObject().put("moderation",1).put("updates",1);
                if(!mode.equals("legacy"))caps.put("uploadCodec",mode.equals("future")?"v2":WorkshopUpload.CODEC);
                options.add(caps.toString());
                boolean enabled=mode.equals("enabled")||mode.equals("wrapped");
                JSONObject request=new JSONObject();
                if(mode.equals("enabled"))request.put("updateId","f".repeat(32)).put("revision",0).put("changeLog","更新");
                api.publish(new JSONObject().put("platform","android").put("uploadCodec","spoof"),source,request,codec(mode));
                try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(posts.remove()))){
                    JSONObject meta=new JSONObject(new String(in.readNBytes(in.readInt()),"UTF-8"));
                    byte[] body=in.readAllBytes();
                    if(enabled){
                        require(WorkshopUpload.CODEC.equals(meta.getString("uploadCodec"))&&meta.has("updateId")==mode.equals("enabled"));
                        require(body.length<original.length);
                        verify(body);
                    }else require(!meta.has("uploadCodec")&&Arrays.equals(body,original));
                }
                require(Arrays.equals(Files.readAllBytes(source.toPath()),original)&&posts.isEmpty()&&options.isEmpty());
            }
        }finally{http.stop(0);}
    }
    public static void main(String[] args)throws Exception{
        ImageIO.setUseCache(false);
        Path dir=Files.createTempDirectory(Path.of(args[0]),"upload-"),source=dir.resolve("original.zip");
        try{
            archive(source.toFile());
            loopback(source.toFile(),Files.readAllBytes(source));
            System.out.println("PASS Android upload negotiation, updates, exact RGBA, metadata, ZIP fallback and cleanup");
        }finally{Files.deleteIfExists(source);Files.delete(dir);}
    }
}
