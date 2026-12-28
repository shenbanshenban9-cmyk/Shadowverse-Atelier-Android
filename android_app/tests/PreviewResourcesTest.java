package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** JVM checks. Optional private fixture: resources.tsv (path, hash, seed) and Android dat files. */
public final class PreviewResourcesTest {
    private static void check(boolean ok,String problem){if(!ok)throw new AssertionError(problem);}
    private static void placement()throws Exception{
        double[] r=new StagePreview.Crop(.5,.5,1,false).placement(1920,1080);
        check(Math.abs(r[0])<.001&&Math.abs(r[1]+60.5)<.001&&Math.abs(r[2]-528)<.001,"center cover");
        r=new StagePreview.Crop(1,0,5,false).placement(528,176);
        check(r[0]==-2112&&r[1]==0&&r[2]==528&&r[3]==880,"pan right");
        r=new StagePreview.Crop(0,1,1,false).placement(384,1024);
        check(Math.abs(r[3]-176)<.001&&r[1]<0,"pan bottom");
        for(double invalid:new double[]{Double.NaN,Double.POSITIVE_INFINITY,.99,5.01}){
            try{new StagePreview.Crop(0,0,invalid,false);throw new AssertionError("bad zoom");}
            catch(IOException expected){}
        }
        try{new StagePreview.Crop(1,-1,1,false);throw new AssertionError("bad offset");}
        catch(IOException expected){}
    }
    private static int[] testArt(){
        int[] inner=new int[528*176];
        for(int i=0;i<inner.length;i++)inner[i]=0xff000000|i;
        return inner;
    }
    private static void pixels()throws Exception{
        int[] border=new int[544*192];Arrays.fill(border,0x5c657689);
        int[] inner=testArt();
        byte[] bytes=StagePreview.compose(border,544,192,inner);
        for(int y=0;y<192;y++)for(int x=0;x<544;x++){
            int p=((191-y)*544+x)*4;
            int color=(bytes[p+3]<<24)|((bytes[p]&255)<<16)|((bytes[p+1]&255)<<8)|(bytes[p+2]&255);
            int expected=x<8||x>=536||y<8||y>=184?border[0]:inner[(y-8)*528+x-8];
            check(color==expected,"border or pixel orientation");
        }
        try{StagePreview.compose(border,528,176,inner);throw new AssertionError("bad texture accepted");}
        catch(IOException expected){}
    }
    private static TextureBundle texture(HomeResources.Source src,String name,byte[] bytes)throws Exception{
        TextureBundle.crypt(bytes,src.key(),src.seed(name));
        return new TextureBundle(bytes,name.substring(name.lastIndexOf('/')+1));
    }
    private static void samples(Path root,Path key)throws Exception{
        Map<String,String[]> meta=new HashMap<>();
        for(String line:Files.readAllLines(root.resolve("resources.tsv"))){
            String[] row=line.split("\t");meta.put(row[0],row);
        }
        Map<String,byte[]> simulated=new HashMap<>();
        HomeResources.Source game=new HomeResources.Source(){
            public byte[] original(String name)throws Exception{
                return simulated.containsKey(name)?simulated.get(name).clone():Files.readAllBytes(root.resolve(meta.get(name)[1]));
            }
            public long seed(String name){return Long.parseLong(meta.get(name)[2]);}
            public byte[] key()throws Exception{return Files.readAllBytes(key);}
            public List<String> dependencies(String name){return Collections.emptyList();}
        };
        for(int stage:new int[]{1,101,108}){
            String name=StagePreview.name(stage);
            TextureBundle original=texture(game,name,game.original(name));
            check(original.width==544&&original.height==192,"stage texture size");
            // Host JVM has no Android ASTC bridge. Keep the original Unity metadata and use
            // an uncompressed frame for the second pass, as with a previously applied mod.
            byte[] rgba=new byte[544*192*4];Arrays.fill(rgba,(byte)0x66);
            byte[] frame=original.replace(rgba);
            TextureBundle.crypt(frame,game.key(),game.seed(name));
            simulated.put(name,frame);
            TextureBundle result=texture(game,name,StagePreview.replacement(game,stage,testArt()));
            check(Arrays.equals(testArt(),StagePreview.extract(result)),"stage round trip");
            check(result.argb()[0]==0x66666666,"corner alpha");
        }
        Map<String,byte[]> live=new HashMap<>();
        HomeRecovery.Source files=new HomeRecovery.Source(){
            public String filename(String name){return meta.get(name)[1];}
            public InputStream current(String name){return new ByteArrayInputStream(live.get(name));}
            public InputStream backup(String name)throws Exception{return new ByteArrayInputStream(game.original(name));}
        };
        HomeRecovery.Plan plan=new HomeRecovery.Plan(1001,1002);
        for(String name:HomeResources.previews(1001)){
            live.put(name,game.original(name));
            plan.files.put(name,HomeRecovery.inspect(files,1001,name,"",""));
        }
        check(plan.pending(),"recovery missing");
        Map<String,File> changes=new LinkedHashMap<>();
        try{
            plan.rebuild(root.toFile(),game,null,null,changes);
            check(changes.size()==2,"both previews required");
            for(Map.Entry<String,File> entry:changes.entrySet()){
                String name=entry.getKey(),donor=HomeResources.previewSource(name,1001,1002);
                byte[] updated=Files.readAllBytes(entry.getValue().toPath());
                live.put(name,updated);
                check(!HomeRecovery.inspect(files,1001,name,"","").original,"active home preview");
                TextureBundle result=texture(game,name,updated.clone()),source=texture(game,donor,game.original(donor));
                check(result.format==source.format&&Arrays.equals(result.pixels(),source.pixels()),"donor pixels");
                check(result.files.keySet().equals(texture(game,name,game.original(name)).files.keySet()),"target identity");
            }
        }finally{for(File f:changes.values())Files.deleteIfExists(f.toPath());}
    }
    public static void main(String[] args)throws Exception{
        placement();pixels();
        if(args.length>0)samples(Paths.get(args[0]),Paths.get(args[1]));
        System.out.println("preview geometry, validation and frame pixels OK"+(args.length>0?", 3 stage bundles and 2 home previews OK":""));
    }
}
