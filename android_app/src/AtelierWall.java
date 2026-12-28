package com.atelier.android;

import android.content.Context;
import android.app.Activity;
import android.graphics.Color;
import android.view.View;
import android.view.Window;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.util.UUID;
import org.json.JSONObject;

/** One device wallpaper, independent of any game's profile. */
final class AtelierWall {
    private final Activity activity;
    private final File directory;
    private final SharedPreferences prefs;
    private final boolean editable;
    private final Runnable changed;
    private static final String KEY="current";
    private static final Object LOCK=new Object();
    AtelierWall(Activity app,boolean canEdit,Runnable onChange){
        activity=app;
        directory=new File(app.getFilesDir(),"appearance");
        prefs=app.getSharedPreferences("appearance",Context.MODE_PRIVATE);
        editable=canEdit;
        changed=onChange;
    }
    private static boolean bright(int color){
        return .2126*Color.red(color)+.7152*Color.green(color)+.0722*Color.blue(color)>145;
    }
    @JavascriptInterface public boolean reducedMotion(){return !android.animation.ValueAnimator.areAnimatorsEnabled();}
    @JavascriptInterface public void tint(int top,int bottom){
        activity.runOnUiThread(()->{
            if(activity.isDestroyed()||activity.isFinishing())return;
            Window window=activity.getWindow();
            window.setStatusBarColor(top|0xff000000);
            window.setNavigationBarColor(bottom|0xff000000);
            View decor=window.getDecorView();
            int mask=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            int flags=decor.getSystemUiVisibility()&~mask;
            if(bright(top))flags|=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if(bright(bottom))flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        });
    }
    private File image(String id)throws IOException{
        if(!id.matches("[a-f0-9]{32}"))throw new IOException("壁纸编号无效");
        return new File(directory,id+".webp");
    }
    @JavascriptInterface public String read(){
        synchronized(LOCK){
            try{
                String config=prefs.getString(KEY,null);
                if(config!=null){
                    JSONObject saved=new JSONObject(config);
                    if(!saved.isNull("id")&&image(saved.getString("id")).isFile())return config;
                    if(!saved.optBoolean("homeMotion",true))return "{\"homeMotion\":false}";
                }
            }catch(Exception ignored){}
            return "null";
        }
    }
    @JavascriptInterface public String write(String json){
        if(!editable)return "{\"error\":\"请从设置页更换壁纸\"}";
        synchronized(LOCK){
            File pending=null;
            try{
                String stored=read();
                String old="null".equals(stored)?null:new JSONObject(stored).optString("id",null);
                String next=null;
                boolean reuseImage=false;
                if(!"null".equals(json)){
                    if(json==null||json.length()>12*1024*1024)throw new IOException("图片过大");
                    JSONObject cfg=new JSONObject(json);
                    boolean motion=cfg.optBoolean("homeMotion",true);
                    String id=old;
                    if(!cfg.isNull("image")){
                        byte[] input=Base64.decode(cfg.getString("image"),Base64.DEFAULT);
                        BitmapFactory.Options opts=new BitmapFactory.Options();
                        opts.inJustDecodeBounds=true;
                        BitmapFactory.decodeByteArray(input,0,input.length,opts);
                        if(!"image/webp".equals(opts.outMimeType)||opts.outWidth<=0||opts.outHeight<=0||
                                (long)opts.outWidth*opts.outHeight>9000000)throw new IOException("图片尺寸或格式无效");
                        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("无法写入壁纸");
                        id=UUID.randomUUID().toString().replace("-","");
                        pending=image(id);
                        try(FileOutputStream out=new FileOutputStream(pending)){out.write(input);out.getFD().sync();}
                    }
                    if(cfg.length()==1&&cfg.opt("homeMotion") instanceof Boolean){
                        next=motion?null:"{\"homeMotion\":false}";
                    }else{
                        if(id==null)throw new IOException("请先选择图片");
                        JSONObject style=cfg.getJSONObject("style");
                        if(style.toString().length()>512)throw new IOException("壁纸设置无效");
                        next=new JSONObject().put("style",style).put("id",id).put("homeMotion",motion).toString();
                        reuseImage=id.equals(old);
                    }
                }
                if(!prefs.edit().putString(KEY,next).commit())throw new IOException("无法保存壁纸设置");
                if(old!=null&&!reuseImage)image(old).delete();
                pending=null;
                if(changed!=null)changed.run();
                return "{}";
            }catch(Exception|OutOfMemoryError e){
                if(pending!=null)pending.delete();
                return "{\"error\":\"无法保存壁纸，请检查图片和存储空间。\"}";
            }
        }
    }
    WebResourceResponse intercept(Uri uri){
        if(!"https".equals(uri.getScheme())||!"atelier.invalid".equals(uri.getHost())||
                uri.getPath()==null||!uri.getPath().startsWith("/appearance/"))return null;
        synchronized(LOCK){
            try{
                String id=uri.getLastPathSegment();
                if(id.equals(new JSONObject(read()).getString("id"))&&uri.getPath().equals("/appearance/"+id))
                    return new WebResourceResponse("image/webp",null,new FileInputStream(image(id)));
            }catch(Exception ignored){}
            return new WebResourceResponse("image/webp",null,new ByteArrayInputStream(new byte[0]));
        }
    }
}
