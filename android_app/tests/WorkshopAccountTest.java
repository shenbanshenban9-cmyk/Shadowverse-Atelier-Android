package com.atelier.android;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.*;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.atelier.android.WorkshopHttpTest.*;

/** Run on the host JVM with one scratch directory. All identities and responses are fixtures. */
public final class WorkshopAccountTest {
    private static final String DEVICE=WorkshopHttp.createToken();
    private static final String ONE="ws1_"+WorkshopHttp.createToken(),TWO="ws1_"+WorkshopHttp.createToken();
    private static final String PROFILE="\"account\":{\"username\":\"test\",\"nickname\":\"小蓝\",\"private\":\"omit\"}";
    private static final String EXPIRED="{\"code\":\"session_expired\"}";
    private static JSONObject op(String name)throws Exception{return new JSONObject().put("op",name);}
    private static JSONObject login()throws Exception{return op("login").put("username","test").put("password","secret pass");}
    private static JSONObject deletion()throws Exception{return op("deleteAccount").put("password","secret pass").put("confirm",true);}
    private static JSONObject profile(String id)throws Exception{return op("profile").put("authorId",id);}
    private static JSONObject follow(String id,Object state)throws Exception{return op("follow").put("authorId",id).put("state",state);}
    private static JSONObject relations(String kind,Object page)throws Exception{return op("relations").put("kind",kind).put("page",page);}
    private static JSONObject save(String name,String signature,String avatar)throws Exception{
        return op("saveProfile").put("nickname",name).put("signature",signature).put("avatar",avatar);
    }
    private static void expired(Probe operation)throws Exception{
        try{operation.run();throw new AssertionError("request was retried or accepted");}
        catch(IOException e){require("登录已过期，请重新登录".equals(e.getMessage()));}
    }
    private static void storage(File dir)throws Exception{
        SecretKey key=KeyGenerator.getInstance("AES").generateKey();
        String url="https://example.invalid/test";
        WorkshopSession store=new WorkshopSession(dir,url,n->key);
        denied(()->store.save(DEVICE));
        store.save(ONE);
        File[] files=dir.listFiles();require(files.length==1);
        byte[] encrypted=Files.readAllBytes(files[0].toPath());
        require(!new String(encrypted,StandardCharsets.US_ASCII).contains(ONE));
        require(new WorkshopSession(dir,url+"2",n->key).current()==null);
        require(ONE.equals(new WorkshopSession(dir,url,n->key).current()));
        store.save(TWO);store.clear(ONE);
        require(TWO.equals(new WorkshopSession(dir,url,n->key).current()));
        encrypted[22]^=1;Files.write(files[0].toPath(),encrypted);
        require(new WorkshopSession(dir,url,n->key).current()==null&&!files[0].exists());
        store.save(ONE);store.clear(ONE);
        require(new WorkshopSession(dir,url,n->key).current()==null);
        require(!Diagnostics.redact("session="+ONE).contains(ONE));
        require(!Diagnostics.redact("email=tester@example.invalid, emailCode=012345, captchaCode=ABCD").matches(".*(example|012345|ABCD).*"));
        require(!Diagnostics.redact("{\"username\":\"Tester+mail@example.invalid\"}").contains("example.invalid"));
    }
    public static void main(String[] args)throws Exception{
        File dir=Files.createTempDirectory(new File(args[0]).toPath(),"sessions-").toFile();
        try{storage(dir);}finally{Files.deleteIfExists(dir.toPath());}
        WorkshopSession session=new WorkshopSession();
        HttpServer http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicReference<String> reply=new AtomicReference<>("{}"),auth=new AtomicReference<>(),
            body=new AtomicReference<>(),route=new AtomicReference<>();
        AtomicInteger status=new AtomicInteger(200),calls=new AtomicInteger();
        AtomicBoolean rotated=new AtomicBoolean();
        http.createContext("/v1/mods",exchange->{
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            route.set(exchange.getRequestMethod()+" "+exchange.getRequestURI());
            calls.incrementAndGet();
            if(rotated.getAndSet(false))session.save(TWO);
            if(status.get()==401&&reply.get().isEmpty())exchange.getResponseHeaders().add("X-Atelier-Error","session_expired");
            byte[] bytes=reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(),bytes.length);
            try(OutputStream out=exchange.getResponseBody()){out.write(bytes);}
        });
        http.start();
        WorkshopHttp api=new WorkshopHttp("http://127.0.0.1:"+http.getAddress().getPort(),DEVICE,"","",session);
        try{
            require(api.account(op("status")).isNull("account"));
            denied(()->api.account(deletion()));
            denied(()->api.account(op("claim")));
            expired(()->api.account(profile("")));
            expired(()->api.account(save("小蓝","","")));
            expired(()->api.account(follow("a".repeat(32),"1")));
            expired(()->api.account(relations("followers","1")));
            denied(()->api.account(op("../status")));
            denied(()->api.account(login().put("device",DEVICE)));
            denied(()->api.account(login().put("password",9)));
            denied(()->api.account(login().put("op","register").put("nickname","小蓝")));
            denied(()->api.account(op("captcha").put("session",ONE)));
            expired(()->api.list("","","",1,false));
            expired(()->api.preview("a".repeat(32),"thumb"));
            expired(()->api.foil("a".repeat(32),null));
            expired(()->api.voice("a".repeat(32),0));
            require(calls.get()==0);
            String id="a".repeat(32),email="test+work@example.invalid",png="data:image/png;base64,iVBORw0KGgo=";
            JSONObject captcha=new JSONObject().put("captchaId",id).put("captchaImage",png).put("answer","omit").put("session",ONE);
            reply.set(captcha.toString());
            JSONObject clean=api.account(op("captcha"));
            require(route.get().equals("POST /v1/mods/account/captcha")&&body.get().equals("{}"));
            require(clean.length()==2&&id.equals(clean.getString("captchaId"))&&png.equals(clean.getString("captchaImage")));
            for(String bad:new String[]{"https://example.invalid","data:image/png;base64,YWJj",png+"#bad",png+"a".repeat(61500)}){
                reply.set(captcha.put("captchaImage",bad).toString());
                denied(()->api.account(op("captcha")));
            }
            reply.set(captcha.put("captchaId","bad").put("captchaImage",png).toString());
            denied(()->api.account(op("captcha")));
            JSONObject sending=op("sendCode").put("email",email).put("captchaCode","AC48").put("captchaId",id);
            for(String retry:new String[]{"0","3601","\"60\"","false"}){
                reply.set("{\"sent\":true,\"retryAfter\":"+retry+"}");
                denied(()->api.account(sending));
            }
            reply.set("{\"sent\":true,\"retryAfter\":60,\"emailCode\":\"omit\",\"session\":\""+ONE+"\"}");
            clean=api.account(sending);
            require(route.get().equals("POST /v1/mods/account/sendCode")&&auth.get().equals("Bearer "+DEVICE));
            require(clean.length()==2&&clean.getBoolean("sent")&&clean.getInt("retryAfter")==60&&session.current()==null);
            require(new JSONObject(body.get()).length()==3&&new JSONObject(body.get()).getString("email").equals(email));
            clean=api.account(sending.put("op","sendResetCode"));
            require(route.get().equals("POST /v1/mods/account/sendResetCode")&&auth.get().equals("Bearer "+DEVICE));
            require(clean.length()==2&&clean.getBoolean("sent")&&clean.getInt("retryAfter")==60&&session.current()==null);
            JSONObject check=op("checkResetCode").put("email",email).put("emailCode","012345");
            denied(()->api.account(new JSONObject(check.toString()).put("newPassword","ignored")));
            for(String bad:new String[]{"false","1","\"true\""}){
                reply.set("{\"verified\":"+bad+"}");denied(()->api.account(check));
            }
            reply.set("{\"verified\":true,\"emailCode\":\"omit\",\"session\":\""+ONE+"\"}");
            clean=api.account(check);
            require(route.get().equals("POST /v1/mods/account/checkResetCode")&&auth.get().equals("Bearer "+DEVICE));
            require(clean.length()==1&&clean.getBoolean("verified")&&session.current()==null);
            require(new JSONObject(body.get()).length()==2&&new JSONObject(body.get()).getString("emailCode").equals("012345"));
            JSONObject reset=op("resetPassword").put("email",email).put("emailCode","012345").put("newPassword","new password");
            denied(()->api.account(new JSONObject(reset.toString()).put("username","test")));
            denied(()->api.account(new JSONObject(reset.toString()).put("emailCode",12345)));
            status.set(400);reply.set("{\"error\":\"验证码错误\"}");
            denied(()->api.account(reset));require(session.current()==null);
            status.set(200);reply.set("{"+PROFILE+",\"session\":\""+TWO+"\"}");
            clean=api.account(reset);
            require(route.get().equals("POST /v1/mods/account/resetPassword")&&auth.get().equals("Bearer "+DEVICE));
            JSONObject resetBody=new JSONObject(body.get());
            require(resetBody.length()==3&&resetBody.getString("email").equals(email)&&resetBody.getString("emailCode").equals("012345"));
            require(resetBody.getString("newPassword").equals("new password"));
            require(clean.length()==1&&clean.has("account")&&TWO.equals(session.current()));
            require(!clean.toString().contains(TWO)&&!clean.toString().contains(email));
            api.account(op("logout"));
            reply.set("{"+PROFILE+",\"session\":\""+ONE+"\",\"recoveryCode\":\"code\",\"other\":\"omit\"}");
            JSONObject registration=login().put("op","register").put("nickname","小蓝").put("email",email).put("emailCode","012345");
            clean=api.account(registration);
            require(auth.get().equals("Bearer "+DEVICE)&&route.get().equals("POST /v1/mods/account/register"));
            require(new JSONObject(body.get()).length()==5&&!body.get().contains("\"op\""));
            require(new JSONObject(body.get()).getString("emailCode").equals("012345"));
            require(clean.length()==1&&clean.getJSONObject("account").length()==2);
            require(!clean.toString().contains(ONE)&&!clean.toString().contains("omit"));
            int consentBefore=calls.get();
            denied(()->api.account(new JSONObject(registration.toString()).put("overseasConsent",true)));
            registration.put("privacyVersion","1.3.1");
            denied(()->api.account(registration));
            for(Object invalid:new Object[]{false,"true",1,JSONObject.NULL})
                denied(()->api.account(registration.put("overseasConsent",invalid)));
            denied(()->api.account(registration.put("overseasConsent",true).put("privacyVersion","unknown")));
            require(calls.get()==consentBefore);
            api.account(registration.put("privacyVersion","1.3.1"));
            JSONObject consentBody=new JSONObject(body.get());
            require(consentBody.length()==7&&Boolean.TRUE.equals(consentBody.opt("overseasConsent")));
            require("1.3.1".equals(consentBody.opt("privacyVersion"))&&auth.get().equals("Bearer "+DEVICE));
            String loginEmail="Long.account+workshop@example.invalid";
            reply.set("{"+PROFILE+",\"session\":\""+TWO+"\"}");
            clean=api.account(login().put("username",loginEmail));
            JSONObject sent=new JSONObject(body.get());
            require(route.get().equals("POST /v1/mods/account/login")&&auth.get().equals("Bearer "+DEVICE));
            require(sent.length()==2&&loginEmail.equals(sent.getString("username"))&&sent.getString("password").equals("secret pass"));
            require("test".equals(clean.getJSONObject("account").getString("username"))&&!clean.toString().contains(loginEmail));
            require(TWO.equals(session.current()));
            api.list("","","",1,true);require(auth.get().equals("Bearer "+TWO));
            reply.set("{"+PROFILE+",\"session\":\""+ONE+"\"}");
            require(api.account(login()).length()==1&&auth.get().equals("Bearer "+DEVICE));
            api.list("","","",1,true);require(auth.get().equals("Bearer "+ONE));
            String avatar="data:image/jpeg;base64,/9j/"+"A".repeat(49124);
            String name="小蓝",signature="🌙".repeat(80);
            JSONObject info=new JSONObject().put("authorId",id).put("nickname",name).put("signature",signature)
                .put("avatar",avatar).put("works",2).put("hearts",9).put("downloads",42).put("own",true).put("email",email);
            JSONObject envelope=new JSONObject().put("profile",info).put("session",TWO);
            reply.set(envelope.toString());
            int start=calls.get();
            denied(()->api.account(profile("not an id")));
            denied(()->api.account(save(name,"","").put("authorId",id)));
            denied(()->api.account(save("","","")));
            denied(()->api.account(save(name.repeat(11),"","")));
            denied(()->api.account(save(name,signature+"a","")));
            denied(()->api.account(save(name,"",avatar+"AAAA")));
            denied(()->api.account(save(name,"",png)));
            denied(()->api.account(save(name,"","data:image/jpeg;base64,AAAA")));
            denied(()->api.account(login().put("username","A".repeat(4096))));
            require(calls.get()==start);
            clean=api.account(save(name,signature,avatar));
            require(route.get().equals("POST /v1/mods/account/saveProfile")&&auth.get().equals("Bearer "+ONE));
            JSONObject saved=new JSONObject(body.get());
            require(saved.length()==3&&saved.getString("avatar").equals(avatar)&&saved.getString("signature").equals(signature));
            require(clean.length()==1&&clean.getJSONObject("profile").length()==8&&!clean.toString().contains(email));
            require(clean.getJSONObject("profile").getString("avatar").equals(avatar)&&ONE.equals(session.current()));
            api.account(profile(""));
            require(route.get().equals("POST /v1/mods/account/profile")&&body.get().equals("{\"authorId\":\"\"}"));
            info.put("avatar","").put("signature","");
            reply.set(envelope.toString());
            require(api.account(save(name,"","")).getJSONObject("profile").getString("avatar").isEmpty());
            info.put("own",false).put("nickname","旧".repeat(64));
            reply.set(envelope.toString());
            require(!api.account(profile(id)).getJSONObject("profile").getBoolean("own"));
            denied(()->api.account(profile("")));
            denied(()->api.account(profile("b".repeat(32))));
            start=calls.get();
            for(Object bad:new Object[]{"true","2","",1,true})denied(()->api.account(follow(id,bad)));
            for(String bad:new String[]{"",id.toUpperCase(),id+"?"})denied(()->api.account(follow(bad,"1")));
            for(Object bad:new Object[]{"","0","-1","01","1.0","10000000",1,true})
                denied(()->api.account(relations("followers",bad)));
            denied(()->api.account(relations("other","1")));
            denied(()->api.account(relations("following","1").put("authorId",id)));
            denied(()->api.account(follow(id,"1").put("device",DEVICE)));
            require(start==calls.get());
            // A legacy profile can be displayed, but cannot confirm a successful follow.
            denied(()->api.account(follow(id,"1")));
            info.put("following",2).put("followers",1).put("canFollow",true);
            reply.set(envelope.toString());
            denied(()->api.account(profile(id)));
            for(boolean state:new boolean[]{true,false}){
                String value=state?"1":"0";
                info.put("isFollowing",state);
                reply.set(envelope.toString());
                JSONObject author=api.account(follow(id,value)).getJSONObject("profile");
                require(route.get().equals("POST /v1/mods/account/follow")&&auth.get().equals("Bearer "+ONE));
                JSONObject request=new JSONObject(body.get());
                require(request.length()==2&&value.equals(request.get("state"))&&request.getString("authorId").equals(id));
                require(author.length()==12&&author.getBoolean("isFollowing")==state&&author.getBoolean("canFollow"));
                require(!author.has("email")&&author.getInt("followers")==1&&author.getInt("following")==2);
                require(api.account(profile(id)).getJSONObject("profile").getBoolean("isFollowing")==state);
                denied(()->api.account(follow(id,state?"0":"1")));
                denied(()->api.account(follow("b".repeat(32),value)));
            }
            info.put("own",true).put("canFollow",false);
            reply.set(envelope.toString());
            require(!api.account(save(name,"","")).getJSONObject("profile").getBoolean("canFollow"));
            denied(()->api.account(follow(id,"0")));
            info.put("own",false).put("canFollow",true);
            for(String key:new String[]{"following","followers","canFollow","isFollowing"}){
                Object original=info.get(key);
                info.put(key,"0");reply.set(envelope.toString());
                denied(()->api.account(profile(id)));
                info.put(key,original);
            }
            JSONArray rows=new JSONArray();
            for(int i=0;i<12;i++)rows.put(new JSONObject().put("authorId",String.format("%032x",i))
                .put("nickname",name).put("signature",signature).put("avatar",avatar)
                .put("isFollowing",true).put("email",email).put("session",TWO));
            JSONObject list=new JSONObject().put("items",rows).put("total",24).put("page",2).put("pageSize",12).put("session",TWO);
            reply.set(list.toString());
            for(String kind:new String[]{"following","followers"}){
                clean=api.account(relations(kind,"2"));
                require(route.get().equals("POST /v1/mods/account/relations")&&auth.get().equals("Bearer "+ONE));
                JSONObject request=new JSONObject(body.get());
                require(request.length()==2&&kind.equals(request.getString("kind"))&&"2".equals(request.get("page")));
                require(clean.length()==4&&clean.getJSONArray("items").length()==12&&clean.getInt("total")==24);
                JSONObject first=clean.getJSONArray("items").getJSONObject(0);
                require(first.length()==5&&first.getBoolean("isFollowing")&&first.getString("avatar").equals(avatar));
                require(!clean.toString().contains(email)&&!clean.toString().contains(TWO));
            }
            denied(()->api.account(relations("following","1")));
            reply.set(list.put("pageSize",13).toString());
            denied(()->api.account(relations("following","2")));
            rows.getJSONObject(0).put("isFollowing",1);
            reply.set(list.put("pageSize",12).toString());
            denied(()->api.account(relations("followers","2")));
            list.put("items",new JSONArray()).put("total",0).put("page",9999999);
            reply.set(list.toString());
            require(api.account(relations("followers","9999999")).getJSONArray("items").length()==0);
            reply.set(list.put("extra","x".repeat(1024*1024)).toString());
            denied(()->api.account(relations("following","9999999")));
            require(ONE.equals(session.current()));
            for(Object bad:new Object[]{-1,1.5,"2",false}){
                info.put("works",bad);reply.set(envelope.toString());
                denied(()->api.account(profile(id)));
            }
            info.put("works",0).put("own","false");reply.set(envelope.toString());
            denied(()->api.account(profile(id)));
            info.put("own",false).put("avatar","https://example.invalid");reply.set(envelope.toString());
            denied(()->api.account(profile(id)));
            require(ONE.equals(session.current()));
            reply.set("{"+PROFILE+",\"deviceWorks\":5,\"deviceHearts\":2}");
            for(String operation:new String[]{"status","claim"}){
                denied(()->api.account(op(operation).put("device",WorkshopHttp.createToken())));
                JSONObject result=api.account(op(operation));
                require(result.getLong("deviceWorks")==5&&result.getInt("deviceHearts")==2);
                require(route.get().equals("POST /v1/mods/account/"+operation));
                require(auth.get().equals("Bearer "+ONE)&&body.get().equals("{\"device\":\""+DEVICE+"\"}"));
            }
            api.account(op("nickname").put("nickname","小蓝"));
            require(new JSONObject(body.get()).length()==1&&auth.get().equals("Bearer "+ONE));
            reply.set("{"+PROFILE+",\"session\":\""+TWO+"\"}");
            api.account(op("password").put("password","old").put("newPassword","new"));
            require(auth.get().equals("Bearer "+ONE)&&session.current().equals(TWO));
            denied(()->api.account(op("recover").put("username","test").put("newPassword","new").put("recoveryCode","code")));
            require(session.current().equals(TWO));
            reply.set("{"+PROFILE+",\"session\":\""+ONE+"\"}");
            api.account(login());
            require(session.current().equals(ONE));
            status.set(401);reply.set("{\"error\":\"普通登录失败\"}");
            denied(()->api.account(login()));require(session.current().equals(ONE));
            reply.set(EXPIRED);rotated.set(true);
            expired(()->api.preview("a".repeat(32),"thumb"));
            require(session.current().equals(TWO)&&auth.get().equals("Bearer "+ONE));
            int before=calls.get();
            expired(()->api.heart(new JSONObject().put("id","b".repeat(32)).put("hearted",true)));
            require(session.current()==null&&calls.get()==before+1);
            reply.set("");session.save(ONE);
            String[] filter=new String[500];java.util.Arrays.fill(filter,"10001110");
            expired(()->api.list("","","",1,false,filter));
            require(session.current()==null&&calls.get()==before+2);
            status.set(200);reply.set("{}");
            expired(()->api.list("","","",1,false));require(calls.get()==before+2);
            session.save(ONE);
            api.account(op("logout"));
            require(body.get().equals("{}")&&auth.get().equals("Bearer "+ONE)&&session.current()==null);
            expired(()->api.list("","","",1,false));
            status.set(401);reply.set(EXPIRED);session.save(ONE);
            require(api.account(op("logout")).isNull("account")&&session.current()==null);
            session.save(ONE);
            int deleteBefore=calls.get();
            denied(()->api.account(op("deleteAccount").put("password","secret pass")));
            denied(()->api.account(deletion().put("password","")));
            denied(()->api.account(deletion().put("password",42)));
            denied(()->api.account(deletion().put("authorId","ignored")));
            for(Object invalid:new Object[]{false,"true",1,JSONObject.NULL})
                denied(()->api.account(deletion().put("confirm",invalid)));
            require(calls.get()==deleteBefore&&ONE.equals(session.current()));
            reply.set("{\"error\":\"密码错误\"}");
            denied(()->api.account(deletion()));
            require(calls.get()==deleteBefore+1&&ONE.equals(session.current()));
            require(route.get().equals("POST /v1/mods/account/deleteAccount")&&auth.get().equals("Bearer "+ONE));
            JSONObject deleteBody=new JSONObject(body.get());
            require(deleteBody.length()==2&&Boolean.TRUE.equals(deleteBody.opt("confirm")));
            require("secret pass".equals(deleteBody.opt("password")));
            status.set(200);
            for(String bad:new String[]{"{}","{\"deleted\":false}","{\"deleted\":\"true\"}"}){
                reply.set(bad);denied(()->api.account(deletion()));require(ONE.equals(session.current()));
            }
            reply.set("{\"account\":null,\"deleted\":true,\"extra\":\"hidden\"}");
            rotated.set(true);
            api.account(deletion());require(TWO.equals(session.current())); // Late reply must not clear a new login.
            clean=api.account(deletion());
            require(clean.length()==2&&clean.isNull("account")&&clean.getBoolean("deleted"));
            require(session.current()==null&&calls.get()==deleteBefore+6);
        }finally{http.stop(0);}
        session.save(TWO);
        require(api.account(op("logout")).isNull("account")&&session.current()==null);
        System.out.println("PASS login, registration consent, recovery, captcha, profiles, encrypted storage, rotation, expiry, logout and confirmed account deletion");
    }
}
