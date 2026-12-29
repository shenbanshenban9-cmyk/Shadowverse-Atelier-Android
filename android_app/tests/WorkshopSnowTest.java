package com.atelier.android;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Takes sanitized desktop publication fixtures, never opens the game's directory. */
public final class WorkshopSnowTest {
    private static void require(boolean ok) { if(!ok)throw new AssertionError(); }
    private static JSONObject manifest(File file)throws Exception {
        try(ZipFile zip=new ZipFile(file);DataInputStream in=new DataInputStream(zip.getInputStream(zip.getEntry("atelier-android.json")))){
            byte[] data=new byte[(int)zip.getEntry("atelier-android.json").getSize()];
            in.readFully(data);
            return new JSONObject(new String(data,"UTF-8"));
        }
    }
    public static void main(String[] args)throws Exception{
        File root=new File(args[0]);
        File pictures=new File(root,"pictures.zip");
        if(pictures.isFile())try(ZipFile archive=new ZipFile(pictures)){
            int total=0;
            for(Enumeration<? extends ZipEntry> it=archive.entries();it.hasMoreElements();){
                ZipEntry entry=it.nextElement();
                String[] parts=entry.getName().split("/");
                require(parts.length==2);
                try(InputStream input=archive.getInputStream(entry)){
                    require(HomeRecovery.matchesPicture(input,parts[1])==parts[0].equals("original"));
                }
                total++;
            }
            require(total==24);
            System.out.println("PASS Android baseline, 12 verified originals, 12 edited resources rejected");
        }
        List<String> ids=Arrays.asList("90001120","90001130","90001140");
        for(int n:new int[]{0,5,15}){
            File source=new File(root,"publish-"+n+".zip");
            File out=new File(root,"android-"+n+".zip");
            Map<String,Long> cards=new LinkedHashMap<>();
            for(String id:ids)cards.put(id,Long.parseLong(id));
            JSONObject request=new JSONObject().put("platform","pc").put("server","cn").put("targetPlatform","android")
                .put("targetServer","cn").put("cardId",ids.get(0)).put("cardIds",new JSONArray(ids));
            WorkshopTransfer.convert(source,out,request,"cn",cards,id->new WorkshopTransfer.Target(){
                public String variant(int group){return id+"0";}
                public String material(String art,String mode){throw new AssertionError();}
            });
            JSONObject pack=manifest(out);
            require(WorkshopPackage.verifyAll(out,pack,"cn",ids).size()==3);
            require(pack.getJSONObject("edits").getJSONObject("names").length()==3);
            require(pack.getJSONObject("artFields").length()==3);
            Set<String> expected=new HashSet<>();
            for(int c=0;c<3;c++){
                String id=ids.get(c);
                require(pack.getJSONObject("fieldOwners").getString(id+"0").equals(id));
                if(n>c*5)for(int i=1;i<=5;i++)expected.add(WorkshopPackage.trackKey(id,"sound/Android/d/Japanese(JP)/dx_"+id+".pck",i));
            }
            WorkshopPackage.verifyVoiceSet(pack,expected);
            require(pack.getJSONArray("resources").length()==12+n);
            System.out.println("PASS PC to Android, 3 cards, 12 images, 3 fields, "+n+" clips");
        }
    }
}
