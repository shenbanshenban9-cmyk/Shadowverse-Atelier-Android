package com.atelier.android;

import java.io.IOException;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

public final class WorkshopPublicationTest {
    public static void main(String[] args)throws Exception {
        Set<String> audio=new HashSet<>();
        JSONArray cards=new JSONArray(),resources=new JSONArray();
        JSONObject owners=new JSONObject();
        for(int i=0;i<3;i++){
            String id=String.valueOf(80000010+i*10);
            cards.put(new JSONObject().put("cardId",id).put("tags",new JSONArray().put("语音").put("卡面").put("战场取景")));
            owners.put(id+"0",id);
            resources.put(new JSONObject().put("owner",id).put("kind","image").put("name","Card/"+id));
            for(int k=0;k<5;k++){
                String name="sound/Android/d/Japanese(JP)/dx_"+id+".pck";
                resources.put(new JSONObject().put("owner",id).put("kind","voice").put("name",name).put("media",k));
                audio.add(WorkshopPackage.trackKey(id,name,k));
            }
        }
        JSONObject meta=new JSONObject().put("cards",cards);
        JSONObject pack=new JSONObject().put("resources",resources).put("fieldOwners",owners);
        WorkshopPackage.verifyPublication(meta,pack);
        WorkshopPackage.verifyVoiceSet(pack,audio);
        for(String field:new String[]{"media","owner","name"}){
            JSONObject corrupt=new JSONObject(pack.toString());
            corrupt.getJSONArray("resources").getJSONObject(2).put(field,field.equals("media")?"0":"incorrect");
            try{WorkshopPackage.verifyVoiceSet(corrupt,audio);throw new AssertionError(field);}
            catch(IOException expected){}
        }
        JSONObject partial=new JSONObject(pack.toString());
        partial.getJSONArray("resources").getJSONObject(2).put("kind","image");
        try{WorkshopPackage.verifyVoiceSet(partial,audio);throw new AssertionError("one missing track");}
        catch(IOException expected){}
        if(!HomeRecovery.matchesPicture(new java.io.ByteArrayInputStream("abc".getBytes("UTF-8")),"SAAVBGB42JH3BVUWH56SRYL7OI"))throw new AssertionError("image");
        if(HomeRecovery.matchesPicture(new java.io.ByteArrayInputStream("abd".getBytes("UTF-8")),"SAAVBGB42JH3BVUWH56SRYL7OI"))throw new AssertionError("edited");
        for(int i=0;i<3;i++){
            JSONObject bad=new JSONObject(pack.toString());
            if(i==2)bad.getJSONObject("fieldOwners").remove("800000300");
            else for(int k=i;k<(i==0?1:6);k++)bad.getJSONArray("resources").getJSONObject(k).put("owner","80000020");
            try{WorkshopPackage.verifyPublication(meta,bad);throw new AssertionError("missing part accepted");}
            catch(IOException expected){}
        }
        System.out.println("PASS Android publication: 3 cards, 15 clips, per-card image/voice/field omissions");
    }
}
