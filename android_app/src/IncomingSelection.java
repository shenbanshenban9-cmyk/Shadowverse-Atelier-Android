package com.atelier.android;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Keep related images, audio tracks and master edits together by mod owner. */
final class IncomingSelection {
    final JSONObject selected,remaining;
    private final Set<String> owners=new LinkedHashSet<>();
    private final Set<String> wanted=new LinkedHashSet<>();
    private static String owner(long key){
        if(LeaderEngine.id(key)>0)return "leaders-"+LeaderEngine.id(key);
        return key<=-1000000000L?"stages-"+(-1000000000L-key):key<0?"homes-"+(-key):"cards-"+key;
    }
    IncomingSelection(JSONObject m,String keys)throws Exception{
        JSONArray a=new JSONArray(keys);
        for(int i=0;i<a.length();i++)wanted.add(a.getString(i));
        if(wanted.isEmpty())throw new IOException("请先选择模组");
        selected=filter(m,true);
        if(!owners.containsAll(wanted))throw new IOException("列表已变化，请刷新后重试");
        remaining=owners.size()>wanted.size()?filter(m,false):null;
    }
    private boolean keep(String key,boolean take){owners.add(key);return wanted.contains(key)==take;}
    private JSONObject filter(JSONObject m,boolean take)throws Exception{
        JSONObject out=new JSONObject(m.toString()),edits=out.getJSONObject("edits");
        JSONArray src=m.getJSONArray("resources"),dst=new JSONArray();
        for(int i=0;i<src.length();i++){
            JSONObject row=src.getJSONObject(i);
            if(keep(owner(row.getLong("owner")),take))dst.put(row);
        }
        out.put("resources",dst);
        for(String type:new String[]{"names","stages","homes"}){
            JSONObject values=edits.getJSONObject(type);
            String prefix=type.equals("names")?"cards-":type+"-";
            for(Iterator<String> it=values.keys();it.hasNext();)if(!keep(prefix+it.next(),take))it.remove();
        }
        JSONObject fields=out.optJSONObject("artFields"),map=out.optJSONObject("fieldOwners");
        if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();){
            String art=it.next();String target=map==null?"":map.optString(art);
            if(target.isEmpty()){
                if(owners.size()!=wanted.size())throw new IOException("旧版传输包缺少取景归属，请全选或重新发送");
                continue;
            }
            if(!keep("cards-"+target,take)){it.remove();map.remove(art);}
        }
        if(edits.getJSONObject("fields").length()!=0)throw new IOException("不支持的跨端取景格式");
        JSONObject receipt=out.optJSONObject("workshopReceipt");
        if(out.optBoolean("workshop")&&receipt!=null){
            JSONObject cards=receipt.getJSONObject("cards");
            for(Iterator<String> it=cards.keys();it.hasNext();){
                String key="cards-"+it.next();
                if(!owners.contains(key)||wanted.contains(key)!=take)it.remove();
            }
        }
        out.put("count",take?wanted.size():owners.size()-wanted.size());
        return out;
    }
    void saveRemainder(ZipFile source,File file)throws Exception{
        Set<String> paths=new LinkedHashSet<>();JSONArray rows=remaining.getJSONArray("resources");
        for(int i=0;i<rows.length();i++)paths.add(rows.getJSONObject(i).getString("file"));
        for(Iterator<String> it=remaining.getJSONObject("edits").getJSONObject("stages").keys();it.hasNext();){
            String key=it.next();
            paths.add("stages/"+key+".png");
            String preview="stages/"+key+"-preview.png";
            if(source.getEntry(preview)!=null)paths.add(preview);
        }
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(file))){
            byte[] buf=new byte[65536];long total=0;
            for(String path:paths){
                ZipEntry entry=source.getEntry(path);
                if(!path.matches("payload/[0-9]+|stages/[0-9]+(-preview)?[.]png")||entry==null||entry.getSize()<0||entry.getSize()>192L*1024*1024)throw new IOException("模组内容无效");
                zip.putNextEntry(new ZipEntry(path));
                try(InputStream in=source.getInputStream(entry)){
                    int n;while((n=in.read(buf))!=-1){total+=n;if(total>2147483648L)throw new IOException("模组过大");zip.write(buf,0,n);}
                }
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("atelier-android.json"));zip.write(remaining.toString().getBytes("UTF-8"));zip.closeEntry();
        }
    }
}
