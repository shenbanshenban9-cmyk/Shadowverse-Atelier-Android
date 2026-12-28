package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import org.json.JSONObject;

/** Run against a disposable, isolated instance on loopback, never the configured server. */
public final class WorkshopHttpTest {
    interface Probe {void run()throws Exception;}
    static void denied(Probe test)throws Exception{
        try{test.run();}catch(IOException ok){return;}
        throw new AssertionError("should have rejected operation");
    }
    static void require(boolean condition){if(!condition)throw new AssertionError("Unexpected workshop response");}
    // The disposable Python fixture seeds two accounts and passes short-lived sessions.
    static WorkshopHttp fixture(String url,String actor)throws Exception{
        require(url.matches("http://127[.]0[.]0[.]1:[0-9]+"));
        String session=System.getenv("ATELIER_FIXTURE_"+actor);
        if(session==null)throw new AssertionError("Missing local fixture session for "+actor);
        WorkshopSession local=new WorkshopSession();
        local.save(session);
        return new WorkshopHttp(url,WorkshopHttp.createToken(),"","",local);
    }
    static void checkLegacy(File archive)throws Exception{
        com.sun.net.httpserver.HttpServer old=com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress("127.0.0.1",0),0);
        java.util.List<String> calls=new java.util.concurrent.CopyOnWriteArrayList<>();
        old.createContext("/v1/mods",exchange->{
            calls.add(exchange.getRequestMethod()+" "+exchange.getRequestURI());
            byte[] reply=(calls.size()==1?"{\"items\":[],\"total\":0}":"{\"moderation\":1}").getBytes("UTF-8");
            if(exchange.getRequestURI().getPath().endsWith("/preview"))reply="RIFF0000WEBP".getBytes("US-ASCII");
            exchange.sendResponseHeaders(200,reply.length);
            try(OutputStream out=exchange.getResponseBody()){out.write(reply);}
        });
        old.start();
        try{
            WorkshopSession session=new WorkshopSession();session.save("ws1_"+WorkshopHttp.createToken());
            WorkshopHttp legacy=new WorkshopHttp("http://127.0.0.1:"+old.getAddress().getPort(),WorkshopHttp.createToken(),"","",session);
            denied(()->legacy.publish(new JSONObject(),archive,new JSONObject()));
            String id="0123456789abcdef0123456789abcdef";
            JSONObject revision=new JSONObject().put("revision",1).put("id",id).put("resubmitId",id)
                .put("title","作品").put("author","作者").put("description","");
            denied(()->legacy.publish(new JSONObject(),archive,revision));
            denied(()->legacy.resubmit(revision));
            require(calls.equals(java.util.Collections.nCopies(3,"GET /v1/mods?page=9999999")));
            for(String kind:new String[]{"before","after","header","headerAfter","emblem","faith"}){
                for(String n:new String[]{"","2","3","4"}){
                    require(legacy.preview(id,kind+n).startsWith("data:image/webp;base64,"));
                    require(calls.get(calls.size()-1).equals("GET /v1/mods/"+id+"/preview?variant="+kind+n));
                }
            }
            for(String invalid:new String[]{"headerAfter5","faith1","before1","after5","emblem+","faith&x=1"})
                denied(()->legacy.preview(id,invalid));
            require(calls.size()==27);
            denied(()->legacy.publish(new JSONObject().put("cards",new org.json.JSONArray()),archive,new JSONObject()));
            require(calls.get(27).equals("GET /v1/mods?page=9999999"));
            denied(()->legacy.preview(id,"thumb",-1));
            denied(()->legacy.voice(id,0,100));
            denied(()->WorkshopHttp.member(new JSONObject().put("member","1")));
            denied(()->WorkshopHttp.requireModeration("{\"moderation\":1,\"bundles\":true}",false,true));
            legacy.preview(id,"",0);legacy.preview(id,"thumb",99);
            require(calls.size()==30&&calls.get(28).endsWith("/preview?member=0")&&calls.get(29).endsWith("/preview?variant=thumb&member=99"));
        }finally{old.stop(0);}
        System.out.println("PASS Legacy backend received preflight only, no upload");
    }
    // The disposable Python fixture performs reviews outside the Android client.
    static JSONObject review(WorkshopHttp author,File dir,String id,String status)throws Exception{
        require(new File(dir,"review-"+status+"-"+id).createNewFile());
        for(int i=0;i<60;i++){
            JSONObject item=new JSONObject(author.list("","","",1,true)).getJSONArray("items").getJSONObject(0);
            require(item.getString("id").equals(id));
            if(item.getString("status").equals(status))return item;
            Thread.sleep(100);
        }
        throw new AssertionError("Fixture did not review "+status);
    }
    public static void main(String[] args)throws Exception{
        File archive=new File(args[0]);
        File temp=File.createTempFile("workshop-",".tmp",new File(args[1]));
        String key=WorkshopHttp.createToken(),url="http://127.0.0.1:18794";
        WorkshopHttp a=fixture(url,"AUTHOR"),b=fixture(url,"VIEWER");
        denied(()->new WorkshopHttp("http://example.org/",key));
        denied(()->new WorkshopHttp("https://x@example.org",key));
        denied(()->a.preview("../test","thumb"));
        denied(()->a.publish(new JSONObject().put("preview","x".repeat(1048577)),archive,new JSONObject()));
        denied(()->a.list("","","",1,false,null,"queue"));
        denied(()->a.list("","","",1,true,null,"queue&mine=0"));
        denied(()->a.publish(new JSONObject(),archive,new JSONObject().put("revision",1)));
        denied(()->a.resubmit(new JSONObject().put("id","../wrong")));
        for(String old:new String[]{"{}","{\"moderation\":true}","{\"moderation\":\"1\"}","{\"moderation\":0}","{\"items\":[{\"moderation\":1}]}","not json"})
            denied(()->WorkshopHttp.requireModeration(old));
        WorkshopHttp.requireModeration("{\"moderation\":1}");
        WorkshopHttp.requireModeration("{\"moderation\":1,\"operations\":{\"submissionsOpen\":true}}");
        String paused="{\"moderation\":1,\"bundles\":1,\"resubmission\":1,\"operations\":{\"submissionsOpen\":false,\"reason\":\"维护中\"}}";
        denied(()->WorkshopHttp.requireModeration(paused));
        denied(()->WorkshopHttp.requireModeration(paused,true,true));
        for(String flags:new String[]{"{\"moderation\":1,\"resubmission\":\"1\"}","{\"resubmission\":1}","{\"moderation\":1,\"resubmission\":true}"})
            denied(()->WorkshopHttp.requireModeration(flags,true));
        checkLegacy(archive);
        String metadata="{\"cardId\":\"10244110\",\"cardName\":\"测试卡牌\",\"title\":\"安卓传输测试\",\"author\":\"测试\",\"platform\":\"android\",\"server\":\"cn\",\"version\":\"1.3.0\"}";
        String result=a.publish(new JSONObject(metadata),archive,new JSONObject());
        JSONObject item=new JSONObject(result).getJSONObject("item");
        String id=item.getString("id");
        try{
            String sha=WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive.toPath())));
            require(result.contains(sha));
            require(item.getString("status").equals("pending"));
            JSONObject fieldView=item.getJSONArray("fieldViews").getJSONObject(0);
            require("102441100".equals(fieldView.getString("art"))&&fieldView.getJSONArray("values").length()==12);
            require(item.getJSONArray("voices").length()==8);
            try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(archive)){
                org.json.JSONArray resources=WorkshopPackageTest.manifest(zip).getJSONArray("resources");
                java.util.Set<String> seen=new java.util.HashSet<>();
                for(int n=0;n<8;n++){
                    JSONObject track=item.getJSONArray("voices").getJSONObject(n);
                    String media=track.getString("media");
                    require(seen.add(media)&&track.getInt("index")==n);
                    boolean found=false;
                    for(int j=0;j<resources.length();j++){
                        JSONObject row=resources.getJSONObject(j);
                        if(!media.equals(row.optString("media")))continue;
                        try(InputStream stream=zip.getInputStream(zip.getEntry(row.getString("file")))){
                            require(java.util.Arrays.equals(a.voice(id,n),stream.readAllBytes()));
                            found=true;
                        }
                    }
                    require(found);
                }
            }
            denied(()->b.voice(id,0));
            denied(()->a.voice(id,-1));
            denied(()->a.voice(id,8));
            JSONObject art=item.getJSONObject("variantArt");
            require(art.getString("before").equals("102441100")&&art.getString("header").equals("102441100"));
            require(art.getString("after").equals("102441101")&&art.getString("headerAfter").equals("102441101"));
            require(a.preview(id,"header").length()>100&&a.preview(id,"headerAfter").length()>100);
            String[] cards={"10244110","10244111"};
            String authorId=item.getString("authorId");
            require(authorId.matches("[0-9a-f]{32}"));
            require(!b.list("","","",1,false,null,"","","","",false,null,authorId).contains(id));
            JSONObject queue=new JSONObject(a.list("","","",1,true,null,"queue"));
            require(queue.getInt("moderation")==1&&queue.getInt("resubmission")==1);
            require(queue.getJSONArray("items").getJSONObject(0).getString("id").equals(id));
            require(a.list("android","cn","安卓传输",1,true,cards,"queue").contains(id));
            require(!a.list("","","",1,true,cards,"published").contains(id));
            require(!b.list("","","",1,true,null,"queue").contains(id));
            require(!a.list("","","",1,false).contains(id));
            require(!b.list("","","",1,false).contains(id));
            require(a.preview(id,"thumb").length()>100);
            denied(()->b.preview(id,"thumb"));
            denied(()->a.download("pending",id,archive.length(),sha,temp));
            denied(()->a.download("approved",id,archive.length(),sha,temp));
            JSONObject rejected=review(a,temp.getParentFile(),id,"rejected");
            require(rejected.getString("reason").equals("测试拒绝原因"));
            require(a.list("","","",1,true,null,"queue").contains(id));
            require(!b.list("","","",1,false).contains(id));
            require(a.preview(id,"thumb").length()>100);
            denied(()->b.preview(id,"thumb"));
            denied(()->a.download("approved",id,archive.length(),sha,temp));
            JSONObject edit=new JSONObject().put("id",id).put("revision",rejected.getInt("revision"))
                .put("title","安卓传输资料重投").put("author","新作者").put("description","调整说明")
                .put("server","global").put("platform","pc");
            denied(()->b.resubmit(edit));
            for(Object wrong:new Object[]{-1,"1",1.5,true})
                denied(()->a.resubmit(new JSONObject(edit.toString()).put("revision",wrong)));
            JSONObject edited=new JSONObject(a.resubmit(edit)).getJSONObject("item");
            require(edited.getString("id").equals(id)&&edited.getString("status").equals("pending"));
            require(edited.getString("server").equals("cn")&&edited.getString("platform").equals("android"));
            require(edited.getString("sha256").equals(sha)&&edited.optString("reason").isEmpty());
            for(String field:new String[]{"title","description"})require(edited.getString(field).equals(edit.getString(field)));
            require(edited.getString("author").equals(item.getString("author"))&&edited.getString("authorId").equals(authorId));
            require(edited.getInt("revision")==rejected.getInt("revision")+1);
            require(!b.list("","","",1,false).contains(id));
            denied(()->a.resubmit(edit));
            JSONObject returned=review(a,temp.getParentFile(),id,"rejected");
            denied(()->a.resubmit(edit));
            JSONObject replacement=new JSONObject().put("resubmitId",id).put("revision",returned.getInt("revision"));
            File changed=new File(args[2]);
            String newSha=WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(changed.toPath())));
            require(!sha.equals(newSha));
            denied(()->a.publish(new JSONObject(metadata),changed,new JSONObject().put("resubmitId",id)));
            denied(()->b.publish(new JSONObject(metadata),changed,replacement));
            denied(()->a.publish(new JSONObject(metadata).put("server","global"),changed,replacement));
            JSONObject uploaded=new JSONObject(a.publish(new JSONObject(metadata),changed,replacement)).getJSONObject("item");
            require(uploaded.getString("id").equals(id)&&uploaded.getString("status").equals("pending"));
            require(uploaded.getString("sha256").equals(newSha)&&uploaded.optString("reason").isEmpty());
            require(uploaded.getInt("revision")==returned.getInt("revision")+1);
            require(new JSONObject(a.list("","","",1,true,null,"queue")).getInt("total")==1);
            denied(()->a.publish(new JSONObject(metadata),changed,replacement));
            require(!b.list("","","",1,false).contains(id));
            System.out.println("PASS scoped queues, metadata-only and archive resubmission, ownership, stale revisions");
            JSONObject accepted=review(a,temp.getParentFile(),id,"approved");
            require(accepted.optString("reason").isEmpty());
            require(b.list("","","",1,false,null,"","","","",false,null,authorId).contains(id));
            require(b.list("","","",1,false,cards,"","","","",false,null,authorId).contains(id));
            require(java.util.Arrays.equals(a.voice(id,0),b.voice(id,0)));
            require(!a.list("","","",1,true,null,"queue").contains(id));
            require(a.list("","","",1,true,cards,"published").contains(id));
            require(!b.list("","","",1,true,cards,"published").contains(id));
            require(a.list("android","cn","安卓传输",1,true).contains(id));
            require(!a.list("android","global","",1,false).contains(id));
            require(!b.list("android","cn","",1,true).contains(id));
            require(b.list("","","",1,false).contains(id));
            require(a.list("android","cn","安卓传输",1,true,cards).contains(id));
            require(!a.list("android","cn","",1,false,new String[0]).contains(id));
            require(!a.list("android","cn","",1,false,new String[]{"10244111"}).contains(id));
            require(!a.list("android","global","",1,false,cards).contains(id));
            require(!a.list("android","cn","",2,false,cards).contains(id));
            require(!b.list("android","cn","",1,true,cards).contains(id));
            String[] full=new String[WorkshopHttp.MAX_CARD_IDS];
            for(int i=0;i<full.length;i++)full[i]=Integer.toString(10000000+i);
            full[full.length-1]="10244110";
            require(a.list("android","cn","",1,true,full).contains(id));
            denied(()->a.list("","","",1,false,new String[]{"1","10244110"}));
            denied(()->a.list("","","",1,false,new String[10001]));
            String preview=a.preview(id,"thumb");
            require(preview.startsWith("data:image/webp;base64,")&&preview.length()>100);
            require(a.preview(id,"before").length()>preview.length());
            require(b.preview(id,"headerAfter").length()>100);
            denied(()->b.remove(id));
            for(String status:new String[]{null,"","pending","rejected","APPROVED","unknown"})
                denied(()->b.download(status,id,changed.length(),newSha,temp));
            denied(()->b.download("approved",id,changed.length()+1,newSha,temp));
            denied(()->b.download("approved",id,changed.length(),sha,temp));
            b.download("approved",id,changed.length(),newSha,temp);
            require(Files.mismatch(changed.toPath(),temp.toPath())==-1);
        }finally{
            Files.deleteIfExists(temp.toPath());a.remove(id);
        }
        require(!a.list("","","",1,true).contains(id));
        System.out.println("PASS Android moderated upload, owner preview, rejection and approval, filters, permissions, download integrity, removal");
    }
}
