package com.atelier.android;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import org.json.*;

/** Older Android MOD ZIPs stored only dat paths. Resolve against a known index, never guess a file. */
final class LegacyCardPack {
    private static final Pattern DATA=Pattern.compile("dat/([A-Za-z0-9]{2})/([A-Za-z0-9]{16,128})");
    private static final Pattern CARD=Pattern.compile("(?:Assets/_Wizard2Resources/Card/Textures/|Card/Header/log_|Card/Materials(?:Low)?/|Card/IconCrest/CRT_|UI/Emblem/utx_tex_em_)([0-9]{9})(?:_front|_back|(?:_[0-9]+)?_M)?");
    private static final Pattern SOUND=Pattern.compile("sound/Android/d/[^/]+/dx_([0-9]{8,9})[.]pck");
    private static long owner(MasterTable master,String path)throws IOException{
        Matcher sound=SOUND.matcher(path),card=CARD.matcher(path);
        if(sound.matches()){
            String id=sound.group(1);
            for(Map.Entry<Long,String> e:master.voices.entrySet()){
                if(id.equals(e.getValue())||("dx_"+id).equals(e.getValue())){
                    long owner=master.modOwner(e.getKey());
                    if(master.cardKeys.containsKey(owner))return owner;
                }
            }
            long owner=master.modOwner(Long.parseLong(id.substring(0,8)));
            if(master.cardKeys.containsKey(owner))return owner;
        }else if(card.matches()){
            String id=card.group(1);
            long primary=Long.parseLong(id.substring(0,7)+"0");
            if(master.cardKeys.containsKey(primary)&&master.artwork.getOrDefault(primary,"").startsWith(id.substring(0,7)))
                return master.modOwner(primary);
            for(long key:master.cardKeys.keySet()){
                String art=master.artwork.get(key);
                if(id.equals(art)||id.equals(master.premiumArt.get(art))||
                        master.styleArt.getOrDefault(key,Collections.emptyList()).contains(id))return master.modOwner(key);
            }
        }
        throw new IOException("旧包中的卡牌与当前索引无法对应："+path);
    }
    private static String text(ZipFile zip,String member,int limit)throws IOException{
        ZipEntry e=zip.getEntry(member);
        if(e==null||e.getSize()<0||e.getSize()>limit)throw new IOException("旧包清单无效");
        byte[] b=new byte[(int)e.getSize()];
        try(DataInputStream in=new DataInputStream(zip.getInputStream(e))){
            in.readFully(b);
            if(in.read()!=-1)throw new IOException("旧包清单长度异常");
        }
        return new String(b,java.nio.charset.StandardCharsets.UTF_8);
    }
    static JSONObject read(ZipFile zip,InputStream history,Map<String,? extends LeaderEngine.Entry> current,
                           MasterTable master)throws Exception{
        JSONObject raw=new JSONObject(text(zip,"manifest.json",8*1024*1024));
        JSONArray files=raw.optJSONArray("textures");
        if(files==null||files.length()==0)return null;
        if(raw.optBoolean("original"))throw new IOException("请选择模组 ZIP，不能将原件还原包作为模组导入");
        JSONObject portable=raw.optJSONObject("androidResources");
        if(files.length()>10000)throw new IOException("旧模组资源过多");
        Set<String> required=new LinkedHashSet<>();
        for(int i=0;i<files.length();i++){
            Matcher m=DATA.matcher(files.getString(i));
            if(!m.matches()||!m.group(2).startsWith(m.group(1))||!required.add(m.group(2)))
                throw new IOException("旧模组路径无效或重复");
        }
        Map<String,LeaderEngine.Entry> resolved=new HashMap<>();
        for(LeaderEngine.Entry a:current.values())if(required.contains(a.hash))resolved.put(a.hash,a);
        if(portable!=null)for(String h:required){
            JSONObject row=portable.getJSONObject(h);
            LeaderEngine.Entry source=new LeaderEngine.Entry(row.getString("name"),h,Long.parseLong(row.getString("seed")));
            if(resolved.containsKey(h)&&(!resolved.get(h).path.equals(source.path)||resolved.get(h).seed!=source.seed))
                throw new IOException("模组的资源名与索引不符");
            resolved.put(h,source);
        }
        if(resolved.size()<required.size()){
            try(BufferedReader input=new BufferedReader(new InputStreamReader(new GZIPInputStream(history),"UTF-8"))){
                for(String line;(line=input.readLine())!=null;){
                    int tab=line.indexOf('\t');
                    if(tab<=0)continue;
                    String h=line.substring(0,tab);
                    if(!required.contains(h)||resolved.containsKey(h))continue;
                    int next=line.indexOf('\t',tab+1);
                    resolved.put(h,new LeaderEngine.Entry(line.substring(next+1),h,Long.parseLong(line.substring(tab+1,next))));
                    if(resolved.size()==required.size())break;
                }
            }
        }
        if(resolved.size()!=required.size())throw new IOException("有 "+(required.size()-resolved.size())+
                " 项旧资源无法对应当前卡牌。已取消整包导入，请从原设备的模组管理器重新导出。");
        JSONArray rows=new JSONArray();
        long total=0;
        for(String hash:required){
            LeaderEngine.Entry a=resolved.get(hash);
            if(!current.containsKey(a.path))throw new IOException("当前版本缺少旧包资源："+a.path);
            String name="dat/"+hash.substring(0,2)+"/"+hash;
            ZipEntry item=zip.getEntry(name);
            if(item==null||item.getSize()<1||item.getSize()>VoiceBankFile.LIMIT||(total+=item.getSize())>2147483648L)
                throw new IOException("旧模组缺少资源或文件过大");
            String sha=PausedMods.digest(zip.getInputStream(item));
            if(portable!=null&&!sha.equals(portable.getJSONObject(hash).getString("sha256")))throw new IOException("卡牌模组校验失败");
            rows.put(new JSONObject().put("name",a.path).put("seed",Long.toString(a.seed))
                    .put("owner",Long.toString(owner(master,a.path))).put("file",name).put("sha256",sha));
        }
        JSONObject names=new JSONObject();
        if(zip.getEntry("manifest")!=null){
            JSONArray items=new JSONArray(text(zip,"manifest",8*1024*1024));
            if(items.length()>10000)throw new IOException("旧模组条目过多");
            for(int i=0;i<items.length();i++){
                JSONObject row=items.getJSONObject(i);
                String kind=row.getString("kind");
                if(!"Master/mastermemory.bytes".equals(row.optString("name")))throw new IOException("旧模组包含未识别的资源");
                if("summon-name".equals(kind)&&row.getLong("owner")==10734120)continue;
                if(!"card-name".equals(kind)||!master.cardKeys.containsKey(row.getLong("owner")))
                    throw new IOException("旧模组包含未识别的文本");
                Object value=new JSONTokener(text(zip,Integer.toString(i),4096)).nextValue();
                if(!(value instanceof String))throw new IOException("旧卡名格式错误");
                names.put(Long.toString(row.getLong("owner")),value);
            }
        }
        // A raw legacy master is a complete, outdated catalogue and must never be restored wholesale.
        return new JSONObject().put("format","atelier-android").put("schema",1).put("resources",rows)
                .put("edits",new JSONObject().put("names",names).put("fields",new JSONObject()));
    }
}
