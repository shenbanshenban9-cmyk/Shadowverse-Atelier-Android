package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static com.atelier.android.WorkshopHttpTest.*;
import static com.atelier.android.WorkshopTransferTest.*;

/** Run only against the local disposable service, using the same image and WEM as the single-card fixture. */
final class WorkshopBundleTest {
    static final String OTHER="10524120";
    static final List<String> IDS=Arrays.asList(ID,OTHER);
    static final String MASTER="Master/mastermemory.bytes";

    static String cover(int color)throws Exception{
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        java.awt.image.BufferedImage img=new java.awt.image.BufferedImage(640,360,java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D pen=img.createGraphics();
        try{pen.setColor(new java.awt.Color(color));pen.fillRect(0,0,640,360);}finally{pen.dispose();}
        javax.imageio.ImageIO.write(img,"jpg",buffer);
        return "data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(buffer.toByteArray());
    }
    static JSONObject card(String id)throws Exception{
        return new JSONObject().put("cardId",id).put("key",id);
    }
    static JSONObject metadata()throws Exception{
        JSONObject p=card(ID).put("cards",new JSONArray().put(card(ID)).put(card(OTHER))).put("title","安卓整合包")
            .put("author","测试作者").put("description","卡面与语音");
        List<String> ids=WorkshopPackage.ids(p,true);
        require(ids.equals(IDS));
        JSONArray rows=new JSONArray();
        for(String key:new String[]{OTHER,ID})rows.put(card(key).put("group","cards").put("name","作品"+key)
            .put("tags",new JSONArray().put("卡面").put("语音")).put("ignore","not for the server"));
        denied(()->WorkshopPackage.metadata(new JSONObject(),p,ids,rows));
        p.put("preview",cover(0x224488));
        JSONObject info=WorkshopPackage.metadata(new JSONObject().put("server","cn").put("platform","android").put("version","1.3.0"),p,ids,rows);
        require(!info.toString().contains("ignore"));
        require(info.getJSONArray("cards").getJSONObject(0).getString("cardId").equals(ID));
        require(info.getJSONArray("cards").getJSONObject(1).getString("cardId").equals(OTHER));
        rows.getJSONObject(0).put("enabled",false);
        denied(()->WorkshopPackage.metadata(new JSONObject(),p,ids,rows));
        denied(()->WorkshopPackage.ids(p.put("cards",new JSONArray().put(card(ID)).put(card(ID))),true));
        denied(()->WorkshopPackage.ids(p.put("cards",new JSONArray().put(card(OTHER)).put(card(ID))),true));
        denied(()->WorkshopPackage.ids(p.put("cards",new JSONArray().put(card(ID)).put(card(OTHER).put("key",ID))),true));
        JSONArray many=new JSONArray();
        for(int i=0;i<100;i++)many.put(card(Long.toString(10244110L+i)));
        require(WorkshopPackage.ids(p.put("cards",many),true).size()==100);
        many.put(card(OTHER));denied(()->WorkshopPackage.ids(p,true));
        return info;
    }
    static void build(File file,boolean pc,String server,byte[] image,byte[][] clips,JSONArray uv)throws Exception{
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file))){
            JSONArray edits=new JSONArray(),manifest=new JSONArray();
            WorkshopPackage writer=new WorkshopPackage(out,Arrays.asList(Long.valueOf(ID),Long.valueOf(OTHER)),server);
            for(int i=1;i>=0;i--){
                String id=IDS.get(i),art=id+"0",bank="sound/"+(pc?"Windows":"Android")+"/d/Japanese(JP)/dx_"+id+".pck";
                String title="改名"+id;
                byte[] clip=clips[i];
                if(pc){
                    member(out,""+manifest.length(),JSONObject.quote(title).getBytes("UTF-8"));
                    manifest.put(pcRow(server,"card-name",MASTER).put("owner",id));
                    member(out,""+manifest.length(),uv.toString().getBytes("UTF-8"));
                    manifest.put(pcRow(server,"field",MASTER).put("group",0).put("owner",id));
                    String path="images/"+manifest.length()+".png";
                    member(out,""+manifest.length(),new byte[]{2});member(out,path,image);
                    manifest.put(pcRow(server,"resource",FACE+art).put("owner",id).put("image",path));
                    member(out,""+manifest.length(),clip);
                    manifest.put(pcRow(server,"voice",bank).put("owner",id).put("media",new JSONArray().put(33).put(100+i)));
                }else{
                    edits.put(new JSONObject().put("kind","name").put("title",title).put("id",id));
                    edits.put(new JSONObject().put("kind","field").put("art",art).put("values",uv).put("id",id));
                    writer.resource(id,new JSONObject().put("kind","image").put("name",FACE+art),s->s.write(image));
                    writer.resource(id,new JSONObject().put("kind","voice").put("name",bank).put("media",100+i),s->s.write(clip));
                }
            }
            if(pc)member(out,"manifest",manifest.toString().getBytes("UTF-8"));else writer.finish(edits);
        }
    }
    static void conversions(File zip,File local,String platform,String from,String to)throws Exception{
        JSONObject request=request(platform,from,to).put("cardIds",new JSONArray(IDS));
        Map<String,Long> cards=new LinkedHashMap<>();
        for(String id:IDS)cards.put(id,Long.parseLong(id));
        WorkshopTransfer.convert(zip,local,request,to,cards,id->new WorkshopTransfer.Target(){
            public String variant(int group){return id+"0";}
            public String material(String art,String mode){throw new AssertionError();}
        });
        File rest=File.createTempFile("remaining-",".zip",local.getParentFile());
        try(ZipFile z=new ZipFile(local)){
            JSONObject data=manifest(z);
            require(WorkshopPackage.verifyAll(local,data,to,IDS).size()==2);
            require(data.getJSONArray("resources").length()==4&&data.getInt("count")==2);
            for(String id:IDS){
                require(data.getJSONObject("fieldOwners").getString(id+"0").equals(id));
                require(data.getJSONObject("edits").getJSONObject("names").getString(id).equals("改名"+id));
            }
            IncomingSelection pick=new IncomingSelection(data,new JSONArray().put("cards-"+OTHER).toString());
            require(pick.selected.getInt("count")==1&&pick.selected.getJSONArray("resources").length()==2);
            pick.saveRemainder(z,rest);
            try(ZipFile remaining=new ZipFile(rest)){
                require(WorkshopPackage.verify(rest,manifest(remaining),to,ID)==10244110L);
            }
            denied(()->WorkshopPackage.verifyAll(local,data,to,Arrays.asList(ID,"10524121")));
        }finally{Files.deleteIfExists(rest.toPath());}
        request.remove("cardIds");
        denied(()->WorkshopTransfer.convert(zip,local,request,to,10244110L,TARGET));
        request.put("cardIds",new JSONArray(IDS));
        cards.put(OTHER,10244110L);
        denied(()->WorkshopTransfer.convert(zip,local,request,to,cards,id->TARGET));
    }
    static void service(File dir,File zip,File local,byte[][] clips)throws Exception{
        String url="http://127.0.0.1:18794";
        WorkshopHttp author=fixture(url,"AUTHOR"),viewer=fixture(url,"VIEWER");
        JSONObject info=metadata();
        JSONObject row=new JSONObject(author.publish(info,zip,new JSONObject())).getJSONObject("item");
        String id=row.getString("id");
        try{
            require(row.getJSONArray("cards").length()==2);
            String cover=author.preview(id,"thumb");
            require(!cover.equals(author.preview(id,"thumb",0)));
            for(int i=0;i<2;i++){
                require(row.getJSONArray("cards").getJSONObject(i).getString("cardId").equals(IDS.get(i)));
                require(author.preview(id,"before",i).length()>100);
                require(Arrays.equals(clips[i],author.voice(id,0,i)));
            }
            denied(()->author.voice(id,0,2));
            denied(()->viewer.voice(id,0,1));
            denied(()->viewer.preview(id,"before",1));
            JSONObject rejected=review(author,dir,id,"rejected");
            JSONObject edit=new JSONObject().put("id",id).put("revision",rejected.getInt("revision"))
                .put("title","新名称").put("author","测试").put("description","重投").put("preview",cover(0x884422));
            author.resubmit(edit);
            String updated=author.preview(id,"thumb");require(!cover.equals(updated));
            rejected=review(author,dir,id,"rejected");
            info.remove("preview");
            author.publish(info,zip,new JSONObject().put("resubmitId",id).put("revision",rejected.getInt("revision")));
            require(updated.equals(author.preview(id,"thumb")));
            JSONObject accepted=review(author,dir,id,"approved");
            require(Arrays.equals(clips[1],viewer.voice(id,0,1)));
            require(viewer.list("","","",1,false,new String[]{OTHER}).contains(id));
            viewer.download("approved",id,zip.length(),accepted.getString("sha256"),local);
            require(Files.mismatch(local.toPath(),zip.toPath())==-1);
        }finally{author.remove(id);}
    }
    static void check(File real,File dir)throws Exception{
        byte[][] clips=new byte[2][];byte[] image=null;
        JSONArray uv;
        try(ZipFile z=new ZipFile(real)){
            JSONObject pack=manifest(z);uv=pack.getJSONObject("artFields").getJSONArray(SOURCE);
            JSONArray rows=pack.getJSONArray("resources");
            for(int i=0;i<rows.length();i++){
                JSONObject r=rows.getJSONObject(i);
                try(InputStream s=z.getInputStream(z.getEntry(r.getString("file")))){
                    if(r.getString("name").equals(FACE+SOURCE))image=s.readAllBytes();
                    if("voice".equals(r.getString("kind"))){
                        if(clips[0]==null)clips[0]=s.readAllBytes();
                        else if(clips[1]==null&&r.getLong("media")!=137526076L)clips[1]=s.readAllBytes();
                    }
                }
            }
        }
        require(image!=null&&clips[1]!=null&&!Arrays.equals(clips[0],clips[1]));
        File zip=File.createTempFile("bundle-",".zip",dir),local=File.createTempFile("converted-",".zip",dir);
        try{
            for(String platform:new String[]{"pc","android"})for(String from:new String[]{"global","cn"}){
                build(zip,platform.equals("pc"),from,image,clips,uv);
                for(String to:new String[]{"global","cn"})conversions(zip,local,platform,from,to);
            }
            System.out.println("PASS multi-card, eight routes, owner mapping, individual import and remainder");
            service(dir,zip,local,clips);
            System.out.println("PASS bundle capability, member image and voice, cover replace/preserve, permissions and download");
        }finally{Files.deleteIfExists(zip.toPath());Files.deleteIfExists(local.toPath());}
    }
}
