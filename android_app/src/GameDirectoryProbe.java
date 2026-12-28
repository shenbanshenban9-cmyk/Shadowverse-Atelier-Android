package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Code 5 keeps the legacy string array first. Diagnostics contain no user file names. */
final class GameDirectoryProbe {
    static final int PROTOCOL=1;
    enum Part { ROOT, META, DAT }
    enum Status { OK, MISSING, DENIED, EMPTY, WRONG_TYPE, INVALID, UNSAFE, ERROR, SKIPPED, UNLISTABLE }
    interface Reader {Status inspect(File file,Part part)throws IOException;}
    private static final byte[] SQLITE="SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final String READY="OK,OK,OK";

    static Status inspect(File node,Part part)throws IOException{
        BasicFileAttributes attrs=Files.readAttributes(node.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(attrs.isSymbolicLink())return Status.UNSAFE;
        if(part==Part.META){
            if(!attrs.isRegularFile())return Status.WRONG_TYPE;
            if(attrs.size()==0)return Status.EMPTY;
            byte[] header=new byte[SQLITE.length];
            try(DataInputStream in=new DataInputStream(new FileInputStream(node))){
                in.readFully(header);
            }catch(EOFException e){return Status.INVALID;}
            return Arrays.equals(SQLITE,header)?Status.OK:Status.INVALID;
        }
        if(!attrs.isDirectory())return Status.WRONG_TYPE;
        if(part==Part.ROOT)return Status.OK;
        boolean any=false;
        try(DirectoryStream<Path> files=Files.newDirectoryStream(node.toPath())){
            for(Path shard:files){
                any=true;
                if(!shard.getFileName().toString().matches("[A-Za-z0-9]{2}"))continue;
                if(Files.readAttributes(shard,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isDirectory())return Status.OK;
            }
        }catch(IOException|RuntimeException e){
            // Some ROMs allow opening a known dat hash but refuse directory enumeration.
            if(denied(e))return Status.UNLISTABLE;
            throw e;
        }
        return any?Status.INVALID:Status.EMPTY;
    }
    static boolean denied(Throwable problem){
        for(Throwable e=problem;e!=null;e=e.getCause()){
            String message=String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if(e instanceof AccessDeniedException||e instanceof SecurityException||message.contains("eacces")
                ||message.contains("eperm")||message.contains("permission denied")||message.contains("operation not permitted"))return true;
        }
        return false;
    }
    private static Status check(Reader reader,File file,Part part){
        try{return reader.inspect(file,part);}
        catch(IOException|RuntimeException e){
            if(denied(e))return Status.DENIED;
            if(e instanceof NoSuchFileException||String.valueOf(e.getMessage()).contains("ENOENT"))return Status.MISSING;
            if(e instanceof NotDirectoryException)return Status.WRONG_TYPE;
            return Status.ERROR;
        }
    }
    static String[] scan(){
        return scan((node,part)->{
            if(part==Part.ROOT&&!GameDirectories.supported(node))return Status.UNSAFE;
            return inspect(node,part);
        });
    }
    static String[] scan(Reader reader){
        String[] results=new String[GameDirectories.ROOTS.length];
        for(int i=0;i<results.length;i++){
            File dir=new File(GameDirectories.ROOTS[i]);
            Status root=check(reader,dir,Part.ROOT);
            Status meta=root==Status.OK?check(reader,new File(dir,"meta"),Part.META):Status.SKIPPED;
            Status dat=root==Status.OK?check(reader,new File(dir,"dat"),Part.DAT):Status.SKIPPED;
            results[i]=root+","+meta+","+dat;
        }
        return results;
    }
    static String[] found(String[] report,boolean extended){
        List<String> matches=new ArrayList<>();
        for(int i=0;i<report.length;i++){
            String path=GameDirectories.ROOTS[i];
            if(!extended&&path.endsWith("/Persistent")&&!GameDirectories.global(path))continue;
            if(READY.equals(report[i])||"OK,OK,UNLISTABLE".equals(report[i]))matches.add(path);
        }
        return matches.toArray(new String[0]);
    }
    private static String label(int i){
        String path=GameDirectories.ROOTS[i];
        return GameDirectories.label(path)+(path.endsWith("/Persistent")?" files/Persistent":" files");
    }
    static String summary(String[] report){
        if(report==null)return "legacy reader (no per-directory result)";
        StringBuilder text=new StringBuilder("root,meta,dat");
        for(int i=0;i<report.length;i++)text.append(" | ").append(label(i)).append('=').append(report[i]);
        return text.toString();
    }
    static String problem(String[] report){
        if(report==null)return "旧版读取服务没有返回目录检查结果。请重启工坊并重新连接 Shizuku。";
        String incomplete=null,failed=null,refused=null;
        for(int i=0;i<report.length;i++){
            String[] parts=report[i].split(",");
            for(int j=0;j<parts.length;j++){
                String item=label(i)+(j==1?"/meta":j==2?"/dat":"");
                switch(parts[j]){
                    case "DENIED": if(refused==null)refused=item;break;
                    case "MISSING": if(j!=0&&incomplete==null)incomplete=item+" 不可见";break;
                    case "EMPTY": if(incomplete==null)incomplete=item+" 为空";break;
                    case "OK":case "SKIPPED":case "UNLISTABLE":break;
                    default: if(failed==null)failed=item;
                }
            }
        }
        if(refused!=null)return "系统拒绝读取 "+refused+"。请确认游戏和工坊在同一用户空间，检查 Shizuku 授权并重新连接。";
        if(failed!=null)return failed+" 读取异常或格式不受支持。请导出错误日志以便排查。";
        if(incomplete!=null)return incomplete+"。请确认对应游戏已下载资源，并检查 Shizuku 是否可读取游戏目录。";
        return "读取服务看不到支持的游戏目录。请确认游戏和工坊在同一用户空间，进入游戏完成资源下载后重试。";
    }
}
