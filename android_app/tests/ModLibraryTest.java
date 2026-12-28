package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Offline profile fixtures. No game resources, accounts or Android device are needed. */
public final class ModLibraryTest {
    private static final long CARD=11064120,OTHER=11064121;
    private static final String WORK="1234567890abcdef1234567890abcdef";
    private static final String ART="Card/Textures/11064120",AUDIO="sound/Android/sample";
    private static void check(boolean flag){if(!flag)throw new AssertionError();}
    interface Action{void run()throws Exception;}
    private static void rejects(Action action)throws Exception{
        try{action.run();}catch(IOException expected){return;}
        throw new AssertionError("expected rejection");
    }
    private static InputStream bytes(String text){return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));}
    private static void record(File root,long owner,int version)throws Exception{
        record(root,owner,version,WORK,"卡面");
    }
    private static void record(File root,long owner,int version,String work,String part)throws Exception{
        JSONObject card=new JSONObject().put("cardId",Long.toString(owner)).put("parts",new JSONArray().put(part));
        JSONObject receipt=new JSONObject().put("id",work).put("modVersion",version)
            .put("cards",new JSONObject().put(Long.toString(owner),card));
        WorkshopInstall.record(root,new JSONObject().put("workshop",true).put("count",1).put("workshopReceipt",receipt));
    }
    private static JSONObject snapshot(AppliedResources applied,File root)throws Exception{
        JSONObject row=new JSONObject().put("name","昔日模组").put("group","cards").put("key",Long.toString(CARD))
            .put("tags",new JSONArray().put("卡面"));
        JSONObject file=applied.index().getJSONObject(ART).put("name",ART).put("target","original")
            .put("baseline",PausedMods.digest(bytes("original")));
        return new JSONObject().put("master","fixture").put("server","cn").put("item",row).put("edits",new JSONObject())
            .put("resources",new JSONArray().put(file)).put("installed",WorkshopInstall.snapshot(root,CARD));
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory("mod-library-").toFile();
        ModLibrary library=new ModLibrary(root);
        library.write(new JSONObject().put("groups",new JSONArray().put("主教")).put("sets",new JSONArray()));
        File second=Files.createTempDirectory("another-channel-").toFile();
        check(new ModLibrary(second).read().getJSONObject("data").length()==0);
        check("主教".equals(library.read().getJSONObject("data").getJSONArray("groups").get(0)));
        check(library.versions(CARD).getJSONArray("versions").length()==0);
        rejects(()->library.remove(CARD,"../other"));
        rejects(()->library.cover(-1,WORK));
        rejects(()->library.write(new JSONObject().put("data",new String(new char[1400000]).replace('\0','全'))));
        check(library.read().getJSONObject("data").has("groups"));

        AppliedResources applied=new AppliedResources(root);
        applied.record(ART,11,CARD,bytes("one"));
        record(root,CARD,1);record(root,OTHER,4);
        String otherSource="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        record(root,CARD,7,otherSource,"闪卡");
        String prior=library.store(CARD,"更新前",true,snapshot(applied,root),applied,new byte[]{1,2},null);
        library.markPrevious(CARD,prior);
        String manual=library.store(CARD,"手动",false,snapshot(applied,root),applied,null,null);
        check(!manual.equals(prior));
        JSONObject pinned=new JSONObject().put("key",Long.toString(CARD)).put("version",manual);
        library.write(new JSONObject().put("presets",new JSONArray().put(new JSONObject().put("entries",new JSONArray().put(pinned)))));
        rejects(()->library.remove(CARD,manual));
        library.write(new JSONObject());
        check(prior.equals(library.store(CARD,"再次保存",true,snapshot(applied,root),applied,null,null)));
        check(library.read().getJSONArray("archived").length()==1);
        check(library.versions(CARD).getJSONArray("versions").length()==2);
        check(prior.equals(library.versions(CARD).getString("previousId")));
        try(InputStream in=library.cover(CARD,prior)){check(in.read()==1);}
        rejects(()->library.markPrevious(OTHER,prior));
        applied.record(ART,12,CARD,bytes("two"));
        applied.record(AUDIO,13,CARD,bytes("additional component"));
        record(root,CARD,2);
        record(root,CARD,3,WORK,"闪卡");
        rejects(()->record(root,CARD,1));
        PausedMods old=new PausedMods(root,CARD,prior);
        check("one".equals(new String(Files.readAllBytes(PausedMods.blob(old.folder(CARD),0).toPath()),StandardCharsets.UTF_8)));
        JSONObject pack=old.read(CARD);
        check(!ModLibrary.same(pack,snapshot(applied,root)));
        applied.reactivate(old.folder(CARD),pack.getJSONArray("resources"),new HashSet<>(Arrays.asList(ART,AUDIO)));
        WorkshopInstall.restore(root,CARD,pack.getJSONObject("installed"));
        check(ModLibrary.same(pack,snapshot(applied,root)));
        check(!applied.index().has(AUDIO));
        check(WorkshopInstall.snapshot(root,CARD).getJSONObject("卡面").getInt("modVersion")==1);
        check(WorkshopInstall.snapshot(root,CARD).getJSONObject("闪卡").getInt("modVersion")==7);
        check(WorkshopInstall.snapshot(root,CARD).getJSONObject("闪卡").getString("id").equals(otherSource));
        check(WorkshopInstall.snapshot(root,OTHER).getJSONObject("卡面").getInt("modVersion")==4);
        check(PausedMods.digest(bytes("one")).equals(applied.index().getJSONObject(ART).get("sha256")));
        PausedMods suspended=new PausedMods(root);
        suspended.save(CARD,snapshot(applied,root),applied,null,null);
        applied.clear();
        String copied=library.savePaused(CARD,"停用备份",false);
        suspended.forget(CARD);
        check(new PausedMods(root,CARD,copied).read(CARD).getJSONObject("item").getString("name").equals("昔日模组"));

        CardBackups backups=new CardBackups(new File(root,"backup"));
        String hash="abcdef0123456789";
        backups.capture(hash,new byte[103]);
        Map<Long,Set<String>> owners=new LinkedHashMap<>();
        owners.put(CARD,Collections.singleton(hash));owners.put(OTHER,Collections.singleton(hash));backups.record(owners);
        File cache=new File(root,"cache");check(cache.mkdir());
        Files.write(new File(cache,"thumb-abc.png").toPath(),new byte[203]);
        new EditJournal(root).write(new JSONObject().put("fields",new JSONObject().put("12",new JSONArray().put(5))));
        JSONObject stats=library.stats(backups,k->k,Collections.singletonMap(12L,CARD),cache);
        check(stats.getLong("backupTotal")==103&&stats.getLong("cache")==203);
        check(stats.getJSONArray("items").getJSONObject(0).getLong("bytes")==3);
        check(stats.getJSONArray("items").getJSONObject(0).getLong("versions")>0);
        library.remove(CARD,prior);
        check("".equals(library.versions(CARD).getString("previousId")));
        check(library.versions(CARD).getJSONArray("versions").length()==2);
        library.remove(CARD,manual);library.remove(CARD,copied);
        check(library.read().getJSONArray("archived").length()==0);
        System.out.println("PASS Android version snapshots, rollback receipts, de-duplication, profiles, groups, sizes, path checks");
    }
}
