package com.atelier.android;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.Files;
import java.util.zip.*;
import org.json.JSONObject;

/** app_process only. Use portable fixture ZIPs in an isolated empty scratch directory. */
public final class WorkshopUploadDeviceTest {
    private static void generatedPng()throws IOException{
        Bitmap bitmap=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        try{
            if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,buffer))throw new IOException();
        }finally{bitmap.recycle();}
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()));
        in.readLong();
        StringBuilder chunks=new StringBuilder();
        while(in.available()>0){
            int size=in.readInt();
            byte[] name=new byte[4];in.readFully(name);
            chunks.append(new String(name,"US-ASCII")).append(" ");
            in.skipBytes(size+4);
        }
        System.out.println("Android PNG encoder chunks "+chunks);
    }
    public static void main(String[] args)throws Exception{
        if(args.length<1)throw new IllegalArgumentException("Expected Android fixture ZIP(s)");
        generatedPng();
        for(String path:args){
            File original=new File(path);
            File target=new File(path+".wire.zip");
            if(!original.isFile()||target.exists())throw new IOException("Missing input or output already exists");
            long start=System.nanoTime();
            File wire=WorkshopUpload.prepare(original,WorkshopWebp.BITMAP);
            long ms=(System.nanoTime()-start)/1000000;
            int count=0;
            long bytes=original.length();
            if(wire!=null){
                try{
                    try(ZipFile zip=new ZipFile(wire)){
                        ZipEntry marker=zip.getEntry("atelier-webp.json");
                        byte[] data=new byte[(int)marker.getSize()];
                        try(DataInputStream in=new DataInputStream(zip.getInputStream(marker))){in.readFully(data);}
                        count=new JSONObject(new String(data,"UTF-8")).getJSONArray("images").length();
                    }
                    bytes=wire.length();
                    Files.move(wire.toPath(),target.toPath());
                }finally{wire.delete();}
            }
            System.out.println("Android "+original.getName()+" before="+original.length()+" after="+bytes
                +" images="+count+" ms="+ms+" codec="+(count==0?"zip":WorkshopUpload.CODEC));
        }
    }
}
