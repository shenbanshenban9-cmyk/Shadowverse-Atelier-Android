package com.atelier.android;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Offline face-only update. No game assets, network, or Android runtime needed. */
public final class WorkshopFoilSyncTest {
    private static final String ID="0123456789abcdef0123456789abcdef", CARD="11064120";
    private static final String FACE="Assets/_Wizard2Resources/Card/Textures/110641200";
    private static final String HD="Card/Materials/110641210_M", LOW="Card/MaterialsLow/110641210_M";

    private static void check(boolean valid){if(!valid)throw new AssertionError();}

    private static JSONObject request(int version,String... parts)throws Exception{
        JSONObject card=new JSONObject().put("cardId",CARD).put("parts",new JSONArray(Arrays.asList(parts)));
        JSONObject receipt=new JSONObject().put("id",ID).put("modVersion",version)
                .put("cards",new JSONObject().put(CARD,card));
        return new JSONObject().put("workshop",true).put("count",1).put("workshopReceipt",receipt);
    }

    private static void printings(String prefix){
        String original=prefix+"00",evolved=prefix+"01",alt=prefix+"02",after=prefix+"03";
        String split=prefix+"04",embedded=prefix+"06";
        Set<String> paths=new HashSet<>();
        for(String id:Arrays.asList(original,evolved,alt,after)){
            paths.add(CardArtTargets.FACE+id);
            paths.add("Card/Header/log_"+id);
        }
        paths.add(CardArtTargets.FACE+split+"_back");
        paths.add(CardArtTargets.FACE+split+"_front");
        paths.add("Card/Materials/"+embedded+"_M");
        Map<String,CardArtTargets.Target> faces=CardArtTargets.collect(original,evolved,true,
            Arrays.asList(alt,split,embedded),paths);
        check(faces.size()==6&&faces.get(after).label.equals("异画 1 · 进化后"));
        check(faces.get(evolved).label.equals("原画 · 进化后"));
        check(CardArtTargets.peers(faces,paths,original).equals(Collections.singletonList(faces.get(alt))));
        check(CardArtTargets.peers(faces,paths,evolved).equals(Collections.singletonList(faces.get(after))));
        check(CardArtTargets.peers(faces,paths,after).equals(Collections.singletonList(faces.get(evolved))));
        check(CardArtTargets.peers(faces,paths,split).isEmpty());
        check(CardArtTargets.peers(faces,paths,embedded).isEmpty());
        check(CardArtTargets.peers(faces,paths,prefix+"10").isEmpty());
        String crest=CardArtTargets.CREST,avatar="UI/Emblem/utx_tex_em_";
        Collections.addAll(paths,crest+original,avatar+original,crest+alt,avatar+alt,avatar+after,crest+"900000000");
        Map<Long,Integer> types=new HashMap<>();
        Map<Long,String> arts=new HashMap<>();
        types.put(1L,1);arts.put(1L,original);
        Map<String,Integer> kinds=CardArtTargets.symbolTypes(original,Collections.emptySet(),types,arts);
        check(CardArtTargets.symbols(faces,kinds,paths).isEmpty());
        types.put(2L,6);arts.put(2L,original);
        types.put(3L,7);arts.put(3L,"900000000");
        kinds=CardArtTargets.symbolTypes(original,Collections.emptySet(),types,arts);
        Map<String,String> icons=CardArtTargets.symbols(faces,kinds,paths);
        check(icons.size()==2);
        check(icons.get(crest+alt).equals("异画 1 · 纹章"));
        check(icons.get(crest+original).equals("原画 · 纹章"));
        types.put(2L,7);
        kinds=CardArtTargets.symbolTypes(original,Collections.singleton(3L),types,arts);
        icons=CardArtTargets.symbols(faces,kinds,paths);
        check(icons.size()==3&&icons.get(crest+alt).equals("异画 1 · 信仰"));
        check(!icons.containsKey(avatar+after));
        check(icons.get(crest+"900000000").startsWith("关联图标"));
        paths.remove(CardArtTargets.FACE+after);
        check(CardArtTargets.peers(faces,paths,evolved).isEmpty());
        Map<String,CardArtTargets.Target> spell=CardArtTargets.collect(original,evolved,false,
            Collections.singleton(alt),paths);
        check(spell.size()==2&&!spell.containsKey(evolved)&&!spell.containsKey(after));
    }

    private static void crossPrefix(long owner,JSONObject active)throws Exception{
        String base="110641200",evo="110641201",alt="987654302",after="987654303";
        Set<String> paths=new HashSet<>();
        for(String art:Arrays.asList(base,evo,alt,after)){
            paths.add(CardArtTargets.FACE+art);
            paths.add("Card/Header/log_"+art);
        }
        Set<String> prints=CardArtTargets.collect(base,evo,true,Collections.singleton(alt),paths).keySet();
        Map<String,Long> one=Collections.singletonMap(FACE,owner);
        // Only the base is in the package. An unselected alternate shares its foil.
        check(WorkshopFoilSync.targets(one,active,art->art.equals(alt)||art.equals(base)?HD:art,
            id->prints).isEmpty());
        check(WorkshopFoilSync.targets(one,active,art->art.equals(base)?HD:art,id->prints).size()==2);
        Set<String> owned=CardArtTargets.resources(prints,art->"Card/Materials/"+(Long.parseLong(art)+10)+"_M");
        check(owned.contains(CardArtTargets.FACE+after)&&owned.contains("Card/Header/log_"+after));
        check(owned.contains("Card/Materials/987654313_M")&&owned.contains("Card/MaterialsLow/987654313_M"));
        check(!owned.contains(CardArtTargets.FACE+"987654305")&&!owned.contains("Card/Materials/987654315_M"));
    }

    public static void main(String[] args)throws Exception{
        printings("1047412");
        printings("1087411");
        long owner=Long.parseLong(CARD);
        Map<String,Long> incoming=new LinkedHashMap<>();
        incoming.put(FACE,owner);
        incoming.put(FACE+"_front",owner);
        incoming.put("Card/Header/log_110641200",owner);
        JSONObject active=new JSONObject().put(HD,new JSONObject().put("owner",CARD))
                .put(LOW,new JSONObject().put("owner",CARD));
        crossPrefix(owner,active);
        java.util.function.Function<Long,Collection<String>> prints=id->Collections.singleton("110641200");
        Map<String,String> targets=WorkshopFoilSync.targets(incoming,active,art->{
            check("110641200".equals(art));return HD;
        },prints);
        check(targets.size()==2&&FACE.equals(targets.get(HD))&&FACE.equals(targets.get(LOW)));
        check(!incoming.containsKey(HD)&&!incoming.containsKey(LOW));
        incoming.put(HD,owner);
        incoming.put(LOW,owner);
        check(WorkshopFoilSync.targets(incoming,active,art->HD,prints).isEmpty());
        check(WorkshopFoilSync.targets(Collections.singletonMap(FACE,owner+1),active,art->HD,prints).isEmpty());
        check(WorkshopFoilSync.targets(Collections.singletonMap(FACE,owner),new JSONObject(),art->HD,prints).isEmpty());

        File root=Files.createTempDirectory("workshop-foil-").toFile();
        try{
            WorkshopInstall.record(root,request(1,"卡面","闪卡","语音"));
            WorkshopInstall.record(root,request(2,"卡面"));
            JSONObject versions=WorkshopInstall.installed(root).getJSONArray("items").getJSONObject(0)
                    .getJSONObject("versions").getJSONObject(CARD);
            check(versions.getInt("卡面")==2&&versions.getInt("闪卡")==1&&versions.getInt("语音")==1);
        }finally{
            WorkshopInstall.forget(root,0);
            Files.delete(root.toPath());
        }
        System.out.println("PASS Android cross-prefix printings, shared material protection, explicit effects and ledger");
    }
}
