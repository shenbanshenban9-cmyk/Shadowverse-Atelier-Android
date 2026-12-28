package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Run with -Xmx32m. Fixtures contain only container headers and dummy bytes. */
public final class VoiceImportTest {
    private static final long ID=0xf1000001L;
    private final File root;
    private VoiceImportTest(File dir){root=dir;}
    private File temp()throws IOException{return File.createTempFile("fixture-",".bin",root);}
    private static void require(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private static ByteBuffer buf(int n){return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);}
    private static byte[] head(int size,int token){
        return buf(28).putInt(0x46464952).putInt(size-8).putInt(0x45564157)
                .putInt(0x20746d66).putInt(8).putInt(65535).putInt(token).array();
    }
    private static byte[] stub(int n,int v){
        return Arrays.copyOf(head(n,v),n);
    }
    private static byte[] embedded(boolean reverse){
        byte[] c=stub(34,3),d=stub(32,4);
        byte[] didx=buf(32).putInt(0x58444944).putInt(24)
            .putInt(301).putInt(0).putInt(c.length).putInt(302).putInt(48).putInt(d.length).array();
        byte[] data=buf(88).putInt(0x41544144).putInt(80).put(c).put(new byte[14]).put(d).array();
        return buf(144).putInt(0x44484b42).putInt(4).putInt(17)
            .put(reverse?data:didx).put(reverse?didx:data)
            .putInt(0x43524948).putInt(4).putInt(0).array();
    }
    private static byte[] pack(boolean reverse,int seed){
        byte[] e=embedded(reverse),a=stub(38+seed,seed),b=stub(42,2);
        int start=128,second=288,third=352;
        ByteBuffer packed=buf(third+b.length).putInt(0x4b504b41).putInt(84).putInt(1)
            .putInt(0).putInt(24).putInt(44).putInt(0)
            .putInt(1).putInt(11).putInt(16).putInt(e.length).putInt(start/16).putInt(0)
            .putInt(2).putInt((int)ID).putInt(32).putInt(a.length).putInt(second/32).putInt(0)
            .putInt(101).putInt(16).putInt(b.length).putInt(third/16).putInt(0);
        packed.position(start);packed.put(e);packed.position(second);packed.put(a);packed.position(third);
        return packed.put(b).array();
    }
    private static void large(File f,int size,int token)throws Exception{
        byte[] header=buf(64).putInt(0x4b504b41).putInt(44).putInt(1)
            .putInt(0).putInt(0).putInt(24).putInt(0)
            .putInt(1).putInt((int)ID).putInt(32).putInt(size).putInt(2).putInt(0).array();
        try(RandomAccessFile out=new RandomAccessFile(f,"rw")){
            out.write(header);out.write(head(size,token));out.setLength((long)size+64);
        }
    }
    private static String sha(File f)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){
            byte[] chunk=new byte[65536];
            for(int n;(n=in.read(chunk))!=-1;)digest.update(chunk,0,n);
        }
        StringBuilder s=new StringBuilder();
        for(byte b:digest.digest())s.append(String.format(Locale.ROOT,"%02x",b&255));
        return s.toString();
    }
    private static int locate(VoiceBank bank,long id){
        for(int j=0;j<bank.clips.size();j++)if(bank.clips.get(j).id==id)return j;
        throw new AssertionError("missing id "+id);
    }
    private static void zip(File archive,File... files)throws Exception{
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){
            for(int i=0;i<files.length;i++){
                out.putNextEntry(new ZipEntry("voice/"+i));
                Files.copy(files[i].toPath(),out);out.closeEntry();
            }
        }
    }
    private void mixed(boolean reverse)throws Exception{
        File base=temp(),clip=temp(),second=temp(),third=temp(),archive=temp();
        Files.write(base.toPath(),pack(reverse,1));
        Files.write(clip.toPath(),stub(97,5));
        Files.write(second.toPath(),stub(61,6));
        Files.write(third.toPath(),stub(40,7));
        zip(archive,clip,second,third);
        Map<String,File> out=new HashMap<>();
        int[] opens={0};
        try(VoiceImport imp=new VoiceImport(root);ZipFile z=new ZipFile(archive)){
            imp.clip("sample",ID,z,"voice/0",sha(clip));
            imp.clip("sample",301,z,"voice/1",null);
            imp.clip("sample",302,z,"voice/2",sha(third));
            imp.prepare(out,key->{opens[0]++;return new FileInputStream(base);});
        }
        require(opens[0]==1&&out.size()==1,"group same bank");
        VoiceBank ref=new VoiceBank(Files.readAllBytes(base.toPath()));
        try(VoiceBankFile bank=new VoiceBankFile(base)){
            for(int slot=0;slot<ref.clips.size();slot++){
                ByteArrayOutputStream clipBytes=new ByteArrayOutputStream();
                bank.exportClip(ref.clips.get(slot).id,clipBytes);
                require(Arrays.equals(clipBytes.toByteArray(),ref.clip(slot)),"workshop voice export");
            }
        }
        for(long id:new long[]{ID,301,302}){
            File src=id==ID?clip:id==301?second:third;
            ref=new VoiceBank(ref.replace(locate(ref,id),Files.readAllBytes(src.toPath())));
        }
        File rebuilt=out.get("sample");
        VoiceBank check=new VoiceBank(Files.readAllBytes(rebuilt.toPath()));
        for(int i=0;i<ref.clips.size();i++)require(Arrays.equals(ref.clip(i),check.clip(i)),"clip "+i);
        require(VoiceBankFile.changes(base,rebuilt).equals(Arrays.asList(ID,301L,302L)),"changed ids");
        File merged=temp();
        VoiceBankFile.merge(base,rebuilt,Arrays.asList(301L,ID,302L),merged);
        require(sha(rebuilt).equals(sha(merged)),"batch merge differs");
        File partial=temp();
        VoiceBankFile.merge(base,rebuilt,Collections.singletonList(301L),partial);
        require(VoiceBankFile.changes(base,partial).equals(Collections.singletonList(301L)),"other tracks changed");
        File keep=temp();
        VoiceBankFile.merge(base,rebuilt,Collections.emptyList(),keep);
        require(sha(base).equals(sha(keep)),"empty selection");
    }
    private void invalid()throws Exception{
        File original=temp(),source=temp(),archive=temp();
        Files.write(original.toPath(),pack(false,1));
        Files.write(source.toPath(),pack(false,7));
        String old=sha(original);
        long count=root.list().length;
        for(int i=0;i<5;i++){
            byte[] data=pack(false,7);
            if(i==2)Arrays.fill(data,288,298,(byte)0);
            if(i==3)data[44]=127;
            if(i==4)data[28]=(byte)255;
            Files.write(source.toPath(),data);zip(archive,source);
            Map<String,File> staged=new LinkedHashMap<>();
            try(VoiceImport imp=new VoiceImport(root);ZipFile z=new ZipFile(archive)){
                imp.bank("x",z,"voice/0",i==0?"invalid":sha(source),Collections.singletonList(i==1?123456L:ID));
                imp.prepare(staged,k->new FileInputStream(original));
                throw new AssertionError("invalid patch accepted: "+i);
            }catch(IOException expected){ /* rejected during staging */ }
            require(staged.isEmpty()&&old.equals(sha(original)),"failed edit touched original");
            require(root.list().length==count,"leftover temp");
        }
    }
    private static byte[] homePack(int number,int token){
        int hash=0x811c9dc5;
        for(char c:("play_dx_home_"+number+"_1").toCharArray())hash=hash*16777619^c;
        ByteBuffer bank=buf(320).putInt(0x4b504b41).putInt(68).putInt(1)
            .putInt(0).putInt(24).putInt(24).putInt(0)
            .putInt(1).putInt(11).putInt(16).putInt(71).putInt(8).putInt(0)
            .putInt(1).putInt((int)ID).putInt(32).putInt(64).putInt(8).putInt(0);
        bank.position(128);
        bank.putInt(0x44484b42).putInt(4).putInt(17).putInt(0x43524948).putInt(51).putInt(3)
            .put((byte)4).putInt(9).putInt(hash).put((byte)1).putInt(99)
            .put((byte)3).putInt(10).putInt(99).putShort((short)0).putInt(100)
            .put((byte)2).putInt(13).putInt(100).put((byte)0).putInt(0).putInt((int)ID);
        bank.position(256);bank.put(stub(64,token));
        return bank.array();
    }
    private void home()throws Exception{
        byte[] source=homePack(110,23),target=homePack(120,28);
        VoiceBank before=new VoiceBank(target);
        require("test".equals(before.labels(Collections.singletonMap("Play_dx_home_120_1","test")).get(0)),"home event");
        int count=root.list().length;
        Map<String,File> staged=new HashMap<>();
        try(VoiceImport imp=new VoiceImport(root)){
            int n=imp.home(staged,key->new ByteArrayInputStream(key.equals("target")?target:source),
                    "target","source",120,110);
            require(n==1&&Arrays.equals(before.replace(0,new VoiceBank(source).clip(0)),
                    Files.readAllBytes(staged.get("target").toPath())),"home mapping");
        }
        require(count==root.list().length,"home leftovers");
        File invalid=temp(),z=temp();
        Files.write(invalid.toPath(),stub(57,33));zip(z,invalid);
        try(VoiceImport imp=new VoiceImport(root);ZipFile zip=new ZipFile(z)){
            imp.bank("raw",zip,"voice/0",sha(invalid),null);
            imp.prepare(new HashMap<>(),key->null);
            throw new AssertionError("invalid bank accepted");
        }catch(IOException expected){ /* bad full PCK refused before any writes */ }
    }
    private void big(int size)throws Exception{
        File original=temp(),patch=temp(),zip=temp();
        large(original,size,12);large(patch,size+16,13);
        zip(zip,patch);
        String old=sha(original),expected=sha(patch);
        Map<String,File> prepared=new LinkedHashMap<>();
        try(VoiceImport imp=new VoiceImport(root);ZipFile z=new ZipFile(zip)){
            imp.bank("big",z,"voice/0",expected,Collections.singletonList(ID));
            imp.prepare(prepared,k->new FileInputStream(original));
        }
        File file=prepared.get("big");
        require(expected.equals(sha(file))&&old.equals(sha(original)),"large payload differs");
        require(VoiceBankFile.changes(original,file).equals(Collections.singletonList(ID)),"large diff");
        require(VoiceBankFile.changes(file,patch).isEmpty(),"identical large files");
    }
    private void real(File f)throws Exception{
        VoiceBank old=new VoiceBank(Files.readAllBytes(f.toPath()));
        if(old.clips.isEmpty())throw new AssertionError("empty bank");
        List<Long> ids=new ArrayList<>();
        for(VoiceBank.Entry clip:old.clips)ids.add(clip.id);
        File archive=temp();
        zip(archive,f);
        Map<String,File> prepared=new HashMap<>();
        try(VoiceImport imp=new VoiceImport(root);ZipFile z=new ZipFile(archive)){
            imp.bank("same",z,"voice/0",sha(f),ids);
            imp.prepare(prepared,key->new FileInputStream(f));
        }
        File result=prepared.get("same");
        require(VoiceBankFile.changes(f,result).isEmpty(),"unchanged PCK");
        VoiceBank again=new VoiceBank(Files.readAllBytes(result.toPath()));
        for(int i=0;i<old.clips.size();i++)require(Arrays.equals(old.clip(i),again.clip(i)),"track drift");
        System.out.println("real tracks "+ids.size());
    }
    public static void main(String[] args)throws Exception{
        File dir=Files.createTempDirectory(new File(args[0]).toPath(),"voice-test-").toFile();
        VoiceImportTest test=new VoiceImportTest(dir);
        try{
            test.mixed(false);test.mixed(true);test.invalid();test.home();
            for(int i=2;i<args.length;i++)test.real(new File(args[i]));
            int mb=Integer.parseInt(args[1]);
            if(mb>0)test.big(mb*1024*1024);
            System.out.println("PASS external + embedded, group, digest, rollback, "+mb+" MiB, heap "+Runtime.getRuntime().maxMemory());
        }finally{
            for(File f:dir.listFiles())Files.deleteIfExists(f.toPath());
            Files.deleteIfExists(dir.toPath());
        }
    }
}
