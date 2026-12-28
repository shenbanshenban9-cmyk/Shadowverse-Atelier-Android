package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Local editor checkpoints, separate from the journal of successfully applied edits. */
final class CardDraft {
    private static final long LIMIT=2*1024*1024;
    private final File file;
    CardDraft(File channel,String index){
        if(!index.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("卡牌草稿索引无效");
        file=new File(channel,"card-draft-"+index+".json");
    }
    boolean exists(){return file.isFile();}
    void clear()throws IOException{Files.deleteIfExists(file.toPath());}
    // Only copy mutable values on the UI thread. MasterTable.bytes is the immutable baseline.
    static JSONObject snapshot(MasterTable table,Set<Long> owners,long selected,int omitted)throws Exception{
        JSONObject names=new JSONObject(),fields=new JSONObject();
        JSONArray cards=new JSONArray();
        for(long id:owners){
            if(!table.cardKeys.containsKey(id))continue;
            String title=table.name(id);
            if(!Objects.equals(title,table.originalLabels.get(table.cardKeys.get(id))))names.put(Long.toString(id),title);
            cards.put(Long.toString(id));
        }
        for(Map.Entry<Long,float[]> field:table.changedResourceFields().entrySet()){
            JSONArray row=new JSONArray();
            for(float n:field.getValue())row.put((double)n);
            fields.put(Long.toString(field.getKey()),row);
        }
        if(cards.length()==0||names.length()+fields.length()==0)return null;
        return new JSONObject().put("schema",1).put("selected",Long.toString(selected)).put("cards",cards)
            .put("names",names).put("fields",fields).put("omitted",omitted);
    }
    void save(JSONObject data,byte[] baseline)throws Exception{
        if(data==null){clear();return;}
        byte[] raw=data.put("master",PausedMods.digest(new ByteArrayInputStream(baseline))).toString().getBytes(StandardCharsets.UTF_8);
        if(raw.length>LIMIT)throw new IOException("草稿数据超过 2 MB");
        File tmp=File.createTempFile("checkpoint-",".tmp",file.getParentFile());
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(raw);out.getFD().sync();}
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{tmp.delete();}
    }
    JSONObject load(byte[] baseline)throws Exception{
        if(Files.isSymbolicLink(file.toPath())||file.length()>LIMIT)throw new IOException("卡牌草稿文件异常");
        JSONObject value=new JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
        if(value.getInt("schema")!=1||!value.getString("master").equals(PausedMods.digest(new ByteArrayInputStream(baseline))))
            throw new IOException("卡牌主数据已变化，为避免覆盖当前修改，未恢复旧草稿");
        return value;
    }
    static MasterTable replay(JSONObject data,MasterTable active,Set<Long> owners)throws Exception{
        MasterTable next=new MasterTable(active.bytes);
        JSONArray cards=data.getJSONArray("cards");
        JSONObject names=data.getJSONObject("names"),fields=data.getJSONObject("fields");
        Set<Long> allowed=new HashSet<>();
        for(int i=0;i<cards.length();i++){
            long id=Long.parseLong(cards.getString(i));
            if(!next.cardKeys.containsKey(id))throw new IOException("草稿中的卡牌已不存在");
            String key=Long.toString(id);
            if(names.has(key))next.rename(id,names.getString(key));
            Set<Long> resources=new HashSet<>(next.ownedFieldsFor(id));
            // Alternate-art framing is keyed by the individual resource, not the base art group.
            for(String art:next.styleArt.getOrDefault(id,Collections.emptyList())){
                Long resource=next.resourceForArt.get(art);
                if(resource!=null)resources.add(resource);
            }
            allowed.addAll(resources);
            if(names.has(key)||resources.stream().anyMatch(r->fields.has(Long.toString(r))))owners.add(id);
        }
        for(Iterator<String> it=fields.keys();it.hasNext();){
            String key=it.next();long resource=Long.parseLong(key);
            JSONArray values=fields.getJSONArray(key);
            if(!allowed.contains(resource)||values.length()!=12)throw new IOException("取景草稿与卡牌不匹配");
            for(int state=0;state<3;state++){
                float[] row=new float[4];
                for(int i=0;i<4;i++)row[i]=(float)values.getDouble(state*4+i);
                if(!Arrays.equals(row,next.resourceField(resource,state,true)))next.setResourceField(resource,state,row);
            }
        }
        if(owners.isEmpty()||(!next.labelsEdited()&&!next.fieldsEdited()))throw new IOException("未找到可恢复的修改");
        return next;
    }
}
