package com.atelier.android;
import java.io.*;

/** Explicit channel roots, shared by discovery and privileged read/write validation. */
final class GameDirectories {
    static final String OFFICIAL="/storage/emulated/0/Android/data/com.netease.yzs/files";
    static final String BILI="/storage/emulated/0/Android/data/com.netease.yzs.bili/files";
    static final String GLOBAL="/storage/emulated/0/Android/data/jp.co.cygames.ShadowverseWorldsBeyond/files";
    static final String[] ROOTS={OFFICIAL,BILI,GLOBAL,GLOBAL+"/Persistent"};
    private static String directory(String path){return path==null?"":path.replaceAll("/+$","");}
    static boolean global(String path){
        String root=directory(path);
        return GLOBAL.equals(root)||(GLOBAL+"/Persistent").equals(root);
    }
    static String tag(String path){return global(path)?"global-":bili(path)?"bili-":"";}
    static boolean supported(File root)throws IOException{
        if(!root.toPath().normalize().equals(root.toPath()))return false;
        String path=root.getCanonicalPath();
        for(String allowed:ROOTS)if(path.equals(new File(allowed).getCanonicalPath()))return true;
        return false;
    }
    static File resourceRoot(File file)throws IOException{
        // The two valid international roots are nested. Check the requested path
        // before resolving it so normalization cannot switch between them.
        if(!file.toPath().normalize().equals(file.toPath()))
            throw new SecurityException("游戏资源路径含相对目录");
        String canonical=file.getCanonicalPath().replace(File.separatorChar,'/');
        for(String allowed:ROOTS){
            File root=new File(allowed).getCanonicalFile();
            String prefix=root.getPath().replace(File.separatorChar,'/')+"/";
            if(!canonical.startsWith(prefix))continue;
            String relative=canonical.substring(prefix.length()-1);
            if(relative.equals("/meta")||relative.matches("/dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}"))return root;
        }
        throw new SecurityException("仅允许读取已支持游戏的资源索引和 dat 文件");
    }
    static boolean bili(String path){return BILI.equals(directory(path));}
    static String label(String path){return global(path)?"国际服":bili(path)?"B服（哔哩哔哩）":"官服";}
    static File stateDirectory(File files,String path){return global(path)?new File(files,"channels/global"):bili(path)?new File(files,"channels/bili"):files;}
}
