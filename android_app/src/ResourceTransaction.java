package com.atelier.android;

import java.io.*;

/** Stage and verify the entire write while the original files are still available for rollback. */
final class ResourceTransaction {
    static final long SINGLE_LIMIT=512L*1024*1024,TOTAL_LIMIT=2L*1024*1024*1024;
    private static final long SPACE_INTERVAL=8L*1024*1024;
    static int countEntries(File file)throws IOException{
        int count=0;
        try(java.util.zip.ZipFile central=new java.util.zip.ZipFile(file)){
            java.util.Enumeration<? extends java.util.zip.ZipEntry> it=central.entries();
            while(it.hasMoreElements())if(it.nextElement().getName().startsWith("dat/"))count++;
        }
        return count;
    }
    static void requireSpace(long available,long rollback,long incoming)throws IOException{
        if(rollback<=0)throw new IOException("原资源为空，请先在游戏中修复资源并重新读取目录");
        // The rollback copy must still fit after inflating the new file.
        if(available<rollback||available-rollback<incoming)
            throw new IOException("游戏目录存储空间不足，无法暂存资源和回滚副本。请清理空间后重试");
    }
    private static void checkIndex(File root,String fingerprint,byte[] buffer)throws Exception{
        if(fingerprint==null)return;
        byte[] current=hash(new File(root,"meta"),buffer);
        if(!fingerprint.matches("[0-9a-f]{64}"))throw new IOException("游戏索引校验值无效");
        for(int i=0;i<current.length;i++){
            if((current[i]&255)!=Integer.parseInt(fingerprint.substring(2*i,2*i+2),16))
                throw new IOException("游戏资源索引已经更新，请重新读取游戏后导入");
        }
    }
    static int apply(File root,InputStream input,String index,int expectedCount)throws Exception{
        java.util.Map<File,File> originals=new java.util.LinkedHashMap<>(),replacements=new java.util.LinkedHashMap<>();
        java.util.List<File> committed=new java.util.ArrayList<>();
        java.util.Set<File> retained=new java.util.HashSet<>();
        try{
            java.util.Map<File,byte[]> expected=new java.util.LinkedHashMap<>();
            long total=0;
            // The ZIP, rollback copies and hash checks run sequentially in this transaction.
            byte[] buffer=new byte[65536];
            try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(input)){
                checkIndex(root,index,buffer);
                java.util.zip.ZipEntry entry;
                while((entry=zip.getNextEntry())!=null){
                    String name=entry.getName();if(!name.startsWith("dat/"))continue;
                    if(!name.matches("dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}"))throw new IOException("无效资源路径");
                    File requested=new File(root,name);
                    File target=requested.getCanonicalFile();
                    if(!target.equals(requested)||!target.getName().startsWith(target.getParentFile().getName()))
                        throw new IOException("资源路径与索引不一致");
                    if(!target.toPath().startsWith(root.toPath().resolve("dat"))||!target.isFile()||replacements.containsKey(target))throw new IOException("资源不存在或重复");
                    long originalSize=target.length(),declared=entry.getSize();
                    if(declared>SINGLE_LIMIT||declared>TOTAL_LIMIT-total)throw new IOException("单次资源过大，请分批写入");
                    requireSpace(target.getUsableSpace(),originalSize,Math.max(declared,1));
                    File incoming=File.createTempFile(".atelier-new-",".tmp",target.getParentFile());replacements.put(target,incoming);
                    long size=0;
                    java.security.MessageDigest checksum=java.security.MessageDigest.getInstance("SHA-256");
                    try(java.io.FileOutputStream out=new java.io.FileOutputStream(incoming)){
                        int count;
                        while((count=zip.read(buffer))!=-1){
                            total+=count;size+=count;
                            if(size>SINGLE_LIMIT||total>TOTAL_LIMIT)throw new IOException("单次资源过大，请分批写入");
                            if(declared<0 && (size-count)/SPACE_INTERVAL!=size/SPACE_INTERVAL)
                                requireSpace(target.getUsableSpace(),originalSize,count);
                            out.write(buffer,0,count);checksum.update(buffer,0,count);
                        }
                        out.getFD().sync();
                    }
                    expected.put(target,checksum.digest());
                    if(size==0)throw new IOException("资源文件为空");
                    requireSpace(target.getUsableSpace(),originalSize,0);
                    File original=File.createTempFile(".atelier-rollback-",".tmp",target.getParentFile());originals.put(target,original);
                    try(java.io.FileInputStream in=new java.io.FileInputStream(target);java.io.FileOutputStream out=new java.io.FileOutputStream(original)){
                        int count;while((count=in.read(buffer))!=-1)out.write(buffer,0,count);out.getFD().sync();
                    }
                    if(original.length()!=originalSize)throw new IOException("原资源大小已变化，请关闭游戏后重新读取");
                }
            }
            if(replacements.isEmpty())throw new IOException("没有可写入的资源");
            if(index!=null&&expectedCount!=replacements.size())throw new IOException("导入资源数量不符，未写入游戏");
            checkIndex(root,index,buffer);
            for(java.util.Map.Entry<File,File> item:replacements.entrySet()){
                File target=item.getKey();
                // Check each target immediately before its own atomic rename.
                if(!java.util.Arrays.equals(hash(target,buffer),hash(originals.get(target),buffer)))throw new IOException("游戏资源正在变化，请关闭游戏后重试");
                move(item.getValue(),target);committed.add(target);
            }
            for(File file:committed){
                if(!java.util.Arrays.equals(expected.get(file),hash(file,buffer)))throw new IOException("资源回读校验失败："+file.getName());
            }
            checkIndex(root,index,buffer);
            return committed.size();
        }catch(Exception e){
            String rollback="";
            for(int i=committed.size()-1;i>=0;i--){
                File target=committed.get(i),original=originals.get(target);
                try{move(original,target);}catch(Exception failure){retained.add(original);rollback+="；恢复副本保留于 "+original.getPath();}
            }
            throw new IOException(e.getMessage()+rollback,e);
        }finally{
            for(File file:replacements.values())file.delete();
            for(File file:originals.values())if(!retained.contains(file))file.delete();
        }
    }
    private static byte[] hash(File file,byte[] buffer)throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        try(java.io.FileInputStream in=new java.io.FileInputStream(file)){int count;while((count=in.read(buffer))!=-1)digest.update(buffer,0,count);}
        return digest.digest();
    }
    private static void move(File source,File target)throws IOException{
        java.nio.file.Files.move(source.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
