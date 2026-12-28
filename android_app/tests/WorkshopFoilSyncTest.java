package com.atelier.android;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Offline face-only update. No game assets, network, or Android runtime needed. */
public final class WorkshopFoilSyncTest {
    private static final String ID="0123456789abcdef0123456789abcdef", CARD="11064120";
    private static final String FACE="Assets/_Wizard2Resources/Card/Textures/110641200";
    private static final String HD="Card/Materials/110641210_M", LOW="Card/MaterialsLow/110641210_M";

    private static void check(boolean valid){if(!valid)throw new AssertionError();}

    private static JSONObject request(int version,String... parts)throws Exception{
        JSONObject card=new JSONObject().put("cardId",CARD).put("parts",new JSONArray(Arrays.asList(parts)));
        JSONObject receipt=new JSONObject().put("id",ID).put("modVersion",version)
                .put("cards",new JSONObject().put(CARD,card));
        return new JSONObject().put("workshop",true).put("count",1).put("workshopReceipt",receipt);
    }

    public static void main(String[] args)throws Exception{
        long owner=Long.parseLong(CARD);
        Map<String,Long> incoming=new LinkedHashMap<>();
        incoming.put(FACE,owner);
        incoming.put(FACE+"_front",owner);
        incoming.put("Card/Header/log_110641200",owner);
        JSONObject active=new JSONObject().put(HD,new JSONObject().put("owner",CARD))
                .put(LOW,new JSONObject().put("owner",CARD));
        Map<String,String> targets=WorkshopFoilSync.targets(incoming,active,art->{
            check("110641200".equals(art));return HD;
        });
        check(targets.size()==2&&FACE.equals(targets.get(HD))&&FACE.equals(targets.get(LOW)));
        check(!incoming.containsKey(HD)&&!incoming.containsKey(LOW));
        incoming.put(HD,owner);
        incoming.put(LOW,owner);
        check(WorkshopFoilSync.targets(incoming,active,art->HD).isEmpty());
        check(WorkshopFoilSync.targets(Collections.singletonMap(FACE,owner+1),active,art->HD).isEmpty());
        check(WorkshopFoilSync.targets(Collections.singletonMap(FACE,owner),new JSONObject(),art->HD).isEmpty());

        File root=Files.createTempDirectory("workshop-foil-").toFile();
        try{
            WorkshopInstall.record(root,request(1,"卡面","闪卡","语音"));
            WorkshopInstall.record(root,request(2,"卡面"));
            JSONObject versions=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0)
                    .getJSONObject("versions").getJSONObject(CARD);
            check(versions.getInt("卡面")==2&&versions.getInt("闪卡")==1&&versions.getInt("语音")==1);
        }finally{
            WorkshopInstall.forget(root,0);
            Files.delete(root.toPath());
        }
        System.out.println("PASS Android face-only update targets, explicit effects, local owners and ledger");
    }
}
