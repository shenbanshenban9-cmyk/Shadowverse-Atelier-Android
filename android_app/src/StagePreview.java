package com.atelier.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.json.JSONObject;

/** The stage picker uses its own texture. Only the inside of its frame is artwork. */
final class StagePreview {
    static final String PREFIX="UI/BattleStage/utx_pict_stage_";
    static final int WIDTH=528,HEIGHT=176,BORDER=8;
    static String name(int stage){return PREFIX+stage;}
    static String path(int stage){return "stages/"+stage+"-preview.png";}

    static final class Crop {
        final double x,y,zoom;
        final boolean fixed;
        Crop(double x,double y,double zoom,boolean fixed)throws IOException{
            if(!(x>=0&&x<=1&&y>=0&&y<=1&&zoom>=1&&zoom<=5))throw new IOException("场地预览取景参数无效");
            this.x=x;this.y=y;this.zoom=zoom;this.fixed=fixed;
        }
        static Crop read(JSONObject value)throws Exception{
            if(value==null||value.length()==0)return new Crop(.5,.5,1,false);
            return new Crop(value.getDouble("x"),value.getDouble("y"),value.getDouble("zoom"),value.optBoolean("fixed"));
        }
        JSONObject json()throws Exception{
            JSONObject value=new JSONObject().put("x",x).put("y",y).put("zoom",zoom);
            if(fixed)value.put("fixed",true);
            return value;
        }
        double[] placement(int width,int height)throws IOException{
            if(width<1||height<1)throw new IOException("场地预览来源尺寸无效");
            double scale=Math.max((double)WIDTH/width,(double)HEIGHT/height)*zoom;
            double w=width*scale,h=height*scale;
            double left=(WIDTH-w)*x,top=(HEIGHT-h)*y;
            return new double[]{left,top,left+w,top+h};
        }
    }
    static int[] render(Bitmap source,Crop crop,double white)throws Exception{
        if(crop.fixed)throw new IOException("缺少自定义场地预览图");
        double[] r=crop.placement(source.getWidth(),source.getHeight());
        Bitmap result=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(result);
            canvas.drawColor(0xff000000);
            canvas.drawBitmap(source,null,new RectF((float)r[0],(float)r[1],(float)r[2],(float)r[3]),
                new Paint(Paint.FILTER_BITMAP_FLAG));
            int[] pixels=new int[WIDTH*HEIGHT];
            result.getPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT);
            BackgroundImage.whiten(pixels,white);
            return pixels;
        }finally{result.recycle();}
    }
    static Bitmap decode(byte[] data,boolean fixed)throws IOException{
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,opts);
        if(opts.outWidth<=0||opts.outHeight<=0||(long)opts.outWidth*opts.outHeight>8*1024*1024
                ||(fixed&&(opts.outWidth!=WIDTH||opts.outHeight!=HEIGHT)))
            throw new IOException(fixed?"场地预览尺寸须为 528 × 176":"背景配方图像无效");
        Bitmap image=BitmapFactory.decodeByteArray(data,0,data.length);
        if(image==null)throw new IOException("场地图片读取失败");
        return image;
    }
    static int[] fromPng(byte[] png)throws IOException{
        Bitmap image=decode(png,true);
        try{
            int[] pixels=new int[WIDTH*HEIGHT];
            image.getPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT);
            return pixels;
        }finally{image.recycle();}
    }
    static byte[] png(int[] pixels)throws IOException{
        Bitmap image=Bitmap.createBitmap(pixels,WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if(!image.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("场地预览编码失败");
            return out.toByteArray();
        }finally{image.recycle();}
    }
    private static void check(int width,int height)throws IOException{
        if(width!=WIDTH+2*BORDER||height!=HEIGHT+2*BORDER)
            throw new IOException("当前场地预览尺寸不受支持，已取消写入");
    }
    static int[] extract(TextureBundle frame)throws IOException{
        check(frame.width,frame.height);
        int[] pixels=frame.argb(),inner=new int[WIDTH*HEIGHT];
        for(int y=0;y<HEIGHT;y++)System.arraycopy(pixels,(y+BORDER)*frame.width+BORDER,inner,y*WIDTH,WIDTH);
        return inner;
    }
    static byte[] compose(int[] original,int width,int height,int[] artwork)throws IOException{
        check(width,height);
        if(artwork.length!=WIDTH*HEIGHT||original.length!=width*height)throw new IOException("场地预览像素不完整");
        byte[] rgba=new byte[width*height*4];int p=0;
        for(int y=height-1;y>=0;y--){
            for(int x=0;x<width;x++){
                int color=(x>=BORDER&&x<width-BORDER&&y>=BORDER&&y<height-BORDER)
                    ?0xff000000|artwork[(y-BORDER)*WIDTH+x-BORDER]:original[y*width+x];
                rgba[p++]=(byte)(color>>>16);rgba[p++]=(byte)(color>>>8);
                rgba[p++]=(byte)color;rgba[p++]=(byte)(color>>>24);
            }
        }
        return rgba;
    }
    static byte[] replacement(HomeResources.Source source,int stage,int[] artwork)throws Exception{
        String name=name(stage);
        byte[] raw=source.original(name),key=source.key();
        long seed=source.seed(name);
        TextureBundle.crypt(raw,key,seed);
        TextureBundle frame=new TextureBundle(raw,name.substring(name.lastIndexOf('/')+1));
        check(frame.width,frame.height);
        byte[] result=frame.replace(compose(frame.argb(),frame.width,frame.height,artwork));
        TextureBundle.crypt(result,key,seed);
        return result;
    }
}
