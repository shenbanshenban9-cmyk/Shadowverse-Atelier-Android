package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class MasterTable {
    private static final Pattern RULE_LABEL=Pattern.compile("SD_([0-9]+)_(.+)");
    private static final Pattern UNNAMED_PACK=Pattern.compile("卡包 [0-9]+");
    final byte[] bytes;
    final int start;
    final Map<String,List<Number>> directory;
    final List<List<Object>> labels;
    final Map<String,List<Object>> byLabel = new LinkedHashMap<>();
    final Map<String,String> originalLabels=new HashMap<>();
    private final Map<Long,Long> modOwners=new HashMap<>();
    private final Map<Long,Long> tokenHeads=new HashMap<>(),tokenPeers=new HashMap<>();
    long modOwner(long id){return modOwners.getOrDefault(id,id);}
    final Map<Long,String> cardKeys = new LinkedHashMap<>();
    final Map<Long,Set<Long>> links = new HashMap<>();
    final Map<Long,Integer> costs=new HashMap<>(),jobs=new HashMap<>(),rarities=new HashMap<>();
    final Map<Long,String> packs=new HashMap<>();
    final Map<Long,Integer> types = new HashMap<>();
    final Map<Long,Map<String,String>> voiceEvents=new HashMap<>();
    final Map<Long,String> voices=new HashMap<>();
    final Map<Long,String> artwork=new HashMap<>();
    final Map<Long,Long> evolved=new HashMap<>();
    private final Map<Long,Long> resourceByCard = new HashMap<>();
    private final Map<Long,String> resourceGroup = new HashMap<>();
    private final Map<Long,Set<Long>> sharedFields=new HashMap<>();
    // Ownership includes styles, but a change must only fan out inside one UV group.
    private final Map<Long,Set<Long>> ownedStyles=new HashMap<>();
    private final Map<Long,Set<Long>> stylePeers=new HashMap<>();
    private final Map<Long,Long> styleRoots=new HashMap<>();
    private final Map<String,Set<Long>> linkedResources = new HashMap<>();
    private static final class FieldRow {
        final int[] at=new int[13];
        final float[] values=new float[12];
    }
    private final Map<Long,FieldRow> fieldRows=new LinkedHashMap<>();
    private final Map<Long,float[]> fieldEdits=new LinkedHashMap<>();
    private byte[] originalFields;
    final Map<Long,String> descriptions = new HashMap<>();
    final Map<Long,List<String>> skills = new HashMap<>();
    final Map<Long,String> homeNames=new LinkedHashMap<>();
    // Search aliases are not additional write targets for mod export.
    final Map<Long,Set<Long>> catalogAliases=new HashMap<>();
    private List<Object> faceKey(long id){
        return Arrays.asList(types.get(id),artwork.get(id),artwork.get(evolved.get(id)));
    }
    boolean collectionPack(long id){
        String label=packs.getOrDefault(id,"");
        return packIds.getOrDefault(id,99999L)<80000&&!label.isEmpty()&&!label.startsWith("卡组编号 ")
            &&!UNNAMED_PACK.matcher(label).matches()&&!label.equals("附属卡牌")&&!label.equals("复数卡牌");
    }
    final Map<Long,List<Long>> catalogGroups=new LinkedHashMap<>();
    final Map<Long,Long> packIds=new HashMap<>();
    final Map<Long,Integer> attack=new HashMap<>(),health=new HashMap<>();
    final Set<String> blackArt=new HashSet<>();
    final Map<String,String> variantNames=new HashMap<>();
    final Map<Long,List<String>> styleArt=new HashMap<>();
    final Map<String,Long> resourceForArt=new HashMap<>();
    final Map<String,String> premiumArt=new HashMap<>();
    final Map<String,String> artVoices=new HashMap<>();
    final Map<String,Map<String,String>> artEvents=new HashMap<>();

    @SuppressWarnings("unchecked")
    MasterTable(byte[] bytes) throws IOException {
        this.bytes=bytes;
        Reader header=new Reader(bytes);
        directory=(Map<String,List<Number>>)header.read();
        start=header.position();
        labels=(List<List<Object>>)table("MasterTextLabel");
        for(List<Object> row:labels) if(row.size()>=2) byLabel.put((String)row.get(0),row);
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())originalLabels.put(entry.getKey(),(String)entry.getValue().get(1));
        for(Object value:table("HomeIllustrationMaster")){
            long home=id(((List<?>)value).get(0));List<Object> title=byLabel.get("HomeIllustrationName_"+home);
            homeNames.put(home,title==null?"主界面 "+home:String.valueOf(title.get(1)));
        }
        Map<Long,List<?>> texts=new HashMap<>();
        for(Object value:table("CardText")){
            List<?> row=(List<?>)value;
            texts.put(id(row.get(0)),row);
        }
        Map<Long,String> resourceArt=new HashMap<>(),resourceVoice=new HashMap<>();
        Map<Long,Map<String,String>> resourceEvents=new HashMap<>();
        Map<String,Set<Long>> byTexture=new HashMap<>();
        for(Object value:table("CardResourceMaster")){
            List<?> row=(List<?>)value;resourceArt.put(id(row.get(0)),String.valueOf(row.get(1)));
            String artKey=String.valueOf(row.get(1));long resourceId=id(row.get(0));
            // Match actual texture AND base UV resource. Emblems can reuse the latter alone.
            if(row.size()>=38 && row.get(1)!=null && row.get(2)!=null && !"0".equals(artKey)){
                Set<Long> peers=byTexture.computeIfAbsent(artKey+"/"+row.get(2),k->new HashSet<>());
                peers.add(resourceId);
                sharedFields.put(resourceId,peers);
            }
            // Emblems/tokens can reuse the same artwork with zero UVs. Prefer the
            // canonical resource whose ID equals its artwork, independent of row order.
            boolean selectedArtResource=!resourceForArt.containsKey(artKey)||artKey.equals(Long.toString(resourceId));
            if(selectedArtResource)resourceForArt.put(artKey,resourceId);
            if(row.size()>38&&row.get(38)!=null)resourceVoice.put(id(row.get(0)),String.valueOf(row.get(38)));
            Map<String,String> events=new LinkedHashMap<>();
            int[] indexes={39,41,42,43,45,46,47,48,49,50};
            String[] titles={"出牌时","攻击时","进化后攻击时","进化时","被破坏时","进化后被破坏时","衍生卡被破坏时","技能发动时","进化后技能发动时","行动时"};
            for(int i=0;i<indexes.length;i++)if(row.size()>indexes[i]&&row.get(indexes[i]) instanceof String)
                for(String event:((String)row.get(indexes[i])).split(","))if(!event.isEmpty()){
                    String label=event.contains("_sp")?"超进化时":titles[i];events.put(event,label);
                }
            resourceEvents.put(id(row.get(0)),events);
            if(selectedArtResource){artEvents.put(artKey,events);artVoices.remove(artKey);if(resourceVoice.containsKey(resourceId))artVoices.put(artKey,resourceVoice.get(resourceId));}
        }
        Map<Long,Long> printBases=new LinkedHashMap<>();
        for(Object value:table("CardMaster")){
            List<?> row=(List<?>)value;
            long card=id(row.get(0));
            long base=id(row.get(1));
            if(card!=base && id(row.get(3))<80000 && id(row.get(5))==0 && id(row.get(6))==card)
                printBases.put(card,base);
            long resource=id(row.get(2));
            artwork.put(card,resourceArt.get(resource));voices.put(card,resourceVoice.get(resource));voiceEvents.put(card,resourceEvents.getOrDefault(resource,Collections.emptyMap()));
            evolved.put(card,id(row.get(7)));
            String pack="CPN_"+id(row.get(3));packs.put(card,byLabel.containsKey(pack)?String.valueOf(byLabel.get(pack).get(1)):"卡包 "+row.get(3));
            packIds.put(card,id(row.get(3)));
            if(packIds.get(card)==81002L||packIds.get(card)==90000L)tokenHeads.put(card,base);
            String group=row.get(6)+"/"+row.get(1);
            resourceByCard.put(card,resource);
            resourceGroup.put(card,group);
            linkedResources.computeIfAbsent(group,k->new HashSet<>()).addAll(fieldPeers(resource));
            List<?> text=texts.get(id(row.get(4)));
            if(text!=null){
                String key=(String)text.get(1);
                if(byLabel.containsKey(key))cardKeys.put(card,key);
                descriptions.put(card,(String)text.get(2));
            }
        }
        Map<Long,Set<Long>> catalogLinks=new HashMap<>();
        Map<Long,String> stats=new HashMap<>();
        Map<Long,List<?>> bases=new LinkedHashMap<>();
        for(Object value:table("BaseCardMaster")){
            List<?> row=(List<?>)value;
            bases.put(id(row.get(0)),row);
        }
        // Reprints share stats, but keep the group head's own name, pack, art and mod ID.
        for(Map.Entry<Long,Long> print:printBases.entrySet()){
            List<?> base=bases.get(print.getValue());
            if(base!=null)bases.putIfAbsent(print.getKey(),base);
        }
        for(Map.Entry<Long,List<?>> entry:bases.entrySet()){
            long card=entry.getKey();
            List<?> row=entry.getValue();
            Set<Long> related=new HashSet<>();
            for(int i=9;i<Math.min(row.size(),12);i++)
                for(Object reference:(List<?>)row.get(i)){
                    related.add(id(reference));
                    if(i<11)catalogLinks.computeIfAbsent(card,k->new HashSet<>()).add(id(reference));
                }
            links.put(card,related);
            types.put(card,((Number)row.get(1)).intValue());
            jobs.put(card,((Number)row.get(2)).intValue());
            costs.put(card,((Number)row.get(4)).intValue());
            rarities.put(card,((Number)row.get(8)).intValue());
            attack.put(card,((Number)row.get(5)).intValue());
            health.put(card,((Number)row.get(6)).intValue());
            stats.put(card,Arrays.asList(row.get(3),row.get(5),row.get(6),row.get(7)).toString());
        }
        // A mode copy (81002) and its actual token (90000) can use separate
        // labels. A custom name may already have split their catalog group.
        // Require one unambiguous match, independent of editable text and UVs.
        Map<String,List<Long>> tokenArt=new HashMap<>();
        for(long card:types.keySet()){
            int type=types.get(card);
            if(type<1||type>4||!tokenHeads.containsKey(card)||!cardKeys.containsKey(card))continue;
            String art=artwork.get(card);
            if(art!=null&&!art.isEmpty())tokenArt.computeIfAbsent(art,k->new ArrayList<>()).add(card);
        }
        for(List<Long> pair:tokenArt.values()){
            if(pair.size()!=2)continue;
            long a=pair.get(0),b=pair.get(1),token=packIds.get(a)==90000L?a:b,copy=token==a?b:a;
            String evo=artwork.get(evolved.get(token));
            if(packIds.get(token)!=90000L||packIds.get(copy)!=81002L
                ||!(token+"0").equals(artwork.get(token))||evo==null||evo.isEmpty()||"0".equals(evo)
                ||!evo.equals(artwork.get(evolved.get(copy)))||!Objects.equals(voices.get(token),voices.get(copy))
                ||!types.get(token).equals(types.get(copy))||!jobs.get(token).equals(jobs.get(copy))
                ||!costs.get(token).equals(costs.get(copy))||!rarities.get(token).equals(rarities.get(copy))
                ||!stats.get(token).equals(stats.get(copy)))continue;
            tokenPeers.put(token,copy);tokenPeers.put(copy,token);
        }
        for(Object value:table("SkillMaster")){
            List<?> row=(List<?>)value;
            skills.computeIfAbsent(id(row.get(4)),k->new ArrayList<>()).add("SSL_"+id(row.get(0)));
        }
        Map<Long,List<String>> rules=new HashMap<>();
        Matcher ruleMatcher=RULE_LABEL.matcher("");
        for(Map.Entry<String,List<Object>> label:byLabel.entrySet()){
            String key=label.getKey();
            if(!key.startsWith("SD_")||!ruleMatcher.reset(key).matches())continue;
            rules.computeIfAbsent(Long.parseLong(ruleMatcher.group(1)),k->new ArrayList<>())
                .add(ruleMatcher.group(2)+"="+label.getValue().get(1));
        }
        Map<List<Object>,List<Long>> groups=new LinkedHashMap<>();
        Set<List<Object>> originals=new HashSet<>();
        Map<List<Object>,List<Long>> copies=new HashMap<>();
        Map<String,List<Long>> icons=new HashMap<>();
        for(long card:links.keySet()){
            if(packIds.getOrDefault(card,99999L)<80000&&artwork.get(card)!=null)originals.add(faceKey(card));
        }
        for(long card:links.keySet()){
            int type=types.getOrDefault(card,0);
            long pack=packIds.getOrDefault(card,99999L);
            if(!cardKeys.containsKey(card))continue;
            if(pack==81001&&originals.contains(faceKey(card))){
                copies.computeIfAbsent(faceKey(card),k->new ArrayList<>()).add(card);
                continue;
            }
            if(type>=5&&type<=7)icons.computeIfAbsent(artwork.get(card),k->new ArrayList<>()).add(card);
            if(pack==80000||type<1||type>4)continue;
            List<String> rule=rules.getOrDefault(card,rules.getOrDefault(printBases.get(card),new ArrayList<>()));
            Collections.sort(rule);
            Long printingId=printBases.containsKey(card)?card:null;
            List<Object> key=Arrays.asList(printingId,name(card),types.get(card),jobs.get(card),costs.get(card),rarities.get(card),artwork.get(card),artwork.get(evolved.get(card)),voices.get(card),stats.get(card),rule);groups.computeIfAbsent(key,k->new ArrayList<>()).add(card);
        }
        for(List<Long> group:groups.values()){group.sort(Comparator.comparing((Long c)->packIds.getOrDefault(c,99999L)>=80000).thenComparingLong(c->c));catalogGroups.put(group.get(0),group);}
        for(Map.Entry<Long,List<Long>> entry:catalogGroups.entrySet()){
            long card=entry.getKey();
            Set<Long> ids=new LinkedHashSet<>(entry.getValue());
            if(entry.getValue().stream().anyMatch(this::collectionPack))
                ids.addAll(copies.getOrDefault(faceKey(card),Collections.emptyList()));
            ids.addAll(icons.getOrDefault(artwork.get(card),Collections.emptyList()));
            for(long link:catalogLinks.getOrDefault(card,Collections.emptySet())){
                int type=types.getOrDefault(link,0);
                if(type>=5&&type<=7)ids.add(link);
            }
            catalogAliases.put(card,ids);
        }
        // CardText labels are shared by normal, evolved and special resource rows.
        // Collapse only non-catalog aliases, never match user-visible name strings.
        Map<String,Long> labelOwners=new HashMap<>();
        for(Map.Entry<Long,List<Long>> group:catalogGroups.entrySet()){
            long id=group.getKey();
            for(long peer:group.getValue()){
                modOwners.put(peer,id);
                String label=cardKeys.get(peer);
                if(label!=null)labelOwners.merge(label,id,Math::min);
                Long evo=evolved.get(peer);
                if(evo!=null&&evo>0&&!types.containsKey(evo))modOwners.put(evo,id);
            }
        }
        for(Map.Entry<Long,String> row:cardKeys.entrySet()){
            long id=row.getKey();Long owner=labelOwners.get(row.getValue());
            if(owner!=null&&!types.containsKey(id))modOwners.putIfAbsent(id,owner);
        }
        if(directory.containsKey("CardStyleResource")){
            Map<Long,Map<Long,String>> styles=new HashMap<>();for(Object value:table("CardStyleResource")){List<?> row=(List<?>)value;String art=resourceArt.get(id(row.get(2)));if(art!=null&&row.size()>4&&row.get(4) instanceof Number&&id(row.get(4))==101)blackArt.add(art);
                if(art!=null&&row.size()>3&&row.get(3) instanceof Number){
                    List<?> text=texts.get(id(row.get(3)));
                    if(text!=null&&!Objects.equals(text.get(1),cardKeys.get(id(row.get(1))))&&originalLabels.containsKey(text.get(1)))variantNames.put(art,originalLabels.get(text.get(1)));
                }
                if(art!=null)styles.computeIfAbsent(id(row.get(1)),k->new TreeMap<>()).put(id(row.get(0)),art);}
            for(long card:cardKeys.keySet()){
                Map<Long,String> variants=styles.get(card);
                if(variants==null)continue;
                styleArt.put(card,new ArrayList<>(variants.values()));
                // A style's paired row identifies its foil for spells and amulets
                // too. Only followers have an additional evolved artwork.
                long pair=evolved.getOrDefault(card,card);
                if(!types.containsKey(card)||pair==card||!styles.containsKey(pair))continue;
                for(Map.Entry<Long,String> variant:variants.entrySet()){
                    String art=variant.getValue(),foil=styles.get(pair).get(variant.getKey());
                    if(foil==null||foil.equals(art))continue;
                    if(types.get(card)==1){
                        premiumArt.put(art,foil);
                        premiumArt.put(Long.toString(Long.parseLong(art)+1),Long.toString(Long.parseLong(foil)+1));
                    }else{
                        premiumArt.putIfAbsent(art,foil);
                    }
                }
            }
        }
        Map<String,Set<String>> shared=new HashMap<>();
        for(long card:styleArt.keySet()){String art=artwork.get(card);if(art!=null)shared.computeIfAbsent(art,k->new TreeSet<>()).addAll(styleArt.get(card));}
        for(long card:cardKeys.keySet()){Set<String> list=shared.get(artwork.get(card));if(list!=null)styleArt.put(card,new ArrayList<>(list));}

        for(Map.Entry<Long,List<String>> entry:styleArt.entrySet()){
            long card=entry.getKey();
            if(types.getOrDefault(card,0)!=1)continue;
            Set<Long> primary=resourcesFor(card);
            for(String art:entry.getValue()){
                Long rid=resourceForArt.get(art);
                if(rid==null||primary.contains(rid))continue;
                // Emblems can reuse the same UV anchor. Only include the declared foil and exact texture peers.
                Set<Long> peers=new LinkedHashSet<>(fieldPeers(rid));
                String foil=premiumArt.get(art);
                Long pair=foil==null?null:resourceForArt.get(foil);
                if(pair!=null)peers.addAll(fieldPeers(pair));
                peers.removeAll(primary);
                ownedStyles.computeIfAbsent(card,k->new LinkedHashSet<>(primary)).addAll(peers);
                for(long peer:peers){
                    stylePeers.put(peer,peers);
                    styleRoots.put(peer,rid);
                }
            }
        }
    }

    static long id(Object value){return ((Number)value).longValue();}

    Map<String,String> homeMessages(long home){
        String prefix="HomeIllustMessageText_dx_home_"+home+"_";Map<String,String> values=new LinkedHashMap<>();
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())if(entry.getKey().startsWith(prefix))values.put(entry.getKey().substring(prefix.length()),String.valueOf(entry.getValue().get(1)));
        return values;
    }
    void setHomeMessages(long home,Map<String,String> messages)throws IOException{
        String prefix="HomeIllustMessageText_dx_home_"+home+"_";
        for(String key:homeMessages(home).keySet()){
            String value=messages.getOrDefault(key,"");if(value.length()>4096)throw new IOException("主界面台词过长");
            byLabel.get(prefix+key).set(1,value);
        }
    }

    String name(long card){
        List<Object> row=byLabel.get(cardKeys.get(card));
        return row==null?"":(String)row.get(1);
    }

    Set<Long> nameTargets(long card){
        Long head=tokenHeads.get(card);
        Long peer=head==null?null:tokenPeers.get(head);
        if(peer==null||!Objects.equals(cardKeys.get(head),cardKeys.get(card)))return Collections.singleton(card);
        return new LinkedHashSet<>(Arrays.asList(card,head,peer));
    }

    boolean namesMatch(long card,String title){
        for(long target:nameTargets(card))if(!name(target).equals(title))return false;
        return true;
    }

    boolean nameEdited(long card){
        for(long target:nameTargets(card))
            if(!name(target).equals(originalLabels.get(cardKeys.get(target))))return true;
        return false;
    }

    private List<?> table(String name) throws IOException {
        return (List<?>)new Reader(rawTable(name)).read();
    }

    private byte[] rawTable(String name) throws IOException {
        List<Number> entry=directory.get(name);
        if(entry==null)throw new IOException("资源缺少 "+name);
        int offset=start+entry.get(0).intValue(),size=entry.get(1).intValue();
        if(offset<start||size<0||offset>bytes.length-size)throw new IOException("资源目录无效");
        // Decode within the directory entry, without slicing the whole compressed table twice.
        Object value=new Reader(bytes,offset,size).read();
        if(!(value instanceof Extension))throw new IOException("不支持的主表压缩格式");
        Extension ext=(Extension)value;
        if(ext.type!=99||ext.length<5||(bytes[ext.offset]&255)!=210)throw new IOException("不支持的主表压缩格式");
        int length=java.nio.ByteBuffer.wrap(bytes,ext.offset+1,4).getInt();
        if(length<0||length>128*1024*1024)throw new IOException("主表过大");
        byte[] raw=new byte[length];
        unpackLz4(bytes,ext.offset+5,ext.length-5,raw,length);
        return raw;
    }

    void rename(long card,String title){
        title=title.trim();
        if(title.isEmpty()||title.length()>60||title.matches("(?s).*[<>『』\\p{Cntrl}].*"))
            throw new IllegalArgumentException("请输入 1–60 个字符的单行名称");
        Set<Long> targets=nameTargets(card);
        Set<String> aliases=new LinkedHashSet<>();
        for(long target:targets){
            String old=name(target);
            if(old.isEmpty())throw new IllegalArgumentException("找不到卡名记录");
            if(!old.equals(title))aliases.add(old);
        }
        if(aliases.isEmpty())return;
        Map<String,Set<String>> references=new HashMap<>();
        for(Map.Entry<Long,Set<Long>> entry:links.entrySet()){
            if(Collections.disjoint(entry.getValue(),targets))continue;
            Set<String> unique=new LinkedHashSet<>(aliases);
            for(long other:entry.getValue()){
                if(targets.contains(other))continue;
                if(name(other).equals(title))throw new IllegalArgumentException("关联效果引用了同名卡牌，请换一个名称");
                unique.remove(name(other));
            }
            if(unique.isEmpty())continue;
            references.put(descriptions.get(entry.getKey()),unique);
            for(String key:skills.getOrDefault(entry.getKey(),Collections.emptyList()))references.put(key,unique);
        }
        for(Map.Entry<String,Set<String>> reference:references.entrySet()){
            List<Object> row=byLabel.get(reference.getKey());
            if(row==null)continue;
            String text=(String)row.get(1);
            for(String old:reference.getValue())text=text.replace("『"+old+"』","『"+title+"』")
                .replace("『<color=Keyword>"+old+"</color>』","『<color=Keyword>"+title+"</color>』");
            row.set(1,text);
        }
        for(long target:targets)byLabel.get(cardKeys.get(target)).set(1,title);
        if(card==10734120){
            List<Object> summon=byLabel.get("ENT_107341200");
            if(summon!=null){
                String oldSummon=(String)summon.get(1);
                String summonTitle=title.equals(originalLabels.get(cardKeys.get(card)))?originalLabels.get("ENT_107341200"):title;
                summon.set(1,summonTitle);
                List<Object> alternate=byLabel.get("ENT_107341250");
                if(alternate!=null)alternate.set(1,title.equals(originalLabels.get(cardKeys.get(card)))?originalLabels.get("ENT_107341250"):title);
                for(String key:Arrays.asList("SD_10734120_01","SD_86534930_01","SSL_107341205","SSL_865349302","CN_86534930")){
                    List<Object> row=byLabel.get(key);
                    if(row!=null)row.set(1,((String)row.get(1)).replace(oldSummon,summonTitle));
                }
            }
        }
    }

    private synchronized void loadFields() throws IOException {
        if(originalFields!=null)return;
        byte[] data=rawTable("CardResourceMaster");
        Reader reader=new Reader(data);
        int rows=reader.arrayLength();
        Map<Long,FieldRow> fields=new LinkedHashMap<>();
        for(int row=0;row<rows;row++){
            int count=reader.arrayLength();
            long resource=id(reader.read());
            FieldRow field=new FieldRow();
            boolean supported=count>=38;
            for(int i=1;i<count;i++){
                int pos=reader.position();
                Object value=reader.read();
                if(i<26||i>=38)continue;
                int j=i-26;
                field.at[j]=pos;
                if(!(value instanceof Number)){supported=false;continue;}
                float n=((Number)value).floatValue();
                if(!Float.isFinite(n)||Math.abs(n)>10)supported=false;
                field.values[j]=n;
                field.at[j+1]=reader.position();
            }
            if(supported)fields.put(resource,field);
        }
        fieldRows.putAll(fields);
        originalFields=data;
    }

    // A re-encoded table can mix float32, float64 and integer zeroes. Preserve
    // the original bytes of every untouched value, including its type marker.
    private void encodeFields(DataOutputStream out)throws IOException{
        int cursor=0;
        for(Map.Entry<Long,FieldRow> entry:fieldRows.entrySet()){
            float[] edit=fieldEdits.get(entry.getKey());
            if(edit==null)continue;
            FieldRow field=entry.getValue();
            for(int i=0;i<12;i++){
                if(Float.compare(edit[i],field.values[i])==0)continue;
                int pos=field.at[i];
                if(pos<cursor||field.at[i+1]<=pos)throw new IOException("取景数据位置异常");
                out.write(originalFields,cursor,pos-cursor);
                if((originalFields[pos]&255)==0xcb){out.writeByte(0xcb);out.writeDouble(edit[i]);}
                else{out.writeByte(0xca);out.writeFloat(edit[i]);}
                cursor=field.at[i+1];
            }
        }
        out.write(originalFields,cursor,originalFields.length-cursor);
    }

    float[] field(long card,int state,boolean original)throws IOException{
        return resourceField(resourceByCard.get(card),state,original);
    }
    // Snapshot coordinates while the unmodified master is already open. Keeping
    // the table itself would retain its labels, textures and encoded source.
    Map<Long,float[]> fieldDefaults()throws IOException{
        loadFields();
        Map<Long,float[]> result=new HashMap<>();
        for(Map.Entry<Long,FieldRow> row:fieldRows.entrySet())
            if(row.getValue().values[0]>0)result.put(row.getKey(),row.getValue().values.clone());
        return Collections.unmodifiableMap(result);
    }
    float[] previewField(long card,String art,Map<Long,float[]> defaults)throws IOException{
        Long resource=art.equals(artwork.get(card))?resourceByCard.get(card):resourceForArt.get(art);
        if(resource==null)return null;
        if(defaults!=null)return defaults.get(resource);
        loadFields();
        FieldRow row=fieldRows.get(resource);
        return row==null?null:fieldEdits.getOrDefault(resource,row.values);
    }
    float[] resourceField(Long resource,int state,boolean original)throws IOException{
        if(state<0||state>=3)throw new IOException("无效战场状态");
        loadFields();
        FieldRow row=fieldRows.get(resource);
        if(row==null)throw new IOException("未找到这张卡可用的战场取景数据");
        float[] source=original?row.values:fieldEdits.getOrDefault(resource,row.values);
        return Arrays.copyOfRange(source,state*4,state*4+4);
    }

    private void putFields(long resource,float[] data){
        if(Arrays.equals(data,fieldRows.get(resource).values))fieldEdits.remove(resource);
        else fieldEdits.put(resource,data);
    }

    void setField(long card,int state,float[] values)throws IOException{
        field(card,state,false);
        for(long key:resourcesFor(card)){
            if(fieldRows.containsKey(key))setResourceField(key,state,values);
        }
    }

    Set<Long> fieldPeers(long resource){
        return sharedFields.getOrDefault(resource,Collections.singleton(resource));
    }
    void setResourceField(long resource,int state,float[] values)throws IOException{
        resourceField(resource,state,false);
        if(values!=null){if(values.length!=4)throw new IOException("取景参数数量错误");for(float v:values)if(!Float.isFinite(v)||Math.abs(v)>10)throw new IOException("取景参数超出范围");if(values[0]<=0||values[1]<=0)throw new IOException("取景范围必须大于零");}
        float[] original=fieldRows.get(resource).values;
        float[] next=fieldEdits.getOrDefault(resource,original).clone();
        System.arraycopy(values==null?original:values,values==null?state*4:0,next,state*4,4);
        putFields(resource,next);
    }
    MasterTable copyForEdit()throws IOException{
        MasterTable copy=new MasterTable(bytes);
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())
            copy.byLabel.get(entry.getKey()).set(1,entry.getValue().get(1));
        if(fieldsEdited()){
            copy.loadFields();
            for(Map.Entry<Long,float[]> e:fieldEdits.entrySet())copy.fieldEdits.put(e.getKey(),e.getValue().clone());
        }
        return copy;
    }
    void restoreCardFrom(MasterTable original,long card)throws IOException{
        if(!Objects.equals(artwork.get(card),original.artwork.get(card))||!cardKeys.containsKey(card))throw new IOException("备份与当前卡牌版本不匹配");
        rename(card,original.name(card));
        loadFields();original.loadFields();
        Set<Long> resources=ownedFieldsFor(card);
        if(resources!=null)for(long resource:resources){
            FieldRow from=original.fieldRows.get(resource);
            if(fieldRows.containsKey(resource)&&from!=null)
                putFields(resource,original.fieldEdits.getOrDefault(resource,from.values).clone());
        }
    }
    boolean labelsEdited(){
        for(Map.Entry<String,List<Object>> entry:byLabel.entrySet())
            if(!Objects.equals(originalLabels.get(entry.getKey()),entry.getValue().get(1)))return true;
        return false;
    }
    boolean fieldsEdited(){return !fieldEdits.isEmpty();}
    Map<Long,float[]> changedResourceFields()throws IOException{
        Map<Long,float[]> result=new LinkedHashMap<>();
        for(Map.Entry<Long,float[]> e:fieldEdits.entrySet())result.put(e.getKey(),e.getValue().clone());
        return result;
    }
    Set<Long> resourcesFor(long card){return linkedResources.getOrDefault(resourceGroup.get(card),Collections.emptySet());}
    Set<Long> ownedFieldsFor(long card){
        return ownedStyles.getOrDefault(card,resourcesFor(card));
    }
    private Set<Long> fieldGroup(long card,Long resource)throws IOException{
        if(resource==null||!ownedFieldsFor(card).contains(resource))throw new IOException("战场取景不属于当前卡牌");
        if(resourcesFor(card).contains(resource))return resourcesFor(card);
        return stylePeers.getOrDefault(resource,Collections.singleton(resource));
    }
    void setStyleField(long card,String art,int state,float[] values)throws IOException{
        Long rid=resourceForArt.get(art);
        Set<Long> peers=fieldGroup(card,rid);
        if(resourcesFor(card).contains(rid))throw new IOException("该画版没有独立取景");
        resourceField(rid,state,false);
        for(long peer:peers)if(fieldRows.containsKey(peer))setResourceField(peer,state,values);
    }
    // Collapse duplicate premium rows into their visible face for portable exports.
    Map<String,Long> exportFields(long card,Set<Long> edited){
        Map<String,Long> result=new TreeMap<>();
        Set<Long> owned=ownedFieldsFor(card);
        for(Map.Entry<String,Long> entry:resourceForArt.entrySet()){
            Long rid=entry.getValue();
            if(!edited.contains(rid)||!owned.contains(rid))continue;
            Long canonical=styleRoots.get(rid);
            if(canonical!=null&&!canonical.equals(rid)&&edited.contains(canonical))continue;
            result.put(entry.getKey(),rid);
        }
        return result;
    }
    // Use the same master rows as setField. Foil and special printings do not
    // necessarily have adjacent IDs, and can have separate texture/UV entries.
    Set<String> workshopFieldArts(long card,String art)throws IOException{
        Long resource=resourceForArt.get(art);
        Set<Long> group=fieldGroup(card,resource);
        loadFields();
        if(!fieldRows.containsKey(resource))throw new IOException("当前游戏缺少卡面 "+art+" 的取景参数");
        Set<String> arts=new TreeSet<>();
        for(Map.Entry<String,Long> entry:resourceForArt.entrySet()){
            if(group.contains(entry.getValue())&&fieldRows.containsKey(entry.getValue())&&entry.getKey().matches("[0-9]{7,12}"))
                arts.add(entry.getKey());
        }
        return arts;
    }
    MasterTable rebaseEditsOnto(MasterTable fresh,long restoredCard)throws IOException{
        Set<String> excluded=new HashSet<>();
        for(long target:nameTargets(restoredCard))excluded.add(cardKeys.get(target));
        for(long card:cardKeys.keySet())if(!excluded.contains(cardKeys.get(card))&&fresh.cardKeys.containsKey(card)&&!Objects.equals(name(card),originalLabels.get(cardKeys.get(card))))fresh.rename(card,name(card));
        Set<Long> omitted=ownedFieldsFor(restoredCard);for(Map.Entry<Long,float[]> entry:changedResourceFields().entrySet())if(!omitted.contains(entry.getKey()))for(int state=0;state<3;state++)fresh.setResourceField(entry.getKey(),state,Arrays.copyOfRange(entry.getValue(),state*4,state*4+4));return fresh;
    }
    // Measure with the same serializers used for output, without retaining either
    // the raw MessagePack or a second copy wrapped in a literal-only LZ4 block.
    private final class TableEdit {
        final String name;
        final int offset,oldLength,rawLength,size;
        TableEdit(String name)throws IOException{
            this.name=name;
            List<Number> entry=directory.get(name);
            offset=entry.get(0).intValue();
            oldLength=entry.get(1).intValue();
            DataOutputStream counter=new DataOutputStream(new OutputStream(){
                @Override public void write(int b){}
                @Override public void write(byte[] b,int off,int len){}
            });
            writeRaw(counter);
            rawLength=counter.size();
            // ext32 header (6), int32 length (5), token (1), extra literal lengths.
            long length=12L+rawLength+(rawLength<15?0:1+(rawLength-15)/255);
            if(length>Integer.MAX_VALUE)throw new IOException("主表过大");
            size=(int)length;
        }
        void writeRaw(DataOutputStream out)throws IOException{
            if(name.equals("MasterTextLabel"))write(out,labels);
            else encodeFields(out);
        }
        void writeTo(DataOutputStream out)throws IOException{
            int before=out.size();
            out.writeByte(0xc9);out.writeInt(size-6);out.writeByte(99);
            out.writeByte(210);out.writeInt(rawLength);
            out.writeByte(Math.min(rawLength,15)<<4);
            if(rawLength>=15){
                int remaining=rawLength-15;
                while(remaining>=255){out.writeByte(255);remaining-=255;}
                out.writeByte(remaining);
            }
            writeRaw(out);
            if(out.size()-before!=size)throw new IOException("主表编码长度不匹配");
        }
    }

    private final class Encoding {
        final List<TableEdit> edits=new ArrayList<>(2);
        final ByteArrayOutputStream header=new ByteArrayOutputStream();
        final int size;
        Encoding()throws IOException{
            if(labelsEdited())edits.add(new TableEdit("MasterTextLabel"));
            if(fieldsEdited())edits.add(new TableEdit("CardResourceMaster"));
            if(edits.isEmpty()){size=bytes.length;return;}
            // Directory order may differ from the order of the blocks in the file.
            edits.sort(Comparator.comparingInt(edit->edit.offset));
            int cursor=0;
            long length=bytes.length-start;
            for(TableEdit edit:edits){
                if(edit.offset<cursor||edit.oldLength<0||edit.offset>bytes.length-start-edit.oldLength)
                    throw new IOException("资源目录无效");
                cursor=edit.offset+edit.oldLength;
                length+=edit.size-edit.oldLength;
            }
            DataOutputStream out=new DataOutputStream(header);
            out.writeByte(0xdf);out.writeInt(directory.size());
            for(Map.Entry<String,List<Number>> entry:directory.entrySet()){
                write(out,entry.getKey());
                int position=entry.getValue().get(0).intValue(),entrySize=entry.getValue().get(1).intValue();
                int adjusted=position;
                for(TableEdit edit:edits){
                    if(position>edit.offset)adjusted+=edit.size-edit.oldLength;
                    if(entry.getKey().equals(edit.name))entrySize=edit.size;
                }
                out.writeByte(0x92);out.writeByte(0xd2);out.writeInt(adjusted);
                out.writeByte(0xd2);out.writeInt(entrySize);
            }
            length+=header.size();
            if(length>Integer.MAX_VALUE)throw new IOException("主表过大");
            size=(int)length;
        }
        void writeTo(OutputStream target)throws IOException{
            if(edits.isEmpty()){target.write(bytes);return;}
            header.writeTo(target);
            DataOutputStream out=new DataOutputStream(target);
            int cursor=start;
            for(TableEdit edit:edits){
                int position=start+edit.offset;
                out.write(bytes,cursor,position-cursor);
                edit.writeTo(out);
                cursor=position+edit.oldLength;
            }
            out.write(bytes,cursor,bytes.length-cursor);
        }
    }

    void encodeTo(OutputStream target)throws IOException{
        new Encoding().writeTo(target);
    }

    byte[] encode()throws IOException{
        Encoding plan=new Encoding();
        if(plan.edits.isEmpty())return bytes;
        // The buffer is sized exactly and never reused after being returned.
        class Result extends ByteArrayOutputStream {
            Result(){super(plan.size);}
            byte[] finish()throws IOException{
                if(count!=plan.size||buf.length!=count)throw new IOException("主表编码长度不匹配");
                return buf;
            }
        }
        Result result=new Result();
        plan.writeTo(result);
        return result.finish();
    }

    static byte[] unpackLz4(byte[] input,int from,int length) throws IOException {
        if(length<0||length>128*1024*1024)throw new IOException("主表过大");
        byte[] output=new byte[length];
        unpackLz4(input,from,input.length-from,output,length);
        return output;
    }

    // The buffers can outlive one block. Neither stale input nor spare output
    // capacity is part of the current block's declared lengths.
    static void unpackLz4(byte[] input,int from,int packed,byte[] output,int length) throws IOException {
        if(from<0||packed<0||from>input.length-packed||length<0||length>output.length||length>128*1024*1024)
            throw new IOException("LZ4 区块越界");
        int p=from,end=from+packed,q=0;
        while(p<end){
            int token=input[p++]&255, literals=token>>>4;
            if(literals==15){
                int extra;
                do{
                    if(p>=end)throw new IOException("LZ4 字面量长度不完整");
                    extra=input[p++]&255;
                    literals+=extra;
                    if(literals>length-q)throw new IOException("LZ4 字面量越界");
                }while(extra==255);
            }
            if(literals>end-p||literals>length-q)throw new IOException("LZ4 字面量越界");
            System.arraycopy(input,p,output,q,literals);p+=literals;q+=literals;
            if(p==end)break;
            if(end-p<2)throw new IOException("LZ4 距离不完整");
            int distance=(input[p++]&255)|((input[p++]&255)<<8);
            if(distance==0||distance>q)throw new IOException("LZ4 距离无效");
            int count=(token&15)+4;
            if(count==19){
                int extra;
                do{
                    if(p>=end)throw new IOException("LZ4 匹配长度不完整");
                    extra=input[p++]&255;
                    count+=extra;
                    if(count>length-q)throw new IOException("LZ4 匹配越界");
                }while(extra==255);
            }
            if(count>length-q)throw new IOException("LZ4 匹配越界");
            while(count-->0){output[q]=output[q-distance];q++;}
        }
        if(q!=length)throw new IOException("LZ4 长度不匹配");
    }

    private static final class Extension {
        final int type,offset,length;
        Extension(int type,int offset,int length){this.type=type;this.offset=offset;this.length=length;}
    }

    private static final class Reader {
        final byte[] bytes;
        final ByteArrayInputStream stream;
        final DataInputStream input;
        final int end;
        Reader(byte[] bytes){this(bytes,0,bytes.length);}
        Reader(byte[] bytes,int offset,int size){
            this.bytes=bytes;end=offset+size;
            stream=new ByteArrayInputStream(bytes,offset,size);
            input=new DataInputStream(stream);
        }
        int position(){return end-stream.available();}
        int consume(int n)throws IOException{
            int at=position();
            if(n<0||n>stream.available()||stream.skip(n)!=n)throw new IOException("MessagePack 长度超出文件");
            return at;
        }
        String text(int n)throws IOException{return new String(bytes,consume(n),n,StandardCharsets.UTF_8);}
        byte[] data(int n)throws IOException{
            if(n<0||n>stream.available())throw new IOException("MessagePack 长度超出文件");
            byte[] result=new byte[n];input.readFully(result);return result;
        }
        Object read()throws IOException {
            int type=input.readUnsignedByte();
            if(type<=127)return type;
            if(type>=224)return (int)(byte)type;
            if((type&0xe0)==0xa0)return text(type&31);
            if((type&0xf0)==0x90)return array(type&15);
            if((type&0xf0)==0x80)return map(type&15);
            switch(type){
                case 0xc0:return null;
                case 0xc2:return false;
                case 0xc3:return true;
                case 0xc4:return data(input.readUnsignedByte());
                case 0xc5:return data(input.readUnsignedShort());
                case 0xc6:return data(input.readInt());
                case 0xc7:return extension(input.readUnsignedByte());
                case 0xc8:return extension(input.readUnsignedShort());
                case 0xc9:return extension(input.readInt());
                case 0xca:return input.readFloat();
                case 0xcb:return input.readDouble();
                case 0xcc:return input.readUnsignedByte();
                case 0xcd:return input.readUnsignedShort();
                case 0xce:return Integer.toUnsignedLong(input.readInt());
                case 0xcf:case 0xd3:return input.readLong();
                case 0xd0:return input.readByte();
                case 0xd1:return input.readShort();
                case 0xd2:return input.readInt();
                case 0xd4:return extension(1);
                case 0xd5:return extension(2);
                case 0xd6:return extension(4);
                case 0xd7:return extension(8);
                case 0xd8:return extension(16);
                case 0xd9:return text(input.readUnsignedByte());
                case 0xda:return text(input.readUnsignedShort());
                case 0xdb:return text(input.readInt());
                case 0xdc:return array(input.readUnsignedShort());
                case 0xdd:return array(input.readInt());
                case 0xde:return map(input.readUnsignedShort());
                case 0xdf:return map(input.readInt());
                default:throw new IOException("未知 MessagePack 标记 "+type);
            }
        }
        int arrayLength()throws IOException{
            int tag=input.readUnsignedByte();
            if((tag&0xf0)==0x90)return tag&15;
            if(tag==0xdc)return input.readUnsignedShort();
            if(tag==0xdd){int n=input.readInt();if(n>=0&&n<=stream.available())return n;}
            throw new IOException("无效的资源表数组");
        }
        Extension extension(int n)throws IOException{return new Extension(input.readByte(),consume(n),n);}
        List<Object> array(int n)throws IOException{
            if(n<0||n>stream.available())throw new IOException("无效数组长度");
            List<Object> list=new ArrayList<>(Math.min(n,4096));
            for(int i=0;i<n;i++)list.add(read());
            return list;
        }
        Map<Object,Object> map(int n)throws IOException{
            if(n<0||n>stream.available()/2)throw new IOException("无效字典长度");
            Map<Object,Object> map=new LinkedHashMap<>();
            for(int i=0;i<n;i++)map.put(read(),read());
            return map;
        }
    }

    private static void write(DataOutputStream out,Object value)throws IOException{
        if(value instanceof String){
            byte[] data=((String)value).getBytes(StandardCharsets.UTF_8);
            if(data.length<32)out.writeByte(0xa0|data.length);
            else if(data.length<256){out.writeByte(0xd9);out.writeByte(data.length);}
            else if(data.length<65536){out.writeByte(0xda);out.writeShort(data.length);}
            else{out.writeByte(0xdb);out.writeInt(data.length);}
            out.write(data);
        }else if(value instanceof List){
            List<?> list=(List<?>)value;
            if(list.size()<16)out.writeByte(0x90|list.size());
            else{out.writeByte(0xdd);out.writeInt(list.size());}
            for(Object item:list)write(out,item);
        }else if(value==null)out.writeByte(0xc0);
        else throw new IOException("文本表字段格式不受支持");
    }
}

