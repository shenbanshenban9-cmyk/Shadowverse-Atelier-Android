package com.atelier.android;

import java.io.IOException;
import java.util.*;
import org.json.*;

/** The full membership is checked against the source ZIP, the selection against the converted data. */
final class WorkshopSelection {
    static final Set<String> PARTS=Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "卡面","横幅","纹章与信仰","卡名","战场取景","语音","闪卡","召唤物")));
    final List<String> members;
    final Set<String> selected=new LinkedHashSet<>();
    private final Map<String,Set<String>> requested=new HashMap<>(),converted=new HashMap<>();
    private final String id;
    private final int version;

    WorkshopSelection(JSONObject request)throws IOException{
        members=WorkshopPackage.ids(request,false);
        id=request.optString("id");
        Object value=request.opt("modVersion");
        version=request.optInt("modVersion",1);
        if(request.has("id")&&!id.matches("[a-f0-9]{32}")||request.has("modVersion")&&
            (!(value instanceof Integer||value instanceof Long)||version<1||version!=((Number)value).longValue()))
            throw new IOException("作品编号或版本无效，请刷新后重试");
        if(!request.has("selection")){
            selected.addAll(members);
            return;
        }
        JSONObject selection=request.optJSONObject("selection");
        if(selection==null||selection.length()==0)throw new IOException("请至少选择一张卡牌");
        for(String member:members)if(selection.has(member)){
            JSONArray names=selection.optJSONArray(member);
            if(names==null||names.length()==0||names.length()>PARTS.size())throw new IOException("请选择卡牌 "+member+" 的改动项");
            Set<String> parts=new LinkedHashSet<>();
            for(int i=0;i<names.length();i++){
                String name=names.optString(i);
                if(!PARTS.contains(name)||!parts.add(name))throw new IOException("所选改动项无效或重复");
            }
            selected.add(member);
            requested.put(member,parts);
        }
        if(selected.size()!=selection.length())throw new IOException("所选卡牌不属于此作品，请刷新后重试");
    }

    static String imagePart(String path){
        if(path.startsWith("Card/Header/"))return "横幅";
        if(path.startsWith("Card/IconCrest/")||path.startsWith("UI/Emblem/"))return "纹章与信仰";
        return "卡面";
    }

    boolean wants(String member,String part){
        return selected.contains(member)&&(requested.isEmpty()||requested.get(member).contains(part));
    }
    boolean take(String member,String part){
        if(!wants(member,part))return false;
        converted.computeIfAbsent(member,k->new LinkedHashSet<>()).add(part);
        return true;
    }

    JSONObject receipt(Map<String,Long> owners)throws Exception{
        JSONObject cards=new JSONObject();
        for(String member:selected){
            Set<String> parts=converted.get(member);
            if(parts==null||!requested.isEmpty()&&!parts.equals(requested.get(member)))
                throw new IOException("卡牌 "+member+" 的所选改动与下载内容不一致，请刷新后重试");
            cards.put(owners.get(member).toString(),new JSONObject().put("cardId",member).put("parts",new JSONArray(parts)));
        }
        return id.isEmpty()?null:new JSONObject().put("id",id).put("modVersion",version).put("cards",cards);
    }
}
