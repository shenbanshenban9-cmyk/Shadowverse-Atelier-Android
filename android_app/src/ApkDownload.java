package com.atelier.android;

import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import javax.net.ssl.HttpsURLConnection;

final class ApkDownload {
    // A Release can replace (or clear) the built-in prefixes without a client update.
    static final Pattern CONFIG=Pattern.compile("(?m)^[ \\t]*<!--\\s*atelier-mirrors:[ \\t]*([^\\r\\n]*?)[ \\t]*-->[ \\t]*$");
    static String[] routes(String notes,String official){
        Matcher match=CONFIG.matcher(notes);
        boolean configured=match.find();
        String prefixes=configured?match.group(1):"https://gh-proxy.com/";
        Set<String> urls=new LinkedHashSet<>();
        for(String prefix:prefixes.trim().split("\\s+")){
            if(urls.size()>=3)break;
            if(prefix.length()<=255&&prefix.matches("https://(?:[a-z0-9][a-z0-9-]{0,62}\\.)+[a-z]{2,63}/"))
                urls.add(prefix+official);
        }
        urls.add(official);
        if(!configured)urls.add("https://ghproxy.net/"+official);
        return urls.toArray(new String[0]);
    }
    interface Progress {void show(int line,int percent);}
    interface Connection {HttpsURLConnection open(URL url)throws IOException;}
    private final Connection connector;
    private volatile boolean cancelled;
    ApkDownload(){this(url->(HttpsURLConnection)url.openConnection());}
    ApkDownload(Connection connector){this.connector=connector;}
    void cancel(){cancelled=true;}
    private void check()throws IOException{
        if(cancelled)throw new InterruptedIOException("已取消下载");
    }
    static boolean validDigest(String digest){
        return digest!=null&&digest.matches("sha256:[0-9a-f]{64}");
    }
    static boolean matches(byte[] hash,String digest){
        return ("sha256:"+BackupArchives.hex(hash)).equals(digest);
    }
    void download(AppUpdates.Release release,File dest,Progress progress)throws Exception{
        if(!validDigest(release.digest)||release.size<=0||release.size>512L*1024*1024)
            throw new IOException("发布信息缺少有效的安装包大小或校验值");
        if(dest.getParentFile().getUsableSpace()<release.size+4L*1024*1024)
            throw new IOException("存储空间不足，请清理空间后重试");
        IOException last=null;
        for(int line=0;line<release.routes.length;line++){
            check();
            progress.show(line,0);
            try{
                transfer(new URL(release.routes[line]),release,dest,progress,line);
                check();
                return;
            }catch(IOException ex){
                dest.delete();
                check();
                last=ex;
            }
        }
        throw new IOException("所有线路均未能取得完整且校验通过的安装包，请稍后重试",last);
    }
    private void transfer(URL url,AppUpdates.Release release,File dest,Progress progress,int line)throws Exception{
        long started=System.nanoTime();
        for(int redirects=0;redirects<=5;redirects++){
            check();
            if(!"https".equals(url.getProtocol())||url.getUserInfo()!=null||
                    (url.getPort()!=-1&&url.getPort()!=443))throw new IOException("下载地址无效");
            HttpsURLConnection c=connector.open(url);
            try{
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(7000);c.setReadTimeout(12000);c.setUseCaches(false);
                c.setRequestProperty("User-Agent","Shadowverse-Atelier-Android");
                c.setRequestProperty("Accept-Encoding","identity");
                int code=c.getResponseCode();
                if(code==301||code==302||code==303||code==307||code==308){
                    String next=c.getHeaderField("Location");
                    if(next==null)throw new IOException("缺少下载地址");
                    url=new URL(url,next);
                    continue;
                }
                long bytes=c.getContentLengthLong();
                if(code!=200||(bytes>=0&&bytes!=release.size))throw new IOException("线路响应异常");
                MessageDigest hash=MessageDigest.getInstance("SHA-256");
                try(InputStream in=c.getInputStream();OutputStream out=new BufferedOutputStream(new FileOutputStream(dest))){
                    byte[] buffer=new byte[65536];long count=0;int n,shown=0;
                    while((n=in.read(buffer))!=-1){
                        check();
                        if((count+=n)>release.size)throw new IOException("安装包过大");
                        if(line+1<release.routes.length&&count<128*1024&&System.nanoTime()-started>15_000_000_000L)
                            throw new IOException("线路过慢");
                        if(System.nanoTime()-started>300_000_000_000L)throw new IOException("下载超时");
                        hash.update(buffer,0,n);out.write(buffer,0,n);
                        int percent=(int)(count*100/release.size);
                        if(percent!=shown){shown=percent;progress.show(line,percent);}
                    }
                    if(count!=release.size||!matches(hash.digest(),release.digest))throw new IOException("安装包校验失败");
                }
                return;
            }finally{c.disconnect();}
        }
        throw new IOException("线路重定向次数过多");
    }
}
