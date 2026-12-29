package com.atelier.android;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import java.util.function.LongFunction;
import org.json.*;

/** Convert one verified workshop download into the ordinary Android inbox format. */
final class WorkshopTransfer {
    interface Target {
        String variant(int group)throws Exception;
        default Set<String> fieldArts(String art)throws Exception{return Collections.singleton(art);}
        String material(String art,String mode)throws Exception;
    }
    private static final long MIB=1024L*1024;
    private static final String ART="[0-9]{7,12}";
    private static final Pattern MATERIAL=Pattern.compile("Card/Materials(Low)?/("+ART+")_M");
    private static final Pattern IMAGE=Pattern.compile("Assets/_Wizard2Resources/Card/Textures/"+ART+
        "(?:_front|_back)?|(?:Card/Header/log_|Card/IconCrest/CRT_|UI/Emblem/utx_tex_em_)"+ART);
    private static final String FACE="Assets/_Wizard2Resources/Card/Textures/";
    private final ZipFile zip;
    private final Map<String,Long> destinations;
    private final Map<String,Target> targets=new HashMap<>();
    private final WorkshopSelection selection;
    private String member,owner;
    private final WorkshopPackage result;
    private final JSONArray changes=new JSONArray();
    private final Map<String,JSONObject> fields=new HashMap<>();
    private final Set<String> files=new HashSet<>(),slots=new HashSet<>();
    private final Map<String,String> titles=new HashMap<>(),summons=new HashMap<>(),claimed=new HashMap<>();
    private final Set<String> visited=new HashSet<>();

    static WorkshopSelection validateRequest(JSONObject p,String region)throws IOException{
        if(!"android".equals(p.optString("targetPlatform"))||!region.equals(p.optString("targetServer")))
            throw new IOException("当前平台或区服已变化，请刷新作品后重试");
        if(!p.optString("platform").matches("pc|android")||!p.optString("server").matches("cn|global"))
            throw new IOException("模组来源无效，请刷新列表");
        return new WorkshopSelection(p);
    }
    static void convert(File source,File output,JSONObject request,String server,long card,Target target)throws Exception{
        convert(source,output,request,server,Collections.singletonMap(request.getString("cardId"),card),id->target);
    }
    static void convert(File source,File output,JSONObject request,String server,Map<String,Long> cards,LongFunction<Target> targets)throws Exception{
        WorkshopSelection selection=validateRequest(request,server);
        if(!cards.keySet().equals(selection.selected)||new HashSet<>(cards.values()).size()!=cards.size())
            throw new IOException("整合包的卡牌编号不完整，或对应同一张本地卡牌");
        boolean pc="pc".equals(request.getString("platform"));
        String from=request.getString("server");
        try(ZipFile zip=new ZipFile(source)){
            if(zip.size()<1||zip.size()>512)throw new IOException("模组文件数量无效");
            long total=0;
            Set<String> seen=new HashSet<>();
            for(Enumeration<? extends ZipEntry> it=zip.entries();it.hasMoreElements();){
                ZipEntry e=it.nextElement();
                if(e.isDirectory()||!seen.add(e.getName())||e.getSize()<0||e.getSize()>(pc?128:64)*MIB||
                   (total+=e.getSize())>256*MIB)throw new IOException("模组资源重复或解压大小超出限制");
            }
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(output)))){
                out.setLevel(Deflater.BEST_SPEED);
                WorkshopTransfer plan=new WorkshopTransfer(zip,out,server,cards,targets,selection);
                if(pc)plan.pc(from);
                else plan.android(source,from);
                if(!seen.equals(plan.files))throw new IOException("模组包含清单外的文件");
                if(!plan.visited.equals(new HashSet<>(selection.members)))throw new IOException("下载文件缺少整合包中的卡牌");
                for(Map.Entry<String,String> e:plan.summons.entrySet())
                    if(!Long.valueOf(e.getKey()).equals(cards.get("10734120"))||!e.getValue().equals(plan.titles.get(e.getKey())))
                        throw new IOException("安卓端无法单独修改召唤物名称，已取消转换");
                plan.result.publishedPlatform=pc?"pc":"android";
                plan.result.publishedServer=from;
                plan.result.finish(plan.changes,selection.receipt(cards));
            }
        }catch(JSONException e){throw new IOException("模组清单不完整或格式已变化",e);}
    }
    private WorkshopTransfer(ZipFile zip,ZipOutputStream out,String server,Map<String,Long> cards,LongFunction<Target> factory,WorkshopSelection selection){
        this.zip=zip;destinations=cards;
        this.selection=selection;
        for(long card:cards.values())targets.put(Long.toString(card),factory.apply(card));
        result=new WorkshopPackage(out,cards.values(),server);
    }
    private void select(String id)throws IOException{
        if(!selection.members.contains(id))throw new IOException("模组包含投稿清单以外的卡牌");
        visited.add(id);
        member=id;
        owner=destinations.containsKey(id)?destinations.get(id).toString():null;
    }
    private ZipEntry entry(String file)throws IOException{
        ZipEntry e=zip.getEntry(file);
        if(e==null||!files.add(file))throw new IOException("模组来源与清单不符，或资源缺失、重复");
        return e;
    }
    private String read(ZipEntry e,int limit)throws IOException{
        if(e.getSize()<=0||e.getSize()>limit)throw new IOException("模组配置大小无效");
        byte[] bytes=new byte[(int)e.getSize()];
        try(DataInputStream input=new DataInputStream(zip.getInputStream(e))){
            input.readFully(bytes);
            if(input.read()!=-1)throw new IOException("模组配置长度无效");
        }
        return new String(bytes,"UTF-8");
    }
    private void slot(String key)throws IOException{
        if(!slots.add(key))throw new IOException("模组含有重复改动："+key);
    }
    private void name(String value)throws Exception{
        slot("card-name/"+owner);
        if(value.trim().isEmpty()||value.length()>60||value.matches("(?s).*[<>『』\\p{Cntrl}].*"))
            throw new IOException("此卡名不符合安卓端的命名要求");
        titles.put(owner,value);
        changes.put(new JSONObject().put("kind","name").put("id",owner).put("title",value));
    }
    private void field(String art,JSONArray values)throws Exception{
        if(art==null||!art.matches(ART)||values.length()!=12)throw new IOException("战场取景参数不完整");
        slot("field/"+art);
        for(int i=0;i<12;i++){
            if(!(values.get(i) instanceof Number)||!(Math.abs(values.getDouble(i))<=10))throw new IOException("战场取景参数无效");
        }
        // A desktop pack can supply one row for the entire group, whereas
        // Android archives often supply one row per linked artwork.
        for(String peer:targets.get(owner).fieldArts(art)){
            JSONObject previous=fields.get(peer);
            if(previous!=null){
                if(!owner.equals(previous.getString("id")))throw new IOException("多张卡牌修改了同一组战场取景");
                JSONArray existing=previous.getJSONArray("values");
                for(int i=0;i<12;i++)if((float)values.getDouble(i)!=(float)existing.getDouble(i))
                    throw new IOException("卡牌 "+owner+" 的关联卡面取景不一致，无法合并");
                continue;
            }
            JSONObject row=new JSONObject().put("kind","field").put("id",owner).put("art",peer).put("values",values);
            fields.put(peer,row);
            changes.put(row);
        }
    }
    private static String trackId(JSONArray tracks,int index)throws Exception{
        Object value=tracks.get(index);
        if(!(value instanceof Integer||value instanceof Long)||tracks.getLong(index)<0||tracks.getLong(index)>0xffffffffL)
            throw new IOException("语音轨道编号无效");
        return tracks.getString(index);
    }
    private static void copy(ZipFile zip,ZipEntry entry,OutputStream out,boolean voice)throws IOException{
        if(entry.getSize()<12)throw new IOException("模组媒体文件不完整");
        try(DataInputStream in=new DataInputStream(zip.getInputStream(entry))){
            byte[] buffer=new byte[65536];
            in.readFully(buffer,0,12);
            if(voice){
                if(!new String(buffer,0,4,"US-ASCII").equals("RIFF")||!new String(buffer,8,4,"US-ASCII").equals("WAVE"))
                    throw new IOException("语音片段格式不受支持");
            }else if(!new String(buffer,0,8,"ISO-8859-1").equals("\u0089PNG\r\n\u001a\n"))
                throw new IOException("卡图应为原尺寸 PNG 文件");
            out.write(buffer,0,12);
            long remaining=entry.getSize()-12;
            for(int n;(n=in.read(buffer))!=-1;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("操作已取消");
                if((remaining-=n)<0)throw new IOException("模组内容长度异常");
                out.write(buffer,0,n);
            }
            if(remaining!=0)throw new IOException("模组资源不完整");
        }
    }
    private void resource(JSONObject row,ZipEntry payload,String expected)throws Exception{
        String kind=row.getString("kind"),name=row.getString("name");
        if(payload!=null&&payload.getSize()>64*MIB)throw new IOException("单项资源超过安卓端的 64 MB 限制");
        if("image".equals(kind)&&IMAGE.matcher(name).matches()){
            slot(name);
        }else if("voice".equals(kind)&&name.matches("sound/Android/d/[A-Za-z()_-]+/dx_[0-9]{6,14}(_[0-9]+)?[.]pck")){
            String media=row.getString("media");
            if(!media.matches("[0-9]{1,10}")||Long.parseLong(media)>0xffffffffL)throw new IOException("语音轨道编号无效");
            slot(name+"/"+Long.parseLong(media));
        }else if("foil".equals(kind)&&MATERIAL.matcher(name).matches()){
            String art=row.optString("art"),mode=row.optString("mode");
            if(!art.matches(ART)||mode.isEmpty())
                throw new IOException("旧版电脑模组缺少可转换的闪卡配方，请作者使用新版工坊重新投稿");
            mode=FoilRecipe.transportMode(mode);
            row.put("mode",mode);
            String local=targets.get(owner).material(art,mode);
            slot(local);
            row.put("name",local);
        }else throw new IOException("不支持此卡牌资源类型，已取消转换");
        String previous=claimed.put(row.getString("name"),owner);
        if(previous!=null&&!previous.equals(owner))throw new IOException("多张卡牌修改了同一个资源，已取消转换");
        result.resource(owner,row,out->{if(!"foil".equals(kind))copy(zip,payload,out,"voice".equals(kind));});
        if(expected!=null&&!expected.equals(row.getString("sha256")))throw new IOException("模组内的资源校验失败");
    }
    private void android(File source,String from)throws Exception{
        JSONObject pack=new JSONObject(read(entry("atelier-android.json"),4<<20));
        WorkshopPackage.verifyAll(source,pack,from,selection.members);
        JSONObject names=pack.getJSONObject("edits").getJSONObject("names"),arts=pack.optJSONObject("artFields");
        for(Iterator<String> it=names.keys();it.hasNext();){
            String id=it.next();select(id);
            if(selection.take(member,"卡名"))name(names.getString(id));
        }
        if(arts!=null)for(Iterator<String> it=arts.keys();it.hasNext();){
            String art=it.next();select(pack.getJSONObject("fieldOwners").getString(art));
            if(selection.take(member,"战场取景"))field(art,arts.getJSONArray(art));
        }
        JSONArray rows=pack.getJSONArray("resources");
        for(int i=0;i<rows.length();i++){
            JSONObject sourceRow=rows.getJSONObject(i);
            select(sourceRow.getString("owner"));
            ZipEntry payload=entry(sourceRow.getString("file"));
            String kind=sourceRow.getString("kind"),path=sourceRow.getString("name");
            if(!selection.take(member,kind.equals("voice")?"语音":kind.equals("foil")?"闪卡":WorkshopSelection.imagePart(path)))continue;
            JSONObject row=new JSONObject().put("kind",sourceRow.getString("kind")).put("name",sourceRow.getString("name"));
            if("voice".equals(row.getString("kind")))row.put("media",sourceRow.getString("media"));
            if("foil".equals(row.getString("kind")))row.put("art",sourceRow.getString("art")).put("mode",sourceRow.getString("mode"));
            resource(row,payload,sourceRow.getString("sha256"));
        }
    }
    private void pc(String from)throws Exception{
        JSONArray manifest=new JSONArray(read(entry("manifest"),4<<20));
        if(manifest.length()>500)throw new IOException("模组资源过多");
        Map<String,String> low=new HashMap<>(),high=new HashMap<>();
        for(int i=0;i<manifest.length();i++){
            JSONObject row=manifest.getJSONObject(i);
            select(row.getString("owner"));
            if(row.has("sourceServer")&&!from.equals(row.getString("sourceServer"))||
               row.has("sourcePlatform")&&!"pc".equals(row.getString("sourcePlatform")))
                throw new IOException("模组来源与投稿信息不符");
            String name=row.getString("name"),kind=row.getString("kind");
            boolean portable=row.optBoolean("portableOnly")&&
                (kind.equals("resource")||kind.equals("portable-bundle"))&&(row.has("image")||row.has("mode"));
            ZipEntry payload=portable?null:entry(Integer.toString(i));
            if(!portable&&payload.getSize()<=0)throw new IOException("电脑模组中的资源为空");
            if(name.equals("Master/mastermemory.bytes")){
                if(kind.equals("summon-name")&&selection.wants(member,"召唤物")!=selection.wants(member,"卡名"))
                    throw new IOException("安卓端需同时选择卡名和召唤物名称");
                if(!selection.take(member,kind.equals("field")?"战场取景":kind.equals("summon-name")?"召唤物":"卡名"))continue;
                JSONArray wrapped=new JSONArray("["+read(payload,16384)+"]");
                if(wrapped.length()!=1)throw new IOException("卡牌修改信息无效");
                if(kind.equals("field")){
                    String art=row.has("art")?row.getString("art"):targets.get(owner).variant(row.isNull("group")?0:row.getInt("group"));
                    field(art,wrapped.getJSONArray(0));
                }else if(kind.equals("card-name")&&wrapped.get(0) instanceof String)name(wrapped.getString(0));
                else if(kind.equals("summon-name")&&wrapped.get(0) instanceof String){slot(kind+"/"+owner);summons.put(owner,wrapped.getString(0));}
                else throw new IOException("安卓端不支持此主表修改");
                continue;
            }
            if(kind.equals("voice")&&name.startsWith("sound/Windows/")){
                if(!selection.take(member,"语音"))continue;
                JSONArray media=row.getJSONArray("media");
                if(media.length()!=2)throw new IOException("电脑端的语音轨道信息不完整");
                String bank=trackId(media,0);
                resource(new JSONObject().put("kind",kind).put("name",name.replace("sound/Windows/","sound/Android/"))
                    .put("media",media.isNull(1)?bank:trackId(media,1)),payload,null);
                continue;
            }
            Matcher material=MATERIAL.matcher(name);
            boolean bundle=material.matches();
            if(!kind.equals("resource")&&!(bundle&&kind.equals("portable-bundle")))
                throw new IOException("电脑模组包含未支持的资源修改");
            boolean picture=row.has("image"),recipe=row.has("mode");
            if(recipe&&(!bundle||material.group(1)!=null))
                throw new IOException("闪卡配方应当绑定至高清卡牌材质");
            if(picture){
                String image="images/"+i+".png";
                if(!image.equals(row.getString("image")))throw new IOException("卡图文件路径无效");
                ZipEntry png=entry(image);
                String path=bundle?FACE+(recipe?row.getString("art"):material.group(2)):name;
                if(selection.take(member,WorkshopSelection.imagePart(path)))
                    resource(new JSONObject().put("kind","image").put("name",path),png,null);
                if(!recipe)continue;
            }
            if(!bundle)throw new IOException("电脑模组缺少可转换的原尺寸卡图，请作者重新投稿");
            if(material.group(1)!=null){
                // Low quality materials mirror another row. A partial import regenerates
                // only the mirrors of selected images or recipes while applying them.
                if(!selection.wants(member,"卡面")||!selection.wants(member,"闪卡"))continue;
                slot(name);low.put(material.group(2),owner);
            }else if(selection.take(member,"闪卡")){
                resource(new JSONObject().put("kind","foil").put("name",name).put("art",row.optString("art"))
                    .put("mode",row.optString("mode")),null,null);
                high.put(material.group(2),owner);
            }
        }
        for(String art:low.keySet()){
            String id=low.get(art);
            if(!id.equals(claimed.get(FACE+art))&&!id.equals(claimed.get(FACE+art+"_front"))&&
                !id.equals(claimed.get(FACE+art+"_back"))&&!id.equals(high.get(art)))
                throw new IOException("缺少低画质材质对应的高清卡图或闪卡配方，已取消转换");
        }
    }
}
