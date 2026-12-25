package com.atelier.android;

import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.json.JSONObject;

/** Device-only regression test on a temporary directory. No installed app or game required. */
public final class SettingsDeviceTest {
    static void check(boolean value,String reason){
        if(!value)throw new AssertionError(reason);
    }
    static void path(String uri,String expected){
        String got=MainActivity.directoryLabel(uri);
        check(Objects.equals(got,expected),"path label "+got);
    }
    public static void main(String[] args)throws Exception{
        File qa=new File(args[0]).getCanonicalFile();
        if(!qa.getAbsolutePath().startsWith("/data/local/tmp/atelier-leader-stage-"))throw new IOException("Use a dedicated fixture");
        for(String sub:new String[]{"影之工坊/导出 MOD+1","备份/镜华 100%","备份/一代#1"}){
            String real="/storage/emulated/0/"+sub;
            path("content://com.android.externalstorage.documents/tree/"+Uri.encode("primary:"+sub),real);
            path(Uri.fromFile(new File(real)).toString(),real);
            path(real,real);
            path("content://com.android.externalstorage.documents/tree/"+Uri.encode("6AB1-5678:"+sub),"/storage/6AB1-5678/"+sub);
        }
        System.out.println("PASS 12 directory labels");
        File data=Files.createTempDirectory(qa.toPath(),"updates-").toFile();
        ContextWrapper ctx=new ContextWrapper(null){
            @Override public File getFilesDir(){return data;}
            @Override public File getCacheDir(){return data;}
            @Override public ApplicationInfo getApplicationInfo(){
                ApplicationInfo info=new ApplicationInfo();info.nativeLibraryDir=qa.getPath();return info;
            }
        };
        byte[] raw=Files.readAllBytes(new File(qa,"sample.json").toPath());
        ResourceUpdates hot=new ResourceUpdates(ctx);hot.load();
        String before=hot.version();
        String label=hot.check(new ByteArrayInputStream(raw));
        check(before.equals(hot.version()),"activation without consent");
        hot.apply(1);check(!hot.tint().isEmpty(),"tint missing after activation");
        String applied=hot.version();check(!applied.equals(before),"no activation");
        hot=new ResourceUpdates(ctx);hot.load();check(hot.version().equals(applied),"not persisted");
        JSONObject bad=new JSONObject(new String(raw,StandardCharsets.UTF_8));
        String sig=bad.getString("signature");
        bad.put("signature",(sig.startsWith("0")?"1":"0")+sig.substring(1));
        boolean rejected=false;
        try{hot.check(new ByteArrayInputStream(bad.toString().getBytes(StandardCharsets.UTF_8)));}
        catch(IOException failure){rejected=failure.getMessage().contains("签名");}
        check(rejected&&hot.version().equals(applied),"invalid packet changed active state");
        hot.apply(0);check(hot.version().equals(before),"reset");
        hot=new ResourceUpdates(ctx);hot.load();rejected=false;
        try{hot.check(new ByteArrayInputStream(raw));}catch(IOException failure){rejected=true;}
        check(rejected,"accepted stale packet");
        System.out.println("PASS offline resource signature, opt-in, persist, reject invalid, reset, reject replay");
    }
}