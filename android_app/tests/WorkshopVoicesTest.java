package com.atelier.android;

import java.io.*;
import java.net.URI;
import java.nio.*;
import java.nio.file.Files;
import java.util.Arrays;
import org.json.*;

import static com.atelier.android.WorkshopHttpTest.*;

final class WorkshopVoicesTest {
    static void check(File root)throws Exception{
        byte[] clip="RIFF0000WAVE".getBytes("US-ASCII");
        ByteBuffer bank=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        bank.putInt(0,0x4b504b41).putInt(16,24).putInt(28,1).putInt(32,123).putInt(36,1)
            .putInt(40,clip.length).putInt(44,52).position(52);
        bank.put(clip);
        File pack=File.createTempFile("local-track-",".pck",root);
        try{
            Files.write(pack.toPath(),bank.array());
            JSONObject entry=new JSONObject().put("media",new JSONArray().put("123"));
            WorkshopVoices.Tracks tracks=new WorkshopVoices.Tracks();
            require(tracks.list().length()==0);
            tracks.add(entry);
            tracks.add(new JSONObject().put("media",new JSONArray().put("not-a-number").put("4294967295")));
            require(tracks.list().length()==2&&tracks.list().getJSONObject(0).getInt("index")==0);
            require(tracks.list().getJSONObject(1).getString("media").equals("4294967295"));
            require(tracks.list().getJSONObject(1).length()==2);
            require(Arrays.equals(WorkshopVoices.local(pack,entry,0),clip));
            java.util.Map<Integer,String> editions=new java.util.LinkedHashMap<>();
            editions.put(0,"base");editions.put(2,"alt");editions.put(4,"shared");
            java.util.Map<String,java.util.List<Integer>> groups=WorkshopVoices.groupBanks(editions,
                art->art.equals("alt")?"independent":"common");
            require(groups.get("common").equals(Arrays.asList(0,4)));
            require(groups.get("independent").equals(Arrays.asList(2)));
            WorkshopVoices.Tracks byArt=new WorkshopVoices.Tracks();
            byArt.addGroups(entry,groups.get("independent"));
            byArt.addGroups(entry,groups.get("common"));
            require(byArt.list().getJSONObject(0).getInt("variant")==2);
            require(byArt.list().getJSONObject(1).getJSONArray("groups").length()==2);
            JSONArray lookup=WorkshopVoices.index(root,groups,path->new FileInputStream(pack));
            require(lookup.length()==2&&lookup.getJSONObject(1).getJSONArray("groups").getInt(0)==2);
            JSONArray key=lookup.getJSONObject(0).getJSONArray("keys").getJSONArray(0);
            require(key.getLong(0)==123&&key.getLong(1)==123);
            require(WorkshopVoices.index(root,groups,path->{throw new IOException();}).length()==0);
            require(WorkshopVoices.index(root,groups,path->new ByteArrayInputStream(new byte[9])).length()==0);
            require(root.listFiles((dir,name)->name.startsWith("workshop-bank-")).length==0);
            denied(()->WorkshopVoices.local(pack,entry,1));
            File temp=Files.createTempDirectory(root.toPath(),"voice-banks-").toFile();
            AppliedResources store=new AppliedResources(temp);
            JSONObject second=new JSONObject().put("blob","6".repeat(32)).put("media",new JSONArray().put("999"));
            JSONObject first=new JSONObject().put("blob","5".repeat(32)).put("media",new JSONArray().put("123"));
            try{
                Files.write(store.blob(first).toPath(),bank.array());
                bank.putInt(32,999).put(56,(byte)'1');
                Files.write(store.blob(second).toPath(),bank.array());
                WorkshopVoices.Tracks joined=new WorkshopVoices.Tracks();
                joined.add(first);
                joined.add(second);
                require(joined.clip(store,0)[4]=='0'&&joined.clip(store,1)[4]=='1');
                denied(()->joined.clip(store,2));
            }finally{
                Files.deleteIfExists(store.blob(first).toPath());
                Files.deleteIfExists(store.blob(second).toPath());
                Files.deleteIfExists(store.root.toPath());
                Files.deleteIfExists(temp.toPath());
            }
            try(VoiceBankFile file=new VoiceBankFile(pack)){
                denied(()->file.previewClip(123,11));
                denied(()->file.previewClip(124,12));
            }
        }finally{Files.deleteIfExists(pack.toPath());}
        WorkshopVoices voices=new WorkshopVoices();
        String[] paths=new String[5];
        try{
            for(int i=0;i<paths.length;i++){
                File output=File.createTempFile("local-preview-",".ogg",root);
                Files.write(output.toPath(),"OggS".getBytes("US-ASCII"));
                paths[i]=URI.create(voices.keep(output)).getPath();
                try(InputStream stream=voices.open(paths[i])){require(stream.read()=='O');}
            }
            denied(()->voices.open(paths[0]));
            denied(()->voices.open("/workshop-voice/../../file"));
        }finally{voices.close();}
        denied(()->voices.open(paths[4]));
        System.out.println("PASS Android selected bank track, bounded read and WebView audio cache lifecycle");
    }
}
