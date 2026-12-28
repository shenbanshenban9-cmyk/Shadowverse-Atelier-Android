package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static com.atelier.android.WorkshopHttpTest.*;

final class WorkshopTransferTest {
    static final String ID="10244110",SOURCE="102441100",FACE="Assets/_Wizard2Resources/Card/Textures/";
    static final WorkshopTransfer.Target TARGET=new WorkshopTransfer.Target(){
        public String variant(int group)throws Exception{
            if(group!=0)throw new IOException("Unknown group");
            return SOURCE;
        }
        public String material(String art,String mode){return "Card/Materials/"+(Long.parseLong(art)+10)+"_M";}
    };
    static JSONObject request(String platform,String from,String to)throws Exception{
        return new JSONObject().put("platform",platform).put("server",from).put("cardId",ID)
            .put("targetPlatform","android").put("targetServer",to);
    }
    static void member(ZipOutputStream out,String name,byte[] data)throws Exception{
        out.putNextEntry(new ZipEntry(name));out.write(data);out.closeEntry();
    }
    static JSONObject manifest(ZipFile source)throws Exception{
        try(InputStream in=source.getInputStream(source.getEntry("atelier-android.json"))){
            return new JSONObject(new String(in.readAllBytes(),"UTF-8"));
        }
    }
    static Map<String,String> inventory(JSONObject data)throws Exception{
        Map<String,String> result=new TreeMap<>();
        JSONArray rows=data.getJSONArray("resources");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            String key=String.join("|",row.getString("kind"),row.getString("name"),row.optString("media"),row.optString("art"),row.optString("mode"));
            require(result.put(key,row.getString("sha256"))==null);
        }
        return result;
    }
    static JSONObject pcRow(String from,String kind,String name)throws Exception{
        return new JSONObject().put("kind",kind).put("name",name).put("owner",ID)
            .put("sourcePlatform","pc").put("sourceServer",from);
    }
    static void pc(File real,File output,String from)throws Exception{
        try(ZipFile source=new ZipFile(real);ZipOutputStream out=new ZipOutputStream(new FileOutputStream(output))){
            out.setLevel(1);
            JSONObject data=manifest(source);
            JSONArray rows=data.getJSONArray("resources"),list=new JSONArray();
            for(int i=0;i<rows.length();i++){
                JSONObject item=rows.getJSONObject(i);
                String name=item.getString("name"),kind=item.getString("kind");
                byte[] bytes={1};
                JSONObject row;
                if(kind.equals("voice")){
                    row=pcRow(from,"voice",name.replace("sound/Android/","sound/Windows/"))
                        .put("media",from.equals("cn")?new JSONArray().put(item.getLong("media")).put(JSONObject.NULL)
                            :new JSONArray().put(12345).put(item.getLong("media")));
                    try(InputStream in=source.getInputStream(source.getEntry(item.getString("file")))){bytes=in.readAllBytes();}
                }else if(kind.equals("foil")){
                    row=pcRow(from,"portable-bundle",name).put("mode",item.getString("mode")).put("art",item.getString("art"));
                }else{
                    boolean embedded=name.equals(FACE+SOURCE);
                    if(embedded)name="Card/Materials/"+SOURCE+"_M";
                    String picture="images/"+i+".png";
                    row=pcRow(from,embedded?"portable-bundle":"resource",name).put("image",picture);
                    try(InputStream in=source.getInputStream(source.getEntry(item.getString("file")))){
                        out.putNextEntry(new ZipEntry(picture));in.transferTo(out);out.closeEntry();
                    }
                }
                member(out,""+i,bytes);list.put(row);
            }
            member(out,""+list.length(),"\"测试卡牌\"".getBytes("UTF-8"));
            list.put(pcRow(from,"card-name","Master/mastermemory.bytes"));
            member(out,""+list.length(),data.getJSONObject("artFields").getJSONArray(SOURCE).toString().getBytes("UTF-8"));
            list.put(pcRow(from,"field","Master/mastermemory.bytes").put("art",SOURCE));
            member(out,""+list.length(),new byte[]{1});
            list.put(pcRow(from,"portable-bundle","Card/MaterialsLow/"+SOURCE+"_M"));
            member(out,"manifest",list.toString().getBytes("UTF-8"));
        }
    }
    static void check(File real,File directory)throws Exception{
        File pc=new File(directory,"pc-compat.zip"),local=new File(directory,"converted.tmp"),bad=new File(directory,"bad-input.tmp");
        JSONObject original;
        try(ZipFile src=new ZipFile(real)){original=manifest(src);}
        Map<String,String> expected=inventory(original);
        for(String from:new String[]{"cn","global"}){
            pc(real,pc,from);
            String other=from.equals("cn")?"global":"cn";
            denied(()->WorkshopTransfer.convert(pc,local,request("pc",other,from),from,10244110L,TARGET));
            denied(()->WorkshopTransfer.convert(pc,local,request("pc",from,other),from,10244110L,TARGET));
            denied(()->WorkshopTransfer.convert(pc,local,request("android",from,from),from,10244110L,TARGET));
            File staged=new File(directory,"android-"+from+".zip");
            WorkshopTransfer.convert(real,staged,request("android","cn",from),from,10244110L,TARGET);
            for(String platform:new String[]{"android","pc"})for(String to:new String[]{"cn","global"}){
                WorkshopTransfer.convert(platform.equals("pc")?pc:staged,local,request(platform,from,to),to,10244110L,TARGET);
                try(ZipFile dst=new ZipFile(local)){
                    JSONObject data=manifest(dst);
                    require(WorkshopPackage.verify(local,data,to,ID)==10244110L);
                    require(inventory(data).equals(expected));
                    require(data.getJSONObject("edits").getJSONObject("names").getString(ID).equals("测试卡牌"));
                    require(data.getJSONObject("artFields").toString().equals(original.getJSONObject("artFields").toString()));
                    require(new IncomingSelection(data,"[\"cards-10244110\"]").remaining==null);
                }
            }
            Files.delete(staged.toPath());
        }
        JSONObject field=pcRow("cn","field","Master/mastermemory.bytes").put("group",0);
        field.remove("sourcePlatform");field.remove("sourceServer");
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(bad))){
            member(out,"manifest",new JSONArray().put(field).toString().getBytes("UTF-8"));
            member(out,"0",original.getJSONObject("artFields").getJSONArray(SOURCE).toString().getBytes("UTF-8"));
        }
        WorkshopTransfer.convert(bad,local,request("pc","cn","global"),"global",10244110L,TARGET);
        try(ZipFile zip=new ZipFile(local)){require(manifest(zip).getJSONObject("artFields").has(SOURCE));}
        JSONObject combined=pcRow("cn","portable-bundle","Card/Materials/102441110_M")
            .put("image","images/0.png").put("art",SOURCE).put("mode","common");
        try(ZipFile source=new ZipFile(real);ZipOutputStream out=new ZipOutputStream(new FileOutputStream(bad))){
            JSONArray list=new JSONArray().put(combined).put(pcRow("cn","portable-bundle","Card/MaterialsLow/102441110_M"));
            member(out,"manifest",list.toString().getBytes("UTF-8"));
            member(out,"0",new byte[]{1});member(out,"1",new byte[]{2});
            JSONArray resources=original.getJSONArray("resources");
            for(int i=0;i<resources.length();i++){
                JSONObject row=resources.getJSONObject(i);
                if(!row.getString("name").equals(FACE+SOURCE))continue;
                try(InputStream in=source.getInputStream(source.getEntry(row.getString("file")))){
                    member(out,"images/0.png",in.readAllBytes());
                }
                break;
            }
        }
        WorkshopTransfer.convert(bad,local,request("pc","cn","global"),"global",10244110L,TARGET);
        try(ZipFile zip=new ZipFile(local)){
            JSONArray rows=manifest(zip).getJSONArray("resources");require(rows.length()==2);
            require(rows.getJSONObject(0).getString("name").equals(FACE+SOURCE));
            require(rows.getJSONObject(1).getString("art").equals(SOURCE)&&rows.getJSONObject(1).getString("mode").equals("common"));
        }
        for(JSONObject row:new JSONObject[]{
                pcRow("cn","voice","sound/Windows/d/Japanese(JP)/dx_10244110.pck").put("media",new JSONArray("[1,-2]")),
                pcRow("cn","portable-bundle","Card/Materials/102441110_M"),
                pcRow("cn","portable-bundle","Card/MaterialsLow/102441100_M"),
                pcRow("cn","resource",FACE+SOURCE),
                pcRow("cn","card-name","Master/mastermemory.bytes").put("owner","10244111")}){
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(bad))){
                member(out,"manifest",new JSONArray().put(row).toString().getBytes("UTF-8"));
                member(out,"0","\"Name\"".getBytes("UTF-8"));
            }
            denied(()->WorkshopTransfer.convert(bad,local,request("pc","cn","global"),"global",10244110L,TARGET));
        }
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(bad))){
            WorkshopPackage pack=new WorkshopPackage(out,10244110,"cn");
            pack.resource(new JSONObject().put("kind","image").put("name",FACE+SOURCE),s->s.write(7));
            pack.finish(new JSONArray());
        }
        JSONObject altered;
        try(ZipFile zip=new ZipFile(bad)){altered=manifest(zip);}
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(bad))){
            member(out,"atelier-android.json",altered.toString().getBytes("UTF-8"));
            member(out,"payload/0","\u0089PNG\r\n\u001a\nbad!".getBytes("ISO-8859-1"));
        }
        denied(()->WorkshopTransfer.convert(bad,local,request("android","cn","global"),"global",10244110L,TARGET));
        for(File file:new File[]{bad,pc,local})Files.deleteIfExists(file.toPath());
        System.out.println("PASS PC/Android CN/global to both Android regions (8 routes), 14 resources, card name, framing, old group, source and integrity rejection");
    }
}
