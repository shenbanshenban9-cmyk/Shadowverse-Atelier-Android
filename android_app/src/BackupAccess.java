package com.atelier.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** The two directory pickers share one storage format and one migration algorithm. */
final class BackupAccess implements OriginalStore.Directory {
    private final Uri dir;
    private final ContentResolver resolver;
    private final File cache;
    private final IBinder service;
    private final boolean direct;
    BackupAccess(Context context,Uri folder,IBinder service){
        dir=folder;resolver=context.getContentResolver();cache=context.getCacheDir();
        this.service=service;direct="file".equals(folder.getScheme());
    }
    interface Request<T> {T run(Parcel req,Parcel response)throws Exception;}
    private <T>T rpc(Request<T> call)throws Exception{
        if(service==null||!service.isBinderAlive())throw new IOException("请先连接 Shizuku 或通过系统目录选择器选择备份目录");
        Parcel req=Parcel.obtain(),res=Parcel.obtain();
        try{
            req.writeInterfaceToken(GameReadService.TOKEN);req.writeString(dir.getPath());
            return call.run(req,res);
        }finally{req.recycle();res.recycle();}
    }
    private void send(int code,Parcel req,Parcel res)throws Exception{
        if(!service.transact(code,req,res,0))throw new IOException("请重新连接 Shizuku 服务");
        res.readException();
    }
    OriginalStore.Report migrate(String token)throws Exception{
        if(!direct)return new OriginalStore(this).migrate(token);
        return rpc((req,res)->{
            req.writeString(token);send(10,req,res);
            OriginalStore.Report r=new OriginalStore.Report();
            r.count=res.readInt();r.duplicates=res.readInt();r.bytes=res.readLong();r.skipped=res.readInt();r.token=res.readString();
            return r;
        });
    }
    boolean save(String name,File file)throws Exception{
        if(!direct)return new OriginalStore(this).save(OriginalStore.pending(name,file));
        try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)){
            return rpc((req,res)->{
                req.writeString(name);fd.writeToParcel(req,0);send(11,req,res);
                return res.readInt()==1;
            });
        }
    }
    String[] names()throws Exception{
        if(!direct)return new OriginalStore(this).names();
        ArrayList<String> names=new ArrayList<>();
        int total;
        do{
            total=rpc((req,res)->{
                req.writeInt(names.size());send(12,req,res);
                int n=res.readInt();Collections.addAll(names,res.createStringArray());return n;
            });
        }while(names.size()<total);
        return names.toArray(new String[0]);
    }
    void export(String name,File file)throws Exception{
        if(!direct){
            try(OutputStream out=new FileOutputStream(file)){new OriginalStore(this).export(name,out);}
        }else try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE)){
            rpc((req,res)->{req.writeString(name);fd.writeToParcel(req,0);send(13,req,res);return null;});
        }
    }
    public List<BackupArchives.Document> list()throws Exception{
        List<BackupArchives.Document> docs=new ArrayList<>();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(dir,DocumentsContract.getTreeDocumentId(dir));
        String[] cols={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try(Cursor cursor=resolver.query(children,cols,null,null,null)){
            if(cursor==null)throw new IOException("无法读取备份目录");
            while(cursor.moveToNext()){
                String name=cursor.getString(1);
                if(BackupArchives.recognized(name))
                    docs.add(document(name,DocumentsContract.buildDocumentUriUsingTree(dir,cursor.getString(0))));
            }
        }
        return docs;
    }
    private BackupArchives.Document document(String label,Uri uri){
        return new BackupArchives.Document(){
            public String identity(){return uri.toString();}
            public String name(){return label;}
            public File open()throws Exception{
                File f=File.createTempFile("inspect-original-",".zip",cache);
                try(InputStream in=Objects.requireNonNull(resolver.openInputStream(uri));OutputStream out=new FileOutputStream(f)){
                    long size=0;int n;byte[] buf=new byte[65536];
                    while((n=in.read(buf))!=-1){size+=n;if(size>BackupArchives.MAX)throw new IOException("备份过大");out.write(buf,0,n);}
                    return f;
                }catch(Exception e){f.delete();throw e;}
            }
            public void release(File copy){copy.delete();}
            public boolean remove()throws Exception{
                return BackupArchives.supported(label)&&DocumentsContract.deleteDocument(resolver,uri);
            }
        };
    }
    public BackupArchives.Document publish(String name,OriginalStore.Write write)throws Exception{
        if(!OriginalStore.volume(name))throw new IOException("原件库名称无效");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(dir,DocumentsContract.getTreeDocumentId(dir));
        Uri uri=DocumentsContract.createDocument(resolver,parent,"application/zip",name);
        if(uri==null)throw new IOException("无法建立原件库");
        try{
            try(OutputStream stream=Objects.requireNonNull(resolver.openOutputStream(uri,"w"))){write.run(stream);}
            try(Cursor c=resolver.query(uri,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(c==null||!c.moveToFirst()||!name.equals(c.getString(0)))throw new IOException("存储服务更改了分卷名称，请检查备份目录");
            }
            return document(name,uri);
        }catch(Exception e){
            try{DocumentsContract.deleteDocument(resolver,uri);}catch(Exception ignored){}
            throw e;
        }
    }
}
