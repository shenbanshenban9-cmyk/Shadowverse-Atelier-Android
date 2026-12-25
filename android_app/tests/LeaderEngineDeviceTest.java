package com.atelier.android;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** app_process test. Requires a disposable staging tree with a copied Android fixture. */
public final class LeaderEngineDeviceTest {
    public static void main(String[] args){try{test(args);System.out.println("PASS");}catch(Throwable t){t.printStackTrace(System.out);System.exit(1);}}
    static void test(String[] args)throws Exception{
        File qa=new File(args[0]).getCanonicalFile();
        if(!qa.getAbsolutePath().startsWith("/data/local/tmp/atelier-leader-stage-"))throw new IOException("Use a dedicated fixture");
        File game=new File(qa,"game"),copy=new File(qa,"modified");
        System.load(new File(qa,"libatelier_leaders.so").getAbsolutePath());
        File meta=new File(qa,"meta");Files.copy(new File(game,"meta").toPath(),meta.toPath(),StandardCopyOption.REPLACE_EXISTING);
        Map<String,LeaderEngine.Entry> index=new HashMap<>();
        Map<String,List<String>> deps=new HashMap<>();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(meta.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor c=db.rawQuery("SELECT n,h,e FROM a",null);
            Cursor dep=db.rawQuery("SELECT a.n,b.n FROM r JOIN a ON a.i=r.f JOIN a b ON b.i=r.t",null)){
            while(c.moveToNext())index.put(c.getString(0),new LeaderEngine.Entry(c.getString(0),c.getString(1),c.getLong(2)));
            while(dep.moveToNext())deps.computeIfAbsent(dep.getString(0),k->new ArrayList<>()).add(dep.getString(1));
        }
        try(InputStream in=new FileInputStream(new File(qa,"test-library.zip"))){System.out.println("library "+LeaderLibrary.install(qa,in));}
        try(java.util.zip.ZipFile received=new java.util.zip.ZipFile(new File(qa,"leaders-link.zip"))){
            byte[] raw=new byte[65536];int size;
            try(DataInputStream stream=new DataInputStream(received.getInputStream(received.getEntry("atelier-android.json")))){
                size=(int)received.getEntry("atelier-android.json").getSize();
                stream.readFully(raw,0,size);
            }
            IncomingSelection selection=new IncomingSelection(new JSONObject(new String(raw,0,size,StandardCharsets.UTF_8)),"[\"leaders-1223\"]");
            JSONObject row=selection.selected.getJSONArray("resources").getJSONObject(0);
            if(selection.remaining!=null||LeaderEngine.id(row.getLong("owner"))!=1223||!row.getBoolean("classic")||row.getInt("donor")!=1803)throw new IOException("transfer mismatch");
            System.out.println("incoming selection OK");
        }
        LeaderEngine.Source source=new LeaderEngine.Source(){
            File raw(String hash){return new File(game,"dat/"+hash.substring(0,2)+"/"+hash);}
            public InputStream open(String hash)throws Exception{
                File snap=new File(copy,hash);return new FileInputStream(snap.exists()?snap:raw(hash));
            }
            public byte[] original(String hash)throws Exception{
                return new File(copy,hash).exists()?Files.readAllBytes(raw(hash).toPath()):null;
            }
        };
        LeaderEngine engine=new LeaderEngine(qa,LeaderLibrary.location(qa),index,deps,source);
        if(args.length>1&&args[1].equals("frames")){
            for(int skin:new int[]{1205,1215,1227,1407}){
                for(int slot:new int[]{4,6,7}){
                    byte[] png=engine.read(new JSONObject().put("op","leader-picture").put("id",skin).put("slot",slot));
                    android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(png,0,png.length);
                    if(image==null)throw new IOException("empty frame");
                    int w=image.getWidth(),h=image.getHeight();
                    int centre=android.graphics.Color.alpha(image.getPixel(w/2,h/2));
                    int corner=android.graphics.Color.alpha(image.getPixel(0,0));
                    System.out.println("preview "+skin+" slot "+slot+" "+w+"x"+h+" alpha "+corner+"/"+centre);
                    image.recycle();
                    if(slot==4 && centre>32 || slot!=4 && corner>32)throw new IOException("unexpected mask in preview");
                }
            }
            return;
        }
        for(String op:new String[]{"leader-list","leader-picture","leader-detail","leader-wav","leader-spine","classic-list","classic-page"}){
            byte[] bytes=engine.read(new JSONObject().put("op",op).put("id",op.startsWith("classic")?1803:1223).put("slot",op.equals("leader-wav")?301:0));
            if(bytes.length<15)throw new IOException(op+" empty");
            System.out.println(op+" OK "+bytes.length);
        }
        try(InputStream preview=engine.stream(new JSONObject().put("op","leader-spine").put("id",1223))){
            if(preview.read()!='{')throw new IOException("stream did not survive staging cleanup");
            long len=1;byte[] buffer=new byte[65536];int n;while((n=preview.read(buffer))!=-1)len+=n;
            if(len<1000)throw new IOException("stream incomplete");
            System.out.println("WebView stream OK "+len);
        }
        String masterHash=index.get(LeaderEngine.MASTER).hash;
        for(boolean legacy:new boolean[]{false,true}){
            LeaderEngine.erase(copy);copy.mkdir();
            byte[] initial=Files.readAllBytes(new File(game,"dat/"+masterHash.substring(0,2)+"/"+masterHash).toPath());
            JSONObject plans=new JSONObject();
            for(String op:new String[]{"leader-apply","leader-restore"}){
                try(LeaderEngine.Job job=engine.new Job()){
                    JSONObject req=new JSONObject().put("op",op).put("target",1223).put("donor",legacy?1803:1001).put("classic",legacy);
                    JSONObject response=new JSONObject(new String(job.run(req,null),StandardCharsets.UTF_8));
                    Map<String,LeaderEngine.Entry> changed=job.changes();
                    if(changed.isEmpty())throw new IOException("no changes");
                    System.out.println(op+" classic="+legacy+" "+response.getString("message")+" total="+changed.size());
                    for(String hash:changed.keySet()){
                        String name=changed.get(hash).path;
                        if(!name.contains("_1223")&&!name.equals(LeaderEngine.MASTER))throw new IOException("cross-target "+name);
                        job.verify(hash);
                        Files.copy(job.file(hash).toPath(),new File(copy,hash).toPath(),StandardCopyOption.REPLACE_EXISTING);
                    }
                    if(op.equals("leader-apply")){
                        plans.put("1223",response);
                        byte[] replay=engine.replay(initial,plans,false);
                        if(!Arrays.equals(replay,Files.readAllBytes(new File(copy,masterHash).toPath())))throw new IOException("replay mismatch");
                        System.out.println("replay OK");
                        byte[] spine=engine.read(new JSONObject().put("op","leader-spine").put("id",1223));
                        if(spine.length<1000)throw new IOException("spine absent");
                    }
                }
            }
            for(File f:copy.listFiles()){
                String hash=f.getName();byte[] original=source.original(hash);
                if(!Arrays.equals(original,Files.readAllBytes(f.toPath())))throw new IOException("restore mismatch "+hash);
            }
            System.out.println("restore byte-for-byte OK");
        }
    }
}
