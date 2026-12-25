package com.atelier.android;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

// Only the package installer receives a temporary read grant for a verified APK.
public final class UpdateProvider extends ContentProvider {
    static final String MIME="application/vnd.android.package-archive";
    static final String BASE="content://com.atelier.android.update/";
    static File directory(Context context){return new File(context.getCacheDir(),"apk-update");}
    private File apk(Uri uri){
        String name=uri.getLastPathSegment();
        if(name==null||!name.matches("[a-f0-9]{64}\\.apk")||!uri.toString().equals(BASE+name))
            throw new IllegalArgumentException("无效的安装包地址");
        return new File(directory(getContext()),name);
    }
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){apk(uri);return MIME;}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("只允许读取");
        return ParcelFileDescriptor.open(apk(uri),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String order){
        File file=apk(uri);
        if(columns==null)columns=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor result=new MatrixCursor(columns);
        MatrixCursor.RowBuilder row=result.newRow();
        for(String c:columns){
            if(OpenableColumns.DISPLAY_NAME.equals(c))row.add("Shadowverse-Atelier.apk");
            else if(OpenableColumns.SIZE.equals(c))row.add(file.length());
            else row.add(null);
        }
        return result;
    }
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
