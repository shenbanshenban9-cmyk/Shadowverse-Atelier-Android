package com.atelier.android;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Offline ledger regression cases using a disposable game profile and real pause snapshots. */
public final class WorkshopInstallTest {
    private static final String WORK="1234567890abcdef1234567890abcdef";
    private static final long LOCAL=11064120,OTHER=11064121;
    private static final String SOURCE="12064120";
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static JSONObject row(long owner)throws Exception{
        return new JSONObject().put("group","cards").put("key",Long.toString(owner))
            .put("name","离线测试").put("tags",new JSONArray().put("卡名"));
    }
    private static JSONObject entry(String id,String part)throws Exception{
        return new JSONObject().put("cardId",id).put("parts",new JSONArray().put(part));
    }
    private static void record(File root,int version,JSONObject cards)throws Exception{
        JSONObject receipt=new JSONObject().put("id",WORK).put("modVersion",version).put("cards",cards);
        WorkshopInstall.record(root,new JSONObject().put("workshop",true).put("count",cards.length())
            .put("workshopReceipt",receipt));
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory("ledger-").toFile();
        String local=Long.toString(LOCAL),other=Long.toString(OTHER);
        record(root,1,new JSONObject().put(local,entry(SOURCE,"卡名")).put(other,entry(other,"卡名")));
        record(root,2,new JSONObject().put(local,entry(SOURCE,"卡面")));
        JSONObject work=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0);
        check(local.equals(work.getJSONObject("owners").get(SOURCE)));
        check(other.equals(work.getJSONObject("owners").get(other)));
        check(work.getInt("modVersion")==1&&work.getJSONObject("versions").getJSONObject(SOURCE).getInt("卡面")==2);
        check(work.getJSONObject("selection").getJSONArray(SOURCE).length()==2);
        PausedMods paused=new PausedMods(root);
        for(long id:new long[]{LOCAL,OTHER})
            paused.save(id,new JSONObject().put("item",row(id)).put("resources",new JSONArray()),null,null,null);
        JSONArray rows=new JSONArray().put(row(LOCAL));
        paused.append(rows,null);
        JSONObject inventory=new JSONObject().put("items",rows).put("connected",true);
        Set<Long> clear=WorkshopInstall.pausedOnlyCards(inventory);
        check(clear.equals(Collections.singleton(OTHER)));
        check(WorkshopInstall.pausedOnlyCards(inventory.put("connected",false)).isEmpty());
        JSONArray single=new JSONArray().put(row(LOCAL));
        paused.append(single,Collections.singleton(LOCAL));
        check(WorkshopInstall.pausedOnlyCards(inventory.put("connected",true).put("items",single)).isEmpty());
        for(long id:new long[]{LOCAL,OTHER}){
            paused.forget(id);
            if(clear.contains(id))WorkshopInstall.forget(root,id);
        }
        JSONObject remaining=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0);
        check(remaining.getJSONObject("owners").length()==1&&local.equals(remaining.getJSONObject("owners").get(SOURCE)));
        check(remaining.getJSONObject("versions").getJSONObject(SOURCE).getInt("卡面")==2);
        WorkshopInstall.forget(root,0);
        Files.delete(new File(root,"disabled-mods-v1").toPath());
        Files.delete(root.toPath());
        System.out.println("PASS Android local owner mapping, mixed versions, single and batch paused deletion, disconnected inventory");
    }
}
