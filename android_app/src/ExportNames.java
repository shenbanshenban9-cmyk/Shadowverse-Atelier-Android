package com.atelier.android;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** File names only. The destination always comes from the configured export directory. */
final class ExportNames {
    static String zip(String input)throws IOException{
        String stem=input==null?"":input.trim();
        while(stem.regionMatches(true,stem.length()-4,".zip",0,4))
            stem=stem.substring(0,stem.length()-4).trim();
        if(stem.isEmpty())throw new IOException("请输入文件名");
        if(stem.startsWith(".")||stem.endsWith(".")||stem.matches(".*[\\\\/:*?\"<>|].*")
                ||stem.codePoints().anyMatch(Character::isISOControl)
                ||stem.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])([.].*)?"))
            throw new IOException("文件名不能包含路径、特殊符号或系统保留名称");
        String name=stem+".zip";
        if(name.getBytes(StandardCharsets.UTF_8).length>255)throw new IOException("文件名过长，请缩短后重试");
        if(BackupArchives.recognized(name))throw new IOException("这是备份文件的保留名称，请换一个文件名");
        return name;
    }
}
