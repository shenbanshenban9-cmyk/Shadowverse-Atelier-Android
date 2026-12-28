package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;

/** Run with a scratch directory and a read-only sample of mastermemory.bytes. */
public final class CardDraftTest {
    public static void main(String[] args)throws Exception{
        File channel=Files.createTempDirectory(Paths.get(args[0]),"card-").toFile();
        byte[] raw=Files.readAllBytes(Paths.get(args[1]));
        MasterTable active=new MasterTable(raw),edit=active.copyForEdit();
        long card=86261180;
        String index=String.join("",Collections.nCopies(64,"a"));
        CardDraft store=new CardDraft(channel,index);
        float[] fields=edit.field(card,0,false);
        fields[2]+=0.015625f;
        edit.rename(card,"测试恢复");
        edit.setField(card,0,fields);
        store.save(CardDraft.snapshot(edit,Collections.singleton(card),card,1),raw);
        if(!store.exists()||new CardDraft(channel,index.replace('a','b')).exists()
             ||new CardDraft(new File(channel,"other"),index).exists())throw new AssertionError("scope");
        try{store.load(new byte[]{0});throw new AssertionError("master mismatch");}catch(IOException expected){}
        JSONObject saved=store.load(raw);
        Set<Long> changed=new LinkedHashSet<>();
        MasterTable result=CardDraft.replay(saved,active,changed);
        if(!"测试恢复".equals(result.name(card))||!Arrays.equals(result.field(card,0,false),fields)
            ||!changed.contains(card)||active.fieldsEdited()||active.labelsEdited())throw new AssertionError("recovery");
        store.clear();
        if(store.exists())throw new AssertionError("discard");
        System.out.println("CardDraftTest PASS");
    }
}
