package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Build an Android overlay from active, selected edits. Never copy the entire live master. */
final class DatArchive {
    interface Reader { InputStream open(String path)throws Exception; }
    interface Leaders { byte[] replay(byte[] master,JSONObject edits)throws Exception; }
    private final Map<String,? extends LeaderEngine.Entry> assets;
    private final MasterTable catalog;
    private final CardBackups originals;
    private final AppliedResources applied;
    private final Reader live;
    private final Leaders leaders;

    DatArchive(Map<String,? extends LeaderEngine.Entry> assets,MasterTable catalog,
               CardBackups originals,AppliedResources applied,Reader live,Leaders leaders){
        this.assets=assets;this.catalog=catalog;this.originals=originals;
        this.applied=applied;this.live=live;this.leaders=leaders;
    }

    private static void entry(ZipOutputStream out,Set<String> hashes,String hash)throws IOException{
        if(!hash.matches("[A-Za-z0-9]{16,128}")||!hashes.add(hash.toLowerCase(Locale.ROOT)))
            throw new IOException("资源文件名无效或重复，请分开导出");
        out.putNextEntry(new ZipEntry("dat/"+hash.substring(0,2)+"/"+hash));
    }

    private boolean resource(ZipOutputStream out,Set<String> hashes,File folder,String path,
                             JSONObject row,String masterHash)throws Exception{
        LeaderEngine.Entry asset=assets.get(path);
        if(asset==null||asset.hash.equals(masterHash)||asset.seed!=Long.parseLong(row.getString("seed")))
            throw new IOException("模组与当前游戏版本不一致，请重新应用后导出");
        File file=applied.blob(row);
        String digest=row.getString("sha256");
        if(!digest.equals(PausedMods.digest(new FileInputStream(file)))||
                !digest.equals(PausedMods.digest(live.open(path))))
            throw new IOException("模组资源已发生变化，请重新读取游戏并检查模组是否生效");
        if(!path.startsWith("sound/")){
            entry(out,hashes,asset.hash);Files.copy(file.toPath(),out);out.closeEntry();
            return true;
        }
        File original=originals.originalFile(asset.hash);
        if(!original.isFile())throw new IOException("缺少当前版本的原始语音包，请先恢复原件备份");
        JSONArray media=row.optJSONArray("media");
        Set<Long> ids=new LinkedHashSet<>();
        if(media==null)ids.addAll(VoiceBankFile.changes(original,file));
        else for(int i=0;i<media.length();i++)ids.add(media.getLong(i));
        if(ids.isEmpty())return false;
        File bank=File.createTempFile("dat-voice-",".pck",folder);
        try{
            VoiceBankFile.merge(original,file,ids,bank);
            entry(out,hashes,asset.hash);Files.copy(bank.toPath(),out);out.closeEntry();
        }finally{bank.delete();}
        return true;
    }

    private boolean leaderFiles(ZipOutputStream out,Set<String> hashes,long owner,int id)throws Exception{
        Set<String> owned=originals.hashes(owner);
        boolean added=false;
        for(LeaderEngine.Entry asset:assets.values()){
            if(!owned.contains(asset.hash))continue;
            if(!LeaderEngine.ownedArtwork(asset.path,id)&&!(asset.path.startsWith("sound/Android/d/")
                    &&asset.path.endsWith("/dx_btl_"+id+".pck")))continue;
            if(PausedMods.digest(live.open(asset.path)).equals(PausedMods.digest(originals.open(asset.hash))))continue;
            entry(out,hashes,asset.hash);
            try(InputStream source=live.open(asset.path)){
                byte[] buffer=new byte[65536];int n;
                while((n=source.read(buffer))!=-1)out.write(buffer,0,n);
            }
            out.closeEntry();added=true;
        }
        return added;
    }

    private void writeMaster(ZipOutputStream out,Set<String> hashes,String hash,JSONObject edits,
                             Set<Long> selection,Set<Long> included)throws Exception{
        JSONObject names=edits.getJSONObject("names"),fields=edits.getJSONObject("fields");
        JSONObject homes=edits.getJSONObject("homes"),records=edits.getJSONObject("leaders");
        int count=names.length()+fields.length()+homes.length();
        if(count==0&&records.length()==0)return;
        if(!originals.contains(hash))throw new IOException("缺少此版本的原始主数据，无法单独打包所选修改");
        byte[] base=originals.read(hash),merged=base;
        if(count>0){
            MasterTable next=new MasterTable(base);
            MasterTable source=homes.length()==0?next:new MasterTable(base);
            if(EditJournal.replay(edits,next,source)!=count)
                throw new IOException("部分修改在本版本中没有对应资源，请检查并重新应用后导出");
            merged=next.encode();
            for(Iterator<String> it=names.keys();it.hasNext();)included.add(catalog.modOwner(Long.parseLong(it.next())));
            for(Iterator<String> it=homes.keys();it.hasNext();)included.add(-Long.parseLong(it.next()));
            if(fields.length()>0)for(long owner:selection)if(owner>0)
                for(long id:catalog.ownedFieldsFor(owner))if(fields.has(Long.toString(id))){included.add(owner);break;}
        }
        if(records.length()>0){
            merged=leaders.replay(merged,edits);
            for(Iterator<String> it=records.keys();it.hasNext();)included.add(LeaderEngine.owner(Integer.parseInt(it.next())));
        }
        if(!Arrays.equals(merged,base)){
            entry(out,hashes,hash);out.write(merged);out.closeEntry();
        }
    }

    int write(File destination,Set<Long> selection,JSONObject journal)throws Exception{
        LeaderEngine.Entry main=assets.get(LeaderEngine.MASTER);
        if(main==null||selection.isEmpty())throw new IOException("请先读取游戏并选择模组");
        JSONObject stored=applied.index(),edits=EditJournal.selected(journal,catalog,selection,false);
        JSONObject records=new JSONObject();
        edits.put("leaders",records);
        Set<Long> included=new HashSet<>();
        Set<String> hashes=new HashSet<>();
        try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(destination)))){
            out.setLevel(Deflater.BEST_SPEED);
            for(Iterator<String> it=stored.keys();it.hasNext();){
                String name=it.next();JSONObject row=stored.getJSONObject(name);
                long owner=catalog.modOwner(row.getLong("owner"));
                if(selection.contains(owner)&&resource(out,hashes,destination.getParentFile(),name,row,main.hash))
                    included.add(owner);
            }
            for(long owner:selection){
                int id=LeaderEngine.id(owner);
                if(id==0)continue;
                String key=Integer.toString(id);
                JSONObject record=journal.getJSONObject("leaders").getJSONObject(key);
                if(leaderFiles(out,hashes,owner,id))included.add(owner);
                if(originals.hashes(owner).contains(main.hash))records.put(key,record);
            }
            // Some home swaps have no text slots and only change the visual asset.
            JSONObject homes=edits.getJSONObject("homes");
            for(long owner:selection)if(owner<0&&owner>-1000000000L&&homes.has(Long.toString(-owner))
                    &&!originals.hashes(owner).contains(main.hash))homes.remove(Long.toString(-owner));
            writeMaster(out,hashes,main.hash,edits,selection,included);
            if(hashes.isEmpty()||!included.containsAll(selection))
                throw new IOException("部分所选模组没有可导出的生效资源，请刷新列表并确认已启用");
        }
        return hashes.size();
    }
}
