package com.atelier.android;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

public final class WorkshopPublicationTest {
    public static void main(String[] args)throws Exception {
        JSONArray cards=new JSONArray(),resources=new JSONArray();
        JSONObject owners=new JSONObject();
        for(int i=0;i<3;i++){
            String id=String.valueOf(80000010+i*10);
            cards.put(new JSONObject().put("cardId",id).put("tags",new JSONArray().put("语音").put("卡面").put("战场取景")));
            owners.put(id+"0",id);
            resources.put(new JSONObject().put("owner",id).put("kind","image").put("name","Card/"+id));
            for(int k=0;k<5;k++)resources.put(new JSONObject().put("owner",id).put("kind","voice").put("media",k));
        }
        JSONObject meta=new JSONObject().put("cards",cards);
        JSONObject pack=new JSONObject().put("resources",resources).put("fieldOwners",owners);
        WorkshopPackage.verifyPublication(meta,pack);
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
