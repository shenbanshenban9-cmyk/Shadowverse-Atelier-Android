package com.atelier.android;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Compact Android transport. Only changed card data may cross this boundary. */
final class WorkshopPackage {
    static final int MAX_CARDS=100;
    interface Body {void write(OutputStream out)throws Exception;}
    private final ZipOutputStream out;
    private final JSONArray resources=new JSONArray();
    private final String server;
    String publishedPlatform,publishedServer;
    private final Set<String> owners=new LinkedHashSet<>(),written=new HashSet<>();
    WorkshopPackage(ZipOutputStream out,long card,String server){
        this(out,Collections.singleton(card),server);
    }
    WorkshopPackage(ZipOutputStream out,Collection<Long> cards,String server){
        this.out=out;
        this.server=server;
        for(long card:cards)owners.add(Long.toString(card));
    }
    static List<String> ids(JSONObject request,boolean publish)throws IOException{
        String key=publish?"cards":"cardIds";
        String first=request.optString("cardId");
        if(!(request.opt("cardId") instanceof String)||!first.matches("[1-9][0-9]{7}")||
            publish&&!first.equals(request.opt("key")))throw new IOException("卡牌编号无效，请重新选择");
        if(!request.has(key))return Collections.singletonList(first);
        JSONArray a=request.optJSONArray(key);
        if(a==null||a.length()<1||a.length()>MAX_CARDS)throw new IOException("整合包应包含 1 至 100 张卡牌");
        Set<String> members=new LinkedHashSet<>();
        for(int i=0;i<a.length();i++){
            JSONObject row=publish?a.optJSONObject(i):null;
            Object id=publish?(row==null?null:row.opt("cardId")):a.opt(i);
            if(!(id instanceof String)||!((String)id).matches("[1-9][0-9]{7}")||i==0&&!id.equals(first)||
                publish&&!id.equals(row.opt("key"))||!members.add((String)id))
                throw new IOException("整合包包含重复卡牌或编号不匹配，请重新选择");
        }
        return new ArrayList<>(members);
    }
    static JSONObject metadata(JSONObject info,JSONObject request,List<String> ids,JSONArray items)throws Exception{
        Map<String,JSONObject> available=new HashMap<>();
        for(int i=0;i<items.length();i++){
            JSONObject row=items.getJSONObject(i);
            if("cards".equals(row.getString("group"))&&row.optBoolean("enabled",true))available.put(row.getString("key"),row);
        }
        JSONArray members=new JSONArray();
        for(String id:ids){
            JSONObject row=available.get(id);
            if(row==null)throw new IOException("卡牌 "+id+" 的模组状态已变化，请重新选择");
            members.put(new JSONObject().put("cardId",id).put("cardName",row.getString("name")).put("tags",row.getJSONArray("tags")));
        }
        JSONObject first=members.getJSONObject(0);
        info.put("cardId",ids.get(0)).put("cardName",first.getString("cardName")).put("tags",first.getJSONArray("tags"))
            .put("title",request.getString("title")).put("author",request.optString("author")).put("description",request.optString("description"));
        String cover=request.optString("preview");
        if(ids.size()>1){
            if(!request.has("resubmitId")&&!request.has("updateId")&&cover.isEmpty())throw new IOException("请为整合包选择封面");
            info.put("cards",members);
        }
        if(!cover.isEmpty())info.put("preview",cover);
        return info;
    }
    private ZipEntry entry(String path){
        ZipEntry e=new ZipEntry(path);
        e.setTime(315532800000L);
        return e;
    }
    void resource(JSONObject row,Body body)throws Exception{
        require(owners.size()==1);
        resource(owners.iterator().next(),row,body);
    }
    void resource(String owner,JSONObject row,Body body)throws Exception{
        require(owners.contains(owner));
        if("foil".equals(row.optString("kind")))row.put("mode",FoilRecipe.transportMode(row.getString("mode")));
        if(resources.length()>=500)throw new IOException("模组的资源超过 500 项，请分批发布");
        written.add(owner);
        String file="payload/"+resources.length();
        out.putNextEntry(entry(file));
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        body.write(new DigestOutputStream(out,hash));
        out.closeEntry();
        resources.put(row.put("file",file).put("owner",owner).put("sha256",WorkshopHttp.hex(hash.digest())));
    }
    void finish(JSONArray edits)throws Exception{
        finish(edits,null);
    }
    void finish(JSONArray edits,JSONObject receipt)throws Exception{
        require(!owners.isEmpty()&&owners.size()<=MAX_CARDS);
        JSONObject names=new JSONObject(),arts=new JSONObject(),fieldOwners=new JSONObject();
        for(int i=0;i<edits.length();i++){
            JSONObject row=edits.getJSONObject(i);
            String owner=row.getString("id");
            if(!owners.contains(owner))throw new IOException("混入了其他卡牌的改动");
            written.add(owner);
            switch(row.getString("kind")){
                case "name":require(!names.has(owner));names.put(owner,row.getString("title"));break;
                case "field":
                    String art=row.getString("art");
                    require(!arts.has(art));
                    arts.put(art,row.getJSONArray("values"));fieldOwners.put(art,owner);break;
                default:throw new IOException("暂不支持此类改动");
            }
        }
        if(resources.length()==0&&names.length()==0&&arts.length()==0)throw new IOException("没有可发布的卡牌改动");
        for(String id:owners)if(!written.contains(id))throw new IOException("未找到卡牌 "+id+" 的有效改动，已取消整包操作");
        // The foil builder reads the already prepared image, so images precede foil recipes.
        JSONArray ordered=new JSONArray();
        for(boolean foil:new boolean[]{false,true})for(int i=0;i<resources.length();i++){
            JSONObject row=resources.getJSONObject(i);
            if(row.getString("kind").equals("foil")==foil)ordered.put(row);
        }
        JSONObject changes=new JSONObject().put("names",names).put("fields",new JSONObject())
            .put("homes",new JSONObject()).put("stages",new JSONObject());
        JSONObject manifest=new JSONObject().put("format","atelier-android").put("schema",1).put("usb",1)
            .put("sourcePlatform","android").put("sourceServer",server).put("count",owners.size()).put("resources",ordered).put("edits",changes)
            .put("artFields",arts).put("fieldOwners",fieldOwners).put("warnings",new JSONArray()).put("workshop",true);
        if(publishedPlatform!=null)manifest.put("publishedPlatform",publishedPlatform).put("publishedServer",publishedServer);
        if(receipt!=null)manifest.put("workshopReceipt",receipt);
        byte[] data=FoilRecipe.compactJson(manifest);
        if(data.length>4*1024*1024)throw new IOException("卡牌改动清单过大");
        out.putNextEntry(entry("atelier-android.json"));out.write(data);out.closeEntry();
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("卡牌创意工坊模组的内容与清单不符");
    }
    static Set<Long> trackIds(JSONArray media)throws Exception{
        Set<Long> ids=new HashSet<>();
        if(media!=null)for(int i=0;i<media.length();i++){
            long n=media.getLong(i);
            if(n<0||n>0xffffffffL||!ids.add(n))throw new IOException("重复或无效语音编号");
        }
        return ids;
    }
    static String trackKey(String owner,String name,long id){return owner+"|"+name+"|"+id;}
    static void verifyVoiceSet(JSONObject pack,Set<String> expected)throws Exception{
        Set<String> actual=new HashSet<>();JSONArray rows=pack.getJSONArray("resources");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if("voice".equals(row.getString("kind"))&&!actual.add(trackKey(row.getString("owner"),row.getString("name"),row.getLong("media"))))
                throw new IOException("语音音轨重复");
        }
        if(!actual.equals(expected))throw new IOException("语音清单与实际改动不一致，请检查卡牌后重试");
    }
    static void verifyPublication(JSONObject info,JSONObject pack)throws Exception{
        JSONArray cards=info.optJSONArray("cards");
        if(cards==null)cards=new JSONArray().put(info);
        Map<String,Set<String>> actual=new HashMap<>();
        JSONObject fields=pack.optJSONObject("fieldOwners");
        if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();)
            actual.computeIfAbsent(fields.getString(it.next()),k->new HashSet<>()).add("战场取景");
        JSONArray resources=pack.getJSONArray("resources");
        for(int i=0;i<resources.length();i++){
            JSONObject row=resources.getJSONObject(i);
            String kind=row.getString("kind");
            String part="voice".equals(kind)?"语音":"foil".equals(kind)?"闪卡":WorkshopSelection.imagePart(row.getString("name"));
            actual.computeIfAbsent(row.getString("owner"),k->new HashSet<>()).add(part);
        }
        for(int i=0;i<cards.length();i++){
            JSONObject card=cards.getJSONObject(i);
            String id=card.getString("cardId");JSONArray tags=card.getJSONArray("tags");
            for(int n=0;n<tags.length();n++){
                String part=tags.getString(n);
                if(("语音".equals(part)||"卡面".equals(part)||"战场取景".equals(part))&&!actual.getOrDefault(id,Collections.emptySet()).contains(part))
                    throw new IOException("卡牌 "+id+" 的"+part+"未能打包，请重新保存后再投稿");
            }
        }
    }
    static long verify(File file,JSONObject pack,String server,String expected)throws Exception{
        Set<String> owners=verifyAll(file,pack,server,expected.isEmpty()?null:Collections.singleton(expected));
        require(owners.size()==1);
        return Long.parseLong(owners.iterator().next());
    }
    static Set<String> verifyAll(File file,JSONObject pack,String server,Collection<String> expected)throws Exception{
        require("atelier-android".equals(pack.optString("format"))&&pack.optInt("schema")==1&&pack.optInt("usb")==1);
        require("android".equals(pack.optString("sourcePlatform","android")));
        require(!pack.has("warnings")||pack.getJSONArray("warnings").length()==0);
        if(!server.equals(pack.getString("sourceServer")))throw new IOException("此模组属于其他区服");
        require(pack.optBoolean("workshop")&&pack.getInt("count")>0&&pack.getInt("count")<=MAX_CARDS);
        JSONObject edits=pack.getJSONObject("edits"),names=edits.getJSONObject("names");
        for(Iterator<String> it=edits.keys();it.hasNext();)
            require(it.next().matches("schema|names|fields|homes|stages"));
        for(String section:new String[]{"fields","homes","stages"})require(edits.getJSONObject(section).length()==0);
        Set<String> owners=new HashSet<>();
        for(Iterator<String> it=names.keys();it.hasNext();)owners.add(it.next());
        JSONObject arts=pack.optJSONObject("artFields"),map=pack.optJSONObject("fieldOwners");
        if(arts!=null){
            require(map!=null&&map.length()==arts.length());
            for(Iterator<String> it=arts.keys();it.hasNext();){
                String art=it.next();
                require(art.matches("[0-9]{7,12}")&&arts.getJSONArray(art).length()==12);
                owners.add(map.getString(art));
            }
        }else require(map==null);
        JSONArray rows=pack.getJSONArray("resources");require(rows.length()<=500);
        Set<String> paths=new HashSet<>(),slots=new HashSet<>();
        Map<String,String> claimed=new HashMap<>();
        try(ZipFile zip=new ZipFile(file)){
            require(zip.size()==rows.length()+1);
            long total=0;
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                owners.add(row.getString("owner"));
                String path=row.getString("file"),name=row.getString("name");
                String previous=claimed.put(name,row.getString("owner"));
                require(previous==null||previous.equals(row.getString("owner")));
                require(slots.add(name+("voice".equals(row.getString("kind"))?"/"+row.getLong("media"):"")));
                require(path.matches("payload/[0-9]{1,3}")&&paths.add(path)&&row.getString("sha256").matches("[0-9a-f]{64}"));
                ZipEntry e=zip.getEntry(path);
                require(e!=null&&e.getSize()>=0&&e.getSize()<=64L*1024*1024&&(total+=e.getSize())<=256L*1024*1024);
                require((e.getSize()==0)=="foil".equals(row.getString("kind")));
                switch(row.getString("kind")){
                    case "image":
                        require(name.matches("Assets/_Wizard2Resources/Card/Textures/[0-9]{7,12}(_back|_front)?|(Card/Header/log_|Card/IconCrest/CRT_|UI/Emblem/utx_tex_em_)[0-9]{7,12}"));break;
                    case "voice":
                        if(e.getSize()>WorkshopHttp.VOICE_LIMIT)throw new IOException("单段语音超过 8 MB，请压缩后重试");
                        require(name.matches("sound/Android/d/[A-Za-z()_-]+/dx_[0-9]{6,14}(_[0-9]+)?[.]pck")&&row.getString("media").matches("[0-9]{1,10}"));break;
                    case "foil":
                        require(name.matches("Card/Materials/[0-9]{7,12}_M")&&row.getString("art").matches("[0-9]{7,12}")&&e.getSize()==0);
                        FoilRecipe.transportMode(row.getString("mode"));break;
                    default:throw new IOException("模组包含不支持的资源");
                }
            }
        }
        require(owners.size()==pack.getInt("count"));
        if(expected!=null)require(owners.size()==expected.size()&&owners.equals(new HashSet<>(expected)));
        for(String card:owners)require(card.matches("[1-9][0-9]{7}"));
        return owners;
    }
}
