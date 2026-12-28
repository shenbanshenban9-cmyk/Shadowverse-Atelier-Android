package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.Collections;
import org.json.*;

public final class AppliedResourcesTest {
    public static void main(String[] args)throws Exception{
        File temp=Files.createTempDirectory(new File(args[0]).toPath(),"catalog-").toFile();
        AppliedResources store=new AppliedResources(temp);
        long seed=9007199254740993L;
        store.record("card",seed,1234,new ByteArrayInputStream(new byte[]{1,2}),"hash-v1");
        JSONObject card=store.index().getJSONObject("card");
        AppliedResources.Changes changes=new AppliedResources.Changes();
        changes.inspect(card,1234,"hash-v1",seed);
        JSONObject old=new JSONObject().put("seed",Long.toString(seed)).put("sha256","edited-sha");
        changes.inspect(old,1234,"other-hash",seed);
        changes.inspect(old,-1234,null,0);
        if(!changes.owners.isEmpty())throw new AssertionError("false positive");
        changes.inspect(card,1234,"hash-v2",seed);
        changes.inspect(old,1234,"old-hash",seed-1);
        changes.inspect(old,-1000000007L,null,0);
        String summary=changes.summary(Collections.singletonMap(1234L,"TestCard"));
        if(changes.missing!=1||changes.changed!=2||changes.owners.size()!=2
                ||!summary.contains("TestCard")||!summary.contains("场地 7"))throw new AssertionError(summary);
        System.out.println("AppliedResourcesTest PASS");
    }
}
