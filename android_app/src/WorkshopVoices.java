package com.atelier.android;

import java.io.*;
import java.util.*;
import org.json.*;

/** Short-lived local audio URLs, scoped to a single workshop WebView. */
final class WorkshopVoices {
    static final String PATH="/workshop-voice/";
    private final Map<String,File> clips=new LinkedHashMap<>();
    private boolean closed;

    interface BankInput { InputStream open(String path)throws IOException; }

    // Group by PCK, not by the display order of available editions. A bank
    // may be shared by the base and alternate art, and groups can have gaps.
    static Map<String,List<Integer>> groupBanks(Map<Integer,String> editions,
                                                java.util.function.Function<String,String> bankForArt){
        Map<String,List<Integer>> result=new LinkedHashMap<>();
        for(Map.Entry<Integer,String> row:editions.entrySet()){
            String bank=bankForArt.apply(row.getValue());
            if(bank!=null)result.computeIfAbsent(bank,k->new ArrayList<>()).add(row.getKey());
        }
        return result;
    }
    // The storage provider may expose only a stream. Bound the copy, parse
    // the directory on disk and discard it before moving to the next bank.
    static JSONArray index(File cache,Map<String,List<Integer>> banks,BankInput source)throws JSONException{
        JSONArray result=new JSONArray();
        int remaining=8192;
        byte[] buffer=new byte[65536];
        for(Map.Entry<String,List<Integer>> row:banks.entrySet()){
            File copy=null;
            try{
                copy=File.createTempFile("workshop-bank-",".pck",cache);
                try(InputStream in=source.open(row.getKey());OutputStream out=new FileOutputStream(copy)){
                    int total=0;
                    for(int n;(n=in.read(buffer))!=-1;){
                        if((total+=n)>VoiceBankFile.LIMIT)throw new IOException("语音包过大");
                        out.write(buffer,0,n);
                    }
                }
                try(VoiceBankFile bank=new VoiceBankFile(copy)){
                    long[][] keys=bank.previewKeys(remaining);
                    remaining-=keys.length;
                    JSONArray pairs=new JSONArray();
                    for(long[] key:keys)pairs.put(new JSONArray().put(key[0]).put(key[1]));
                    result.put(new JSONObject().put("groups",new JSONArray(row.getValue())).put("keys",pairs));
                }
            }catch(IOException|SecurityException ignored){
                // A missing bank must not disable listening or claim a false match.
                return new JSONArray();
            }finally{if(copy!=null)copy.delete();}
        }
        return result;
    }

    // Mirror packPortable's owned sound entries, including non-Japanese and
    // secondary banks. Paths and file references never cross the JS bridge.
    static final class Tracks {
        private final JSONArray visible=new JSONArray();
        private final List<JSONObject> banks=new ArrayList<>();
        private final List<Integer> positions=new ArrayList<>();
        void add(JSONObject entry)throws JSONException{addGroups(entry,null);}
        void addGroups(JSONObject entry,List<Integer> groups)throws JSONException{
            JSONArray media=entry.optJSONArray("media");
            if(media!=null)for(int i=0;i<media.length()&&banks.size()<500;i++){
                String id=media.optString(i);
                if(!id.matches("[0-9]{1,10}")||Long.parseLong(id)>0xffffffffL)continue;
                JSONObject item=new JSONObject().put("index",banks.size()).put("media",id);
                if(groups!=null&&!groups.isEmpty())item.put("variant",groups.get(0)).put("groups",new JSONArray(groups));
                visible.put(item);
                banks.add(entry);
                positions.add(i);
            }
        }
        JSONArray list(){return visible;}
        byte[] clip(AppliedResources store,int index)throws Exception{
            if(index<0||index>=banks.size())throw new IOException("这条语音已变更，请刷新后再试");
            JSONObject entry=banks.get(index);
            return local(store.blob(entry),entry,positions.get(index));
        }
    }
    static byte[] local(File blob,JSONObject entry,int index)throws Exception{
        JSONArray media=entry==null?null:entry.optJSONArray("media");
        if(media==null||index<0||index>=media.length())throw new IOException("这条语音已变更，请刷新后再试");
        try(VoiceBankFile bank=new VoiceBankFile(blob)){
            return bank.previewClip(media.getLong(index),WorkshopHttp.VOICE_LIMIT);
        }
    }
    synchronized String keep(File file)throws IOException{
        if(closed)throw new IOException("预览页面已关闭");
        if(file.length()<4||file.length()>16L*1024*1024)throw new IOException("解码后的语音大小超出限制");
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            if(in.readInt()!=0x4f676753)throw new IOException("语音解码失败");
        }
        if(clips.size()>=4)clips.remove(clips.keySet().iterator().next()).delete();
        String key=UUID.randomUUID().toString().replace("-","");
        clips.put(key,file);
        return "https://atelier.invalid"+PATH+key;
    }
    synchronized InputStream open(String path)throws IOException{
        File clip=path.startsWith(PATH)?clips.get(path.substring(PATH.length())):null;
        if(clip==null)throw new IOException("语音预览已过期");
        return new FileInputStream(clip);
    }
    synchronized void close(){
        closed=true;
        for(File file:clips.values())file.delete();
        clips.clear();
    }
}
