package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.zip.*;
import org.json.*;

/** Reuses an offline portable fixture to exercise Android output, pending import and the service. */
public final class WorkshopPackageTest {
    static void checkDisplay()throws Exception{
        String before="102441100",after="102441101",token="102441150";
        String back=WorkshopDisplay.FACE+before+"_back";
        java.util.Set<String> paths=new java.util.HashSet<>(java.util.Arrays.asList(
            "UI/Card2D/frame2d_follower_legend","UI/Card2D/frame2d_spell_gold",back,
            WorkshopDisplay.FACE+before+"_front","Card/Materials/"+after+"_M","Card/Header/log_"+before,
            "Card/Header/log_"+after,"Card/IconCrest/CRT_"+token,"UI/Emblem/utx_tex_em_"+token));
        JSONObject display=WorkshopDisplay.collect(paths,before,after,java.util.Arrays.asList(token,token,before),1,4,java.util.Collections.emptyList(),null,null);
        WorkshopHttpTest.require(!display.has("fieldViews")&&!display.has("fieldFrames"));
        WorkshopHttpTest.require(display.getString("frame").endsWith("follower_legend"));
        JSONArray rows=display.getJSONArray("visuals");
        WorkshopHttpTest.require(rows.length()==6);
        int n=0;
        for(String kind:new String[]{"before","after","header","headerAfter","emblem","faith"}){
            JSONObject row=rows.getJSONObject(n++);
            WorkshopHttpTest.require(row.getString("kind").equals(kind));
            WorkshopHttpTest.require(row.getString("original").startsWith("https://atelier.invalid/original/"));
            WorkshopHttpTest.require(row.getString("current").equals(row.getString("original").replace("/original/","/thumb/")));
            WorkshopHttpTest.require(row.length()==5&&row.getInt("variant")==0);
        }
        WorkshopHttpTest.require(rows.getJSONObject(0).getString("current").endsWith(back+"?layers=1"));
        WorkshopHttpTest.require(rows.getJSONObject(1).getString("current").endsWith("Card/Materials/"+after+"_M"));
        WorkshopHttpTest.require(rows.getJSONObject(5).getString("art").equals(token));
        paths.remove("Card/Materials/"+after+"_M");
        paths.add(WorkshopDisplay.FACE+before);
        JSONObject spell=WorkshopDisplay.collect(paths,before,after,java.util.Collections.emptyList(),4,3,java.util.Collections.emptyList(),null,null);
        WorkshopHttpTest.require(spell.getString("frame").endsWith("spell_gold"));
        WorkshopHttpTest.require(spell.getJSONArray("visuals").length()==2);
        WorkshopHttpTest.require(spell.getJSONArray("visuals").getJSONObject(0).getString("current").endsWith(before));
        JSONArray noArt=WorkshopDisplay.collect(paths,before,null,java.util.Collections.emptyList(),1,4,java.util.Collections.emptyList(),null,null).getJSONArray("visuals");
        WorkshopHttpTest.require(noArt.length()==3&&noArt.getJSONObject(2).getString("kind").equals("headerAfter"));
        paths.remove(WorkshopDisplay.FACE+before);
        for(String state:new String[]{"","evol_","super_evol_"})
            paths.add("Card/Frame/000/TexturesLow/frame2d_field_follower_"+state+"legend");
        for(String art:new String[]{"102441104","102441105","102441106"}) {
            paths.add(WorkshopDisplay.FACE+art);
            paths.add("Card/Header/log_"+art);
        }
        java.util.Set<String> changed=new java.util.HashSet<>(java.util.Arrays.asList(WorkshopDisplay.FACE+before+"_front","Card/IconCrest/CRT_"+token));
        JSONObject detail=WorkshopDisplay.collect(paths,before,after,java.util.Collections.singletonList(token),1,4,
            java.util.Collections.singletonList("102441106"),changed,(art,original)->{
                if("102441106".equals(art))return new float[12];
                return new float[]{.6f,.7f,original?.1f:.2f,0,.5f,.6f,0,0,.4f,.5f,0,0};
            });
        JSONArray fields=detail.getJSONArray("fieldViews"),frames=detail.getJSONArray("fieldFrames");
        WorkshopHttpTest.require(fields.length()==3&&frames.length()==3);
        WorkshopHttpTest.require(frames.getJSONObject(2).getString("frame").endsWith("super_evol_legend"));
        WorkshopHttpTest.require(fields.getJSONObject(1).getString("after").equals("102441105"));
        WorkshopHttpTest.require(fields.getJSONObject(1).getInt("group")==2);
        WorkshopHttpTest.require(fields.getJSONObject(2).getInt("group")==3&&!fields.getJSONObject(2).has("values"));
        WorkshopHttpTest.require(fields.getJSONObject(0).getJSONArray("defaults").getDouble(2)<.15);
        WorkshopHttpTest.require(fields.getJSONObject(0).getJSONArray("values").getDouble(2)>.15);
        rows=detail.getJSONArray("visuals");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            WorkshopHttpTest.require(row.getBoolean("modified")==(i==0||row.getString("kind").equals("emblem")));
            if(row.getString("art").equals("102441104"))WorkshopHttpTest.require(row.getInt("variant")==2);
        }
        System.out.println("PASS Android local visuals, before/after headers, paired icons, layers and frame variants");
    }
    static void checkInventory(File root)throws Exception{
        WorkshopInventory inventory=new WorkshopInventory();
        Object master=new Object();
        int[] loads={0};
        java.util.function.Supplier<String> read=()->Integer.toString(++loads[0]);
        WorkshopHttpTest.require(inventory.read(false,master,root,"r1",read).equals("1"));
        WorkshopHttpTest.require(inventory.read(true,master,root,"r1",read).equals("2"));
        WorkshopHttpTest.require(inventory.read(false,master,root,"r1",read).equals("1"));
        WorkshopHttpTest.require(inventory.read(true,master,root,"r1",read).equals("2"));
        File journal=new File(root,"applied-edits-v1.1.json");
        Files.writeString(journal.toPath(),"{}");
        WorkshopHttpTest.require(inventory.read(true,master,root,"r1",read).equals("3"));
        WorkshopHttpTest.require(inventory.read(false,master,root,"r1",read).equals("4"));
        WorkshopHttpTest.require(inventory.read(false,master,root,"r2",read).equals("5"));
        WorkshopHttpTest.require(inventory.read(false,new Object(),root,"r2",read).equals("6"));
        inventory.clear();
        inventory.read(false,master,root,"r1",()->"{\"error\":\"test\"}");
        WorkshopHttpTest.require(inventory.read(false,master,root,"r1",read).equals("7"));
        inventory.clear();
        WorkshopHttpTest.require(inventory.read(false,master,root,"r1",read).equals("8"));
        Files.delete(journal.toPath());
        System.out.println("PASS Android picker/cache, source reload, manual refresh and error recovery");
    }
    static JSONObject manifest(ZipFile zip)throws Exception{
        try(InputStream s=zip.getInputStream(zip.getEntry("atelier-android.json"))){
            return new JSONObject(new String(s.readAllBytes(),"UTF-8"));
        }
    }
    static void build(File fixture,File file,String title)throws Exception{
        try(ZipFile source=new ZipFile(fixture);ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file))){
            JSONObject info=manifest(source);
            JSONArray rows=info.getJSONArray("resources");
            WorkshopPackage writer=new WorkshopPackage(out,10244110L,"cn");
            for(int i=rows.length()-1;i>=0;i--){
                JSONObject row=rows.getJSONObject(i);
                String path=(String)row.remove("file");
                String expected=(String)row.remove("sha256");
                row.remove("owner");
                writer.resource(row,stream->{try(InputStream data=source.getInputStream(source.getEntry(path))){data.transferTo(stream);}});
                WorkshopHttpTest.require(row.getString("sha256").equals(expected));
            }
            writer.finish(new JSONArray()
                .put(new JSONObject().put("kind","field").put("id",10244110L).put("art","102441100")
                    .put("values",info.getJSONObject("artFields").getJSONArray("102441100")))
                .put(new JSONObject().put("kind","name").put("id",10244110L).put("title",title)));
        }
    }
    public static void main(String[] args)throws Exception{
        checkDisplay();
        WorkshopVoicesTest.check(new File(args[1]));
        File index=Files.createTempDirectory(new File(args[1]).toPath(),"test-index-").toFile();
        try{checkInventory(index);}finally{Files.deleteIfExists(index.toPath());}
        File output=File.createTempFile("workshop-card-",".zip",new File(args[1]));
        try{
            build(new File(args[0]),output,"测试卡牌");
            WorkshopTransferTest.check(output,output.getParentFile());
            try(ZipFile zip=new ZipFile(output)){
                JSONObject card=manifest(zip);
                WorkshopPackage.verify(output,card,"cn","10244110");
                IncomingSelection plan=new IncomingSelection(card,"[\"cards-10244110\"]");
                WorkshopHttpTest.require(plan.remaining==null&&plan.selected.getBoolean("workshop"));
                WorkshopHttpTest.require(plan.selected.getJSONArray("resources").length()==14);
                WorkshopHttpTest.require(WorkshopPackage.verify(output,plan.selected,"cn","")==10244110L);
                WorkshopHttpTest.denied(()->WorkshopPackage.verify(output,plan.selected.put("workshop",false),"cn",""));
                WorkshopHttpTest.require(plan.selected.getJSONObject("fieldOwners").getString("102441100").equals("10244110"));
                WorkshopHttpTest.denied(()->WorkshopPackage.verify(output,card,"global","10244110"));
                WorkshopHttpTest.denied(()->WorkshopPackage.verify(output,card,"cn","10244111"));
                card.getJSONArray("resources").getJSONObject(0).put("owner","12345678");
                WorkshopHttpTest.denied(()->WorkshopPackage.verify(output,card,"cn","10244110"));
                card.getJSONArray("resources").getJSONObject(0).put("owner","10244110").put("kind","scene");
                WorkshopHttpTest.denied(()->WorkshopPackage.verify(output,card,"cn","10244110"));
            }
            File changed=File.createTempFile("workshop-replacement-",".zip",new File(args[1]));
            try{
                build(new File(args[0]),changed,"重新投稿的卡牌名称");
                WorkshopHttpTest.main(new String[]{output.getAbsolutePath(),args[1],changed.getAbsolutePath()});
                WorkshopBundleTest.check(output,new File(args[1]));
            }finally{Files.deleteIfExists(changed.toPath());}
            System.out.println("PASS Android portable workshop archive, same-region selection, mixed-owner and non-card rejection");
        }finally{Files.deleteIfExists(output.toPath());}
    }
}
