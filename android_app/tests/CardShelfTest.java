package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.json.*;

/** Offline fixtures for a game rebuild, a mixed installation and an interrupted overwrite. */
public final class CardShelfTest {
    static final String V1="MZKMONGMVOHUID7QQJPLIQ64P4",V2="DMTHMGOEQEWMI3XCQF2HRBGKKA";
    static final long CARD=11054110L;
    static final String FACE="Assets/_Wizard2Resources/Card/Textures/110541100",FOIL="Card/Materials/110541110_M";
    static final String VOICE="sound/Android/d/Japanese(JP)/11054110.pck";
    static InputStream in(String data){return new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));}
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    interface Attempt{void run()throws Exception;}
    static void reject(Attempt run)throws Exception{
        try{run.run();}catch(CardShelf.Conflict expected){return;}
        throw new AssertionError("unsafe resource accepted");
    }
    static String read(InputStream stream)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[256];int n;
        while((n=stream.read(buf))!=-1)out.write(buf,0,n);
        return new String(out.toByteArray(),StandardCharsets.UTF_8);
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory(Paths.get(args[0]),"card-shelf-").toFile();
        AppliedResources applied=new AppliedResources(root);
        CardBackups backups=new CardBackups(new File(root,"originals"));
        applied.record(FACE,11,CARD,in("face-mod"),V1);
        applied.record(FOIL,19,CARD,in("custom-foil"),V1);
        applied.record(VOICE,17,CARD,in("voice-mod"),"voiceHash00000001");
        applied.record("another",11,10021110,in("other-card"),V1);
        JSONObject old=applied.index(),face=old.getJSONObject(FACE),foil=old.getJSONObject(FOIL);
        JSONObject sound=old.getJSONObject(VOICE).put("media",new JSONArray().put("50"));
        CardShelf.Check moved=CardShelf.inspect(FACE,face,V2,12,in("v2"),backups);
        check(moved.detached&&!backups.contains(V2),"new original needs no old backup");
        check(CardShelf.inspect(FACE,face,V1,11,in("v1"),backups).detached,"same catalogue repaired");
        check(CardShelf.inspect(FACE,face,null,0,null,backups).detached,"removed path");
        reject(()->CardShelf.inspect(FACE,face,V2,12,in("face-mod"),backups));
        reject(()->CardShelf.inspect(FACE,face,V1,11,in("face-mod"),backups));
        backups.capture(V1,"v1".getBytes(StandardCharsets.UTF_8));
        // A pre-flight backup of an unknown replacement does not make it an official asset.
        backups.capture(V2,"third-party".getBytes(StandardCharsets.UTF_8));
        reject(()->CardShelf.inspect(FACE,face,V2,12,in("third-party"),backups));
        reject(()->CardShelf.inspect(FACE,face,V1,11,in("third-party"),backups));
        reject(()->CardShelf.inspect(FACE,face,V1,12,in("face-mod"),backups));
        CardShelf.Check live=CardShelf.inspect(FOIL,foil,V1,19,in("custom-foil"),backups);
        check(!live.detached&&live.baseline.equals(PausedMods.digest(in("v1"))),"legacy installed edit");
        JSONObject wrong=new JSONObject(foil.toString()).put("cardOriginal",PausedMods.digest(in("other")));
        reject(()->CardShelf.inspect(FOIL,wrong,V1,19,in("custom-foil"),backups));
        reject(()->CardShelf.inspect(VOICE,sound,V2,17,in("v2"),backups));
        sound.put("cardOriginal",PausedMods.digest(in("voice-original")));
        CardShelf.Check gone=CardShelf.inspect(VOICE,sound,"voiceHash00000001",17,in("voice-original"),backups);
        check(gone.detached,"sound uses recorded SHA only");
        JSONObject edit=new JSONObject().put("names",new JSONObject().put(""+CARD,"custom"))
                .put("fields",new JSONObject().put("34",new JSONArray().put(5)));
        JSONObject item=new JSONObject().put("key",""+CARD).put("group","cards").put("name","test").put("tags",new JSONArray());
        JSONObject pack=new JSONObject().put("master","updated").put("server","cn").put("item",item)
                .put("resources",new JSONArray()).put("edits",edit);
        CardShelf.append(pack,face,FACE,V2,moved);
        CardShelf.append(pack,foil,FOIL,V1,live);
        CardShelf.append(pack,sound,VOICE,"voiceHash00000001",gone);
        JSONArray rows=pack.getJSONArray("resources");
        check(pack.optBoolean("detached")&&!rows.getJSONObject(1).optBoolean("detached"),"mixed rows");
        check(!rows.getJSONObject(0).getString("target").equals(V2),"do not bind old raw bytes to new target");
        ModLibrary library=new ModLibrary(root);
        String id=library.store(CARD,"v1",true,pack,applied,null,null);
        library.markPrevious(CARD,id);
        JSONObject versions=library.versions(CARD);
        check(versions.getString("previousId").isEmpty()&&versions.getJSONArray("versions").getJSONObject(0)
                .optBoolean("detached"),"wrong build cannot be directly reactivated");
        try{
            applied.recordBatch(batch->{
                batch.retire(rows);
                batch.record(FACE,12,CARD,in("new-face"),V2);
                throw new IOException("simulated interruption");
            });
            throw new AssertionError("interruption ignored");
        }catch(IOException expected){check(expected.getMessage().startsWith("simulated"),"unexpected failure");}
        check(applied.index().toString().equals(old.toString())||applied.index().getJSONObject(FACE)
                .getString("sha256").equals(face.getString("sha256"))&&applied.index().has(VOICE),"rolled back old revision");
        applied.recordBatch(batch->{batch.retire(rows);batch.record(FACE,12,CARD,in("new-face"),V2);});
        JSONObject next=applied.index();
        check(!next.has(VOICE)&&next.has(FOIL)&&next.has("another")&&next.getJSONObject(FACE)
                .getString("gameHash").equals(V2),"remove only obsolete entries");
        check(read(backups.open(V1)).equals("v1")&&read(backups.open(V2)).equals("third-party"),"no backup replacement");
        PausedMods archive=new PausedMods(root,CARD,id);
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        CardShelf.exportVersion(archive.folder(CARD),archive.read(CARD),output);
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))){
            for(String expected:new String[]{"face-mod","custom-foil","voice-mod"}){
                check(zip.getNextEntry()!=null&&expected.equals(read(zip)),"old file retained");
            }
            check(zip.getNextEntry().getName().equals("atelier-android.json"),"configuration manifest");
            JSONObject manifest=new JSONObject(read(zip));
            JSONObject edits=manifest.getJSONObject("edits");
            check(edits.has("fields")&&edits.has("names"),"semantic edits preserved");
            JSONArray resources=manifest.getJSONArray("resources");
            check(resources.getJSONObject(2).has("media")&&!resources.getJSONObject(0).has("blob")
                    &&!resources.getJSONObject(0).has("gameHash")&&!resources.getJSONObject(0).has("target"),"portable metadata");
        }
        try{
            applied.recordBatch(batch->batch.retire(rows));
            throw new AssertionError("cleared newer record");
        }catch(IOException expected){check(applied.index().has(FACE),"newer blob safe");}
        System.out.println("CardShelfTest PASS");
    }
}
