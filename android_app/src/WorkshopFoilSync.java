package com.atelier.android;

import java.io.IOException;
import java.util.*;
import java.util.function.Function;
import org.json.JSONObject;

/** Material mirrors are local side effects of an image edit, never new workshop selections. */
final class WorkshopFoilSync {
    private static final String FACE=CardArtTargets.FACE;

    // An unselected printing can share either resolution of the same material.
    // Only a one-to-one mapping is safe to rebind when the user changes a face.
    static Map<String,String> materialOwners(Collection<String> prints,Function<String,String> premium){
        Map<String,String> result=new HashMap<>();
        for(String art:prints){
            String material=premium.apply(art);
            String previous=result.put(material,art);
            if(previous!=null&&!art.equals(previous))result.put(material,"");
        }
        return result;
    }

    static Map<String,String> targets(Map<String,Long> prepared,JSONObject active,
                                      Function<String,String> premium,Function<Long,Collection<String>> prints)throws IOException{
        Map<String,String> result=new LinkedHashMap<>();
        Map<Long,Map<String,String>> byOwner=new HashMap<>();
        for(Map.Entry<String,Long> item:prepared.entrySet()){
            String face=item.getKey();
            if(!face.startsWith(FACE)||item.getValue()<=0)continue;
            String art=face.substring(FACE.length());
            if(!art.matches("[0-9]{7,12}"))continue; // _front/_back use layerCopies.
            String high=premium.apply(art);
            Map<String,String> owners=byOwner.computeIfAbsent(item.getValue(),id->materialOwners(prints.apply(id),premium));
            if(!art.equals(owners.get(high)))continue;
            for(String name:new String[]{high,high.replace("Materials/","MaterialsLow/")}){
                if(prepared.containsKey(name))continue; // Explicit incoming effect wins.
                JSONObject saved=active.optJSONObject(name);
                if(saved==null||saved.optLong("owner",-1)!=item.getValue())continue;
                if(result.put(name,face)!=null)throw new IOException("多张卡面关联同一闪卡材质，请分开导入");
            }
        }
        return result;
    }
}
