package com.atelier.android;

import java.io.*;
import java.util.Base64;
import java.util.zip.*;
import org.json.*;

/** Optional device-side codec check. Run with the test APK and a separate scratch directory. */
public final class WorkshopWebpDeviceTest {
    // Synthetic RGBA at alpha 0, 1, 138, 255. Encoded by libwebp with lossless=true, exact=true.
    static final byte[] WEBP=Base64.getDecoder().decode(
        "UklGRkIAAABXRUJQVlA4TDYAAAAvAUAAEB8gECACpPA/ZUhB2gaM5vn8hoaQgPg/wCGLJFlAkuD8VhedQZzmgUzaNtR21yL6Hx8=");
    static final String RGBA="d2e18a0cf9fe62c7d2f4e2ee68e7e8410e58463f43aaab1df51cb7351bc63f00";
    static JSONObject marker(String path)throws Exception{
        return new JSONObject().put("v",1).put("images",new JSONArray().put(new JSONObject()
            .put("path",path).put("width",2).put("height",2).put("rgba",RGBA)));
    }
    static void put(ZipOutputStream out,String path,byte[] data)throws IOException{
        out.putNextEntry(new ZipEntry(path));out.write(data);out.closeEntry();
    }
    public static void main(String[] args)throws Exception{
        File zip=File.createTempFile("webp-device-",".zip",new File(args[0]));
        try{
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(zip))){
                put(out,"manifest","[{\"image\":\"images/0.png\"}]".getBytes("UTF-8"));
                put(out,"atelier-webp.json",marker("images/0.png").toString().getBytes("UTF-8"));
                put(out,"images/0.png.webp",WEBP);
            }
            WorkshopWebp.restore(zip,"pc",new WorkshopHttp.Download("codec-test"),WorkshopWebp.BITMAP);
            try(ZipFile result=new ZipFile(zip)){
                if(result.size()!=2||result.getEntry("images/0.png")==null)throw new AssertionError();
            }
            System.out.println("PASS Android VP8L and reconstructed PNG preserve RGBA, including transparent RGB");
        }finally{zip.delete();}
    }
}
