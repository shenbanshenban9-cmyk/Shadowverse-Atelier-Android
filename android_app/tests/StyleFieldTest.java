package com.atelier.android;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

/** Pass a local unmodified master, card ID and alternate face ID. Never writes game data. */
public final class StyleFieldTest {
    public static void main(String[] args) throws Exception {
        MasterTable src=new MasterTable(Files.readAllBytes(Paths.get(args[0])));
        long card=Long.parseLong(args[1]);
        String art=args[2],base=src.artwork.get(card);
        long rid=src.resourceForArt.get(art);
        float[] before=src.previewField(card,base,null);
        MasterTable edit=src.copyForEdit();
        float[] expected=src.previewField(card,art,null).clone();
        for(int i=0;i<3;i++){
            expected[4*i+2]+=.08f;
            expected[4*i+3]+=.12f;
            edit.setStyleField(card,art,i,Arrays.copyOfRange(expected,4*i,4*i+4));
        }
        MasterTable saved=new MasterTable(edit.encode());
        if(!Arrays.equals(before,saved.previewField(card,base,null)))throw new AssertionError("base changed");
        if(!Arrays.equals(expected,saved.previewField(card,art,null)))throw new AssertionError("style lost");
        Set<String> targets=saved.workshopFieldArts(card,art);
        if(!new HashSet<>(Arrays.asList(art,saved.premiumArt.get(art))).containsAll(targets)||!targets.contains(art))throw new AssertionError("ownership");
        Set<Long> edited=new HashSet<>();
        for(String key:targets){
            long peer=saved.resourceForArt.get(key);
            edited.add(peer);
            for(int i=0;i<3;i++)if(!Arrays.equals(saved.resourceField(peer,i,false),Arrays.copyOfRange(expected,4*i,4*i+4)))throw new AssertionError("foil");
        }
        if(!saved.exportFields(card,edited).equals(Collections.singletonMap(art,rid)))throw new AssertionError("export");
        for(int i=0;i<3;i++)saved.setField(card,i,src.field(card,i,false));
        if(!Arrays.equals(expected,saved.previewField(card,art,null)))throw new AssertionError("style overwritten");
        try{saved.workshopFieldArts(-1,art);throw new AssertionError("wrong card accepted");}
        catch(java.io.IOException expectedFailure){}
        System.out.println("PASS styles "+targets+" base voice="+src.voices.get(card)+" alt="+src.artVoices.get(art));
    }
}
