package com.atelier.android;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.Arrays;

final class ApkUpdateDialog {
    static final int INSTALL_PERMISSION=2231;
    private final Activity activity;
    private final AppUpdates.Release release;
    private ApkDownload current;
    private AlertDialog dialog;
    private File ready;
    private boolean waiting;

    ApkUpdateDialog(Activity activity,AppUpdates.Release release){
        this.activity=activity;this.release=release;
    }
    boolean active(){return waiting||current!=null||(dialog!=null&&dialog.isShowing());}
    void close(){
        if(current!=null)current.cancel();
        current=null;waiting=false;
        if(dialog!=null)dialog.dismiss();
    }
    private boolean alive(){return !activity.isFinishing()&&!activity.isDestroyed();}
    void start(){
        if(!alive()||current!=null)return;
        ApkDownload work=new ApkDownload();
        current=work;
        ProgressBar bar=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        int inset=(int)(24*activity.getResources().getDisplayMetrics().density);
        bar.setPadding(inset,0,inset,0);
        dialog=new AlertDialog.Builder(activity).setTitle("下载影之工坊 v"+release.version)
                .setMessage("准备下载…").setView(bar)
                .setNegativeButton("取消下载",(d,w)->close()).setOnCancelListener(d->close()).show();
        new Thread(()->{
            File part=null;
            try{
                if(!ApkDownload.validDigest(release.digest))throw new IOException("发布信息缺少安装包校验值，请稍后重试");
                File dir=UpdateProvider.directory(activity);
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建下载目录");
                File target=new File(dir,release.digest.substring(7)+".apk");
                if(!cached(target,release)){
                    part=File.createTempFile("download-",".apk",dir);
                    work.download(release,part,(line,percent)->activity.runOnUiThread(()->{
                        if(current!=work||!alive())return;
                        String route=release.url.equals(release.routes[line])?"GitHub 官方源":"镜像 "+(line+1);
                        dialog.setMessage(percent==100?"正在校验安装包…":route+"  ·  "+percent+"%");
                        bar.setProgress(percent);
                    }));
                    verifyPackage(activity,part,release.version);
                    if(!part.renameTo(target))throw new IOException("无法保存安装包");
                }else verifyPackage(activity,target,release.version);
                File[] old=dir.listFiles();
                if(old!=null)for(File f:old)if(!target.equals(f)&&f.getName().matches("[a-f0-9]{64}\\.apk"))f.delete();
                activity.runOnUiThread(()->{
                    if(current!=work||!alive())return;
                    current=null;dialog.dismiss();ready=target;
                    install();
                });
            }catch(Exception e){
                activity.runOnUiThread(()->{
                    if(current!=work||!alive())return;
                    current=null;dialog.dismiss();
                    dialog=new AlertDialog.Builder(activity).setTitle("下载未完成")
                        .setMessage(e instanceof IOException?e.getMessage():"安装包验证失败")
                        .setPositiveButton("重试",(d,w)->start()).setNegativeButton("关闭",null).show();
                });
            }finally{if(part!=null)part.delete();}
        },"atelier-apk-download").start();
    }
    private static boolean cached(File f,AppUpdates.Release r)throws Exception{
        if(!f.isFile()||f.length()!=r.size)return false;
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
        }
        return ApkDownload.matches(digest.digest(),r.digest);
    }
    private static Signature[] signers(PackageInfo info){
        if(Build.VERSION.SDK_INT>=28)return info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
        return info.signatures;
    }
    static void verifyPackage(Context context,File file,String version)throws Exception{
        PackageManager pm=context.getPackageManager();
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo local=pm.getPackageInfo(context.getPackageName(),flags);
        PackageInfo next=pm.getPackageArchiveInfo(file.getAbsolutePath(),flags);
        if(next==null||!local.packageName.equals(next.packageName)||!version.equals(next.versionName)||
                AppUpdates.compareVersions(version,local.versionName)<=0||
                (Build.VERSION.SDK_INT>=28?next.getLongVersionCode()<=local.getLongVersionCode():next.versionCode<=local.versionCode))
            throw new IOException("安装包的应用或版本不匹配，已停止安装");
        Signature[] trusted=signers(local);
        if(trusted==null||trusted.length==0||!Arrays.equals(trusted,signers(next)))
            throw new IOException("安装包签名不匹配，已停止安装");
    }
    void permissionResult(){
        if(!waiting||!alive())return;
        waiting=false;
        if(activity.getPackageManager().canRequestPackageInstalls())install();
        else Toast.makeText(activity,"已取消安装，可在检查更新中重试",Toast.LENGTH_LONG).show();
    }
    private void install(){
        if(!ready.isFile()){
            Toast.makeText(activity,"安装包已被清理，请重新下载",Toast.LENGTH_LONG).show();return;
        }
        if(!activity.getPackageManager().canRequestPackageInstalls()){
            dialog=new AlertDialog.Builder(activity).setTitle("安装影之工坊 v"+release.version)
                .setMessage("安装包已校验。请允许影之工坊安装应用，返回后继续。")
                .setNegativeButton("稍后",null).setPositiveButton("去设置",(d,w)->{
                    try{
                        waiting=true;
                        activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:"+activity.getPackageName())),INSTALL_PERMISSION);
                    }catch(RuntimeException e){
                        waiting=false;
                        Toast.makeText(activity,"请在系统设置中允许影之工坊安装应用",Toast.LENGTH_LONG).show();
                    }
                }).show();
            return;
        }
        try{
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(UpdateProvider.BASE+ready.getName()),UpdateProvider.MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(RuntimeException e){
            Toast.makeText(activity,"无法打开系统安装界面，请检查安装权限",Toast.LENGTH_LONG).show();
        }
    }
}
