package com.atelier.android;

import java.io.IOException;
import java.util.*;
import org.json.*;

/** A fixed selection from the inventory shown at confirmation time. */
final class ShelfDeletion {
    static final class Item {
        final String key,label;
        final long owner;
        final boolean enabled;
        Item(JSONObject live)throws Exception{
            key=live.getString("key");
            owner=Long.parseLong(live.optString("storedKey",key));
            enabled=live.optBoolean("enabled",true);
            if(owner==0||(!key.equals(Long.toString(owner))&&(enabled||!key.equals("paused-"+owner))))
                throw new IOException("模组编号无效");
            String group=live.getString("group");
            String type=group.equals("cards")?"卡牌":group.equals("stages")?"背景":group.equals("homes")?"主界面":"主战者";
            label=type+" · "+live.getString("id")+"　"+live.getString("name")+(enabled?"":"（已停用）");
        }
    }
    final List<Item> rows=new ArrayList<>();
    final boolean needsGame;
    final String summary;
    ShelfDeletion(JSONArray requested,JSONObject inventory)throws Exception{
        if(inventory.has("error"))throw new IOException(inventory.getString("error"));
        JSONArray all=inventory.getJSONArray("items");
        if(requested.length()<1||requested.length()>all.length())throw new IOException("请选择要删除的模组");
        Map<String,JSONObject> byKey=new HashMap<>();
        for(int i=0;i<all.length();i++){
            JSONObject row=all.getJSONObject(i);
            if(byKey.put(row.getString("key"),row)!=null)throw new IOException("模组编号重复，请刷新后重试");
        }
        int active=0;
        StringBuilder labels=new StringBuilder();
        for(int i=0;i<requested.length();i++){
            JSONObject request=requested.getJSONObject(i),live=byKey.remove(request.getString("key"));
            if(live==null||request.getBoolean("enabled")!=live.optBoolean("enabled",true)||
                    request.optLong("modified",0)!=live.optLong("modified",0))
                throw new IOException("模组列表已变化，请刷新后重试");
            Item item=new Item(live);
            rows.add(item);
            if(item.enabled)active++;
            labels.append("\n").append(item.label);
        }
        needsGame=active>0;
        summary=(needsGame?"请先关闭游戏。已启用的模组将还原为原件。":"")+
            (rows.size()>active?"已停用的模组将删除停用记录。":"")+"保留原始备份。\n"+labels;
    }
}
