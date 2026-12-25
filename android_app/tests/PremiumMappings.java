package com.atelier.android;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;

public class PremiumMappings {
    private static void check(MasterTable m, String art, String expected) {
        String actual=m.premiumArt.get(art);
        if(!expected.equals(actual))throw new AssertionError(art+" => "+actual+"; expected "+expected);
    }

    public static void main(String[] args)throws Exception{
        MasterTable m=new MasterTable(Files.readAllBytes(Paths.get(args[0])));
        int followers=0,other=0;
        for(long card:m.catalogGroups.keySet()){
            boolean follower=m.types.getOrDefault(card,0)==1;
            for(String art:m.styleArt.getOrDefault(card,Collections.emptyList())){
                String foil=m.premiumArt.get(art);
                if(foil==null||foil.equals(art))throw new AssertionError(card+" "+art+" => "+foil);
                if(follower){
                    check(m,Long.toString(Long.parseLong(art)+1),Long.toString(Long.parseLong(foil)+1));
                    followers++;
                }else other++;
            }
        }
        check(m,"108641202","108641212");
        check(m,"108641203","108641213");
        check(m,"107341102","107341112");
        // These spells/amulets use paired style records, not the usual +10.
        // The next numeric ID is the foil, never a new evolved artwork.
        int irregular=0;
        for(int n:new int[]{61,63,65,67,77,79}){
            String art=String.valueOf(100000000+n),foil=String.valueOf(100000001+n);
            if(args.length==2&&"--available".equals(args[1])
                    &&!m.premiumArt.containsKey(art)&&!m.premiumArt.containsKey(foil)
                    &&m.styleArt.values().stream().noneMatch(list->list.contains(art)||list.contains(foil)))continue;
            check(m,art,foil);
            if(m.premiumArt.containsKey(foil))throw new AssertionError("Bogus evolution for "+art);
            irregular++;
        }
        System.out.println("PASS style mappings: "+followers+" follower, "+other+" other, "+irregular+"/6 irregular IDs present");
    }
}
