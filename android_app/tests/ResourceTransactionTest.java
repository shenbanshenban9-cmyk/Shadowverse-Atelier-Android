package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Standalone JDK regression test. No Android device or game files are required. */
public final class ResourceTransactionTest {
    private static final String ART="dat/AA/AA0000000000000000",VOICE="dat/BB/BB0000000000000000";
    private static final byte[] OLD={1,2,3},INDEX={10},NEXT={11},NEW_ART={7,8,9},NEW_VOICE={9,10};
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static String hash(byte[] bytes)throws Exception{
        StringBuilder hex=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))
            hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }
    private static byte[] bundle(String second)throws IOException{
        ByteArrayOutputStream result=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(result)){
            zip.putNextEntry(new ZipEntry(ART));zip.write(NEW_ART);zip.closeEntry();
            zip.putNextEntry(new ZipEntry(second));zip.write(NEW_VOICE);zip.closeEntry();
        }
        return result.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory(Paths.get(args[0]).toRealPath(),"transaction-test-");
        Path artwork=root.resolve(ART),audio=root.resolve(VOICE),meta=root.resolve("meta");
        Files.createDirectories(artwork.getParent());Files.createDirectories(audio.getParent());
        try{
            Files.write(artwork,OLD);Files.write(audio,OLD);
            for(int i=0;i<5;i++){
                Files.write(meta,i==0?NEXT:INDEX);
                String second=i==1?"dat/ZZ/BB0000000000000000":i==2?"dat/BB/BB4040000000000000":VOICE;
                final boolean race=i==4;
                ByteArrayInputStream in=new ByteArrayInputStream(bundle(second)){
                    @Override public void close()throws IOException{
                        if(race)Files.write(meta,NEXT);
                        super.close();
                    }
                };
                try{
                    ResourceTransaction.apply(root.toFile(),in,hash(INDEX),i==3?1:2);
                    throw new AssertionError("unexpected success "+i);
                }catch(IOException e){
                    if(i==0||i==4)check(e.getMessage().contains("索引"));
                    if(i==3)check(e.getMessage().contains("数量"));
                }
                check(Arrays.equals(OLD,Files.readAllBytes(artwork)));
                check(Arrays.equals(OLD,Files.readAllBytes(audio)));
                check(artwork.getParent().toFile().list().length==1);
                check(audio.getParent().toFile().list().length==1);
            }
            Files.write(meta,INDEX);
            check(ResourceTransaction.apply(root.toFile(),new ByteArrayInputStream(bundle(VOICE)),hash(INDEX),2)==2);
            check(Arrays.equals(NEW_ART,Files.readAllBytes(artwork)));
            check(Arrays.equals(NEW_VOICE,Files.readAllBytes(audio)));
            System.out.println("PASS verified pair, changed index before/during import, path, count, missing file, cleanup");
        }finally{
            for(Path p:Arrays.asList(artwork,audio,meta,artwork.getParent(),audio.getParent(),root.resolve("dat"),root))
                Files.deleteIfExists(p);
        }
    }
}
