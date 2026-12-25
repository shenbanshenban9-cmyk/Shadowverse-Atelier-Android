package com.atelier.android;

import java.io.IOException;
import java.util.Collection;

/** A resource path stays stable across game updates even when its dat filename changes. */
final class CardPackage {
    static final String FACE="Assets/_Wizard2Resources/Card/Textures/";
    static void rebind(byte[] bytes,byte[] key,long oldSeed,LeaderEngine.Entry target)throws IOException{
        TextureBundle.crypt(bytes,key,oldSeed);
        String name=target.path;
        if(name.startsWith(FACE)||name.startsWith("Card/Header/log_")||name.startsWith("Card/IconCrest/CRT_")||name.startsWith("UI/Emblem/utx_tex_em_")){
            String texture=name.substring(name.lastIndexOf('/')+1);
            TextureBundle image=new TextureBundle(bytes,texture);
            if(image.width<1||image.height<1)throw new IOException("缺少卡牌贴图："+name);
        }else new BundleArchive(bytes);
        TextureBundle.crypt(bytes,key,target.seed);
    }
    static String summary(Collection<String> names){
        int faces=0,voices=0,headers=0,crests=0,foils=0;
        for(String n:names){
            if(n.startsWith(FACE))faces++;
            else if(n.startsWith("sound/"))voices++;
            else if(n.startsWith("Card/Header/"))headers++;
            else if(n.startsWith("UI/Emblem/")||n.startsWith("Card/IconCrest/"))crests++;
            else if(n.startsWith("Card/Materials/")||n.startsWith("Card/MaterialsLow/"))foils++;
        }
        if(faces+voices+headers+crests+foils==0)return "已应用所选资源";
        String result="卡图 "+faces+" · 语音包 "+voices;
        if(headers>0)result+=" · 横幅 "+headers;
        if(crests>0)result+=" · 纹章 "+crests;
        if(foils>0)result+=" · 闪卡 "+foils;
        return result;
    }
}
