package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.LongFunction;
import org.json.*;

/** Per-channel ownership of imported card components. Never mark a download as installed. */
final class WorkshopInstall {
    private static final int MAX_BYTES=16<<20;
    private static File file(File directory){return new File(directory,"workshop-installed.json");}

    interface Coordinates {float[] read(long resource,int state)throws IOException;}

    // A name or framing-only update can legitimately produce no changed files.
    // Check every requested value and component before treating it as a successful import.
    static boolean matchesMasterOnly(JSONObject pack,LongFunction<String> title,Coordinates coordinates,String summon)throws Exception{
        if(!pack.optBoolean("workshop")||!pack.has("workshopReceipt")||pack.getJSONArray("resources").length()!=0)return false;
        JSONObject edits=pack.getJSONObject("edits"),names=edits.getJSONObject("names"),fields=edits.getJSONObject("fields");
        if(edits.getJSONObject("homes").length()!=0||edits.getJSONObject("stages").length()!=0)return false;
        JSONObject cards=pack.getJSONObject("workshopReceipt").getJSONObject("cards");
        if(cards.length()==0||cards.length()!=pack.getInt("count")||names.length()+fields.length()==0)return false;
        Set<String> named=new HashSet<>(),framed=new HashSet<>();
        for(Iterator<String> it=names.keys();it.hasNext();){
            String owner=it.next();
            if(!names.getString(owner).trim().equals(title.apply(Long.parseLong(owner))))return false;
            named.add(owner);
        }
        for(Iterator<String> it=fields.keys();it.hasNext();){
            String key=it.next();
            JSONArray values=fields.getJSONArray(key);
            if(values.length()!=12)return false;
            for(int state=0;state<3;state++){
                float[] row=coordinates.read(Long.parseLong(key),state);
                for(int n=0;n<4;n++)if(row[n]!=(float)values.getDouble(state*4+n))return false;
            }
        }
        JSONObject owners=pack.optJSONObject("fieldOwners");
        if(owners!=null)for(Iterator<String> it=owners.keys();it.hasNext();)framed.add(owners.getString(it.next()));
        if(framed.isEmpty()!=(fields.length()==0))return false;
        for(Iterator<String> it=cards.keys();it.hasNext();){
            String owner=it.next();
            JSONArray parts=cards.getJSONObject(owner).getJSONArray("parts");
            if(parts.length()==0)return false;
            for(int i=0;i<parts.length();i++)switch(parts.getString(i)){
                case "卡名":if(!named.remove(owner))return false;break;
                case "战场取景":if(!framed.remove(owner))return false;break;
                case "召唤物":if(!"10734120".equals(owner)||!names.getString(owner).trim().equals(summon))return false;break;
                default:return false;
            }
        }
        return named.isEmpty()&&framed.isEmpty();
    }

    private static JSONObject read(File directory)throws Exception{
        File f=file(directory);
        if(!f.exists())return new JSONObject();
        if(!f.isFile()||f.length()>MAX_BYTES)throw new IOException("模组安装记录异常");
        return new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
    }
    private static void save(File directory,JSONObject data)throws Exception{
        byte[] bytes=data.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES)throw new IOException("模组安装记录过大");
        File temp=File.createTempFile("workshop-installed-",".tmp",directory);
        try{
            Files.write(temp.toPath(),bytes);
            Files.move(temp.toPath(),file(directory).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp.toPath());}
    }

    // Preflight only the filtered inbox members, before preparing any game writes.
    static synchronized void checkVersion(File directory,JSONObject selected)throws Exception{
        merged(directory,selected);
    }

    static synchronized void record(File directory,JSONObject applied)throws Exception{
        JSONObject ledger=merged(directory,applied);
        if(ledger!=null)save(directory,ledger);
    }

    private static JSONObject merged(File directory,JSONObject applied)throws Exception{
        JSONObject receipt=applied.optJSONObject("workshopReceipt");
        if(!applied.optBoolean("workshop")||receipt==null)return null;
        String id=receipt.getString("id");
        int version=receipt.getInt("modVersion");
        JSONObject cards=receipt.getJSONObject("cards");
        if(!id.matches("[a-f0-9]{32}")||version<1||cards.length()!=applied.getInt("count"))
            throw new IOException("模组安装来源不完整");
        JSONObject ledger=read(directory);
        for(Iterator<String> it=cards.keys();it.hasNext();){
            String owner=it.next();
            JSONObject card=cards.getJSONObject(owner);
            String source=card.getString("cardId");
            JSONArray parts=card.getJSONArray("parts");
            if(!owner.matches("[1-9][0-9]{7}")||!source.matches("[1-9][0-9]{7}")||parts.length()==0)
                throw new IOException("安装记录缺少有效卡牌");
            JSONObject stamp=new JSONObject().put("id",id).put("modVersion",version).put("cardId",source);
            JSONObject entries=ledger.optJSONObject(owner);
            if(entries==null)ledger.put(owner,entries=new JSONObject());
            boolean linkedName=false;
            for(int i=0;i<parts.length();i++){
                String part=parts.getString(i);
                if(!WorkshopSelection.PARTS.contains(part))throw new IOException("安装记录含无效改动项");
                JSONObject old=entries.optJSONObject(part);
                if(old!=null&&id.equals(old.getString("id"))&&old.getInt("modVersion")>version)
                    throw new IOException("卡牌 "+owner+" 的"+part+"已安装更新版本，请重新下载");
                if("卡名".equals(part)&&"10734120".equals(owner))linkedName=true;
            }
            if(linkedName)entries.remove("召唤物");
            for(int i=0;i<parts.length();i++)entries.put(parts.getString(i),stamp);
        }
        return ledger;
    }

    static synchronized JSONObject snapshot(File directory,long owner)throws Exception{
        JSONObject current=read(directory).optJSONObject(Long.toString(owner));
        return current==null?new JSONObject():current;
    }

    // Only a locally captured, verified version may deliberately restore an older receipt.
    // Normal package imports still go through checkVersion/merged.
    static void validateSnapshot(JSONObject entries)throws Exception{
        if(entries==null)return;
        for(Iterator<String> it=entries.keys();it.hasNext();){
            String part=it.next();JSONObject stamp=entries.getJSONObject(part);
            if(!WorkshopSelection.PARTS.contains(part)||!stamp.getString("id").matches("[a-f0-9]{32}")
                ||!stamp.getString("cardId").matches("[1-9][0-9]{7}")||stamp.getInt("modVersion")<1)
                throw new IOException("存档中的模组安装记录无效");
        }
    }
    static synchronized void restore(File directory,long owner,JSONObject entries)throws Exception{
        if(entries==null||owner<=0)return; // Legacy suspensions predate per-snapshot ownership.
        validateSnapshot(entries);
        JSONObject ledger=read(directory);
        if(entries.length()==0)ledger.remove(Long.toString(owner));
        else ledger.put(Long.toString(owner),entries);
        save(directory,ledger);
    }
    static synchronized void forget(File directory,long owner)throws Exception{
        if(owner<0)return;
        if(owner==0){Files.deleteIfExists(file(directory).toPath());return;}
        JSONObject ledger=read(directory);
        if(ledger.remove(Long.toString(owner))!=null)save(directory,ledger);
    }

    // The ledger is per local card, shared by a paused snapshot and any newer active mod.
    static Set<Long> pausedOnlyCards(JSONObject inventory)throws Exception{
        if(inventory.has("error"))throw new IOException(inventory.getString("error"));
        if(!inventory.optBoolean("connected"))return Collections.emptySet();
        JSONArray rows=inventory.getJSONArray("items");
        Set<Long> active=new HashSet<>(),paused=new HashSet<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(!"cards".equals(row.optString("group")))continue;
            if(row.optBoolean("enabled",true))active.add(row.getLong("key"));
            else if(!row.optBoolean("conflict")&&row.getString("key").equals(row.getString("storedKey")))
                paused.add(row.getLong("storedKey"));
        }
        paused.removeAll(active);
        return paused;
    }

    static synchronized JSONObject installed(File directory)throws Exception{
        JSONObject ledger=read(directory);
        Map<String,JSONObject> byWork=new LinkedHashMap<>();
        for(Iterator<String> owners=ledger.keys();owners.hasNext();){
            String owner=owners.next();
            JSONObject entries=ledger.getJSONObject(owner);
            for(Iterator<String> it=entries.keys();it.hasNext();){
                String part=it.next();
                JSONObject stamp=entries.getJSONObject(part);
                String id=stamp.getString("id"),card=stamp.getString("cardId");
                int version=stamp.getInt("modVersion");
                JSONObject item=byWork.get(id);
                if(item==null){
                    item=new JSONObject().put("id",id).put("cardIds",new JSONArray()).put("selection",new JSONObject())
                        .put("versions",new JSONObject()).put("owners",new JSONObject()).put("modVersion",version);
                    byWork.put(id,item);
                }
                JSONObject versions=item.getJSONObject("versions"),selection=item.getJSONObject("selection");
                if(!versions.has(card)){
                    item.getJSONObject("owners").put(card,owner);
                    versions.put(card,new JSONObject());
                    selection.put(card,new JSONArray());
                    item.getJSONArray("cardIds").put(card);
                }
                selection.getJSONArray(card).put(part);
                versions.getJSONObject(card).put(part,version);
                item.put("modVersion",Math.min(item.getInt("modVersion"),version));
            }
        }
        return new JSONObject().put("items",new JSONArray(byWork.values()));
    }
}
