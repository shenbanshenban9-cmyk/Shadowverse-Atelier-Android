package com.atelier.android;

public final class PageMotionTest {
    private static void route(PageMotion nav,String destination,int expected){
        int actual=nav.enter(destination);
        if(actual!=expected)throw new AssertionError(destination+": "+actual+" instead of "+expected);
    }
    public static void main(String[] args){
        PageMotion nav=new PageMotion();
        route(nav,"home",0);
        route(nav,"cards",1);
        route(nav,"detail",1);
        route(nav,"detail",0);
        route(nav,"cards",-1);
        route(nav,"settings",1);
        route(nav,"settings",0);
        route(nav,"cards",-1);
        route(nav,"home",-1);
        route(nav,"workshop",1);
        route(nav,"home",-1);
        route(nav,"mods",1);
        for(String child:new String[]{"inbox","detail","leaders","background","homes"}){
            route(nav,child,1);
            route(nav,"mods",-1);
        }
        route(nav,"mods",0);
        route(nav,"home",-1);
        System.out.println("PASS Android forward, cached back, nested settings, inbox and same-screen updates");
    }
}
