package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import org.json.*;

/** Only IDs and locally generated catalogue payloads, never executable files. */
final class LeaderLibrary {
    private static final Pattern PART=Pattern.compile("(?:(?:catalog|library)\\.json|[1-9][0-9]{0,5}(?:\\.json|\\.png|-[01]\\.tex)|Extras/[1-9][0-9]{0,5}/(?:(?:class|vs|lines)\\.json|(?:deck|portrait)\\.png|excite\\.txt|[1-9][0-9]?\\.(?:acb|wem)))");
    private static final long MAX_FILE=96L<<20, MAX_LIBRARY=8L<<30;
    private static String hex(byte[] bytes){
        final String digits="0123456789abcdef";
        StringBuilder result=new StringBuilder(bytes.length*2);
        for(byte b:bytes)result.append(digits.charAt((b&255)>>>4)).append(digits.charAt(b&15));
        return result.toString();
    }
    private static void verifyModel(File stage,int id,Set<String> seen)throws IOException{
        // Stream large skeletons without retaining the entire JSON tree on phones.
        try(android.util.JsonReader reader=new android.util.JsonReader(new InputStreamReader(
                new FileInputStream(new File(stage,id+".json")),StandardCharsets.UTF_8))){
            int pages=0;boolean skeleton=false,atlas=false;
            reader.beginObject();
            while(reader.hasNext()){
                String field=reader.nextName();
                if(field.equals("pages")){
                    reader.beginArray();
                    while(reader.hasNext()){
                        reader.nextString();
                        if(pages>=2||!seen.contains(id+"-"+pages+".tex"))throw new IOException("一代主战者图集不完整 "+id);
                        pages++;
                    }
                    reader.endArray();
                }else if(field.equals("atlas"))atlas=!reader.nextString().isEmpty();
                else{
                    if(field.equals("skeleton"))skeleton=reader.peek()==android.util.JsonToken.BEGIN_OBJECT;
                    reader.skipValue();
                }
            }
            reader.endObject();
            if(pages==0||!skeleton||!atlas)throw new IOException("一代主战者模型不完整 "+id);
        }
    }
    static File location(File base)throws IOException{
        File dest=new File(base,"ClassicLeaders"),prev=new File(base,"ClassicLeaders.previous");
        if(!dest.exists()&&prev.isDirectory()&&!prev.renameTo(dest))throw new IOException("无法恢复上次的一代资源库");
        return dest;
    }
    static synchronized int install(File base,InputStream stream)throws Exception{
        File dest=location(base),prev=new File(base,"ClassicLeaders.previous");
        File stage=Files.createTempDirectory(base.toPath(),"classic-import-").toFile();
        try{
            Set<String> seen=new HashSet<>();
            Map<String,String> hashes=new HashMap<>();
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            long total=0;
            try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(stream))){
                byte[] buffer=new byte[131072];ZipEntry entry;
                while((entry=zip.getNextEntry())!=null){
                    String key=entry.getName();
                    if(!PART.matcher(key).matches()||!seen.add(key)||seen.size()>32001||entry.isDirectory())
                        throw new IOException("资源库含无效路径或重复文件");
                    File file=new File(stage,key);file.getParentFile().mkdirs();
                    long size=0;sha.reset();
                    long limit=key.equals("catalog.json")?1L<<20:key.equals("library.json")?4L<<20:key.endsWith(".json")?32L<<20:MAX_FILE;
                    // ACB is the desktop voice track. Verify it but store only WEM on Android.
                    try(OutputStream out=key.endsWith(".acb")?null:new FileOutputStream(file)){
                        for(int n;(n=zip.read(buffer))!=-1;){
                            size+=n;total+=n;
                            if(size>limit||total>MAX_LIBRARY)throw new IOException("资源库过大");
                            sha.update(buffer,0,n);
                            if(out!=null)out.write(buffer,0,n);
                        }
                    }
                    zip.closeEntry();
                    if(!key.equals("library.json"))hashes.put(key,hex(sha.digest()));
                    if(size==0)throw new IOException("资源库包含空文件");
                    if(key.endsWith(".tex")){
                        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
                            int w=Integer.reverseBytes(in.readInt()),h=Integer.reverseBytes(in.readInt()),format=Integer.reverseBytes(in.readInt());
                            if((w!=2048&&w!=4096)||(h!=2048&&h!=4096)||!Arrays.asList(4,34,48,49).contains(format))
                                throw new IOException("仅支持原生 2048 像素以上的高清图集");
                            long blocks=(((w+3)/4)*((h+3)/4));
                            long required=format==4?4L*w*h:format==49?((w+4)/5)*((h+4)/5)*16L:blocks*16L;
                            if(size<required+12)throw new IOException("一代贴图不完整 "+key);
                        }
                    }
                }
            }
            if(!seen.contains("catalog.json")||!seen.contains("library.json"))throw new IOException("请选择一代主战者资源库 ZIP");
            JSONObject manifest=new JSONObject(new String(Files.readAllBytes(new File(stage,"library.json").toPath()),StandardCharsets.UTF_8));
            JSONObject expected=manifest.getJSONObject("files");
            if(!"atelier-classic-v1".equals(manifest.optString("format"))||expected.length()!=hashes.size())
                throw new IOException("资源清单与 ZIP 不符");
            for(Map.Entry<String,String> item:hashes.entrySet()){
                String key=item.getKey();
                if(!item.getValue().equals(expected.optString(key)))throw new IOException("资源校验失败 "+key);
                if(key.endsWith(".acb")||key.endsWith(".wem")){
                    String peer=key.substring(0,key.length()-3)+(key.endsWith(".acb")?"wem":"acb");
                    if(!seen.contains(peer))throw new IOException("跨平台语音不完整");
                }
            }
            JSONArray rows=new JSONArray(new String(Files.readAllBytes(new File(stage,"catalog.json").toPath()),StandardCharsets.UTF_8));
            Set<Integer> ids=new HashSet<>();
            if(rows.length()==0||rows.length()>1000)throw new IOException("资源库目录无效");
            for(int n=0;n<rows.length();n++){
                JSONObject row=rows.getJSONObject(n);
                // The original catalogue uses 99 for neutral, alongside normalized 0.
                int id=row.getInt("id"),job=row.optInt("job",-1);
                if(id<=0||!ids.add(id)||!seen.contains(id+".json")||!seen.contains(id+".png")||!seen.contains(id+"-0.tex")
                        ||job<0||(job>8&&job!=99)||!row.optBoolean("classic")||row.getString("name").trim().isEmpty())throw new IOException("主战者资源不完整");
                verifyModel(stage,id,seen);
            }
            if(prev.exists())LeaderEngine.erase(prev);
            if(dest.exists()&&!dest.renameTo(prev))throw new IOException("无法保留原资源库");
            if(!stage.renameTo(dest)){
                if(prev.exists()&&!prev.renameTo(dest))throw new IOException("请重启工坊恢复上一版资源库");
                throw new IOException("无法安装一代资源库");
            }
            if(prev.exists())LeaderEngine.erase(prev);
            return rows.length();
        }finally{if(stage.exists())LeaderEngine.erase(stage);}
    }
}
