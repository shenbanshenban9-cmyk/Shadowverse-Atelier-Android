package com.atelier.android;

import java.util.*;
import java.util.function.Function;

/** The editor and the optional multi-print crop must agree on the exact art and evolution. */
final class CardArtTargets {
    static final String FACE="Assets/_Wizard2Resources/Card/Textures/";
    static final class Target {
        final String art,before,label;
        final int state;
        Target(String art,String before,int group,boolean follower,int state){
            this.art=art;
            this.before=before;
            this.state=state;
            this.label=(group==0?"原画":"异画 "+group)+(follower?(state==0?" · 进化前":" · 进化后"):"");
        }
    }
    static Map<String,Target> collect(String base,String evolved,boolean follower,
            Collection<String> alternates,Set<String> paths){
        Map<String,Target> result=new LinkedHashMap<>();
        if(base==null)return result;
        result.put(base,new Target(base,base,0,follower,0));
        if(follower&&evolved!=null&&!evolved.equals(base))
            result.put(evolved,new Target(evolved,base,0,true,1));
        int group=0;
        for(String art:alternates){
            if(result.containsKey(art)||!art.matches("[0-9]{7,12}"))continue;
            result.put(art,new Target(art,art,++group,follower,0));
            if(!follower)continue;
            String after=Long.toString(Long.parseLong(art)+1);
            if(result.containsKey(after)||alternates.contains(after)||!paths.contains("Card/Header/log_"+after))continue;
            if(paths.contains(FACE+after)||paths.contains("Card/Materials/"+after+"_M")||paths.contains(FACE+after+"_front"))
                result.put(after,new Target(after,art,group,true,1));
        }
        return result;
    }

    static final String CREST="Card/IconCrest/CRT_";
    // Master types 5 and 6 are crests, 7 is faith. Both use battle textures.
    // UI/Emblem is a separate player profile asset.
    static Map<String,Integer> symbolTypes(String base,Set<Long> linked,Map<Long,Integer> types,Map<Long,String> arts){
        Map<String,Integer> kinds=new TreeMap<>();
        for(Map.Entry<Long,Integer> row:types.entrySet()){
            int type=row.getValue();
            if(type<5||type>7)continue;
            String art=arts.get(row.getKey());
            if(art!=null&&!art.isEmpty()&&(art.equals(base)||linked.contains(row.getKey())))kinds.put(art,type);
        }
        return kinds;
    }
    static Map<String,String> symbols(Map<String,Target> targets,Map<String,Integer> kinds,Set<String> paths){
        Map<String,String> result=new LinkedHashMap<>();
        if(targets.isEmpty())return result;
        String base=targets.values().iterator().next().before;
        for(Target t:targets.values())if(t.state==0)
            addSymbol(result,paths,t.art,t.label.replace(" · 进化前",""),kinds.getOrDefault(t.art,kinds.get(base)));
        for(Map.Entry<String,Integer> entry:kinds.entrySet())
            addSymbol(result,paths,entry.getKey(),"关联图标 "+entry.getKey(),entry.getValue());
        return result;
    }
    private static void addSymbol(Map<String,String> out,Set<String> paths,String art,String title,Integer type){
        if(type!=null&&paths.contains(CREST+art))out.putIfAbsent(CREST+art,title+(type==7?" · 信仰":" · 纹章"));
    }

    static boolean independent(Set<String> paths,String art){
        return paths.contains(FACE+art)&&!paths.contains(FACE+art+"_front")&&!paths.contains(FACE+art+"_back");
    }
    /** Include the precise evolved IDs of alternate printings, even across unrelated numeric prefixes. */
    static Set<String> resources(Collection<String> arts,Function<String,String> premium){
        Set<String> result=new HashSet<>();
        for(String art:arts){
            result.add(FACE+art);
            result.add(CREST+art);
            result.add("UI/Emblem/utx_tex_em_"+art); // Retain legacy restore support.
            result.add(FACE+art+"_front");
            result.add(FACE+art+"_back");
            result.add("Card/Header/log_"+art);
            String high=premium.apply(art);
            result.add("Card/Materials/"+art+"_M");
            result.add("Card/MaterialsLow/"+art+"_M");
            result.add(high);
            result.add(high.replace("Materials/","MaterialsLow/"));
        }
        return result;
    }
    static List<Target> peers(Map<String,Target> targets,Set<String> paths,String art){
        Target source=targets.get(art);
        if(source==null||!independent(paths,art))return Collections.emptyList();
        List<Target> result=new ArrayList<>();
        for(Target target:targets.values())
            if(target!=source&&target.state==source.state&&independent(paths,target.art))result.add(target);
        return result;
    }
}
