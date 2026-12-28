package com.atelier.android;

import android.util.AtomicFile;
import java.io.*;
import java.util.Objects;
import org.json.*;

/** Local, profile-independent presets. A failed write leaves the old JSON intact. */
final class FoilPresets {
    private static final int MAX_BYTES=16*1024*1024;
    private static String name(String s)throws Exception{
        s=s.trim();
        if(s.isEmpty()||s.codePointCount(0,s.length())>40||s.matches("(?s).*\\p{Cntrl}.*"))
            throw new IOException("预设名称须为 1 至 40 个字符");
        return s;
    }
    private static AtomicFile recoveryFile(File dir,String server,long card,String art)throws IOException{
        if(card<=0||!art.matches("[0-9]{5,13}")||!server.matches("[a-z0-9-]{0,48}"))
            throw new IOException("闪卡恢复编号无效");
        return new AtomicFile(new File(new File(dir,"foil-recovery"),server+card+"-"+art+".json"));
    }
    static synchronized void clearRecovery(File dir,String server,long card,String art){
        try{recoveryFile(dir,server,card,art).delete();}
        catch(Exception e){android.util.Log.w("FoilPresets","无法清除已应用的闪卡恢复记录");}
    }
    static synchronized JSONObject recovery(File dir,String server,long card,JSONObject req)throws Exception{
        if(!server.equals(req.getString("server"))||!Long.toString(card).equals(req.getString("card")))
            throw new IOException("卡牌或区服已切换，请重新打开闪卡编辑器");
        AtomicFile db=recoveryFile(dir,server,card,req.getString("art"));
        switch(req.getString("op")){
            case "load":
                try{
                    if(db.getBaseFile().length()>327680)throw new IOException("闪卡恢复文件过大");
                    return new JSONObject().put("mode",FoilRecipe.PREFIX+new String(db.readFully(),"UTF-8"));
                }catch(FileNotFoundException missing){
                    if(db.getBaseFile().exists())throw missing;
                }
                break;
            case "save":
                String mode=FoilRecipe.editorState(req.getString("mode"));
                FileOutputStream out=db.startWrite();
                try{
                    out.write(mode.substring(FoilRecipe.PREFIX.length()).getBytes("UTF-8"));
                    db.finishWrite(out);
                }catch(Exception e){db.failWrite(out);throw e;}
                break;
            case "clear":
                db.delete();
                if(db.getBaseFile().exists())throw new IOException("无法清除闪卡恢复记录");
                break;
            default:throw new IOException("无效的闪卡恢复操作");
        }
        return new JSONObject();
    }
    static synchronized JSONObject request(File dir,JSONObject req)throws Exception{
        AtomicFile db=new AtomicFile(new File(dir,"foil-presets.json"));
        JSONObject rows;
        try{
            if(db.getBaseFile().length()>MAX_BYTES)throw new IOException("预设文件过大");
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
                    rows.put(key,new FoilRecipe(req.getString("mode")).mode());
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
            byte[] data=FoilRecipe.compactJson(rows);
            if(data.length>MAX_BYTES)throw new IOException("预设文件过大，请先删除不需要的预设");
            FileOutputStream out=db.startWrite();
            try{
                out.write(data);
                db.finishWrite(out);
            }catch(Exception e){db.failWrite(out);throw e;}
        }
        return new JSONObject().put("presets",rows);
    }
}

