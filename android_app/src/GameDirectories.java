package com.atelier.android;
import java.io.*;

/** Explicit channel roots, shared by discovery and privileged read/write validation. */
final class GameDirectories {
    static final String OFFICIAL="/storage/emulated/0/Android/data/com.netease.yzs/files";
    static final String BILI="/storage/emulated/0/Android/data/com.netease.yzs.bili/files";
    static final String GLOBAL="/storage/emulated/0/Android/data/jp.co.cygames.ShadowverseWorldsBeyond/files";
    static final String[] ROOTS={OFFICIAL,BILI,GLOBAL,GLOBAL+"/Persistent",OFFICIAL+"/Persistent",BILI+"/Persistent"};
    private static final String STORAGE="/storage/emulated/";
    private static final java.util.regex.Pattern USER=java.util.regex.Pattern.compile("0|[1-9][0-9]{0,4}");
    private static String directory(String path){
        if(path==null)return "";
        return path.endsWith("/")?path.replaceAll("/+$",""):path;
    }
    private static String user(String path){
        if(path==null||!path.startsWith(STORAGE))return "";
        int end=path.indexOf('/',STORAGE.length());
        if(end<0)return "";
        String id=path.substring(STORAGE.length(),end);
        return USER.matcher(id).matches()?id:"";
    }
    // Use the same package allowlist for every explicitly selected Android user.
    private static String primary(String path){
        String id=user(path);
        if(id.isEmpty())return "";
        return directory(id.equals("0")?path:STORAGE+"0"+path.substring(STORAGE.length()+id.length()));
    }
    static String manual(String input)throws IOException{
        String root=directory(input==null?"":input.trim());
        if(root.startsWith("file:///"))root=root.substring(7);
        if(root.endsWith("/dat"))root=root.substring(0,root.length()-4);
        else if(root.endsWith("/meta"))root=root.substring(0,root.length()-5);
        if(!allowed(root))throw new IOException("请输入完整的游戏 files 或 dat 路径，支持官服、B 服和国际服。");
        return root;
    }
    static boolean global(String path){
        String root=primary(path);
        return GLOBAL.equals(root)||(GLOBAL+"/Persistent").equals(root);
    }
    static String tag(String path){
        String id=user(path);
        String channel=global(path)?"global-":bili(path)?"bili-":"";
        return id.isEmpty()||id.equals("0")?channel:"user"+id+"-"+(channel.isEmpty()?"cn-":channel);
    }
    private static boolean allowed(String path){
        String base=primary(path);
        for(String root:ROOTS)if(root.equals(base))return true;
        return false;
    }
    static boolean known(File root){
        return allowed(root.getPath().replace(File.separatorChar,'/'));
    }
    static boolean supported(File root)throws IOException{
        if(!known(root))return false;
        // Resolve only this candidate. A denied sibling package must not block other channels.
        File storage=new File(STORAGE).getCanonicalFile();
        return root.getCanonicalFile().equals(new File(storage,root.getPath().substring(STORAGE.length())));
    }
    static File resourceRoot(File file)throws IOException{
        // Check the requested path before resolving it so normalization cannot switch roots.
        if(!file.toPath().normalize().equals(file.toPath()))
            throw new SecurityException("游戏资源路径含相对目录");
        File root=file.getParentFile();
        if(!file.getName().equals("meta")){
            if(root!=null)root=root.getParentFile();
            if(root!=null)root=root.getParentFile();
        }
        if(root!=null&&known(root)){
            String relative=file.getPath().substring(root.getPath().length()+1).replace(File.separatorChar,'/');
            if((relative.equals("meta")||relative.matches("dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}"))
                &&supported(root)&&file.getCanonicalFile().equals(new File(root.getCanonicalFile(),relative)))return root.getCanonicalFile();
        }
        throw new SecurityException("仅允许读取已支持游戏的资源索引和 dat 文件");
    }
    static boolean bili(String path){String root=primary(path);return BILI.equals(root)||(BILI+"/Persistent").equals(root);}
    static String label(String path){return global(path)?"国际服":bili(path)?"B服（哔哩哔哩）":"官服";}
    static File stateDirectory(File files,String path){
        String id=user(path);
        if(!id.isEmpty()&&!id.equals("0"))files=new File(files,"profiles/user"+id);
        return global(path)?new File(files,"channels/global"):bili(path)?new File(files,"channels/bili"):files;
    }
}
