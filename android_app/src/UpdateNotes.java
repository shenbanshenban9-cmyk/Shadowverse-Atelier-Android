package com.atelier.android;

import java.util.regex.Pattern;

/** Plain text for the native dialog. Never render markup from a release. */
final class UpdateNotes {
    private UpdateNotes() {}
    private static final Pattern SKIP = Pattern.compile(
        "^(?:快速开始|更新方法|更新方式|安装|升级方法|升级方式|使用说明|使用方法|下载|校验|注意事项|鸣谢|致谢|反馈|相关链接|影之工坊|Shadowverse|SHA[- ]?256|Checksums?|Downloads?|Installation|Full Changelog)",Pattern.CASE_INSENSITIVE);
    private static final Pattern CHANGE = Pattern.compile(
        "(?:更新内容|本次更新|功能|新增|优化|变化|调整|问题修复|修复|改进|变更|What's New|What's Changed|Fixes|Features|Changes|Improvements)",Pattern.CASE_INSENSITIVE);
    private static String clip(String text,int count){
        return text.codePointCount(0,text.length())>count?text.substring(0,text.offsetByCodePoints(0,count))+"…":text;
    }
    static String parse(String body) {
        if(body==null||body.isEmpty())return "";
        String text=clip(body,16384).replaceAll("(?s)<!--.*?-->","");
        StringBuilder result=new StringBuilder();
        String heading="";
        boolean omit=false,fence=false;
        int items=0;
        for(String raw:text.split("\\r?\\n")){
            String line=raw.trim();
            if(line.startsWith("\u0060\u0060\u0060")||line.startsWith("~~~")){fence=!fence;continue;}
            if(fence||line.isEmpty()||line.startsWith("!["))continue;
            boolean title=line.startsWith("#")||line.matches("\\*\\*[^*]{1,32}\\*\\*[:：]?");
            line=line.replaceFirst("^#+\\s*","").replaceFirst("^\\s*(?:[-+*•]|\\d+[.)、])\\s+","")
                .replaceAll("!?\\[([^\\]]{0,240})\\]\\([^)]{0,1024}\\)","$1")
                .replaceAll("<[^>]{0,512}>","").replace("**","").replace("__","").replace("\u0060","")
                .replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]","").trim();
            if(title){
                boolean useful=CHANGE.matcher(line).find();
                omit=SKIP.matcher(line).find()&&!useful;
                heading=useful&&!line.startsWith("影之工坊")?clip(line,32):"";
                continue;
            }
            if(omit||line.isEmpty()||line.matches("^(?:下载地址|下载链接|更新方法|安装方法|校验码|Full Changelog).*")||
                line.matches("(?i).*(?:https?://|sha[- ]?256|[a-f0-9]{48,}).*")||line.matches("[-=_* ]+"))continue;
            if(items>=20||result.length()>=1800){result.append("\n…");break;}
            if(!heading.isEmpty()){
                if(result.length()>0)result.append("\n\n");
                result.append(heading);
                heading="";
            }
            if(result.length()>0)result.append('\n');
            result.append("• ").append(clip(line,220));
            items++;
        }
        return result.toString();
    }
}
