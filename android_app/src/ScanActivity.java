package com.atelier.android;
import android.app.*;
import android.os.Bundle;
import android.content.Intent;
import android.hardware.Camera;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.common.HybridBinarizer;

/** Local QR decoder. Camera frames never leave the preview. */
public class ScanActivity extends Activity implements SurfaceHolder.Callback {
    private Camera camera;
    private SurfaceView surface;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(checkSelfPermission("android.permission.CAMERA")!=0)requestPermissions(new String[]{"android.permission.CAMERA"},51);
        else preview();
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] grants){
        if(grants.length>0&&grants[0]==0)preview();else finish();
    }
    void preview(){
        FrameLayout panel=new FrameLayout(this);surface=new SurfaceView(this);panel.addView(surface);
        TextView tip=new TextView(this);tip.setText("将电脑上的工坊二维码放在画面中央");tip.setGravity(17);tip.setTextColor(-1);tip.setTextSize(18);tip.setPadding(20,40,20,40);tip.setBackgroundColor(0x99000000);
        panel.addView(tip,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));setContentView(panel);surface.getHolder().addCallback(this);
    }
    public void surfaceCreated(SurfaceHolder h){start(h);}
    @Override protected void onResume(){super.onResume();if(surface!=null&&surface.getHolder().getSurface().isValid())start(surface.getHolder());}
    void start(SurfaceHolder h){
        if(camera!=null)return;
        try{
            camera=Camera.open();Camera.Parameters p=camera.getParameters();
            if(p.getSupportedFocusModes().contains("continuous-picture"))p.setFocusMode("continuous-picture");
            Camera.Size best=p.getPreviewSize();
            for(Camera.Size s:p.getSupportedPreviewSizes())if(Math.abs(s.width-1280)<Math.abs(best.width-1280))best=s;
            p.setPreviewSize(best.width,best.height);camera.setParameters(p);
            Camera.CameraInfo info=new Camera.CameraInfo();Camera.getCameraInfo(0,info);
            int angle=(info.orientation-getWindowManager().getDefaultDisplay().getRotation()*90+360)%360;
            camera.setDisplayOrientation(angle);camera.setPreviewDisplay(h);
            int width=best.width,height=best.height;float aspect=angle%180==0?(float)width/height:(float)height/width;
            int w=Math.min(surface.getWidth(),(int)(surface.getHeight()*aspect));
            if(w>0)surface.setLayoutParams(new FrameLayout.LayoutParams(w,(int)(w/aspect),Gravity.CENTER));
            camera.setPreviewCallback(new Camera.PreviewCallback(){
                long last;
                public void onPreviewFrame(byte[] data,Camera c){
                    if(c!=camera||android.os.SystemClock.elapsedRealtime()-last<220)return;
                    last=android.os.SystemClock.elapsedRealtime();
                    try{
                        PlanarYUVLuminanceSource frame=new PlanarYUVLuminanceSource(data,width,height,0,0,width,height,false);
                        String code=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(frame)),java.util.Collections.singletonMap(DecodeHintType.TRY_HARDER,Boolean.TRUE)).getText();
                        if(code.startsWith("ATELIER1|")){c.setPreviewCallback(null);setResult(RESULT_OK,new Intent().putExtra("code",code));finish();}
                    }catch(Exception ignored){}
                }
            });camera.startPreview();
        }catch(Exception e){Toast.makeText(this,"相机不可用，请检查相机权限",1).show();finish();}
    }
    public void surfaceChanged(SurfaceHolder h,int f,int w,int height){}
    public void surfaceDestroyed(SurfaceHolder h){release();}
    void release(){if(camera!=null){camera.setPreviewCallback(null);camera.release();camera=null;}}
    @Override protected void onPause(){release();super.onPause();}
}
