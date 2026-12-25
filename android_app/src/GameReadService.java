package com.atelier.android;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.IOException;

/** Shizuku game reads and creation of new exported ZIP files in shared storage. */
public final class GameReadService extends Binder {
    public static final String TOKEN="com.atelier.android.GameReadService";
    private final java.util.Set<String> created=new java.util.HashSet<>();
    public GameReadService(){}
    @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags){
        if(code==IBinder.INTERFACE_TRANSACTION){reply.writeString(TOKEN);return true;}
        if(code==16777115){System.exit(0);return true;}
        if(code==4||code==14){
            try{
                data.enforceInterface(TOKEN);
                File root=new File(data.readString());
                if(!GameDirectories.supported(root))throw new SecurityException("仅允许写入已支持的游戏 files 目录");
                root=root.getCanonicalFile();
                String index=code==14?data.readString():null;
                int count=code==14?data.readInt():-1;
                if(code==14&&(index==null||count<1))throw new IOException("导入缺少游戏索引");
                ParcelFileDescriptor fd=ParcelFileDescriptor.CREATOR.createFromParcel(data);
                int written=ResourceTransaction.apply(root,new ParcelFileDescriptor.AutoCloseInputStream(fd),index,count);
                reply.writeNoException();reply.writeInt(written);
            }catch(Exception e){reply.writeException(new IllegalStateException(e.getMessage()));}
            return true;
        }
        if(code==2||code==3){
            try{
                data.enforceInterface(TOKEN);
                File root=new File("/storage/emulated/0").getCanonicalFile(),file=new File(data.readString()).getCanonicalFile();
                if(!file.getPath().startsWith(root.getPath()+"/")||file.getPath().startsWith(root.getPath()+"/Android/")||
                    !file.getName().matches("影之工坊-.*[.]zip"))throw new SecurityException("导出位置须位于共享存储，且不能位于 Android 目录");
                if(code==3){
                    if(!created.remove(file.getPath()))throw new SecurityException("仅可清理本服务新建的导出文件");
                    if(file.exists()&&!file.delete())throw new IOException("无法清理未完成导出");
                    reply.writeNoException();return true;
                }
                File parent=file.getParentFile();
                if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("无法创建导出目录");
                if(!file.createNewFile())throw new IOException("导出文件已存在");
                created.add(file.getPath());
                try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_WRITE_ONLY)){
                    reply.writeNoException();fd.writeToParcel(reply,0);
                }
            }catch(Exception e){reply.writeException(e instanceof RuntimeException?(RuntimeException)e:new IllegalStateException(e.getMessage()));}
            return true;
        }
        // Keep the legacy service codes unused. A stale service must never
        // interpret a volume migration as the old whole-archive deletion.
        if(code>=10 && code<=13){
            try{
                data.enforceInterface(TOKEN);
                File root=new File(data.readString()).getCanonicalFile();
                String base=new File("/storage/emulated/0").getCanonicalPath();
                if(!root.getPath().startsWith(base+"/")||root.getPath().startsWith(base+"/Android/")||root.getPath().equals(base+"/Android"))
                    throw new SecurityException("备份目录必须在共享存储内");
                originals(root,code,data,reply);
            }catch(Exception e){reply.writeException(new IllegalStateException(e.getMessage()));}
            return true;
        }
        if(code==5){
            try{
                data.enforceInterface(TOKEN);
                java.util.List<String> found=new java.util.ArrayList<>();
                for(String path:GameDirectories.ROOTS){
                    File root=new File(path).getCanonicalFile();
                    if(new File(root,"meta").isFile()&&new File(root,"dat").isDirectory())found.add(path);
                }
                reply.writeNoException();reply.writeStringArray(found.toArray(new String[0]));
            }catch(Exception e){reply.writeException(new IllegalStateException(e.getMessage()));}
            return true;
        }
        if(code!=1)return false;
        try{
            data.enforceInterface(TOKEN);
            File file=new File(data.readString());
            GameDirectories.resourceRoot(file);
            file=file.getCanonicalFile();
            try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)){
                reply.writeNoException();fd.writeToParcel(reply,0);
            }
        }catch(Exception e){reply.writeException(e instanceof RuntimeException?(RuntimeException)e:new IllegalStateException(e.getMessage()));}
        return true;
    }
    private synchronized void originals(File root,int code,Parcel data,Parcel reply)throws Exception{
        OriginalStore store=new OriginalStore(OriginalStore.directory(root));
        if(code==10){
            OriginalStore.Report r=store.migrate(data.readString());
            reply.writeNoException();reply.writeInt(r.count);reply.writeInt(r.duplicates);
            reply.writeLong(r.bytes);reply.writeInt(r.skipped);reply.writeString(r.token);
        }else if(code==11){
            String name=data.readString();
            if(!BackupArchives.supported(name))throw new IOException("原件记录名称无效");
            if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法创建备份目录");
            File tmp=File.createTempFile(".incoming-",".tmp",root);
            try{
                try(java.io.InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.CREATOR.createFromParcel(data));
                    java.io.OutputStream out=new java.io.FileOutputStream(tmp)){
                    byte[] buffer=new byte[65536];long size=0;int n;
                    while((n=in.read(buffer))!=-1){
                        size+=n;if(size>BackupArchives.MAX)throw new IOException("请分批备份");
                        out.write(buffer,0,n);
                    }
                }
                boolean created=store.save(OriginalStore.pending(name,tmp));
                reply.writeNoException();reply.writeInt(created?1:0);
            }finally{tmp.delete();}
        }else if(code==12){
            int start=data.readInt();
            String[] names=store.names();
            if(start<0||start>names.length)throw new IOException("目录已变化，请重新打开");
            int end=Math.min(start+256,names.length);
            reply.writeNoException();reply.writeInt(names.length);
            reply.writeStringArray(java.util.Arrays.copyOfRange(names,start,end));
        }else{
            String name=data.readString();
            try(java.io.OutputStream stream=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.CREATOR.createFromParcel(data))){
                store.export(name,stream);
            }
            reply.writeNoException();
        }
    }
}
