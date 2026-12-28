package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import static com.atelier.android.WorkshopHttpTest.*;
import static com.atelier.android.WorkshopTransferTest.*;

/** Isolated inbox, optional read-only 11064120 archive and master table. */
public final class WorkshopInboxTest {
    static final String CARD="11064120", NORMAL="110641200", FOIL="110641210";
    static final long OWNER=11064120L;
    static JSONObject entry(File f)throws Exception{
        try(ZipFile z=new ZipFile(f)){return manifest(z);}
    }
    static void fieldOnly(File f,boolean conflict)throws Exception{
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(f))){
            JSONArray rows=new JSONArray();
            for(int i=0;i<(conflict?2:1);i++){
                rows.put(new JSONObject().put("kind","field").put("owner",CARD)
                    .put("name","Master/mastermemory.bytes").put("art",i==0?NORMAL:FOIL));
                JSONArray data=new JSONArray("[0.61,0.61,0.20,0.22,0.42,0.42,0.11,0.32,0.4,0.4,0.2,0.1]");
                if(i==1)data.put(0,0.66);
                member(out,""+i,data.toString().getBytes("UTF-8"));
            }
            member(out,"manifest",rows.toString().getBytes("UTF-8"));
        }
    }
    static WorkshopInbox.Convert convert(String platform,String server,WorkshopTransfer.Target target,Path real,boolean conflict){
        return (source,output)->{
            if(real==null)fieldOnly(source,conflict);
            else Files.copy(real,source.toPath(),StandardCopyOption.REPLACE_EXISTING);
            JSONObject p=request(platform,"cn",server).put("cardId",CARD);
            WorkshopTransfer.convert(source,output,p,server,OWNER,target);
            JSONObject pack=entry(output);
            require(WorkshopPackage.verify(output,pack,server,CARD)==OWNER);
            require(pack.getJSONObject("artFields").getJSONArray(NORMAL).toString()
                .equals(pack.getJSONObject("artFields").getJSONArray(FOIL).toString()));
            IncomingSelection selection=new IncomingSelection(pack,"[\"cards-"+CARD+"\"]");
            require(selection.remaining==null&&selection.selected.getJSONObject("fieldOwners").length()==2);
            if(real==null)require(pack.getJSONArray("resources").length()==0);
            else require(inventory(pack).equals(inventory(entry(real.toFile()))));
        };
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory(Paths.get(args[0]),"download-test-");
        File cache=Files.createDirectory(root.resolve("cache")).toFile();
        File inbox=Files.createDirectory(root.resolve("inbox")).toFile();
        MasterTable master=args.length>1?new MasterTable(Files.readAllBytes(Paths.get(args[1]))):null;
        WorkshopTransfer.Target target=new WorkshopTransfer.Target(){
            public String variant(int group){return NORMAL;}
            public String material(String art,String mode){throw new AssertionError();}
            public Set<String> fieldArts(String art)throws Exception{
                return master==null?new TreeSet<>(Arrays.asList(NORMAL,FOIL)):master.workshopFieldArts(OWNER,art);
            }
        };
        try{
            if(master!=null)denied(()->master.workshopFieldArts(OWNER,"102441100"));
            WorkshopInbox.Convert cn=convert("pc","cn",target,null,false);
            require(WorkshopInbox.receive(cache,inbox,cn));
            require(!WorkshopInbox.receive(cache,inbox,cn));
            require(cache.list().length==0&&inbox.list().length==1);
            require(WorkshopInbox.receive(cache,inbox,convert("pc","global",target,null,false)));
            denied(()->WorkshopInbox.receive(cache,inbox,convert("pc","cn",target,null,true)));
            denied(()->WorkshopInbox.receive(cache,inbox,(src,out)->{
                Files.write(src.toPath(),new byte[]{1});Files.write(out.toPath(),new byte[]{2});
                throw new InterruptedIOException("cancel");
            }));
            require(cache.list().length==0&&inbox.list().length==2);
            if(args.length>2){
                for(String server:new String[]{"cn","global"}){
                    WorkshopInbox.Convert real=convert("android",server,target,Paths.get(args[2]),false);
                    require(WorkshopInbox.receive(cache,inbox,real));
                    require(!WorkshopInbox.receive(cache,inbox,real));
                }
                require(cache.list().length==0&&inbox.list().length==4);
                System.out.println("PASS 11064120 real archive, CN/global, media, both field rows, dedupe");
            }
            int retained=inbox.list().length;
            List<File> clear=new ArrayList<>();
            require(WorkshopInbox.collectTransfers(inbox,WorkshopInboxTest::entry,clear)==0&&clear.isEmpty());
            File local=new File(inbox,UUID.randomUUID()+".zip");
            try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(local))){
                member(z,"atelier-android.json","{\"count\":2}".getBytes("UTF-8"));
            }
            require(WorkshopInbox.collectTransfers(inbox,WorkshopInboxTest::entry,clear)==2&&clear.equals(Collections.singletonList(local)));
            Files.delete(local.toPath());
            File.createTempFile("workshop-download-",".tmp",cache);
            File.createTempFile("workshop-bank-",".tmp",cache);
            File.createTempFile("workshop-import-",".tmp",inbox);
            File other=File.createTempFile("usb-",".tmp",inbox);
            WorkshopInbox.cleanup(cache,inbox);
            require(cache.list().length==0&&inbox.list().length==retained+1&&other.exists());
            System.out.println("PASS framing-only PC, grouped UVs, conflict rejection, cancellation, transfer isolation, restart cleanup");
        }finally{
            for(File directory:new File[]{cache,inbox}){
                for(File file:directory.listFiles())Files.delete(file.toPath());
                Files.delete(directory.toPath());
            }
            Files.delete(root);
        }
    }
}
