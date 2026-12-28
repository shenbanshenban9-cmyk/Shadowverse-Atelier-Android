package com.atelier.android;
import java.io.*;
public final class GameDirectoriesTest {
    static int count;
    static void check(boolean ok){count++;if(!ok)throw new AssertionError("case "+count);}
    static void rejectManual(String path)throws Exception{
        try{GameDirectories.manual(path);throw new AssertionError(path);}catch(IOException expected){count++;}
    }
    static void reject(String path)throws Exception{try{GameDirectories.resourceRoot(new File(path));throw new AssertionError(path);}catch(SecurityException expected){count++;}}
    public static void main(String[] args)throws Exception{
        for(String root:GameDirectories.ROOTS){
            check(GameDirectories.supported(new File(root+"/")));
            check(GameDirectories.resourceRoot(new File(root+"/meta")).equals(new File(root).getCanonicalFile()));
            check(GameDirectories.resourceRoot(new File(root+"/dat/MP/MPYO5KYC53KIW72ZJNPCGQBSYU")).equals(new File(root).getCanonicalFile()));
            reject(root+"/../secret");reject(root+"/dat/MP/../../../meta");reject(root+"/dat/MP/short");reject(root+"/config");
            reject(root+"/dat/../meta");
            check(!GameDirectories.supported(new File(root+"/dat/..")));
            check(GameDirectories.tag(root).equals(GameDirectories.tag(root+"/")));
        }
        reject(GameDirectories.BILI+"-other/meta");reject("/storage/emulated/0/Android/data/unrelated/files/meta");
        check(!GameDirectories.supported(new File(GameDirectories.BILI+"/dat")));
        check(GameDirectories.bili(GameDirectories.BILI+"/"));
        File files=new File("user-files");
        java.util.Set<File> spaces=new java.util.HashSet<>();
        java.util.Set<String> tags=new java.util.HashSet<>();
        for(String user:new String[]{"0","10","999"}){
            for(String base:new String[]{GameDirectories.OFFICIAL,GameDirectories.BILI,GameDirectories.GLOBAL}){
                String root=base.replace("/emulated/0/","/emulated/"+user+"/");
                check(spaces.add(GameDirectories.stateDirectory(files,root)));
                check(tags.add(GameDirectories.tag(root)));
                for(String path:new String[]{root,root+"/Persistent"}){
                    check(GameDirectories.manual(" "+path+"/dat/ ").equals(path));
                    check(GameDirectories.manual("file://"+path+"/meta").equals(path));
                    check(GameDirectories.manual(path).equals(path));
                    check(GameDirectories.supported(new File(path)));
                    check(!GameDirectories.supported(new File(path+"/dat")));
                    check(GameDirectories.global(path)==base.equals(GameDirectories.GLOBAL));
                    check(GameDirectories.bili(path)==base.equals(GameDirectories.BILI));
                    check(GameDirectories.stateDirectory(files,path).equals(GameDirectories.stateDirectory(files,root)));
                    check(GameDirectories.tag(root).equals(GameDirectories.tag(path)));
                    check(GameDirectories.resourceRoot(new File(path+"/meta")).equals(new File(path).getCanonicalFile()));
                    check(GameDirectories.resourceRoot(new File(path+"/dat/MP/MPYO5KYC53KIW72ZJNPCGQBSYU")).equals(new File(path).getCanonicalFile()));
                    reject(path+"/dat/MP/../../meta");rejectManual(path+"/dat/../meta");rejectManual(path+"/cache");
                }
            }
        }
        for(String user:new String[]{"-1","00","0/../999","0a","100000",""}){
            String path=GameDirectories.OFFICIAL.replace("/emulated/0/","/emulated/"+user+"/");
            rejectManual(path);check(!GameDirectories.known(new File(path)));
        }
        rejectManual("/storage/emulated/999/Android/data/com.tencent.mobileqq/files/dat");
        rejectManual(GameDirectories.OFFICIAL+"/dat/MP");
        rejectManual(null);
        for(String base:new String[]{GameDirectories.OFFICIAL,GameDirectories.BILI,GameDirectories.GLOBAL}){
            String nested=base+"/Persistent";
            check(GameDirectories.known(new File(nested)));
            check(GameDirectories.tag(base).equals(GameDirectories.tag(nested+"/")));
            check(GameDirectories.label(base).equals(GameDirectories.label(nested)));
            check(GameDirectories.stateDirectory(files,base).equals(GameDirectories.stateDirectory(files,nested)));
            check(!GameDirectories.known(new File(base+"/persistent2")));
            reject(base+"/Persistent2/meta");reject(nested+"/Persistent/meta");
        }
        check(!GameDirectories.supported(new File(GameDirectories.GLOBAL+"/Persistent/..")));
        check(GameDirectories.stateDirectory(files,GameDirectories.GLOBAL+"/Persistent/").equals(new File(files,"channels/global")));
        check(GameDirectories.label(GameDirectories.GLOBAL+"/").equals("国际服"));
        check(GameDirectories.stateDirectory(files,GameDirectories.OFFICIAL).equals(files));
        check(!GameDirectories.stateDirectory(files,GameDirectories.BILI).equals(files));
        check(GameDirectories.stateDirectory(files,GameDirectories.BILI).equals(new File(files,"channels/bili")));
        System.out.println("PASS "+count+" channel roots, traversal rejection, read/write whitelist and state isolation checks");
    }
}
