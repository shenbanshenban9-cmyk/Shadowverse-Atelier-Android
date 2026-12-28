package com.atelier.android;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import com.sun.net.httpserver.HttpServer;
import org.json.*;

/** JVM tests with Android org.json. Optional arguments are a plain material and a single-texture bundle. */
public final class FoilMasksTest {
    private static final int W=424,H=512;
    private static final String TEX="tx_foil_ring_one",WARP="tx_foil_distortion";
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static JSONObject shape(int kind,double x)throws Exception{
        return new JSONObject().put("kind",kind).put("x",x).put("y",.5)
            .put("w",.5).put("h",1).put("feather",.18);
    }
    private static JSONObject brush(boolean full)throws Exception{
        byte[] bits=new byte[W*H/8];
        if(full)Arrays.fill(bits,(byte)255);
        else bits[0]=(byte)128;
        return shape(4,.5).put("feather",0).put("bits",Base64.getEncoder().encodeToString(bits));
    }
    private static JSONObject layer(int set)throws Exception{
        return new JSONObject().put("tex",TEX).put("tint","#9a8b7c").put("motion",1).put("blend",1)
            .put("u",0).put("v",0).put("rotation",0).put("spiral",0).put("angle",0).put("fixed",0)
            .put("speed",1).put("min",0).put("max",1).put("alpha",1).put("flash",false)
            .put("scale",new JSONArray().put(1).put(1)).put("offset",new JSONArray().put(0).put(0))
            .put("maskSet",set);
    }
    private static JSONObject recipe(JSONArray masks,int... sets)throws Exception{
        JSONArray layers=new JSONArray();
        for(int i:sets)layers.put(layer(i));
        return new JSONObject().put("v",2).put("masks",masks).put("layers",layers);
    }
    private static String mode(JSONObject o){return FoilRecipe.PREFIX+o.toString();}
    private static FoilRecipe parse(JSONObject o)throws Exception{return new FoilRecipe(mode(o));}
    private static void invalid(String text)throws Exception{
        try{new FoilRecipe(text);throw new AssertionError("Accepted an invalid recipe");}
        catch(IOException|JSONException expected){}
    }
    private static void validation()throws Exception{
        JSONArray masks=new JSONArray().put(shape(1,.25)).put(shape(1,.75));
        for(Object value:new Object[]{-1,4,1.2,"1",false,null}){
            JSONObject r=recipe(masks,1);
            r.getJSONArray("layers").getJSONObject(0).put("maskSet",value);
            invalid(mode(r));
        }
        JSONObject r=recipe(masks,1);
        r.getJSONArray("layers").getJSONObject(0).put("masked",false);
        invalid(mode(r));
        invalid(mode(recipe(new JSONArray(),0)));
        invalid(mode(recipe(new JSONArray().put(brush(false).put("bits","Z")),1)));
        JSONArray many=new JSONArray();
        for(int i=0;i<9;i++)many.put(shape(0,.5));
        invalid(mode(recipe(many,1)));
        invalid(mode(recipe(many,0)));
        JSONObject barriers=recipe(masks,1,2,1,2,1,2,1);
        parse(barriers);
        for(int i=1;i<7;i+=2)barriers.getJSONArray("layers").getJSONObject(i).put("blend",3);
        invalid(mode(barriers));
        JSONObject tooMany=recipe(masks,1,2,1);
        for(int i=0;i<3;i++)tooMany.getJSONArray("layers").getJSONObject(i).put("tex",WARP);
        invalid(mode(tooMany));
    }
    private static void pixels()throws Exception{
        JSONObject left=shape(1,.25),right=shape(1,.75);
        JSONArray masks=new JSONArray().put(left).put(right);
        JSONObject r=recipe(masks,1,2,3,0,1,2);
        for(int i=4;i<6;i++)r.getJSONArray("layers").getJSONObject(i).put("tex",WARP);
        byte[][] p=parse(r).maskPixels();
        check(p[0].length==128*128*4,"vector resolution");
        int l=(64*128+32)*4,h=(64*128+96)*4;
        check((p[0][l+1]&255)==255&&p[0][h+1]==0&&p[1][l+1]==0&&(p[1][h+1]&255)==255,"separate colors");
        for(int i=0;i<p[0].length;i+=4){
            check(p[0][i+2]==p[0][i+1]&&p[1][i+2]==p[1][i+1],"independent distortion");
            check((p[0][i+3]&255)==Math.max(p[0][i+1]&255,p[1][i+1]&255),"union");
            check((p[1][i+3]&255)==255&&(p[0][i]&255)==255&&(p[1][i]&255)==255,"unused or full");
        }
        JSONObject old=layer(0);old.remove("maskSet");
        JSONObject v1=new JSONObject().put("v",1).put("mask",left).put("layers",new JSONArray().put(old));
        byte[][] legacy=parse(v1).maskPixels();
        check(Arrays.deepEquals(legacy,parse(recipe(masks,1)).maskPixels()),"legacy default");
        old.put("masked",false);
        check(Arrays.deepEquals(parse(v1).maskPixels(),parse(recipe(masks,0)).maskPixels()),"legacy opt out");
        JSONObject manual=brush(false);
        JSONArray mix=new JSONArray().put(manual).put(right.put("invert",true));
        p=parse(recipe(mix,1,2,3)).maskPixels();
        check(p[0].length==W*H*4,"mixed resolution");
        int corner=(H-1)*W*4;
        check((p[0][corner+1]&255)==255&&p[0][corner+5]==0&&p[0][1]==0,"brush orientation");
        check(p[1][(H/2*W+W*3/4)*4+1]==0&&(p[1][(H/2*W+W/4)*4+1]&255)==255,"inverted vector");
        manual.put("feather",.125);
        mix.put(1,brush(false).put("feather",.125).put("invert",true));
        p=parse(recipe(mix,1,2,3)).maskPixels();
        check((p[0][corner+1]&255)>0&&(p[0][corner+1]&255)<255,"feather");
        for(int i=0;i<p[0].length;i+=4){
            int a=p[0][i+1]&255,b=p[1][i+1]&255;
            check(a+b==255&&(p[0][i+3]&255)==Math.max(a,b),"feather, invert, then union");
        }
    }
    private static FoilRecipe large()throws Exception{
        JSONArray all=new JSONArray();
        for(int i=0;i<8;i++)all.put(brush(true).put("invert",i==7));
        JSONObject r=recipe(all,128,255);
        String text=mode(r).replace("\\/","/");
        FoilRecipe large=new FoilRecipe(text.replace("/","\\/"));
        check(large.mode().equals(text)&&text.length()>280000,"escaped brush bytes");
        check(large.maskPixels()[0][1]==0&&(large.maskPixels()[1][1]&255)==255,"highest bit and full union");
        char[] spaces=new char[327680+FoilRecipe.PREFIX.length()-text.length()];
        Arrays.fill(spaces,' ');
        new FoilRecipe(text+new String(spaces));
        invalid(text+new String(spaces)+" ");
        return large;
    }
    private static void transport(FoilRecipe large,Path root)throws Exception{
        Path source=Files.createTempFile(root,"brush-",".zip");
        Path target=Files.createTempFile(root,"converted-",".zip");
        try{
            try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(source))){
                WorkshopPackage pack=new WorkshopPackage(out,10361311,"cn");
                pack.resource(new JSONObject().put("name","Card/Materials/103613110_M")
                    .put("kind","foil").put("art","103613110").put("mode",large.mode().replace("/","\\/")),s->{});
                pack.finish(new JSONArray());
            }
            JSONObject request=new JSONObject().put("server","cn").put("platform","android").put("cardId","10361311")
                .put("targetPlatform","android").put("targetServer","global");
            WorkshopTransfer.convert(source.toFile(),target.toFile(),request,"global",10361311,new WorkshopTransfer.Target(){
                public String variant(int ignored){throw new AssertionError();}
                public String material(String art,String mode)throws Exception{
                    check(new FoilRecipe(mode).mode().equals(large.mode()),"transfer mode");
                    return "Card/Materials/"+art+"_M";
                }
            });
            try(ZipFile zip=new ZipFile(target.toFile())){
                ZipEntry entry=zip.getEntry("atelier-android.json");
                byte[] bytes=new byte[(int)entry.getSize()];
                try(DataInputStream in=new DataInputStream(zip.getInputStream(entry))){in.readFully(bytes);}
                JSONObject manifest=new JSONObject(new String(bytes,"UTF-8"));
                WorkshopPackage.verify(target.toFile(),manifest,"global","10361311");
                check(manifest.getJSONArray("resources").getJSONObject(0).getString("mode").equals(large.mode()),"manifest mode");
            }
        }finally{
            Files.deleteIfExists(source);
            Files.deleteIfExists(target);
        }
    }
    static void presets(FoilRecipe large,Path root)throws Exception{
        Path dir=Files.createTempDirectory(root,"mask-presets-");
        try{
            String key="闪卡预设 / 1";
            JSONObject list=new JSONObject().put("action","list");
            JSONObject save=new JSONObject().put("action","save").put("name",key).put("mode",large.mode().replace("/","\\/"));
            FoilPresets.request(dir.toFile(),save);
            String previous=FoilPresets.request(dir.toFile(),list).getJSONObject("presets").getString(key);
            check(previous.equals(large.mode()),"preset slash normalization");
            String replacement=parse(recipe(new JSONArray().put(shape(1,.5)),1)).mode();
            save.put("mode",replacement).put("expected",previous);
            check(replacement.equals(FoilPresets.request(dir.toFile(),save).getJSONObject("presets").getString(key)),"preset overwrite");
            try{FoilPresets.request(dir.toFile(),save);throw new AssertionError("stale write");}catch(IOException expected){}
            JSONObject remove=new JSONObject().put("action","remove").put("name",key).put("expected",replacement);
            check(FoilPresets.request(dir.toFile(),remove).getJSONObject("presets").length()==0,"preset removal");
        }finally{
            Files.deleteIfExists(dir.resolve("foil-presets.json"));
            Files.deleteIfExists(dir);
        }
    }
    private static void preview(FoilRecipe large)throws Exception{
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String id="00000000000000000000000000000001";
        String path="/v1/mods/"+id+"/foil";
        byte[] single=FoilRecipe.compactJson(new JSONObject().put("cardId","10361311").put("effects",
            new JSONArray().put(new JSONObject().put("art","103613110").put("mode",large.mode()))));
        byte[] member=("{\"cardId\":\"10361310\",\"effects\":[{\"art\":\"103613100\",\"mode\":\"common:frost\"},"+
            "{\"art\":\"103613101\",\"mode\":\"103613110\"}]}").getBytes("UTF-8");
        server.createContext(path,exchange->{
            try{
                String route=exchange.getRequestURI().toString();
                byte[] body=route.equals(path)?single:route.equals(path+"?member=1")?member:null;
                if(body==null){exchange.sendResponseHeaders(200,WorkshopHttp.FOIL_LIMIT+1);return;}
                exchange.sendResponseHeaders(200,body.length);
                exchange.getResponseBody().write(body);
            }finally{exchange.close();}
        });
        server.start();
        try{
            WorkshopSession session=new WorkshopSession();session.save("ws1_"+WorkshopHttp.createToken());
            WorkshopHttp api=new WorkshopHttp("http://127.0.0.1:"+server.getAddress().getPort(),WorkshopHttp.createToken(),"","",session);
            check(api.foil(id,null).getJSONArray("effects").getJSONObject(0).getString("mode").equals(large.mode()),"single preview");
            check(api.foil(id,1).getJSONArray("effects").length()==2,"member preview");
            for(int bad:new int[]{2,-1,100}){
                try{api.foil(id,bad);throw new AssertionError("size or index");}catch(IOException expected){}
            }
        }finally{server.stop(0);}
    }
    private static void material(FoilRecipe recipe,Path base,Path sample)throws Exception{
        HomeResources.Source src=new HomeResources.Source(){
            public byte[] original(String name)throws Exception{return Files.readAllBytes(sample);}
            public List<String> dependencies(String name){return Collections.emptyList();}
            public byte[] key(){return new byte[1];}
            public long seed(String name){return 0;}
        };
        byte[] bytes=recipe.apply(new FoilPreview(Files.readAllBytes(base)),src);
        FoilPreview saved=new FoilPreview(bytes);
        check(recipe.mode().equals(FoilRecipe.installed(saved)),"embedded recipe");
        byte[][] pixels=recipe.maskPixels();
        for(int i=0;i<2;i++){
            long id=saved.slots.get(i==0?"_MaskTex":"_MaskTexSub").get("m_Texture").get("m_PathID").number();
            SerializedAssets file=saved.files.get(saved.materialFile);boolean found=false;
            for(SerializedAssets.Entry e:file.objects)if(e.type==28&&e.id==id){
                check(Arrays.equals(file.tree(e).get("image data").bytes,pixels[i]),"embedded pixels "+i);
                found=true;
            }
            check(found,"embedded mask "+i);
        }
    }
    public static void main(String[] args)throws Exception{
        check(Math.abs(FoilRecipe.materialRgb(255,1f)-.735357f)<1e-6,"white foil sRGB");
        for(float gain:new float[]{0f,.001f,.25f,.82f,.84f,1f})for(int i=0;i<=255;i++)
            check(Math.abs(FoilRecipe.shaderRgb(FoilRecipe.materialRgb(i,gain))*2-i*gain/255f)<1e-6,"foil color roundtrip");
        validation();pixels();
        FoilRecipe full=large();
        transport(full,Paths.get(args[0]));
        preview(full);
        System.out.println("PASS v1/v2 validation, ordering, masks, distortion, large recipes, workshop transfer and local HTTP preview");
        if(Boolean.getBoolean("test.presets")){
            presets(full,Paths.get(args[0]));
            System.out.println("PASS preset save, load, overwrite, stale write and removal");
        }
        if(args.length>=3){
            material(full,Paths.get(args[1]),Paths.get(args[2]));
            JSONObject r=recipe(new JSONArray().put(shape(1,.25)).put(brush(false)),1,2,3,1,2);
            for(int i=3;i<5;i++)r.getJSONArray("layers").getJSONObject(i).put("tex",WARP);
            material(parse(r),Paths.get(args[1]),Paths.get(args[2]));
            System.out.println("PASS material write, both RGBA masks and exact metadata readback");
        }
    }
}
