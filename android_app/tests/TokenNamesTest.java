package com.atelier.android;

import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;

/** Uses the same read-only local master fixture as CardPrintingsTest. */
public final class TokenNamesTest {
    private static void check(boolean ok,String what){
        if(!ok)throw new AssertionError(what);
    }
    private static String label(MasterTable m,String key){
        return String.valueOf(m.byLabel.get(key).get(1));
    }
    public static void main(String[] args)throws Exception{
        byte[] raw=Files.readAllBytes(Paths.get(args[0]));
        MasterTable original=new MasterTable(raw),edit=new MasterTable(raw);
        Map<Long,String> expected=new LinkedHashMap<>();
        int pairs=0;
        for(long copy:original.types.keySet()){
            if(original.packIds.getOrDefault(copy,0L)!=81002L)continue;
            long token=Long.parseLong(original.artwork.get(copy))/10;
            check(original.nameTargets(copy).contains(token)&&original.nameTargets(token).contains(copy),"peer "+copy);
            String title="衍生测试"+copy;
            edit.rename(++pairs%2==0?copy:token,title);
            expected.put(copy,title);expected.put(token,title);
        }
        check(pairs>=43,"missing token cases");
        MasterTable saved=new MasterTable(edit.encode());
        int matched=0;
        for(long id:saved.cardKeys.keySet()){
            String title=null;
            for(long target:saved.nameTargets(id))if(expected.containsKey(target))title=expected.get(target);
            if(title!=null)matched++;
            check(Objects.equals(saved.name(id),title==null?original.name(id):title),"unexpected label "+id);
        }
        check(matched>=pairs*4&&!saved.fieldsEdited(),"form coverage");
        for(String key:Arrays.asList("SD_10154110_01","SD_86254110_01")){
            check(label(saved,key).contains("衍生测试86254140")&&label(saved,key).contains("衍生测试86254150"),key);
        }
        check(!original.nameTargets(10104120L).contains(86204120L),"ordinary art copies");
        MasterTable legacy=new MasterTable(raw);
        long a=86204130L,b=90004110L;
        legacy.byLabel.get(legacy.cardKeys.get(a)).set(1,"单边旧版");
        legacy=new MasterTable(legacy.encode());
        check(!legacy.namesMatch(a,"单边旧版"),"split fixture");
        MasterTable draft=legacy.copyForEdit();
        draft.rename(a,"单边旧版");
        check(draft.namesMatch(a,"单边旧版")&&draft.nameEdited(a),"same-name save");
        JSONObject checkpoint=CardDraft.snapshot(draft,Collections.singleton(a),a,0);
        check(checkpoint!=null,"repair-only draft");
        MasterTable replay=CardDraft.replay(checkpoint,legacy,new HashSet<>());
        check(replay.namesMatch(b,"单边旧版"),"draft replay");
        JSONObject history=new JSONObject().put("names",new JSONObject().put(""+a,"单边旧版"));
        EditJournal.checkTokenRecovery(history,legacy,original);
        MasterTable conflict=legacy.copyForEdit();
        conflict.byLabel.get(conflict.cardKeys.get(b)).set(1,"其他工具的改动");
        try{EditJournal.checkTokenRecovery(history,conflict,original);throw new AssertionError("conflict");}
        catch(java.io.IOException expectedConflict){check(conflict.name(b).equals("其他工具的改动"),"preserve conflict");}
        check(EditJournal.replay(history,legacy,original)==1&&legacy.namesMatch(b,"单边旧版"),"old mod reapply");
        EditJournal.restore(history,legacy,original);
        check(legacy.namesMatch(b,original.name(b)),"restore");
        draft.rename(10131320L,"独立再版");
        MasterTable rebased=draft.rebaseEditsOnto(new MasterTable(raw),a);
        check(rebased.namesMatch(a,original.name(a))&&rebased.name(10131320L).equals("独立再版"),"rebase");
        Path tmp=Files.createTempDirectory(Paths.get(args[1]),"token-journal-");
        try {
            EditJournal journal=new EditJournal(tmp.toFile());
            journal.master(draft);journal.removeCard(a,draft);
            JSONObject names=journal.read().getJSONObject("names");
            check(!names.has(""+a)&&!names.has(""+b)&&names.has("10131320"),"journal cleanup");
        } finally {
            Files.deleteIfExists(tmp.resolve("applied-edits-v1.1.json"));
            Files.deleteIfExists(tmp);
        }
        System.out.println("TokenNamesTest PASS pairs="+pairs+" checked labels="+matched+" all rows="+saved.cardKeys.size());
    }
}
