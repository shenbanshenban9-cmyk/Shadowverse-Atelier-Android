package com.atelier.android;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;

/** Keep the two JSON snapshots across WebView navigation, but never pin an old master table. */
final class WorkshopInventory {
    private volatile Snapshot current;

    private static final class Snapshot {
        final WeakReference<Object> master;
        final String revision;
        volatile String cards, mods;
        Snapshot(Object master,String revision){
            this.master=new WeakReference<>(master);
            this.revision=revision;
        }
    }

    void clear(){current=null;}

    String read(boolean cards,Object master,File root,String packs,Supplier<String> load){
        StringBuilder version=new StringBuilder(root.getAbsolutePath()).append('|').append(packs);
        for(String name:new String[]{"applied-resources-v1.1/index.json","applied-edits-v1.1.json","disabled-mods-v1"}){
            File file=new File(root,name);
            version.append('|').append(file.lastModified()).append(':').append(file.length());
        }
        String revision=version.toString();
        Snapshot s=current;
        if(s==null||s.master.get()!=master||!s.revision.equals(revision))
            current=s=new Snapshot(master,revision);
        String saved=cards?s.cards:s.mods;
        if(saved!=null)return saved;
        String value=load.get();
        if(!value.startsWith("{\"error\"")){
            if(cards)s.cards=value;else s.mods=value;
        }
        return value;
    }
}
