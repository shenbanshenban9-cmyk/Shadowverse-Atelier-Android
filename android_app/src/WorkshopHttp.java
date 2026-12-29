package com.atelier.android;

import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native transport. The page cannot supply an endpoint, credentials or a filesystem path. */
final class WorkshopHttp {
    static final int ZIP_LIMIT=100*1024*1024, META_LIMIT=1024*1024;
    static final int MAX_CARD_IDS=10000;
    static final int VOICE_LIMIT=8*1024*1024;
    static final int FOIL_LIMIT=4*1024*1024;
    private static final java.util.regex.Pattern CARD_ID=java.util.regex.Pattern.compile("[1-9][0-9]{7}");
    private static final int JSON_LIMIT=2*1024*1024, PREVIEW_LIMIT=6*1024*1024;
    private final String base,token,testCode;
    private final WorkshopSession sessions;
    private final URL origin;
    private final SSLSocketFactory workshopTls;
    static final class Rejected extends IOException {
        final int status;
        final String response;
        Rejected(int status,String response){
            super("卡牌创意工坊请求失败（"+status+"）");
            this.status=status;
            this.response=response;
        }
    }
    WorkshopHttp(String base,String token)throws IOException{
        this(base,token,"");
    }
    WorkshopHttp(String base,String token,String testCode)throws IOException{
        this(base,token,testCode,"");
    }
    WorkshopHttp(String base,String token,String testCode,String rootCa)throws IOException{
        this(base,token,testCode,rootCa,new WorkshopSession());
    }
    WorkshopHttp(String base,String token,String testCode,String rootCa,WorkshopSession sessions)throws IOException{
        URL host=new URL(base);
        if(!(base.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}")&&host.getPort()>0&&host.getPort()<=65535||"https".equals(host.getProtocol()))
            ||host.getHost().isEmpty()||host.getUserInfo()!=null||host.getRef()!=null||host.getQuery()!=null
            ||host.getPort()==0||host.getPort()>65535||!token.matches("[a-f0-9]{64}")||(!rootCa.isEmpty()&&testCode.isEmpty())
            ||(!testCode.isEmpty()&&(!"https".equals(host.getProtocol())||!testCode.matches("[a-f0-9]{64}"))))
            throw new IOException("卡牌创意工坊连接配置无效");
        this.origin=host;
        this.workshopTls=rootCa.isEmpty()?null:dedicatedTls(rootCa);
        this.base=base+"/v1/mods";
        this.token=token;
        this.testCode=testCode;
        this.sessions=sessions;
    }
    private static SSLSocketFactory dedicatedTls(String encoded)throws IOException{
        try{
            byte[] der=Base64.getDecoder().decode(encoded);
            X509Certificate root=(X509Certificate)CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
            root.checkValidity();
            if(!Arrays.equals(root.getEncoded(),der)||root.getBasicConstraints()<0
                    ||!root.getSubjectX500Principal().equals(root.getIssuerX500Principal()))
                throw new IOException("卡牌创意工坊根证书无效");
            root.verify(root.getPublicKey());
            KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null,null);
            store.setCertificateEntry("workshop-private-root",root);
            TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext context=SSLContext.getInstance("TLS");
            context.init(null,trust.getTrustManagers(),null);
            return context.getSocketFactory();
        }catch(GeneralSecurityException|IllegalArgumentException e){
            throw new IOException("卡牌创意工坊根证书校验失败",e);
        }
    }
    static String hex(byte[] bytes){
        StringBuilder value=new StringBuilder();
        for(byte b:bytes)value.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        return value.toString();
    }
    static String createToken(){
        byte[] id=new byte[32];new SecureRandom().nextBytes(id);return hex(id);
    }
    private static String item(String id)throws IOException{
        if(!id.matches("[a-f0-9]{32}"))throw new IOException("模组编号无效");
        return "/"+id;
    }
    private String credential()throws IOException{
        String session=sessions.current();
        if(session==null)throw new Expired();
        return session;
    }
    private HttpURLConnection connection(String method,String path,String bearer)throws Exception{
        URL url=new URL(base+path);
        if(!url.getProtocol().equals(origin.getProtocol())||!url.getHost().equalsIgnoreCase(origin.getHost())
                ||url.getPort()!=origin.getPort()||url.getUserInfo()!=null||url.getRef()!=null
                ||!(path.isEmpty()||path.startsWith("/")||path.startsWith("?"))||!url.toURI().normalize().equals(url.toURI()))
            throw new IOException("卡牌创意工坊请求地址无效");
        boolean direct=workshopTls!=null||base.startsWith("http://");
        HttpURLConnection c=(HttpURLConnection)(direct?url.openConnection(Proxy.NO_PROXY):url.openConnection());
        c.setInstanceFollowRedirects(false);
        // This connection alone trusts the dedicated workshop root. Keep the platform hostname/IP verifier.
        if(workshopTls!=null)((HttpsURLConnection)c).setSSLSocketFactory(workshopTls);
        c.setUseCaches(false);
        c.setConnectTimeout(12000);
        c.setReadTimeout(45000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization","Bearer "+bearer);
        if(!testCode.isEmpty())c.setRequestProperty("X-Atelier-Test",testCode);
        c.setRequestProperty("Accept-Encoding","identity");
        return c;
    }
    private static long copy(InputStream in,OutputStream out,long limit)throws IOException{
        return copy(in,out,limit,null);
    }
    interface DownloadProgress {void update(long received,long total,String stage);}
    private static long copy(InputStream in,OutputStream out,long limit,DownloadProgress progress)throws IOException{
        return copy(in,out,limit,progress,null);
    }
    private static long copy(InputStream in,OutputStream out,long limit,DownloadProgress progress,Download job)throws IOException{
        long size=0;
        long last=progress==null?0:System.nanoTime();
        byte[] block=new byte[65536];
        for(int n;(n=in.read(block))!=-1;){
            if(job!=null)job.check();
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("操作已取消");
            if((size+=n)>limit)throw new IOException("文件超出大小限制");
            out.write(block,0,n);
            if(progress!=null&&n>0){
                long now=System.nanoTime();
                if(size==limit||now-last>=100_000_000L){
                    progress.update(size,limit,"download");
                    last=now;
                }
            }
        }
        return size;
    }
    private static byte[] bytes(InputStream input,int limit)throws IOException{
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(in!=null)copy(in,out,limit);
            return out.toByteArray();
        }
    }
    private static final class Expired extends IOException {
        Expired(){super("登录已过期，请重新登录");}
    }
    private InputStream response(HttpURLConnection c,long limit,String bearer)throws IOException{
        int status=c.getResponseCode();
        if(status<200||status>=300){
            String error=new String(bytes(c.getErrorStream(),65536),"UTF-8");
            if(status==401&&bearer.startsWith("ws1_")){
                // Streaming HttpURLConnection can discard a 401 response body.
                boolean expired="session_expired".equals(c.getHeaderField("X-Atelier-Error"));
                if(!expired)try{expired="session_expired".equals(new JSONObject(error).optString("code"));}
                    catch(org.json.JSONException ignored){}
                if(expired){
                    sessions.clear(bearer);
                    throw new Expired();
                }
            }
            throw new Rejected(status,error);
        }
        if(c.getContentLengthLong()>limit)throw new IOException("服务器返回内容过大");
        return c.getInputStream();
    }
    private String json(HttpURLConnection c,String bearer)throws IOException{
        return new String(bytes(response(c,JSON_LIMIT,bearer),JSON_LIMIT),"UTF-8");
    }
    String list(String platform,String region,String term,int page,boolean mine)throws Exception{
        return list(platform,region,term,page,mine,null);
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds)throws Exception{
        return list(platform,region,term,page,mine,cardIds,"");
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope)throws Exception{
        return list(platform,region,term,page,mine,cardIds,scope,"","");
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order)throws Exception{
        return list(platform,region,term,page,mine,cardIds,scope,sort,order,"");
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind)throws Exception{
        return list(platform,region,term,page,mine,cardIds,scope,sort,order,kind,false,null);
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind,boolean favorites,JSONArray workIds)throws Exception{
        return list(platform,region,term,page,mine,cardIds,scope,sort,order,kind,favorites,workIds,"");
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind,boolean favorites,JSONArray workIds,String authorId)throws Exception{
        return list(platform,region,term,page,mine,cardIds,scope,sort,order,kind,favorites,workIds,authorId,"");
    }
    String list(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind,boolean favorites,JSONArray workIds,String authorId,String tiles)throws Exception{
        return listRaw(platform,region,term,page,mine,cardIds,scope,sort,order,kind,favorites,workIds,authorId,tiles,false);
    }
    JSONObject listPage(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind,boolean favorites,JSONArray workIds,String authorId,String tiles,boolean following)throws Exception{
        JSONObject result=new JSONObject(listRaw(platform,region,term,page,mine,cardIds,scope,sort,order,kind,favorites,workIds,authorId,tiles,following));
        // Older servers can ignore the filter and return the whole workshop.
        if(following&&!Boolean.TRUE.equals(result.opt("following")))
            throw new IOException("当前服务暂不支持查看已关注作者的作品，请等待服务端升级");
        return result;
    }
    private String listRaw(String platform,String region,String term,int page,boolean mine,String[] cardIds,String scope,
                String sort,String order,String kind,boolean favorites,JSONArray workIds,String authorId,String tiles,boolean following)throws Exception{
        if(!platform.matches("pc|android|")||!region.matches("cn|global|")||!kind.matches("mod|bundle|")
            ||page<1||term.length()>256||mine&&favorites
            ||following&&(mine||favorites||!authorId.isEmpty())
            ||!authorId.isEmpty()&&(mine||!authorId.matches("[0-9a-f]{32}"))
            ||!scope.isEmpty()&&(!mine||!("queue".equals(scope)||"published".equals(scope))))
            throw new IOException("筛选条件无效");
        String query="?page="+page+(mine?"&mine=1":"")+(scope.isEmpty()?"":"&scope="+scope)
            +(platform.isEmpty()?"":"&platform="+platform)
            +(region.isEmpty()?"":"&server="+region)+(term.isEmpty()?"":"&q="+URLEncoder.encode(term,"UTF-8"));
        if(!sort.isEmpty()||!order.isEmpty()){
            if(!sort.matches("downloads|hearts|comments|name|published")||!order.matches("asc|desc"))
                throw new IOException("排序条件无效");
            query+="&sort="+sort+"&order="+order;
        }
        if(!kind.isEmpty())query+="&kind="+kind;
        if(favorites)query+="&favorites=1";
        if(following)query+="&following=1";
        if(!authorId.isEmpty())query+="&authorId="+authorId;
        if(!tiles.isEmpty()){
            if(!tiles.matches("1(?:[.][a-f0-9]{64}){0,24}"))throw new IOException("缩略图缓存标识无效");
            query+="&tiles="+tiles;
        }
        if(cardIds!=null||workIds!=null){
            JSONObject out=new JSONObject();
            if(cardIds!=null){
                if(cardIds.length>MAX_CARD_IDS)throw new IOException("筛选的卡牌过多");
                for(String id:cardIds)
                    if(id==null||!CARD_ID.matcher(id).matches())throw new IOException("筛选卡牌编号无效");
                out.put("cardIds",new JSONArray(Arrays.asList(cardIds)));
            }
            if(workIds!=null){
                validateIds(workIds,500);
                out.put("workIds",workIds);
            }
            byte[] body=out.toString().getBytes("UTF-8");
            if(body.length>256*1024)throw new IOException("筛选条件过长");
            return postJson("/query"+query,body);
        }
        String bearer=credential();
        HttpURLConnection c=connection("GET",query,bearer);
        try{return json(c,bearer);}finally{c.disconnect();}
    }
    private String postJson(String path,byte[] body)throws Exception{
        return postJson(path,body,credential());
    }
    private String postJson(String path,byte[] body,String bearer)throws Exception{
        HttpURLConnection c=connection("POST",path,bearer);
        try{
            if(path.endsWith("/download")){c.setConnectTimeout(4000);c.setReadTimeout(4000);}
            if(path.equals("/account/logout")){c.setConnectTimeout(3000);c.setReadTimeout(3000);}
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/json");
            // Buffer small JSON so response details survive authentication failures.
            if(body.length>4096)c.setFixedLengthStreamingMode(body.length);
            try(OutputStream stream=c.getOutputStream()){stream.write(body);}
            if(path.startsWith("/account/")){
                int limit=path.equals("/account/relations")?1024*1024:64*1024;
                return new String(bytes(response(c,limit,bearer),limit),"UTF-8");
            }
            return json(c,bearer);
        }finally{c.disconnect();}
    }
    private static String accountField(JSONObject source,String key)throws IOException{
        Object value=source.opt(key);
        if(!(value instanceof String))throw new IOException("账号信息格式无效");
        return (String)value;
    }
    private static JSONObject captchaReply(JSONObject reply)throws Exception{
        String id=accountField(reply,"captchaId"),image=accountField(reply,"captchaImage");
        String prefix="data:image/png;base64,";
        if(!id.matches("[0-9a-f]{32}")||image.length()>60*1024||!image.startsWith(prefix))
            throw new IOException("图形验证码响应无效");
        byte[] png;
        try{png=Base64.getDecoder().decode(image.substring(prefix.length()));}
        catch(IllegalArgumentException e){throw new IOException("图形验证码格式无效");}
        if(!Arrays.equals(Arrays.copyOf(png,8),new byte[]{(byte)0x89,'P','N','G',13,10,26,10}))
            throw new IOException("图形验证码格式无效");
        return new JSONObject().put("captchaId",id).put("captchaImage",image);
    }
    private static void validateProfile(JSONObject profile,int nicknameLimit)throws IOException{
        String nickname=accountField(profile,"nickname"),signature=accountField(profile,"signature");
        String avatar=accountField(profile,"avatar");
        if(nickname.trim().isEmpty()||nickname.codePointCount(0,nickname.length())>nicknameLimit)
            throw new IOException("昵称长度无效");
        if(signature.codePointCount(0,signature.length())>80)throw new IOException("个性签名最多 80 个字符");
        if(avatar.isEmpty())return;
        String prefix="data:image/jpeg;base64,";
        if(avatar.length()>49152||!avatar.startsWith(prefix))throw new IOException("头像格式或大小无效");
        byte[] jpeg;
        try{jpeg=Base64.getDecoder().decode(avatar.substring(prefix.length()));}
        catch(IllegalArgumentException e){throw new IOException("头像格式无效");}
        if(jpeg.length<3||jpeg[0]!=(byte)0xff||jpeg[1]!=(byte)0xd8||jpeg[2]!=(byte)0xff)
            throw new IOException("头像格式无效");
    }
    private static long countField(JSONObject object,String key)throws IOException{
        Object value=object.opt(key);
        if(!(value instanceof Integer||value instanceof Long)||((Number)value).longValue()<0)
            throw new IOException("作者统计数据无效");
        return ((Number)value).longValue();
    }
    private static boolean flagField(JSONObject object,String key)throws IOException{
        Object value=object.opt(key);
        if(!(value instanceof Boolean))throw new IOException("关注状态无效");
        return (Boolean)value;
    }
    private static JSONObject publicAuthor(JSONObject profile)throws Exception{
        String id=accountField(profile,"authorId");
        if(!id.matches("[0-9a-f]{32}"))throw new IOException("作者编号无效");
        validateProfile(profile,64);
        JSONObject result=new JSONObject().put("authorId",id);
        for(String key:new String[]{"nickname","signature","avatar"})result.put(key,profile.getString(key));
        return result;
    }
    private static JSONObject relationsReply(JSONObject reply,int requested)throws Exception{
        JSONArray rows=reply.optJSONArray("items"),items=new JSONArray();
        long total=countField(reply,"total");
        if(countField(reply,"page")!=requested||countField(reply,"pageSize")!=12||rows==null
                ||rows.length()>12||rows.length()>Math.max(0,total-(requested-1)*12L))
            throw new IOException("关注或粉丝列表分页无效");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)throw new IOException("关注或粉丝列表无效");
            items.put(publicAuthor(row).put("isFollowing",flagField(row,"isFollowing")));
        }
        return new JSONObject().put("items",items).put("total",total).put("page",requested).put("pageSize",12);
    }
    private static JSONObject profileReply(JSONObject reply,String requested,String followState)throws Exception{
        JSONObject profile=reply.optJSONObject("profile");
        if(profile==null)throw new IOException("作者资料无效");
        String id=accountField(profile,"authorId");
        Object own=profile.opt("own");
        boolean matches=requested.isEmpty()?Boolean.TRUE.equals(own):requested.equals(id);
        if(!(own instanceof Boolean)||!matches)
            throw new IOException("作者资料与请求不匹配");
        JSONObject result=publicAuthor(profile).put("own",own);
        for(String key:new String[]{"works","hearts","downloads"})result.put(key,countField(profile,key));
        if(followState!=null||profile.has("following")||profile.has("followers")||profile.has("isFollowing")||profile.has("canFollow")){
            boolean isFollowing=flagField(profile,"isFollowing"),canFollow=flagField(profile,"canFollow");
            if(followState!=null&&(Boolean.TRUE.equals(own)||isFollowing!="1".equals(followState)))
                throw new IOException("关注结果与请求不匹配");
            result.put("following",countField(profile,"following")).put("followers",countField(profile,"followers"))
                .put("isFollowing",isFollowing).put("canFollow",canFollow);
        }
        return new JSONObject().put("profile",result);
    }
    // Serialize identity changes. Background downloads can still finish with their original credentials.
    synchronized JSONObject account(JSONObject request)throws Exception{
        String op=accountField(request,"op");
        String[] fields;
        switch(op){
            case "captcha":fields=new String[0];break;
            case "sendCode":case "sendResetCode":fields=new String[]{"email","captchaId","captchaCode"};break;
            case "checkResetCode":fields=new String[]{"email","emailCode"};break;
            case "register":fields=new String[]{"username","password","nickname","email","emailCode"};break;
            case "login":fields=new String[]{"username","password"};break;

            case "resetPassword":fields=new String[]{"email","emailCode","newPassword"};break;
            case "password":fields=new String[]{"password","newPassword"};break;
            case "deleteAccount":fields=new String[]{"password"};break;
            case "nickname":fields=new String[]{"nickname"};break;
            case "profile":fields=new String[]{"authorId"};break;
            case "follow":fields=new String[]{"authorId","state"};break;
            case "presence":fields=new String[]{"state"};break;
            case "relations":fields=new String[]{"kind","page"};break;
            case "saveProfile":fields=new String[]{"nickname","signature","avatar"};break;
            case "status":case "claim":case "logout":fields=new String[0];break;
            default:throw new IOException("无效的账号操作");
        }
        boolean deleting=op.equals("deleteAccount");
        boolean consent=op.equals("register")&&(request.has("privacyVersion")||request.has("overseasConsent"));
        if(request.length()!=fields.length+1+(deleting?1:consent?2:0))throw new IOException("账号请求参数无效");
        JSONObject body=new JSONObject();
        for(String field:fields)body.put(field,accountField(request,field));
        if(deleting){
            if(!Boolean.TRUE.equals(request.opt("confirm"))||body.getString("password").isEmpty())
                throw new IOException("请填写密码并明确确认注销");
            body.put("confirm",true);
        }
        if(consent){
            if(!"1.3.1".equals(request.opt("privacyVersion"))||!Boolean.TRUE.equals(request.opt("overseasConsent")))
                throw new IOException("请确认当前隐私政策与境外处理授权");
            body.put("privacyVersion","1.3.1").put("overseasConsent",true);
        }
        boolean deviceFlow=op.equals("register")||op.equals("login")||op.equals("resetPassword");
        boolean counts=op.equals("status")||op.equals("claim");
        boolean mail=op.equals("sendCode")||op.equals("sendResetCode");
        boolean verifying=op.equals("captcha")||mail||op.equals("checkResetCode");
        boolean saving=op.equals("saveProfile"),reading=op.equals("profile");
        boolean follow=op.equals("follow"),relations=op.equals("relations");
        String path="/account/"+op,bearer=deviceFlow||verifying?token:sessions.current();
        JSONObject guest=new JSONObject().put("account",JSONObject.NULL);
        if(bearer==null){
            if(op.equals("status")||op.equals("logout"))return guest;
            if(reading||saving||follow||relations)throw new Expired();
            throw new IOException("请先登录创意工坊账号");
        }
        if(op.equals("logout")){
            sessions.clear(bearer);
            try{postJson(path,"{}".getBytes("UTF-8"),bearer);}
            catch(IOException ignored){/* Offline sign-out still clears the private local session. */}
            return guest;
        }
        if(counts)body.put("device",token);
        if(saving)validateProfile(body,20);
        String authorId=reading||follow?body.getString("authorId"):"";
        if((follow||!authorId.isEmpty())&&!authorId.matches("[0-9a-f]{32}"))
            throw new IOException("作者编号无效");
        if((follow||op.equals("presence"))&&!body.getString("state").matches("[01]"))throw new IOException("关注状态无效");
        if(relations&&(!body.getString("kind").matches("following|followers")||!body.getString("page").matches("[1-9][0-9]{0,6}")))
            throw new IOException("关注或粉丝列表参数无效");
        byte[] data=body.toString().getBytes("UTF-8");
        if(data.length>(saving?65536:4096))throw new IOException("账号信息过长");
        JSONObject reply=new JSONObject(postJson(path,data,bearer));
        if(deleting){
            if(!Boolean.TRUE.equals(reply.opt("deleted")))throw new IOException("账号注销响应无效");
            sessions.clear(bearer);
            return guest.put("deleted",true);
        }
        if(saving||reading||follow)return profileReply(reply,authorId,follow?body.getString("state"):null);
        if(op.equals("presence")){
            if(!Boolean.TRUE.equals(reply.opt("ok")))throw new IOException("在线状态响应无效");
            return new JSONObject().put("ok",true);
        }
        if(relations)return relationsReply(reply,Integer.parseInt(body.getString("page")));
        if(op.equals("captcha"))return captchaReply(reply);
        if(op.equals("checkResetCode")){
            if(!Boolean.TRUE.equals(reply.opt("verified")))throw new IOException("邮箱验证码未通过验证");
            return new JSONObject().put("verified",true);
        }
        if(mail){
            Object retry=reply.opt("retryAfter");
            if(!(retry instanceof Integer||retry instanceof Long)||((Number)retry).longValue()<1||((Number)retry).longValue()>3600)
                throw new IOException("邮箱验证码响应无效");
            if(!Boolean.TRUE.equals(reply.opt("sent")))throw new IOException("验证码未发送，请稍后重试");
            return new JSONObject().put("sent",true).put("retryAfter",retry);
        }
        if(op.equals("status")&&reply.has("account")&&reply.isNull("account")){
            sessions.clear(bearer);
            return guest;
        }
        JSONObject account=reply.getJSONObject("account");
        JSONObject result=new JSONObject().put("account",new JSONObject()
            .put("username",accountField(account,"username")).put("nickname",accountField(account,"nickname")));
        if(counts)for(String field:new String[]{"deviceWorks","deviceHearts"}){
            Object value=reply.opt(field);
            if(!(value instanceof Integer||value instanceof Long)||((Number)value).longValue()<0)
                throw new IOException("服务器返回的设备统计无效");
            result.put(field,value);
        }
        if(deviceFlow||op.equals("password"))sessions.save(accountField(reply,"session"));
        return result;
    }
    JSONObject comments(JSONObject request)throws Exception{
        String path=item(request.getString("id"))+"/comments";
        byte[] data=request.getJSONObject("body").toString().getBytes("UTF-8");
        if(data.length>8192)throw new IOException("评论请求过长");
        return new JSONObject(postJson(path,data));
    }
    JSONObject heart(JSONObject request)throws Exception{
        if(!(request.opt("id") instanceof String)||!(request.opt("hearted") instanceof Boolean))
            throw new IOException("红心操作参数无效");
        String path=item(request.getString("id"))+"/heart";
        byte[] body=new JSONObject().put("hearted",request.getBoolean("hearted")).toString().getBytes("UTF-8");
        JSONObject reply=new JSONObject(postJson(path,body));
        Object count=reply.opt("hearts");
        if(!(reply.opt("hearted") instanceof Boolean)||!(count instanceof Integer||count instanceof Long)
                ||((Number)count).longValue()<0)
            throw new IOException("服务器未返回有效的红心数据，请刷新后重试");
        return reply;
    }
    private static Set<String> validateIds(JSONArray ids,int max)throws Exception{
        if(ids==null||ids.length()<1||ids.length()>max)throw new IOException("一次可查询 1 至 "+max+" 个作品");
        Set<String> requested=new HashSet<>();
        for(int i=0;i<ids.length();i++){
            if(!(ids.opt(i) instanceof String)||!requested.add(ids.getString(i)))throw new IOException("作品编号无效或重复");
            item(ids.getString(i));
        }
        return requested;
    }
    JSONObject updates(JSONObject request)throws Exception{
        JSONArray ids=request.optJSONArray("ids");
        Set<String> requested=validateIds(ids,50);
        JSONObject reply=new JSONObject(postJson("/updates",new JSONObject().put("ids",ids).toString().getBytes("UTF-8")));
        JSONArray items=reply.getJSONArray("items");
        for(int i=0;i<items.length();i++){
            JSONObject row=items.getJSONObject(i);
            if(!requested.remove(row.getString("id"))||row.optInt("modVersion")<1)
                throw new IOException("作品版本数据无效，请刷新后重试");
        }
        return reply;
    }
    JSONObject report(JSONObject request)throws Exception{
        String path=item(request.optString("id"))+"/report";
        String category=request.optString("category"),detail=request.optString("detail","").trim();
        if(!category.matches("色情低俗|暴力血腥|政治敏感|广告引流|侵权搬运|恶意或损坏文件|其他")
                ||"其他".equals(category)&&detail.isEmpty()||detail.codePointCount(0,detail.length())>500
                ||request.has("detail")&&!(request.opt("detail") instanceof String))
            throw new IOException("请检查举报类型和说明");
        JSONObject body=new JSONObject().put("revision",revision(request)).put("category",category).put("detail",detail);
        JSONObject reply=new JSONObject(postJson(path,body.toString().getBytes("UTF-8")));
        if(!Boolean.TRUE.equals(reply.opt("ok")))throw new IOException("举报未确认，请稍后重试");
        return reply;
    }
    String remove(String id)throws Exception{
        String bearer=credential();
        HttpURLConnection c=connection("DELETE",item(id),bearer);
        try{return json(c,bearer);}finally{c.disconnect();}
    }
    byte[] voice(String id,int index)throws Exception{
        return voice(id,index,null);
    }
    static Integer member(JSONObject request)throws IOException{
        if(!request.has("member"))return null;
        Object value=request.opt("member");
        if(!(value instanceof Integer)||(int)value<0||(int)value>=WorkshopPackage.MAX_CARDS)
            throw new IOException("无效的整合包卡牌序号");
        return (Integer)value;
    }
    private static String memberQuery(Integer member,boolean first)throws IOException{
        if(member==null)return "";
        if(member<0||member>=WorkshopPackage.MAX_CARDS)throw new IOException("无效的整合包卡牌序号");
        return (first?"?":"&")+"member="+member;
    }
    JSONObject foil(String id,Integer member)throws Exception{
        String bearer=credential();
        HttpURLConnection c=connection("GET",item(id)+"/foil"+memberQuery(member,true),bearer);
        try{
            byte[] raw=bytes(response(c,FOIL_LIMIT,bearer),FOIL_LIMIT);
            JSONObject body=new JSONObject(new String(raw,"UTF-8"));
            String card=body.getString("cardId");
            org.json.JSONArray effects=body.getJSONArray("effects"),clean=new org.json.JSONArray();
            if(!CARD_ID.matcher(card).matches()||effects.length()>500)throw new IOException("闪卡预览数据不完整");
            for(int i=0;i<effects.length();i++){
                JSONObject row=effects.getJSONObject(i);
                String art=row.getString("art"),mode=row.getString("mode");
                if(!art.matches("[0-9]{7,12}"))throw new IOException("闪卡预览卡图编号无效");
                mode=mode.startsWith(FoilRecipe.PREFIX)?new FoilRecipe(mode).mode():FoilRecipe.transportMode(mode);
                clean.put(new JSONObject().put("art",art).put("mode",mode));
            }
            return new JSONObject().put("cardId",card).put("effects",clean);
        }finally{c.disconnect();}
    }
    byte[] voice(String id,int index,Integer member)throws Exception{
        if(index<0||index>=500)throw new IOException("无效的音轨序号");
        String bearer=credential();
        HttpURLConnection c=connection("GET",item(id)+"/voice?index="+index+memberQuery(member,false),bearer);
        try{
            byte[] data=bytes(response(c,VOICE_LIMIT,bearer),VOICE_LIMIT);
            if(data.length<12||!new String(data,0,4,"US-ASCII").equals("RIFF")||!new String(data,8,4,"US-ASCII").equals("WAVE"))
                throw new IOException("语音片段格式不受支持");
            return data;
        }finally{c.disconnect();}
    }
    String preview(String id,String variant)throws Exception{
        return preview(id,variant,null);
    }
    String preview(String id,String variant,Integer member)throws Exception{
        if(!variant.matches("thumb|(?:before|after|header(?:After)?|emblem|faith)[2-4]?|"))
            throw new IOException("预览类型无效");
        String bearer=credential();
        HttpURLConnection c=connection("GET",item(id)+"/preview"+(variant.isEmpty()?"":"?variant="+variant)+memberQuery(member,variant.isEmpty()),bearer);
        try{
            byte[] data=bytes(response(c,PREVIEW_LIMIT,bearer),PREVIEW_LIMIT);
            if(data.length<12||!"RIFF".equals(new String(data,0,4,"US-ASCII"))
                ||!"WEBP".equals(new String(data,8,4,"US-ASCII")))throw new IOException("预览图格式无效");
            return "data:image/webp;base64,"+Base64.getEncoder().encodeToString(data);
        }finally{c.disconnect();}
    }
    static void requireModeration(String response)throws IOException{
        requireModeration(response,false);
    }
    private static boolean supports(JSONObject response,String feature){
        Object version=response.opt(feature);
        return version instanceof Number&&((Number)version).doubleValue()==1;
    }
    static void requireModeration(String response,boolean resubmit)throws IOException{
        requireModeration(response,resubmit,false);
    }
    static void requireModeration(String response,boolean resubmit,boolean bundle)throws IOException{
        try{
            JSONObject capabilities=new JSONObject(response);
            if(supports(capabilities,"moderation")){
                JSONObject operations=capabilities.optJSONObject("operations");
                if(operations!=null&&Boolean.FALSE.equals(operations.opt("submissionsOpen"))){
                    String reason=operations.optString("reason","").trim();
                    throw new IOException(reason.isEmpty()?"工坊已暂停投稿，请稍后再试":"工坊已暂停投稿。"+reason);
                }
                if(resubmit&&!supports(capabilities,"resubmission"))
                    throw new IOException("当前作品库不支持重新投稿，请更新电脑端测试服务后再提交");
                if(bundle&&!supports(capabilities,"bundles"))
                    throw new IOException("当前作品库不支持整合包，请更新电脑端测试服务后再提交");
                return;
            }
        }catch(org.json.JSONException ignored){}
        throw new IOException("当前作品库不支持审核，请更新电脑端测试服务后再提交");
    }
    private static long revision(JSONObject p)throws IOException{
        Object value=p.opt("revision");
        if(!(value instanceof Integer||value instanceof Long)||((Number)value).longValue()<0)
            throw new IOException("投稿版本无效，请刷新后重试");
        return ((Number)value).longValue();
    }
    private static void changeLog(JSONObject request,JSONObject metadata)throws Exception{
        String note=request.optString("changeLog").trim();
        if(!(request.opt("changeLog") instanceof String)||note.isEmpty()||note.codePointCount(0,note.length())>500)
            throw new IOException("请填写 1 至 500 字的更新说明");
        metadata.put("changeLog",note);
    }
    String resubmit(JSONObject p)throws Exception{
        String path=item(p.optString("id"))+"/resubmit";
        JSONObject changes=new JSONObject().put("revision",revision(p));
        for(String key:new String[]{"title","author","description"}){
            if(!(p.opt(key) instanceof String))throw new IOException("请检查投稿资料是否完整");
            changes.put(key,p.getString(key));
        }
        if(!p.optString("preview").isEmpty())changes.put("preview",p.getString("preview"));
        if(p.has("changeLog"))changeLog(p,changes);
        byte[] body=changes.toString().getBytes("UTF-8");
        if(body.length>(changes.has("preview")?META_LIMIT:32*1024))throw new IOException("投稿资料过长");
        String bearer=credential();
        requireModeration(list("","","",9999999,false),true,p.optBoolean("bundle")||changes.has("preview"));
        if(!bearer.equals(credential()))throw new IOException("登录状态已更新，请重新确认投稿");
        return postJson(path,body,bearer);
    }
    String publish(JSONObject metadata,File file,JSONObject request)throws Exception{
        return publish(metadata,file,request,WorkshopWebp.BITMAP);
    }
    String publish(JSONObject metadata,File file,JSONObject request,WorkshopWebp.Decoder decoder)throws Exception{
        if(file.length()<=0||file.length()>WorkshopUpload.DRAFT_LIMIT)throw new IOException("模组文件为空或过大，请分批发布");
        metadata.remove("uploadCodec");
        boolean replacing=request.has("resubmitId"),updating=request.has("updateId");
        if(replacing&&updating||(!replacing&&!updating)&&request.has("revision"))
            throw new IOException("投稿目标无效，请刷新后重试");
        if(updating){
            String id=request.optString("updateId");
            item(id);
            metadata.put("updateId",id).put("revision",revision(request));
            changeLog(request,metadata);
        }else if(replacing){
            String id=request.optString("resubmitId");
            item(id);
            metadata.put("resubmitId",id).put("revision",revision(request));
            if(request.has("changeLog"))changeLog(request,metadata);
        }
        byte[] meta=metadata.toString().getBytes("UTF-8");
        if(meta.length<2||meta.length>META_LIMIT)throw new IOException("预览和发布信息超过 1 MB");
        // Check the running service before transmitting the author's package or its metadata.
        String bearer=credential();
        String capabilities=list("","","",9999999,false);
        requireModeration(capabilities,replacing,metadata.has("cards"));
        JSONObject caps=new JSONObject(capabilities);
        if(updating&&!supports(caps,"updates"))
            throw new IOException("当前作品库暂不支持模组更新，请稍后重试");
        File prepared=WorkshopUpload.CODEC.equals(caps.opt("uploadCodec"))?WorkshopUpload.prepare(file,decoder):null;
        try{
            if(prepared!=null){
                byte[] modern=new JSONObject(new String(meta,"UTF-8")).put("uploadCodec",WorkshopUpload.CODEC)
                    .toString().getBytes("UTF-8");
                if(modern.length<=META_LIMIT){file=prepared;meta=modern;}
            }
            long size=file.length();
            if(size<=0||size>ZIP_LIMIT)throw new IOException("模组文件为空或超过 100 MB，请分批发布");
            return postPackage(bearer,meta,file,size);
        }finally{if(prepared!=null)prepared.delete();}
    }
    private String postPackage(String bearer,byte[] meta,File file,long size)throws Exception{
        if(!bearer.equals(credential()))throw new IOException("登录状态已更新，请重新确认投稿");
        HttpURLConnection c=connection("POST","",bearer);
        try{
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/octet-stream");
            c.setFixedLengthStreamingMode(4L+meta.length+size);
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(c.getOutputStream()));
                InputStream in=new FileInputStream(file)){
                out.writeInt(meta.length);out.write(meta);
                if(copy(in,out,size)!=size)throw new IOException("模组文件已变化，请重新发布");
            }
            return json(c,bearer);
        }finally{c.disconnect();}
    }
    static final class Download {
        final String id;
        volatile boolean cancelled;
        private boolean converting;
        private HttpURLConnection connection;
        private String receipt;
        long size;

        Download(String id){this.id=id;}
        synchronized boolean cancel(){
            if(converting)return false;
            if(cancelled)return true;
            cancelled=true;
            HttpURLConnection active=connection;
            if(active!=null)new Thread(active::disconnect,"workshop-cancel").start();
            return true;
        }
        void check()throws IOException{
            if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消下载");
        }
        synchronized void attach(HttpURLConnection c)throws IOException{check();connection=c;}
        synchronized void detach(){connection=null;}
        synchronized void convert()throws IOException{check();converting=true;}
    }

    void selected(JSONObject request,File temp,Download job,DownloadProgress progress)throws Exception{
        selected(request,temp,job,progress,WorkshopWebp.BITMAP);
    }
    void selected(JSONObject request,File temp,Download job,DownloadProgress progress,WorkshopWebp.Decoder decoder)throws Exception{
        String sha=request.getString("sha256");
        if(!"approved".equals(request.optString("status"))||!sha.matches("[a-f0-9]{64}"))
            throw new IOException("作品信息无效，请刷新后重试");
        JSONObject body=new JSONObject().put("sha256",sha).put("selection",request.getJSONObject("selection"))
            .put("imageCodec","webp-lossless-v1");
        String bearer=credential(),path=item(request.getString("id"))+"/download";
        job.receipt=null;
        while(true){
            job.check();
            String receipt=selectedArchive(path,bearer,body.toString().getBytes("UTF-8"),temp,job,progress);
            job.check();
            try{
                WorkshopWebp.restore(temp,request.optString("platform"),job,body.has("imageCodec")?decoder:null);
            }catch(WorkshopWebp.DecodeFailure failed){
                // A device that cannot preserve exact RGBA gets one ordinary download.
                // No receipt is published for the discarded attempt.
                job.check();
                if(!body.has("imageCodec"))throw failed;
                body.remove("imageCodec");
                if(!bearer.equals(credential()))throw new IOException("登录状态已变化，请重新下载");
                continue;
            }
            job.check();
            job.receipt=receipt;
            return;
        }
    }

    private String selectedArchive(String path,String bearer,byte[] body,File temp,Download job,DownloadProgress progress)throws Exception{
        HttpURLConnection c=connection("POST",path,bearer);
        try{
            job.attach(c);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/json");
            try(OutputStream out=c.getOutputStream()){out.write(body);}
            job.check();
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(DataInputStream in=new DataInputStream(response(c,ZIP_LIMIT+110L,bearer));
                OutputStream out=new DigestOutputStream(new FileOutputStream(temp),digest)){
                byte[] header=new byte[110];
                in.readFully(header);
                String h=new String(header,"US-ASCII");
                if(!h.matches("SV1 [0-9]{10}[a-f0-9]{96}"))throw new IOException("选装文件信息无效");
                long size=Long.parseLong(h.substring(4,14));
                if(size<=0||size>ZIP_LIMIT)throw new IOException("选装文件大小无效");
                job.size=size;
                job.check();
                progress.update(0,size,"download");
                long received=copy(in,out,size,progress,job);
                job.check();
                progress.update(received,size,"verify");
                if(received!=size||!hex(digest.digest()).equals(h.substring(14,78)))
                    throw new IOException("下载不完整或校验失败，请重新下载");
                return h.substring(78);
            }
        }finally{job.detach();c.disconnect();}
    }

    boolean acknowledge(String id,Download job){
        try{
            if(job.receipt==null)return false;
            postJson(item(id)+"/download",new JSONObject().put("complete",job.receipt).toString().getBytes("UTF-8"));
            return true;
        }catch(Exception ignored){return false;} // Never invalidate a committed inbox file.
    }

    void download(String status,String id,long size,String sha,File temp)throws Exception{
        download(status,id,size,sha,temp,null);
    }
    void download(String status,String id,long size,String sha,File temp,DownloadProgress progress)throws Exception{
        if(!"approved".equals(status))throw new IOException("仅可下载已通过审核的模组");
        if(!sha.matches("[a-f0-9]{64}")||size<=0||size>ZIP_LIMIT)throw new IOException("模组大小或校验信息无效");
        String bearer=credential();
        HttpURLConnection c=connection("GET",item(id)+"/download",bearer);
        try{
            if(progress!=null)progress.update(0,size,"download");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=response(c,size,bearer);
                OutputStream out=new DigestOutputStream(new FileOutputStream(temp),digest)){
                long received=copy(in,out,size,progress);
                if(progress!=null&&received==size)progress.update(received,size,"verify");
                if(received!=size||!hex(digest.digest()).equals(sha))
                    throw new IOException("下载不完整或校验失败，请重新下载");
            }
        }finally{c.disconnect();}
    }
}
