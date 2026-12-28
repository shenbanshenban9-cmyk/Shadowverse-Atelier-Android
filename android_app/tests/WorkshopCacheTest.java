package com.atelier.android;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.*;

/** JDK 17, android-json.jar. Only ephemeral files and an isolated loopback HTTP fixture. */
public final class WorkshopCacheTest {
    static void check(boolean valid,String label){if(!valid)throw new AssertionError(label);}
    static byte[] image(int size,int seed){
        byte[] bytes=Arrays.copyOf("RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII),size);
        bytes[12]=(byte)seed;bytes[13]=(byte)(seed>>8);
        return bytes;
    }
    static String hash(byte[] data)throws Exception{
        return WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    static String url(byte[] data){return "data:image/webp;base64,"+Base64.getEncoder().encodeToString(data);}
    static JSONObject item(String status,String key)throws Exception{
        return new JSONObject().put("status",status).put("thumbHash",key);
    }
    static JSONObject page(JSONObject... rows)throws Exception{
        return new JSONObject().put("items",new JSONArray(Arrays.asList(rows)));
    }
    static JSONObject list(WorkshopHttp service,String hints,boolean filtered)throws Exception{
        String[] cards=filtered?new String[]{"11000001"}:null;
        return new JSONObject(service.list("","cn","",1,false,cards,"","published","desc","",false,null,"",hints));
    }
    static void protocol(File dir)throws Exception{
        WorkshopCache cache=new WorkshopCache(dir);
        byte[] data=image(48,1);
        String key=hash(data),id=WorkshopHttp.createToken().substring(0,32);
        String session="ws1_"+WorkshopHttp.createToken();
        WorkshopSession login=new WorkshopSession();login.save(session);
        List<String> requests=new CopyOnWriteArrayList<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        byte[] first=page(item("approved",key).put("thumbUrl",url(data))).toString().getBytes("UTF-8");
        byte[] next=page(item("approved",key),item("pending",key),item("rejected",key),item("approved",hash(image(48,2)))).toString().getBytes("UTF-8");
        server.createContext("/v1/mods",e->{
            if(!("Bearer "+session).equals(e.getRequestHeaders().getFirst("Authorization"))){
                e.sendResponseHeaders(403,-1);e.close();return;
            }
            e.getRequestBody().readAllBytes();
            requests.add(e.getRequestMethod()+" "+e.getRequestURI());
            byte[] body=e.getRequestURI().getPath().endsWith("/preview")?data:requests.size()==1?first:next;
            e.sendResponseHeaders(200,body.length);
            try(OutputStream out=e.getResponseBody()){out.write(body);}
        });
        server.start();
        try{
            WorkshopHttp service=new WorkshopHttp("http://127.0.0.1:"+server.getAddress().getPort(),WorkshopHttp.createToken(),"","",login);
            cache.attach(list(service,cache.hints(),false));
            check(requests.get(0).endsWith("&tiles=1"),"first request");
            WorkshopCache reopened=new WorkshopCache(dir);
            JSONArray rows=reopened.attach(list(service,reopened.hints(),true)).getJSONArray("items");
            check(requests.get(1).startsWith("POST /v1/mods/query?")&&requests.get(1).endsWith("&tiles=1."+key),"filtered list hints");
            check(url(data).equals(rows.getJSONObject(0).optString("thumbUrl")),"approved hit");
            for(int i=1;i<rows.length();i++)check(!rows.getJSONObject(i).has("thumbUrl"),"private or different hash");
            Path tile=dir.toPath().resolve("workshop-thumbs-v1/"+key+".webp");
            Files.write(tile,image(48,99));
            JSONObject damaged=reopened.attach(list(service,reopened.hints(),false)).getJSONArray("items").getJSONObject(0);
            check(!damaged.has("thumbUrl")&&!Files.exists(tile),"corrupt cache falls back");
            reopened.remember(key,service.preview(id,"thumb"));
            check(Arrays.equals(data,Files.readAllBytes(tile))&&requests.size()==4,"authorized preview repaired tile");
            for(String invalid:new String[]{"1&mine=1","1.abc","1"+("."+key).repeat(25)}){
                try{list(service,invalid,false);throw new AssertionError("bad hints");}catch(IOException expected){}
            }
            check(requests.size()==4,"blocked invalid requests");
        }finally{server.stop(0);}
    }
    static void limits(File dir)throws Exception{
        WorkshopCache cache=new WorkshopCache(dir);
        byte[] large=image(72*1024,1),oversize=image(72*1024+1,3),wrong=image(56,45);
        cache.attach(page(item("pending",hash(large)).put("thumbUrl",url(large))));
        cache.remember(hash(wrong),url(large));cache.remember(hash(oversize),url(oversize));
        wrong[0]=0;cache.remember(hash(wrong),url(wrong));cache.remember(hash(large),"data:image/webp;base64,%%%");
        check(cache.hints().equals("1"),"ignore private, malformed, mismatched and oversized thumbnails");
        JSONObject[] rows=new JSONObject[8];
        for(int i=0;i<rows.length;i++){
            byte[] data=image(large.length,i);
            cache.remember(hash(data),url(data));
            rows[i]=item("approved",hash(data));
        }
        cache.attach(page(rows));
        for(int i=0;i<rows.length;i++)check(rows[i].has("thumbUrl")==(i<6),"page budget");
        for(int i=0;i<385;i++){
            byte[] data=image(24,i);
            cache.remember(hash(data),url(data));
        }
        check(cache.hints().split("[.]").length==25,"at most 24 hints");
        try(var stream=Files.list(dir.toPath().resolve("workshop-thumbs-v1"))){
            check(stream.count()==384,"bounded image cache");
        }
    }
    static Path file(Path dir,String name,boolean old)throws IOException{
        Path p=Files.write(dir.resolve(name),new byte[]{7});
        if(old)Files.setLastModifiedTime(p,FileTime.fromMillis(System.currentTimeMillis()-2L*86400000));
        return p;
    }
    static void cleanup(Path dir)throws Exception{
        WorkshopCache cache=new WorkshopCache(dir.toFile());
        Path oldDownload=file(dir,"workshop-download-123.tmp",true),temp=file(dir,"preview-456.tmp",true);
        Path oldUpload=file(dir,"workshop-upload-123.tmp",true);
        Path png=file(dir,"web-thumb-cn-AABB-0.png",false);
        Path ongoing=file(dir,"workshop-download-456.tmp",false),voice=file(dir,"workshop-voice-456.ogg",false);
        List<Path> protectedFiles=new ArrayList<>(Arrays.asList(ongoing,voice));
        protectedFiles.add(file(dir,"workshop-upload-456.tmp",false));
        for(String n:new String[]{"draft.png","editing.tmp","backup.zip","workshop-import-123.tmp","workshop-download-draft.tmp","session-1.tmp"})
            protectedFiles.add(file(dir,n,true));
        byte[] data=image(24,98);cache.remember(hash(data),url(data));
        Path tiles=dir.resolve("workshop-thumbs-v1");
        protectedFiles.add(file(tiles,"tile-987.tmp",true));
        protectedFiles.add(file(tiles,"draft.webp",true));
        check(Arrays.equals(cache.manage(-1),new long[]{25,2,1,0}),"classification");
        check(Arrays.equals(cache.manage(1),new long[]{25,0,1,2})&&!Files.exists(oldDownload)&&!Files.exists(oldUpload),"stale transfers only");
        check(Arrays.equals(cache.manage(2),new long[]{25,0,0,1})&&!Files.exists(temp),"stale preview only");
        check(Arrays.equals(cache.manage(0),new long[]{0,0,0,25})&&!Files.exists(png),"thumbnails only");
        for(Path p:protectedFiles)check(Arrays.equals(Files.readAllBytes(p),new byte[]{7}),"protected "+p.getFileName());
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("atelier-cache-test-");
        try{
            protocol(Files.createDirectory(root.resolve("protocol")).toFile());
            limits(Files.createDirectory(root.resolve("limits")).toFile());
            cleanup(Files.createDirectory(root.resolve("clear")));
            System.out.println("PASS WorkshopCache and WorkshopHttp (loopback, cache integrity, bounds, cleanup)");
        }finally{
            try(var files=Files.walk(root)){
                for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.delete(p);
            }
        }
    }
}
