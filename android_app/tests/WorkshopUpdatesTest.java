package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static com.atelier.android.WorkshopHttpTest.*;
import static com.atelier.android.WorkshopTransferTest.*;

/** Local-only test. Optionally pass a portable fixture and a disposable loopback service port. */
public final class WorkshopUpdatesTest {
    static final String WORK="11111111111111111111111111111111",ALT="22222222222222222222222222222222";
    static final String OTHER=WorkshopBundleTest.OTHER;
    static final byte[] PNG="\u0089PNG\r\n\u001a\nTEST".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    static JSONArray parts(String... parts){return new JSONArray(Arrays.asList(parts));}
    static JSONObject read(File local)throws Exception{
        try(ZipFile z=new ZipFile(local)){return manifest(z);}
    }
    static JSONObject requestFor(String platform,String region,String target)throws Exception{
        return request(platform,region,target).put("id",WORK).put("modVersion",1)
            .put("revision",2).put("cardIds",parts(ID,OTHER));
    }
    static void unchanged(File source,File local)throws Exception{
        JSONObject q=requestFor("android","global","global");
        Map<String,Long> only=Collections.singletonMap(ID,Long.parseLong(ID));
        for(String part:new String[]{"卡名","战场取景"}){
            q.put("selection",new JSONObject().put(ID,parts(part)));
            WorkshopTransfer.convert(source,local,q,"global",only,id->TARGET);
            JSONObject pack=read(local);
            if(part.equals("卡名")){
                require(WorkshopInstall.matchesMasterOnly(pack,id->"改名"+id,(k,s)->null,null));
                require(!WorkshopInstall.matchesMasterOnly(pack,id->"本地旧名",(k,s)->null,null));
            }else{
                JSONArray values=pack.getJSONObject("artFields").getJSONArray(SOURCE);
                pack.getJSONObject("edits").getJSONObject("fields").put("123",values);
                require(WorkshopInstall.matchesMasterOnly(pack,id->null,(k,s)->new float[]{1,1,0,0},null));
                require(!WorkshopInstall.matchesMasterOnly(pack,id->null,(k,s)->new float[]{1,1,0,s},null));
                denied(()->WorkshopInstall.matchesMasterOnly(pack,id->null,(k,s)->{throw new IOException("missing field");},null));
            }
            pack.getJSONObject("workshopReceipt").getJSONObject("cards").getJSONObject(ID).put("parts",parts("闪卡"));
            require(!WorkshopInstall.matchesMasterOnly(pack,id->"改名"+id,(k,s)->new float[]{1,1,0,0},null));
        }
    }
    static void selections(File root)throws Exception{
        File source=new File(root,"source.zip"),local=new File(root,"local.zip");
        byte[] clip="RIFF0000WAVE".getBytes("US-ASCII");
        Map<String,Long> both=new LinkedHashMap<>();
        for(String id:WorkshopBundleTest.IDS)both.put(id,Long.valueOf(id));
        WorkshopTransfer.Target missing=new WorkshopTransfer.Target(){
            public String variant(int group){throw new AssertionError("Unselected UV read");}
            public String material(String art,String mode){throw new AssertionError("Unselected material read");}
            public Set<String> fieldArts(String art){throw new AssertionError("Unselected linked artwork read");}
        };
        for(String platform:new String[]{"pc","android"})for(String from:new String[]{"cn","global"}){
            WorkshopBundleTest.build(source,platform.equals("pc"),from,PNG,new byte[][]{clip,clip},new JSONArray("[1,1,0,0,1,1,0,0,1,1,0,0]"));
            for(String target:new String[]{"cn","global"}){
                JSONObject q=requestFor(platform,from,target);
                for(Object invalid:new Object[]{new JSONArray(),new JSONObject(),new JSONObject().put("77777777",parts("卡名")),
                    new JSONObject().put(ID,parts()),new JSONObject().put(ID,parts("语音","语音")),new JSONObject().put(ID,parts("错"))})
                    denied(()->WorkshopTransfer.validateRequest(q.put("selection",invalid),target));
                q.put("selection",new JSONObject().put(OTHER,parts("语音")));
                Map<String,Long> one=Collections.singletonMap(OTHER,Long.valueOf(OTHER));
                WorkshopTransfer.convert(source,local,q,target,one,id->missing);
                JSONObject pack=read(local);
                WorkshopPackage.verifyAll(local,pack,target,one.keySet());
                require(pack.getJSONArray("resources").length()==1&&pack.getJSONArray("resources").getJSONObject(0).getString("kind").equals("voice"));
                require(pack.getJSONObject("fieldOwners").length()==0&&pack.getJSONObject("edits").getJSONObject("names").length()==0);
                q.put("selection",new JSONObject().put(OTHER,parts("闪卡")));
                denied(()->WorkshopTransfer.convert(source,local,q,target,one,id->missing));
                q.put("selection",new JSONObject().put(ID,parts("卡面","卡名")).put(OTHER,parts("语音")));
                WorkshopTransfer.convert(source,local,q,target,both,id->missing);
                pack=read(local);
                WorkshopPackage.verifyAll(local,pack,target,both.keySet());
                require(pack.getJSONArray("resources").length()==2&&pack.getJSONObject("edits").getJSONObject("names").length()==1);
                require(pack.getJSONObject("fieldOwners").length()==0);
            }
        }
        JSONObject pack=read(local);
        require(!WorkshopInstall.matchesMasterOnly(pack,id->"改名"+id,(k,s)->new float[]{1,1,0,0},null));
        File repeat=new File(root,"repeat.zip");
        try{unchanged(source,repeat);}finally{Files.deleteIfExists(repeat.toPath());}
        IncomingSelection split=new IncomingSelection(pack,parts("cards-"+ID).toString());
        require(WorkshopInstall.installed(root).getJSONArray("items").length()==0);
        WorkshopInstall.record(root,split.selected);
        JSONObject first=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0);
        require(first.getJSONArray("cardIds").length()==1&&first.getJSONObject("selection").getJSONArray(ID).length()==2);
        try(ZipFile zip=new ZipFile(local)){split.saveRemainder(zip,source);}
        JSONObject rest=read(source);
        WorkshopPackage.verifyAll(source,rest,"global",Collections.singleton(OTHER));
        require(rest.getJSONObject("workshopReceipt").getJSONObject("cards").length()==1);
        WorkshopInstall.record(root,rest);
        require(WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0).getJSONArray("cardIds").length()==2);
        JSONObject material=pcRow("cn","portable-bundle","Card/Materials/102441110_M")
            .put("image","images/0.png").put("art",SOURCE).put("mode","common");
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(source))){
            JSONArray list=new JSONArray().put(material).put(pcRow("cn","portable-bundle","Card/MaterialsLow/102441110_M"));
            member(out,"manifest",list.toString().getBytes("UTF-8"));member(out,"0",new byte[]{1});
            member(out,"1",new byte[]{2});member(out,"images/0.png",PNG);
        }
        for(String part:new String[]{"卡面","闪卡"}){
            JSONObject q=request("pc","cn","global").put("id",WORK).put("modVersion",2)
                .put("selection",new JSONObject().put(ID,parts(part)));
            WorkshopTransfer.convert(source,local,q,"global",Long.parseLong(ID),part.equals("卡面")?missing:TARGET);
            JSONObject chosen=read(local);
            JSONArray rows=chosen.getJSONArray("resources");
            require(rows.length()==1&&rows.getJSONObject(0).getString("kind").equals(part.equals("卡面")?"image":"foil"));
            WorkshopInstall.record(root,chosen);
            WorkshopInstall.checkVersion(root,chosen); // same-version reimport
        }
        denied(()->WorkshopInstall.checkVersion(root,pack));
        denied(()->WorkshopInstall.checkVersion(root,split.selected));
        denied(()->WorkshopInstall.record(root,split.selected));
        WorkshopInstall.checkVersion(root,rest); // an unchecked newer card must not block this one
        JSONObject nameOnly=new JSONObject(split.selected.toString()).put("resources",new JSONArray());
        nameOnly.getJSONObject("workshopReceipt").getJSONObject("cards").getJSONObject(ID).put("parts",parts("卡名"));
        WorkshopInstall.checkVersion(root,nameOnly); // older name and newer illustration can coexist
        JSONObject otherWork=new JSONObject(split.selected.toString());
        otherWork.getJSONObject("workshopReceipt").put("id",ALT);
        WorkshopInstall.checkVersion(root,otherWork);
        JSONObject newer=new JSONObject(split.selected.toString());
        newer.getJSONObject("workshopReceipt").put("modVersion",3);
        WorkshopInstall.checkVersion(root,newer);
        first=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0);
        JSONObject versions=first.getJSONObject("versions").getJSONObject(ID);
        require(first.getInt("modVersion")==1&&versions.getInt("卡名")==1&&versions.getInt("闪卡")==2&&versions.getInt("卡面")==2);
        rest.getJSONObject("workshopReceipt").put("id",ALT).put("modVersion",3);
        WorkshopInstall.record(root,rest);
        require(WorkshopInstall.installed(root).getJSONArray("items").length()==2);
        WorkshopInstall.forget(root,Long.parseLong(ID));
        require(WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0).getString("id").equals(ALT));
        WorkshopInstall.forget(root,0);
        require(WorkshopInstall.installed(root).getJSONArray("items").length()==0);
        System.out.println("PASS Android selective components, optional bundle members, split inbox, PC combined foil, per-part versions and downgrade checks");
    }

    static void moderate(File root,String id,String status)throws Exception{
        File marker=new File(root,"review-"+status+"-"+id);
        require(marker.createNewFile());
        for(int i=0;i<80&&marker.exists();i++)Thread.sleep(100);
        require(!marker.exists());
    }
    static void service(File root,File fixture,int port)throws Exception{
        String url="http://127.0.0.1:"+port;
        WorkshopHttp author=fixture(url,"AUTHOR"),user=fixture(url,"VIEWER");
        File file=File.createTempFile("test-release-",".zip",root);
        file.deleteOnExit();
        WorkshopPackageTest.build(fixture,file,"测试卡牌");
        JSONObject info=new JSONObject().put("cardId",ID).put("cardName","测试卡牌").put("title","版本测试")
            .put("author","测试").put("platform","android").put("server","cn").put("version","1.3.0");
        String id=new JSONObject(author.publish(info,file,new JSONObject())).getJSONObject("item").getString("id");
        JSONObject ids=new JSONObject().put("ids",parts(id));
        require(user.updates(ids).getJSONArray("items").length()==0);
        moderate(root,id,"approved");
        JSONObject visible=user.updates(ids).getJSONArray("items").getJSONObject(0);
        require(visible.getInt("modVersion")==1);
        user.heart(new JSONObject().put("id",id).put("hearted",true));
        require(user.list("","","",1,false,null,"","published","desc","",true,null).contains(id));
        require(user.list("","","",1,false,new String[]{ID},"","published","desc","",true,parts(id)).contains(id));
        require(!user.list("","","",1,false,null,"","published","desc","",false,parts(ALT)).contains(id));
        WorkshopPackageTest.build(fixture,file,"测试卡牌新版");
        JSONObject update=new JSONObject().put("updateId",id).put("revision",visible.getInt("revision"));
        denied(()->author.publish(new JSONObject(info.toString()),file,update));
        update.put("changeLog","第一次更新");
        denied(()->user.publish(new JSONObject(info.toString()),file,update));
        JSONObject draft=new JSONObject(author.publish(new JSONObject(info.toString()),file,update)).getJSONObject("item");
        require(!id.equals(draft.getString("id"))&&draft.getString("status").equals("pending"));
        require(user.updates(ids).getJSONArray("items").getJSONObject(0).getInt("modVersion")==1);
        moderate(root,draft.getString("id"),"rejected");
        JSONObject returned=new JSONObject(author.list("","","",1,true,null,"queue")).getJSONArray("items").getJSONObject(0);
        JSONObject again=new JSONObject().put("id",returned.getString("id")).put("revision",returned.getInt("revision"))
            .put("author","测试").put("title","版本测试").put("description","").put("changeLog","重投更新");
        author.resubmit(again);
        moderate(root,draft.getString("id"),"approved");
        JSONObject updated=user.updates(ids).getJSONArray("items").getJSONObject(0);
        require(updated.getString("id").equals(id)&&updated.getInt("modVersion")==2&&updated.getString("changeLog").equals("重投更新"));
        require(user.list("","","",1,false,null,"","published","desc","",true,null).contains(id));
        JSONObject report=new JSONObject().put("id",id).put("revision",updated.getInt("revision")).put("category","其他");
        denied(()->user.report(report));
        report.put("detail","测试举报");
        denied(()->author.report(report));
        require(user.report(report).getBoolean("ok"));
        denied(()->user.report(report));
        System.out.println("PASS Android service update, review rejection and retry, favorites, filtered query, report");
    }
    public static void main(String[] args)throws Exception{
        File root=new File(args[0]);
        Path dir=Files.createTempDirectory(root.toPath(),"test-select-");
        try{selections(dir.toFile());}
        finally{
            for(String file:new String[]{"source.zip","local.zip","workshop-installed.json"})
                Files.deleteIfExists(dir.resolve(file));
            Files.delete(dir);
        }
        if(args.length==3)service(root,new File(args[1]),Integer.parseInt(args[2]));
    }
}
