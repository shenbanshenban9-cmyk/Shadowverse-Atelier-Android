package com.atelier.android;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import org.json.*;

/** Rehearse the exact master-data part of a version switch on a read-only local fixture. */
public final class ModLibraryMasterTest {
    private static final long CARD=11064120L, OTHER=10831310L;
    private static void check(boolean ok,String label){
        if(!ok)throw new AssertionError(label);
    }
    private static JSONObject pack(MasterTable table,long card,boolean title,boolean field)throws Exception{
        JSONObject snapshot=new JSONObject();
        if(title)snapshot.put("names",new JSONObject().put(Long.toString(card),table.name(card)));
        if(field){
            JSONObject fields=new JSONObject();
            for(Map.Entry<Long,float[]> row:table.changedResourceFields().entrySet()){
                if(!table.resourcesFor(card).contains(row.getKey()))continue;
                JSONArray values=new JSONArray();
                for(float n:row.getValue())values.put((double)n);
                fields.put(Long.toString(row.getKey()),values);
            }
            if(fields.length()==0)throw new AssertionError("fixture has no fields");
            snapshot.put("fields",fields);
        }
        return snapshot;
    }
    private static MasterTable swap(MasterTable original,MasterTable data,JSONObject from,JSONObject to)throws Exception{
        MasterTable current=new MasterTable(data.encode());
        EditJournal.restore(new JSONObject(from.toString()),current,original);
        int expected=0;
        for(String section:new String[]{"names","fields","homes"})if(to.has(section))expected+=to.getJSONObject(section).length();
        check(EditJournal.replay(new JSONObject(to.toString()),current,original)==expected,"replay");
        return new MasterTable(current.encode());
    }
    public static void main(String[] args)throws Exception{
        byte[] raw=Files.readAllBytes(Paths.get(args[0]));
        MasterTable original=new MasterTable(raw),one=new MasterTable(raw),two=new MasterTable(raw);
        float[] framing={0.15f,0.23f,0.11f,0.1f};
        one.rename(OTHER,"另一张");one.rename(CARD,"初版");one.setField(CARD,0,framing);
        two.rename(CARD,"新版");
        JSONObject a=pack(one,CARD,true,true),b=pack(two,CARD,true,false),artOnly=new JSONObject();
        MasterTable after=swap(original,one,a,b);
        check("新版".equals(after.name(CARD))&&"另一张".equals(after.name(OTHER)),"target title");
        check(Arrays.equals(original.field(CARD,0,false),after.field(CARD,0,false)),"removed framing");
        after=swap(original,after,b,a);
        check("初版".equals(after.name(CARD))&&Arrays.equals(framing,after.field(CARD,0,false)),"rollback");
        after=swap(original,after,a,artOnly);
        check(original.name(CARD).equals(after.name(CARD))&&"另一张".equals(after.name(OTHER)),"only art active");
        check(Arrays.equals(original.field(CARD,0,false),after.field(CARD,0,false)),"original framing");
        after=swap(original,after,artOnly,a);
        check("初版".equals(after.name(CARD))&&Arrays.equals(framing,after.field(CARD,0,false)),"reapply");
        System.out.println("PASS Android card version switching, name and field removal, rollback, reapply, unrelated cards");
        long linked=10734120L;
        if(original.cardKeys.containsKey(linked)){
            MasterTable linkedData=new MasterTable(raw);
            linkedData.rename(linked,"联动版本");
            MasterTable linkedRestored=swap(original,linkedData,pack(linkedData,linked,true,false),artOnly);
            for(String alias:new String[]{"ENT_107341200","ENT_107341250"}){
                if(original.byLabel.containsKey(alias))check(Objects.equals(original.byLabel.get(alias).get(1),
                    linkedRestored.byLabel.get(alias).get(1)),"linked "+alias);
            }
            System.out.println("PASS Android special summon label restoration");
        }
    }
}
