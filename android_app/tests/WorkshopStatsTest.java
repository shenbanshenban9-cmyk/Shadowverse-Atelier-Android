package com.atelier.android;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONObject;
import static com.atelier.android.WorkshopHttpTest.*;

/** Exercise Android requests without a device or a real workshop. */
public final class WorkshopStatsTest {
    public static void main(String[] args)throws Exception{
        String id="0123456789abcdef0123456789abcdef";
        String token="ws1_"+WorkshopHttp.createToken();
        WorkshopSession session=new WorkshopSession();
        session.save(token);
        HttpServer http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        List<String> calls=new CopyOnWriteArrayList<>();
        http.createContext("/v1/mods",exchange->{
            String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            calls.add(exchange.getRequestMethod()+" "+exchange.getRequestURI()+" "+body);
            String reply="{\"items\":[{\"downloads\":9,\"hearts\":2,\"hearted\":true,\"authorId\":\""+id+"\"}]}";
            String query=exchange.getRequestURI().getQuery();
            if(query!=null&&query.contains("&following=1")&&!query.contains("q=unsupported"))
                reply="{\"following\":"+(query.contains("q=disabled")?"false":query.contains("q=invalid")?"\"true\"":"true")+","+reply.substring(1);
            if(exchange.getRequestURI().getPath().endsWith("/heart"))
                reply=body.equals("{\"hearted\":true}")?"{\"hearted\":true,\"hearts\":2}":"{\"hearted\":false,\"hearts\":1}";
            byte[] data=reply.getBytes(StandardCharsets.UTF_8);
            boolean auth=("Bearer "+token).equals(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(auth?200:401,data.length);
            try(OutputStream stream=exchange.getResponseBody()){stream.write(data);}
        });
        http.start();
        try{
            WorkshopHttp api=new WorkshopHttp("http://127.0.0.1:"+http.getAddress().getPort(),WorkshopHttp.createToken(),"","",session);
            api.list("","","",1,false);
            require(calls.remove(0).equals("GET /v1/mods?page=1 "));
            api.list("","","",1,false,null,"","published","desc");
            require(calls.remove(0).equals("GET /v1/mods?page=1&sort=published&order=desc "));
            for(boolean filtered:new boolean[]{false,true}){
                JSONObject reply=new JSONObject(api.list("","","",2,false,filtered?new String[]{"10001110"}:null,"","","","",false,null,id));
                require(reply.getJSONArray("items").getJSONObject(0).getString("authorId").equals(id));
                require(calls.remove(0).equals((filtered?"POST /v1/mods/query":"GET /v1/mods")+"?page=2&authorId="+id+" "+
                    (filtered?"{\"cardIds\":[\"10001110\"]}":"")));
                String method=filtered?"POST /v1/mods/query":"GET /v1/mods";
                String[] filter=filtered?new String[]{"10001110"}:null;
                String payload=filtered?"{\"cardIds\":[\"10001110\"]}":"";
                reply=api.listPage("android","cn","",2,false,filter,"","published","desc","mod",false,null,"","1",true);
                require(reply.getBoolean("following")&&reply.getJSONArray("items").length()==1);
                require(calls.remove(0).equals(method+"?page=2&platform=android&server=cn&sort=published&order=desc&kind=mod&following=1&tiles=1 "+payload));
                for(String q:new String[]{"unsupported","disabled","invalid"}){
                    denied(()->api.listPage("","",q,2,false,filter,"","","","",false,null,"","",true));
                    require(calls.remove(0).equals(method+"?page=2&q="+q+"&following=1 "+payload));
                }
            }
            denied(()->api.listPage("","","",1,true,null,"","","","",false,null,"","",true));
            denied(()->api.listPage("","","",1,false,null,"","","","",true,null,"","",true));
            denied(()->api.listPage("","","",1,false,null,"","","","",false,null,id,"",true));
            for(String bad:new String[]{id+"&mine=1",id.toUpperCase(),id.substring(1)})
                denied(()->api.list("","","",1,false,null,"","","","",false,null,bad));
            denied(()->api.list("","","",1,true,null,"","","","",false,null,id));
            for(String kind:new String[]{"","mod","bundle"})
            for(String sort:new String[]{"downloads","hearts","name","published"})for(String order:new String[]{"asc","desc"}){
                String suffix="&sort="+sort+"&order="+order+(kind.isEmpty()?"":"&kind="+kind);
                JSONObject row=new JSONObject(api.list("android","cn","a&b",2,false,null,"",sort,order,kind))
                    .getJSONArray("items").getJSONObject(0);
                require(calls.remove(0).equals("GET /v1/mods?page=2&platform=android&server=cn&q=a%26b"+suffix+" "));
                require(row.getInt("downloads")==9&&row.getInt("hearts")==2&&row.getBoolean("hearted"));
                api.list("","","",1,true,new String[]{"10001110"},"published",sort,order,kind);
                require(calls.remove(0).equals("POST /v1/mods/query?page=1&mine=1&scope=published"+suffix
                    +" {\"cardIds\":[\"10001110\"]}"));
            }
            for(boolean on:new boolean[]{true,true,false}){
                JSONObject result=api.heart(new JSONObject().put("id",id).put("hearted",on).put("extra",9));
                require(result.getBoolean("hearted")==on&&result.getInt("hearts")== (on?2:1));
                require(calls.remove(0).equals("POST /v1/mods/"+id+"/heart {\"hearted\":"+on+"}"));
            }
            denied(()->api.list("","","",1,false,null,"","name&mine=1","asc"));
            denied(()->api.list("","","",1,false,null,"","published","desc/"));
            denied(()->api.list("","","",1,false,null,"","name","asc","all"));
            denied(()->api.list("","","",1,false,new String[]{"10001110"},"","downloads","desc","bundle&mine=1"));
            denied(()->api.heart(new JSONObject().put("id",id).put("hearted","true")));
            denied(()->api.heart(new JSONObject().put("id",id)));
            denied(()->api.heart(new JSONObject().put("id","../invalid").put("hearted",true)));
            require(calls.isEmpty());
            System.out.println("PASS Android sort orders, filter requests, heart toggles and validation");
        }finally{http.stop(0);}
    }
}
