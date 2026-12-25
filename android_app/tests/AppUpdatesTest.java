package com.atelier.android;

import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import java.io.*;
import java.nio.file.Files;
import org.json.*;

// Run with the installed APK on the classpath. Files stay in an isolated test directory.
public final class AppUpdatesTest extends ContextWrapper {
    private final File dir;
    private final ApplicationInfo info=new ApplicationInfo();
    AppUpdatesTest(File tmp, String lib) {
        super(null);
        dir=tmp;
        info.nativeLibraryDir=lib;
    }
    @Override public File getFilesDir(){return dir;}
    @Override public File getCacheDir(){return dir;}
    @Override public ApplicationInfo getApplicationInfo(){return info;}
    static void check(boolean value){if(!value)throw new AssertionError();}
    static void ignoredVersions(SharedPreferences prefs,boolean firstRun) {
        AppUpdates.Result offer=new AppUpdates.Result();
        offer.program=new AppUpdates.Release("v9.10.0","9.10.0","test.apk");
        offer.resource="资源 r3";
        offer.sequence=3;
        if(firstRun){
            check(offer.forPrompt(prefs,false).available());
            offer.ignore(prefs);
        }
        check(!offer.forPrompt(prefs,false).available());
        AppUpdates.Result manual=offer.forPrompt(prefs,true);
        check(manual.program!=null&&manual.resource!=null);
        check(!offer.forPrompt(prefs,false).available());
        offer.sequence=4;
        offer.resource="资源 r4";
        AppUpdates.Result resource=offer.forPrompt(prefs,false);
        check(resource.program==null&&resource.sequence==4&&resource.resource!=null);
        offer.sequence=3;
        offer.resource="资源 r3";
        offer.program=new AppUpdates.Release("v9.10.1","9.10.1","update.apk");
        AppUpdates.Result newer=offer.forPrompt(prefs,false);
        check(newer.program!=null&&newer.resource==null);
        newer.ignore(prefs);
        check(!offer.forPrompt(prefs,false).available());
        offer.program=new AppUpdates.Release("v9.10.0","9.10.0","test.apk");
        offer.ignore(prefs);
    }
    public static void main(String[] args)throws Exception {
        String name="Shadowverse-Atelier-Android-v9.10.0.apk";
        JSONObject file=new JSONObject().put("name",name).put("size",4000).put("state","uploaded");
        JSONObject release=new JSONObject().put("tag_name","v9.10.0").put("assets",new JSONArray().put(file));
        JSONObject hotfix=new JSONObject().put("tag_name","v1.2.2.1").put("assets",new JSONArray().put(
                new JSONObject().put("name","Shadowverse-Atelier-Android-v1.2.2.1.apk").put("size",4000).put("state","uploaded")));
        check(AppUpdates.parse(hotfix,"1.2.2").version.equals("1.2.2.1"));
        check(AppUpdates.parse(hotfix,"1.2.2.1")==null);
        check(AppUpdates.parse(hotfix,"1.2.3")==null);
        check(AppUpdates.compareVersions("1.2.2.10","1.2.2.9")>0);
        check(AppUpdates.compareVersions("1.2","1.2.0.0")==0);
        check(AppUpdates.compareVersions("999999.999999.999999.999999","999999.999999.999999")>0);
        for(String invalid:new String[]{"1.2.2.1.0","1.2.2.","1.2.2.-1","1.2.2.1-beta","1.2.2.1000000"}){
            try{AppUpdates.compareVersions(invalid,"1.2");throw new AssertionError();}catch(IOException expected){}
        }
        AppUpdates.Result result=new AppUpdates.Result();
        check(!result.available()&&result.summary(true).contains("暂无"));
        result.program=AppUpdates.parse(release,"9.9.9");
        check(result.program.url.endsWith("/v9.10.0/"+name));
        check(result.program.notes.isEmpty()&&result.summary(true).contains("未附更新说明"));
        release.put("body","## 更新内容\n- 改进 **文件选择**\n- 安装器支持切换线路\n\n### Bug 修复\n1. 修复[导入](https://example.org/)错误。\n## 更新方法\n下载并覆盖安装\nSHA-256 abc");
        result.program=AppUpdates.parse(release,"9.9.9");
        check(result.program.notes.equals("更新内容\n• 改进 文件选择\n• 安装器支持切换线路\n\nBug 修复\n• 修复导入错误。"));
        check(result.summary(false).contains("改进 文件选择"));
        check(!result.summary(true).contains("https://"));
        check(UpdateNotes.parse("# 影之工坊\n## 快速开始\n安装\n### 问题修复\n- 修复读取\n## 下载\n链接").equals("问题修复\n• 修复读取"));
        check(UpdateNotes.parse(null).isEmpty());
        check(AppUpdates.parse(release,"9.10.0")==null);
        check(AppUpdates.parse(release.put("draft",true),"1.0.0")==null);
        check(AppUpdates.parse(release.put("draft",false).put("prerelease",true),"1.0.0")==null);
        release.put("prerelease",false);
        file.put("state","new");
        try{AppUpdates.parse(release,"1.0.0");throw new AssertionError();}catch(IOException expected){}
        System.out.println("PASS Android version ordering, draft, prerelease, missing APK, URL");
        if(args.length==0)return;
        AppUpdatesTest context=new AppUpdatesTest(new File(args[0]),args[1]);
        ResourceUpdates hot=new ResourceUpdates(context);
        byte[] data=Files.readAllBytes(new File(context.dir,"stable.json").toPath());
        JSONObject bad=new JSONObject(new String(data,"UTF-8")).put("signature",String.format("%0128d",0));
        try{hot.verify(bad,true);throw new AssertionError();}catch(IOException expected){
            if(!expected.getMessage().contains("签名无效"))throw expected;
        }
        result.resource=hot.check(new ByteArrayInputStream(data));
        check(result.summary(true).contains("9.10.0")&&result.summary(true).contains(result.resource));
        hot.apply(1);
        ResourceUpdates saved=new ResourceUpdates(context);
        saved.load();
        check(!saved.tint().isEmpty()&&saved.tint().equals(hot.tint()));
        try{saved.check(new ByteArrayInputStream(data));throw new AssertionError();}catch(IOException expected){
            if(!expected.getMessage().contains("更高版本"))throw expected;
        }
        System.out.println("PASS Android signature, combined update, activation, persistence and replay");
    }
}

