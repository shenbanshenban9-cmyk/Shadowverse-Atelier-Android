package com.atelier.android;

import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.*;
import javax.imageio.ImageIO;
import org.json.*;
import static com.atelier.android.WorkshopWebpDeviceTest.*;
import static com.atelier.android.WorkshopHttpTest.*;
import static com.atelier.android.WorkshopTransferTest.*;

/** Real ZIP, PNG and loopback HTTP. The host JVM substitutes only Android's bitmap codec. */
public final class WorkshopWebpTest {
    private static final String WORK="d".repeat(32),FIRST="a".repeat(32),SECOND="b".repeat(32);
    private static final String PC="images/1.png",MOBILE="payload/1";
    private static final byte[] PNG=Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAHUlEQVR4AQESAO3/AW83hQDRK8IBAAxNPYr+LJX/NP8GyhJfargAAAAASUVORK5CYII=");
    private static final WorkshopHttp.DownloadProgress PROGRESS=(received,total,stage)->require(received<=total);
    private static String sha(byte[] data)throws Exception{
        return WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    private static byte[] json(Object o)throws Exception{return o.toString().getBytes("UTF-8");}
    private static WorkshopHttp.Download job(){return new WorkshopHttp.Download("webp-test");}
    private static JSONObject selected(boolean pc)throws Exception{
        JSONObject parts=new JSONObject().put(ID,new JSONArray().put("卡面"));
        return request(pc?"pc":"android","cn","cn").put("id",WORK).put("status","approved")
            .put("sha256","f".repeat(64)).put("selection",parts);
    }
    private static WorkshopWebp.Decoder codec(boolean damagePng){
        return (input,mime,width,height)->{
            require(width==2&&height==2);
            boolean webp="image/webp".equals(mime);
            if(webp)require(Arrays.equals(input.readAllBytes(),WEBP));
            else require("image/png".equals(mime));
            BufferedImage image=ImageIO.read(webp?new ByteArrayInputStream(PNG):input);
            if(damagePng&&!webp)image.setRGB(0,0,0);
            return new WorkshopWebp.Image(){
                public void row(int[] pixels,int y){image.getRGB(0,y,width,1,pixels,0,width);}
                public boolean png(OutputStream out)throws IOException{return ImageIO.write(image,"png",out);}
                public void close(){image.flush();}
            };
        };
    }
    private static byte[] fixture(boolean pc,JSONObject marker,byte[] data,String extra)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)){
            String path=pc?PC:MOBILE;
            JSONArray rows=new JSONArray();
            for(int i=0;i<2;i++){
                String file=pc?"images/"+i+".png":"payload/"+i;
                String name=FACE+SOURCE+(i==0?"_front":"_back");
                if(pc)rows.put(pcRow("cn","resource",name).put("portableOnly",true).put("image",file));
                else rows.put(new JSONObject().put("kind","image").put("name",name).put("owner",ID)
                    .put("file",file).put("sha256",sha(PNG)));
                if(i==0||marker==null)put(zip,file,PNG);
            }
            if(pc)put(zip,"manifest",json(rows));
            else{
                JSONObject edits=new JSONObject();
                for(String key:new String[]{"names","fields","homes","stages"})edits.put(key,new JSONObject());
                put(zip,"atelier-android.json",json(new JSONObject().put("format","atelier-android").put("schema",1)
                    .put("usb",1).put("workshop",true).put("count",1).put("sourceServer","cn")
                    .put("resources",rows).put("edits",edits)));
            }
            if(marker!=null){
                put(zip,path+".webp",data);
                put(zip,"atelier-webp.json",json(marker));
            }
            if(extra!=null)put(zip,extra,PNG);
        }
        return bytes.toByteArray();
    }
    private static void verify(File source,File target,boolean pc)throws Exception{
        try(ZipFile zip=new ZipFile(source)){
            require(zip.size()==3&&zip.getEntry("atelier-webp.json")==null);
            String path=pc?PC:MOBILE;
            require(zip.getEntry(path+".webp")==null);
            try(InputStream in=zip.getInputStream(zip.getEntry(pc?"images/0.png":"payload/0"))){
                require(Arrays.equals(in.readAllBytes(),PNG));
            }
            try(InputStream in=zip.getInputStream(zip.getEntry(path))){
                String hash=sha(in.readAllBytes());
                require(!sha(PNG).equals(hash));
                if(!pc)require(hash.equals(manifest(zip).getJSONArray("resources").getJSONObject(1).getString("sha256")));
            }
        }
        WorkshopTransfer.convert(source,target,selected(pc),"cn",Long.parseLong(ID),TARGET);
        try(ZipFile zip=new ZipFile(target)){
            JSONObject pack=manifest(zip);
            require(WorkshopPackage.verify(target,pack,"cn",ID)==Long.parseLong(ID));
            require(pack.getJSONArray("resources").length()==2);
            require(WORK.equals(pack.getJSONObject("workshopReceipt").getString("id")));
        }
    }
    private static void reject(File source,JSONObject marker,byte[] data,String extra)throws Exception{
        Files.write(source.toPath(),fixture(true,marker,data,extra));
        denied(()->WorkshopWebp.restore(source,"pc",job(),(in,m,w,h)->{throw new AssertionError("decoded invalid data");}));
    }
    private static void archives(File source,File target)throws Exception{
        for(boolean pc:new boolean[]{true,false}){
            Files.write(source.toPath(),fixture(pc,marker(pc?PC:MOBILE),WEBP,null));
            WorkshopWebp.restore(source,pc?"pc":"android",job(),codec(false));
            verify(source,target,pc);
        }
        for(String bad:new String[]{MOBILE,"../"+PC,"images/01.png","images/500.png","images/0.png","images/2.png"})
            reject(source,marker(bad),WEBP,null);
        for(String extra:new String[]{PC,"images/3.png.webp","x/1.png","../extra"})reject(source,marker(PC),WEBP,extra);
        for(Object bad:new Object[]{0,4097,1,2.5,"2",Integer.MAX_VALUE}){
            JSONObject info=marker(PC);info.getJSONArray("images").getJSONObject(0).put("width",bad);
            reject(source,info,WEBP,null);
        }
        JSONObject info=marker(PC);
        info.getJSONArray("images").put(info.getJSONArray("images").getJSONObject(0));
        reject(source,info,WEBP,null);
        reject(source,marker(PC).put("v",2),WEBP,null);
        reject(source,marker(PC).put("extra","x".repeat(128*1024)),WEBP,null);
        info=marker(PC);info.getJSONArray("images").getJSONObject(0).put("rgba",RGBA.toUpperCase(Locale.ROOT));
        reject(source,info,WEBP,null);
        info=marker(PC);info.getJSONArray("images").getJSONObject(0).put("width",4096).put("height",1025);
        reject(source,info,WEBP,null);
        for(int i:new int[]{0,4,15,16,20,21,24}){
            byte[] bad=WEBP.clone();bad[i]^=(byte)0x80;
            reject(source,marker(PC),bad,null);
        }
        info=marker(PC);info.getJSONArray("images").getJSONObject(0).put("rgba","1".repeat(64));
        byte[] badPixels=fixture(true,info,WEBP,null);
        Files.write(source.toPath(),badPixels);
        denied(()->WorkshopWebp.restore(source,"pc",job(),codec(false)));
        require(Arrays.equals(Files.readAllBytes(source.toPath()),badPixels));
        // A tiny archive may claim many otherwise valid 4 MP frames. Bound aggregate work before decoding.
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(source))){
            JSONArray list=new JSONArray();
            for(int i=0;i<65;i++){
                String path="payload/"+i;
                list.put(new JSONObject().put("path",path).put("width",2048).put("height",2048).put("rgba",RGBA));
                put(zip,path+".webp",WEBP);
            }
            put(zip,"atelier-webp.json",json(new JSONObject().put("v",1).put("images",list)));
        }
        try{
            WorkshopWebp.restore(source,"android",job(),codec(false));
            throw new AssertionError("aggregate pixel limit missing");
        }catch(WorkshopWebp.DecodeFailure expected){}
    }
    private static byte[] reply(byte[] payload,String receipt)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(String.format(Locale.ROOT,"SV1 %010d%s%s",payload.length,sha(payload),receipt).getBytes("US-ASCII"));
        out.write(payload);return out.toByteArray();
    }
    private static void loopback(File source,File target)throws Exception{
        byte[] old=fixture(false,null,null,null),compressed=fixture(false,marker(MOBILE),WEBP,null);
        byte[] modern=reply(compressed,FIRST),legacy=reply(old,SECOND);
        List<JSONObject> calls=new CopyOnWriteArrayList<>();
        Queue<byte[]> replies=new java.util.concurrent.ConcurrentLinkedQueue<>();
        HttpServer http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/v1/mods/"+WORK+"/download",exchange->{
            try{
                JSONObject body=new JSONObject(new String(exchange.getRequestBody().readAllBytes(),"UTF-8"));
                calls.add(body);
                byte[] bytes=body.has("complete")?"{}".getBytes("UTF-8"):replies.remove();
                exchange.sendResponseHeaders(200,bytes.length);
                try(OutputStream out=exchange.getResponseBody()){out.write(bytes);}
            }catch(Exception error){throw new AssertionError(error);}
        });
        http.start();
        try{
            WorkshopSession session=new WorkshopSession();session.save("ws1_"+WorkshopHttp.createToken());
            WorkshopHttp api=new WorkshopHttp("http://127.0.0.1:"+http.getAddress().getPort(),
                WorkshopHttp.createToken(),"","",session);
            JSONObject request=selected(false);
            WorkshopHttp.Download good=job();
            replies.add(modern);
            api.selected(request,source,good,PROGRESS,codec(false));
            verify(source,target,false);
            require(calls.size()==1&&api.acknowledge(WORK,good)&&FIRST.equals(calls.get(1).getString("complete")));
            calls.clear();replies.add(legacy);
            api.selected(request,source,job(),PROGRESS);
            require(calls.size()==1&&Arrays.equals(old,Files.readAllBytes(source.toPath())));
            for(WorkshopWebp.Decoder codec:new WorkshopWebp.Decoder[]{codec(true),(in,m,w,h)->{throw new WorkshopWebp.DecodeFailure();}}){
                calls.clear();replies.add(modern);replies.add(legacy);
                WorkshopHttp.Download retry=job();
                api.selected(request,source,retry,PROGRESS,codec);
                require(retry.size==old.length&&Arrays.equals(old,Files.readAllBytes(source.toPath())));
                require(calls.size()==2&&"webp-lossless-v1".equals(calls.get(0).get("imageCodec")));
                require(!calls.get(1).has("imageCodec")&&calls.get(1).length()==2);
                for(String key:new String[]{"selection","sha256"})
                    require(calls.get(0).getString(key).equals(calls.get(1).getString(key)));
                require(api.acknowledge(WORK,retry)&&calls.size()==3&&SECOND.equals(calls.get(2).getString("complete")));
            }
            calls.clear();replies.add(modern);replies.add(modern);
            WorkshopHttp.Download twice=job();
            denied(()->api.selected(request,source,twice,PROGRESS,codec(true)));
            require(calls.size()==2&&!api.acknowledge(WORK,twice));
            calls.clear();replies.add(modern);
            WorkshopHttp.Download cancel=job();
            denied(()->api.selected(request,source,cancel,PROGRESS,(in,m,w,h)->{
                require(cancel.cancel());throw new WorkshopWebp.DecodeFailure();
            }));
            require(cancel.cancelled&&calls.size()==1&&!api.acknowledge(WORK,cancel));
            calls.clear();byte[] bad=modern.clone();bad[14]=bad[14]=='0'?(byte)'1':(byte)'0';replies.add(bad);
            WorkshopHttp.Download corrupt=job();
            denied(()->api.selected(request,source,corrupt,PROGRESS,(in,m,w,h)->{throw new AssertionError();}));
            require(calls.size()==1&&!api.acknowledge(WORK,corrupt)&&replies.isEmpty());
        }finally{http.stop(0);}
    }
    public static void main(String[] args)throws Exception{
        ImageIO.setUseCache(false);
        File dir=Files.createTempDirectory(new File(args[0]).toPath(),"webp-").toFile();
        File source=new File(dir,"source.zip"),target=new File(dir,"target.zip");
        try{
            archives(source,target);loopback(source,target);
            System.out.println("PASS mixed PC/Android WebP, PNG round-trip, exact RGBA, SV1, retry, cancellation and receipts");
        }finally{
            Files.deleteIfExists(source.toPath());Files.deleteIfExists(target.toPath());Files.delete(dir.toPath());
        }
    }
}
