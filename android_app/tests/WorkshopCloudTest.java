package com.atelier.android;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks per-request settings before connect. Never resolves a hostname or sends a request. */
public final class WorkshopCloudTest {
    static void check(boolean pass){if(!pass)throw new AssertionError();}
    static void reject(String origin,String code)throws Exception{
        try{new WorkshopHttp(origin,WorkshopHttp.createToken(),code);throw new AssertionError();}
        catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        String origin="https://example.invalid/workshop",local="http://127.0.0.1:18790";
        String marker=WorkshopHttp.createToken(),token=WorkshopHttp.createToken();
        reject(local,marker);reject(origin,"B"+marker.substring(1));reject(origin,marker.substring(1));
        try{new WorkshopHttp(origin,token,"","invalid");throw new AssertionError();}catch(IOException expected){}
        try{new WorkshopHttp(origin,token,marker,"invalid");throw new AssertionError();}catch(IOException expected){}
        Method method=WorkshopHttp.class.getDeclaredMethod("connection",String.class,String.class,String.class);
        method.setAccessible(true);
        WorkshopHttp cloud=new WorkshopHttp(origin,token,marker);
        for(WorkshopHttp api:new WorkshopHttp[]{cloud,new WorkshopHttp(origin,token),new WorkshopHttp(local,token)}){
            for(String verb:new String[]{"GET","POST","DELETE"}){
                HttpURLConnection connection=(HttpURLConnection)method.invoke(api,verb,"?page=1",token);
                try{
                    String actual=connection.getRequestProperty("X-Atelier-Test");
                    check(api==cloud?marker.equals(actual):actual==null);
                    check(!connection.getInstanceFollowRedirects());
                    check(!connection.getURL().toString().contains(marker));
                }finally{connection.disconnect();}
            }
        }
        check(new URL(origin+"/unrelated").openConnection().getRequestProperty("X-Atelier-Test")==null);
        check(!Diagnostics.redact("X-Atelier-Test: "+marker).contains(marker));
        if(!BuildInfo.WORKSHOP_TEST_CODE.isEmpty())
            check(!Diagnostics.redact("echo "+BuildInfo.WORKSHOP_TEST_CODE).contains(BuildInfo.WORKSHOP_TEST_CODE));
        System.out.println("PASS cloud-only test headers, HTTPS enforcement, redirects and redaction");
    }
}
