package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Classify a saved edit against the current catalogue before changing the shelf.
 * A matching logical path is not proof that an old backup can still be installed. */
final class CardShelf {
    private CardShelf(){}
    static final class Conflict extends IOException {
        Conflict(String name){
            super("无法确认当前文件或原件，已保留游戏文件。请在模组管理器中单独卸载此卡，选择保留文件并解除旧记录。\n"+name);
        }
    }
    static final class Check {
        final String current,baseline;
        final boolean detached;
        Check(String current,String baseline,boolean detached){
            this.current=current;this.baseline=baseline;this.detached=detached;
        }
    }
    static boolean matches(JSONObject saved,String target,long seed)throws Exception{
        String old=saved.optString("gameHash","");
        return (old.isEmpty()||old.equals(target))&&(!saved.has("seed")||Long.toString(seed).equals(saved.getString("seed")));
    }
    static Check inspect(String name,JSONObject saved,String target,long seed,InputStream disk,
                         CardBackups backups)throws Exception{
        if(target==null)return new Check("","",true); // Path removed from the active catalogue.
        HomeRecovery.Signature live=new HomeRecovery.Signature(disk);
        boolean same=matches(saved,target,seed);
        boolean contentId=!name.startsWith("sound/")&&live.content.equals(target);
        // A backup taken during *this* import may contain an unrelated edit. Never
        // infer that the file is original solely because it matches that copy.
        String recorded=saved.optString("cardOriginal","");
        if(contentId||same&&live.sha.equals(recorded))
            return new Check(live.sha,"",true);
        if(same&&live.sha.equals(saved.getString("sha256"))&&backups.contains(target)){
            String original=PausedMods.digest(backups.open(target));
            if((recorded.isEmpty()||recorded.equals(original))&&!original.equals(live.sha))
                return new Check(live.sha,original,false);
        }
        throw new Conflict(name);
    }
    static void append(JSONObject pack,JSONObject entry,String name,String hash,Check check)throws Exception{
        JSONObject copy=new JSONObject(entry.toString()).put("name",name)
            .put("target",check.detached?entry.optString("gameHash",""):hash).put("baseline",check.baseline);
        if(check.detached){
            pack.put("detached",true);
            copy.put("detached",true);
        }
        pack.getJSONArray("resources").put(copy);
    }
    static void exportVersion(File dir,JSONObject pack,OutputStream stream)throws Exception{
        try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(stream))){
            JSONArray rows=pack.getJSONArray("resources"),items=new JSONArray();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                File blob=PausedMods.blob(dir,i);
                if(!blob.isFile()||Files.isSymbolicLink(blob.toPath())
                        ||!row.getString("sha256").equals(PausedMods.digest(new FileInputStream(blob))))
                    throw new IOException("存档文件校验失败，未导出");
                String member="resources/"+i;
                JSONObject item=new JSONObject().put("file",member);
                for(String field:new String[]{"name","seed","owner","sha256","media"})
                    if(row.has(field))item.put(field,row.get(field));
                items.put(item);
                zip.putNextEntry(new ZipEntry(member));
                Files.copy(blob.toPath(),zip);zip.closeEntry();
            }
            JSONObject manifest=new JSONObject().put("format","atelier-android").put("schema",1)
                .put("version","1.1").put("edits",new JSONObject(pack.getJSONObject("edits").toString()).put("schema",1))
                .put("resources",items);
            zip.putNextEntry(new ZipEntry("atelier-android.json"));
            zip.write(manifest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
        }
    }
}
