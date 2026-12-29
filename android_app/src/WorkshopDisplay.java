package com.atelier.android;

import java.util.*;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Local WebView image addresses only. No file reads or network requests while collecting these slots. */
final class WorkshopDisplay {
    interface Coordinates { float[] get(String art,boolean original)throws IOException; }
    static final String FACE="Assets/_Wizard2Resources/Card/Textures/";
    private static final String HEADER="Card/Header/log_";
    private static final String THUMB="https://atelier.invalid/thumb/",ORIGINAL="https://atelier.invalid/original/";
    private static final String[] FRAMES={"","follower","amulet","amulet","spell"};
    private static final String[] RARITIES={"","bronze","silver","gold","legend"};
    private final Set<String> paths;
    private final Set<String> modified;
    private final JSONArray visuals=new JSONArray(),fields=new JSONArray(),frames=new JSONArray();
    private final Set<String> icons=new LinkedHashSet<>();
    private int variant;
    private WorkshopDisplay(Set<String> paths,Set<String> modified){this.paths=paths;this.modified=modified;}

    private void append(String kind,String art,String path,boolean layered)throws JSONException{
        if(!paths.contains(path))return;
        String suffix=path+(layered?"?layers=1":"");
        JSONObject item=new JSONObject().put("kind",kind).put("art",art).put("variant",variant)
            .put("original",ORIGINAL+suffix).put("current",THUMB+suffix);
        if(modified!=null)item.put("modified",modified.contains(path)||
            layered&&modified.contains(FACE+art+"_front"));
        visuals.put(item);
    }
    private void face(String kind,String art)throws JSONException{
        String path=FACE+art;
        if(paths.contains(path))append(kind,art,path,false);
        else if(paths.contains(path+"_front")&&paths.contains(path+"_back"))append(kind,art,path+"_back",true);
        else append(kind,art,"Card/Materials/"+art+"_M",false);
    }
    private Map<String,Integer> symbolTypes;
    private Integer baseSymbol;
    private void symbol(String art,Integer type)throws JSONException{
        if(type==null||!icons.add(art))return;
        append(type==7?"faith":"emblem",art,"Card/IconCrest/CRT_"+art,false);
    }
    private static boolean hasFace(Set<String> paths,String art){
        return paths.contains(FACE+art)||paths.contains("Card/Materials/"+art+"_M")||
            paths.contains(FACE+art+"_front")&&paths.contains(FACE+art+"_back");
    }
    // Keep the existing group numbers, including gaps. Old PC files have only this number.
    static Map<Integer,String> groups(Set<String> paths,String base,Collection<String> styles){
        Map<Integer,String> groups=new LinkedHashMap<>();
        groups.put(0,base);
        if(base.length()<2)return groups;
        String prefix=base.substring(0,base.length()-2);
        boolean pair=paths.contains(HEADER+prefix+"01");
        int last=0;
        for(int suffix=2;suffix<100;suffix+=2){
            String art=prefix+(suffix<10?"0":"")+suffix;
            if(!paths.contains(HEADER+art)||!hasFace(paths,art)||art.equals(base))continue;
            if(pair&&!paths.contains(HEADER+prefix+(suffix<10?"0":"")+(suffix+1)))continue;
            last=suffix/2;
            groups.put(last,art);
        }
        for(String art:styles)if(art!=null&&art.matches("[0-9]{7,12}")&&!groups.containsValue(art))groups.put(++last,art);
        return groups;
    }
    private static void coords(JSONObject view,String key,String art,Coordinates source,boolean original)throws JSONException{
        try{
            float[] values=source.get(art,original);
            if(values==null||values.length!=12)return;
            JSONArray numbers=new JSONArray();
            for(int i=0;i<values.length;i++){
                float value=values[i];
                if(!Float.isFinite(value)||Math.abs(value)>10||i%4<2&&value<=0)return;
                numbers.put((double)value);
            }
            view.put(key,numbers);
        }catch(IOException ignored){} // Missing framing must not hide an otherwise valid painting.
    }
    private void group(int group,String before,String after,Coordinates source)throws JSONException{
        variant=group;
        face("before",before);
        if(after!=null)face("after",after);
        append("header",before,HEADER+before,false);
        if(after!=null)append("headerAfter",after,HEADER+after,false);
        symbol(before,symbolTypes.getOrDefault(before,baseSymbol));
        if(source!=null){
            JSONObject row=new JSONObject().put("group",group).put("art",before).put("before",before).put("after",after);
            coords(row,"values",before,source,false);
            coords(row,"defaults",before,source,true);
            fields.put(row);
        }
    }
    static JSONObject collect(Set<String> paths,String base,String evolved,Map<String,Integer> kinds,int type,int rarity,
                              Collection<String> styles,Set<String> modified,Coordinates source)throws JSONException{
        WorkshopDisplay display=new WorkshopDisplay(paths,modified);
        display.symbolTypes=kinds;
        display.baseSymbol=kinds.get(base);
        String frame="";
        if(type>0&&type<FRAMES.length&&rarity>0&&rarity<RARITIES.length){
            String path="UI/Card2D/frame2d_"+FRAMES[type]+"_"+RARITIES[rarity];
            if(paths.contains(path))frame=THUMB+path;
            if(type==1&&source!=null)for(String state:new String[]{"","evol_","super_evol_"}){
                String file="frame2d_field_follower_"+state+RARITIES[rarity];
                JSONObject item=new JSONObject();
                if(paths.contains("Card/Frame/000/TexturesLow/"+file))item.put("frame","https://atelier.invalid/frame/"+file);
                display.frames.put(item);
            }
        }
        if(type!=1||base.equals(evolved))evolved=null;
        if(type==1&&evolved==null&&base.endsWith("00")){
            String after=base.substring(0,base.length()-2)+"01";
            if(paths.contains(HEADER+after))evolved=after;
        }
        for(Map.Entry<Integer,String> pair:groups(paths,base,styles).entrySet()){
            String before=pair.getValue(),after=null;
            if(type==1){
                if(pair.getKey()==0&&evolved!=null)after=evolved;
                else{
                    String next=Long.toString(Long.parseLong(before)+1);
                    if(paths.contains(HEADER+next)||hasFace(paths,next))after=next;
                }
            }
            display.group(pair.getKey(),before,after,type==1?source:null);
        }
        display.variant=0;
        for(Map.Entry<String,Integer> entry:kinds.entrySet())display.symbol(entry.getKey(),entry.getValue());
        JSONObject result=new JSONObject().put("frame",frame).put("visuals",display.visuals);
        if(source!=null&&type==1)result.put("fieldViews",display.fields).put("fieldFrames",display.frames);
        return result;
    }
}
