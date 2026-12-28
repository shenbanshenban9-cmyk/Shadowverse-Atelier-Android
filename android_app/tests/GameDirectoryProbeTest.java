package com.atelier.android;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import static com.atelier.android.GameDirectoryProbe.Part.*;
import static com.atelier.android.GameDirectoryProbe.Status.*;

public final class GameDirectoryProbeTest {
    static int count;
    static void check(boolean ok){if(!ok)throw new AssertionError("case "+(count+1));count++;}
    static String rootPath(File node,GameDirectoryProbe.Part part){
        return (part==ROOT?node:node.getParentFile()).getPath().replace(File.separatorChar,'/');
    }
    static String[] local(Path base){
        return GameDirectoryProbe.scan((node,part)->{
            if(!GameDirectories.OFFICIAL.equals(rootPath(node,part)))throw new NoSuchFileException("absent");
            return GameDirectoryProbe.inspect(part==ROOT?base.toFile():base.resolve(node.getName()).toFile(),part);
        });
    }
    public static void main(String[] args)throws Exception{
        String[] mixed=GameDirectoryProbe.scan((file,part)->{
            String root=rootPath(file,part);
            if(root.equals(GameDirectories.OFFICIAL)&&part==META)throw new IOException("open failed: EACCES");
            if(root.equals(GameDirectories.BILI))throw new IOException("I/O");
            if(root.equals(GameDirectories.GLOBAL)&&part==DAT)throw new AccessDeniedException("hidden filename");
            if(root.equals(GameDirectories.BILI+"/Persistent"))throw new NoSuchFileException("hidden filename");
            return OK;
        });
        check(mixed[0].equals("OK,DENIED,OK"));
        check(mixed[1].equals("ERROR,SKIPPED,SKIPPED"));
        check(mixed[2].equals("OK,OK,DENIED"));
        check(GameDirectoryProbe.problem(mixed).contains("拒绝读取 官服 files/meta"));
        check(!GameDirectoryProbe.summary(mixed).contains("hidden filename"));
        check(Arrays.equals(GameDirectoryProbe.found(mixed,false),new String[]{GameDirectories.GLOBAL+"/Persistent"}));
        check(Arrays.equals(GameDirectoryProbe.found(mixed,true),new String[]{GameDirectories.GLOBAL+"/Persistent",GameDirectories.OFFICIAL+"/Persistent"}));
        check(GameDirectoryProbe.problem(null).contains("旧版读取服务"));
        check(GameDirectoryProbe.denied(new IOException(new IllegalStateException("open failed: EPERM"))));
        check(GameDirectoryProbe.denied(new SecurityException()));
        check(!GameDirectoryProbe.denied(new NoSuchFileException("file")));
        String[] blocked=GameDirectoryProbe.scan((file,part)->{throw new SecurityException();});
        check(GameDirectoryProbe.found(blocked,true).length==0&&GameDirectoryProbe.problem(blocked).contains("拒绝读取"));
        check(GameDirectoryProbe.found(GameDirectoryProbe.scan((file,part)->part==DAT?UNLISTABLE:OK),true).length==GameDirectories.ROOTS.length);
        check(GameDirectoryProbe.found(GameDirectoryProbe.scan((file,part)->part==DAT?UNLISTABLE:MISSING),true).length==0);
        Path dir=Files.createTempDirectory(Paths.get(args[0]),"directoryProbe-");
        Path meta=dir.resolve("meta"),dat=dir.resolve("dat"),shard=dat.resolve("3A");
        try{
            check(local(dir)[0].equals("OK,MISSING,MISSING"));
            check(GameDirectoryProbe.found(local(dir),true).length==0);
            Files.createDirectory(meta);Files.createFile(dat);
            check(local(dir)[0].equals("OK,WRONG_TYPE,WRONG_TYPE"));
            Files.delete(meta);Files.delete(dat);
            Files.createFile(meta);Files.createDirectory(dat);
            check(local(dir)[0].equals("OK,EMPTY,EMPTY"));
            Files.write(meta,new byte[]{1,2});Files.createFile(shard);
            check(local(dir)[0].equals("OK,INVALID,INVALID"));
            Files.delete(shard);Files.createDirectory(shard);
            Files.write(meta,"SQLite format 3\0".getBytes(StandardCharsets.US_ASCII));
            check(Arrays.equals(GameDirectoryProbe.found(local(dir),true),new String[]{GameDirectories.OFFICIAL}));
        }finally{
            Files.deleteIfExists(shard);Files.deleteIfExists(dat);Files.deleteIfExists(meta);Files.deleteIfExists(dir);
        }
        System.out.println("PASS "+count+" permission, fallback, candidate isolation, directory and index checks");
    }
}
