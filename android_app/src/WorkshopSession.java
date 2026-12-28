package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** The installation credential is independent of this replaceable account session. */
final class WorkshopSession {
    interface Keys { SecretKey key(String name)throws GeneralSecurityException,IOException; }
    private static final int IV_BYTES=12, TAG_BITS=128, SESSION_BYTES=68;
    private final File file;
    private final Keys keys;
    private volatile String current;

    // Standalone protocol tests use an ephemeral identity.
    WorkshopSession(){file=null;keys=null;}

    WorkshopSession(File noBackup,String url,Keys keys)throws IOException{
        this.keys=keys;
        if(noBackup==null)throw new IOException("无法访问工坊登录目录");
        String digest;
        try{digest=WorkshopHttp.hex(MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IOException("无法确定工坊登录目录");}
        file=new File(noBackup,"workshop-session-"+digest);
        if(!file.exists())return;
        try{
            if(file.length()==IV_BYTES+SESSION_BYTES+TAG_BITS/8){
                byte[] data=Files.readAllBytes(file.toPath());
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE,keys.key(file.getName()),new GCMParameterSpec(TAG_BITS,data,0,IV_BYTES));
                cipher.updateAAD(file.getName().getBytes(StandardCharsets.UTF_8));
                String session=new String(cipher.doFinal(data,IV_BYTES,data.length-IV_BYTES),StandardCharsets.US_ASCII);
                if(valid(session)){current=session;return;}
            }
        }catch(BadPaddingException|InvalidKeyException lostKey){
            // A changed keystore must not turn a corrupt session into a bearer.
        }catch(GeneralSecurityException e){throw new IOException("无法读取工坊登录状态");}
        Files.deleteIfExists(file.toPath());
    }

    private static boolean valid(String value){return value!=null&&value.matches("ws1_[a-f0-9]{64}");}
    String current(){return current;}

    synchronized void save(String session)throws IOException{
        if(!valid(session))throw new IOException("服务器返回的登录状态无效");
        if(file!=null){
            File tmp=File.createTempFile("session-",".tmp",file.getParentFile());
            try{
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE,keys.key(file.getName()));
                if(cipher.getIV().length!=IV_BYTES)throw new IOException("无法安全保存工坊登录状态");
                cipher.updateAAD(file.getName().getBytes(StandardCharsets.UTF_8));
                try(FileOutputStream out=new FileOutputStream(tmp)){
                    out.write(cipher.getIV());
                    out.write(cipher.doFinal(session.getBytes(StandardCharsets.US_ASCII)));
                    out.getFD().sync();
                }
                Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }catch(GeneralSecurityException e){throw new IOException("无法安全保存工坊登录状态");}
            finally{tmp.delete();}
        }
        current=session;
    }

    synchronized void clear(String expected)throws IOException{
        if(expected==null||!expected.equals(current))return;
        if(file!=null)Files.deleteIfExists(file.toPath());
        current=null;
    }
}
