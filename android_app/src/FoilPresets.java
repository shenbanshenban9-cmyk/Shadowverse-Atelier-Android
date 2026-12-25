package com.atelier.android;

import android.util.AtomicFile;
import java.io.*;
import java.util.Objects;
import org.json.*;

/** Local, profile-independent presets. A failed write leaves the old JSON intact. */
final class FoilPresets {
    private static String name(String s)throws Exception{
        s=s.trim();
        if(s.isEmpty()||s.codePointCount(0,s.length())>40||s.matches("(?s).*\\p{Cntrl}.*"))
            throw new IOException("预设名称须为 1 至 40 个字符");
        return s;
    }
    static synchronized JSONObject request(File dir,JSONObject req)throws Exception{
        AtomicFile db=new AtomicFile(new File(dir,"foil-presets.json"));
        JSONObject rows;
        try{
            if(db.getBaseFile().length()>16*1024*1024)throw new IOException("预设文件过大");
            rows=new JSONObject(new String(db.readFully(),"UTF-8"));
        }catch(FileNotFoundException missing){
            if(db.getBaseFile().exists())throw missing;
            rows=new JSONObject();
        }
        String op=req.getString("action");
        if(!"list".equals(op)){
            String key=name(req.getString("name"));
            if(!Objects.equals(rows.opt(key),req.opt("expected")))throw new IOException("预设已变动，请重新打开预设库");
            switch(op){
                case "save":
                    if(!rows.has(key)&&rows.length()>=256)throw new IOException("最多保存 256 个预设");
                    String mode=req.getString("mode");
                    new FoilRecipe(mode);
                    rows.put(key,mode);
                    break;
                case "remove":
                    if(rows.remove(key)==null)throw new IOException("找不到预设");
                    break;
                case "rename":
                    String dest=name(req.getString("newName"));
                    if(rows.has(dest))throw new IOException("同名预设已存在");
                    String prev=rows.getString(key);
                    rows.remove(key);rows.put(dest,prev);
                    break;
                default:throw new IOException("未知预设操作");
            }
            FileOutputStream out=db.startWrite();
            try{
                out.write(rows.toString().getBytes("UTF-8"));
                db.finishWrite(out);
            }catch(Exception e){db.failWrite(out);throw e;}
        }
        return new JSONObject().put("presets",rows);
    }
}

