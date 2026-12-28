package com.atelier.android;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Verify the stored scene even if a recipe will rebuild it from the current game. */
final class StagePackage {
    private StagePackage() {}

    static long prepare(ZipFile zip,String member,String sha256,long used,File target,
                        byte[] key,long oldSeed,long newSeed,File cache)throws Exception{
        ZipEntry entry=zip.getEntry(member);
        if(entry==null||entry.isDirectory()||entry.getSize()<=0||entry.getSize()>ResourceTransaction.SINGLE_LIMIT)
            throw new IOException("背景配置资源大小无效");
        long size=entry.getSize();
        if(used<0||used>ResourceTransaction.TOTAL_LIMIT-size)throw new IOException("配置包过大");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        int position=0;
        try(InputStream in=zip.getInputStream(entry);
            OutputStream out=target==null?null:new FileOutputStream(target)){
            byte[] buffer=new byte[65536];
            for(int n;(n=in.read(buffer))!=-1;){
                if(n>size-position)throw new IOException("背景配置资源长度不符");
                digest.update(buffer,0,n);
                if(out!=null){
                    // A legacy export with no recipe must preserve its original UnityFS layout.
                    TextureBundle.cryptChunk(buffer,n,position,key,oldSeed);
                    TextureBundle.cryptChunk(buffer,n,position,key,newSeed);
                    out.write(buffer,0,n);
                }
                position+=n;
            }
        }
        StringBuilder hex=new StringBuilder(64);
        for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        if(position!=size||!sha256.contentEquals(hex))throw new IOException("背景资源校验失败");
        if(target!=null){
            // Validate every block before letting the caller commit the staged file.
            try(DiskBundle ignored=new DiskBundle(new FileInputStream(target),key,newSeed,cache)){}
        }
        return used+size;
    }
}
