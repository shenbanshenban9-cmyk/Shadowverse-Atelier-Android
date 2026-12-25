package com.atelier.android;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;

/** Run with one unmodified or previously customized local master table. No file writes. */
public final class FieldEncodingTest {
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    static byte[] raw(MasterTable m)throws Exception{
        Method read=MasterTable.class.getDeclaredMethod("rawTable", String.class);
        read.setAccessible(true);
        return (byte[])read.invoke(m,"CardResourceMaster");
    }
    static int[] positions(MasterTable m,long rid)throws Exception{
        m.resourceField(rid,0,false);
        Field rows=MasterTable.class.getDeclaredField("fieldRows");
        rows.setAccessible(true);
        Object field=((Map<?,?>)rows.get(m)).get(rid);
        Field at=field.getClass().getDeclaredField("at");
        at.setAccessible(true);
        return (int[])at.get(field);
    }
    static byte[] patch(MasterTable m, byte[] data)throws Exception{
        Method replace=MasterTable.class.getDeclaredMethod("replaceTable",String.class,byte[].class,byte[].class,int.class,Map.class);
        replace.setAccessible(true);
        return (byte[])replace.invoke(null,"CardResourceMaster",data,m.bytes,m.start,m.directory);
    }
    public static void main(String[] args)throws Exception{
        MasterTable base=new MasterTable(Files.readAllBytes(Paths.get(args[0])));
        int followers=0,styles=0;
        long rid=-1;
        for(long card:base.catalogGroups.keySet())if(base.types.getOrDefault(card,0)==1){
            for(int s=0;s<3;s++){
                float[] uv=base.field(card,s,false);
                check(uv[0]>0&&uv[1]>0,"missing dimensions for "+card+" state "+s);
            }
            followers++;
            for(String art:base.styleArt.getOrDefault(card,Collections.emptyList())){
                Long id=base.resourceForArt.get(art);
                for(int s=0;s<3;s++)base.resourceField(id,s,false);
                styles++;
                if(rid<0)rid=id;
            }
        }
        check(followers>0&&styles>0,"no test cards");
        if("900321100".equals(base.artwork.get(90032110L))){
            MasterTable editTable=base.copyForEdit();
            float[][] expected=new float[3][];
            for(int state=0;state<3;state++){
                float[] field=base.field(90032110L,state,false).clone();
                field[2]+=.013f;
                expected[state]=field;
                editTable.setField(90032110L,state,field);
            }
            check(editTable.changedResourceFields().keySet().equals(base.resourcesFor(90032110L)),"shared artwork edits");
            MasterTable parsed=new MasterTable(editTable.encode());
            for(long card:new long[]{90032110L,87402110L,87404110L}){
                if(!"900321100".equals(base.artwork.get(card)))continue;
                for(int state=0;state<3;state++)
                    check(Arrays.equals(expected[state],parsed.field(card,state,false)),"shared art "+card);
            }
            editTable.restoreCardFrom(base,90032110L);
            check(!editTable.fieldsEdited()&&Arrays.equals(editTable.encode(),base.bytes),"shared reset");
        }
        byte[] before=raw(base);
        int[] p=positions(base,rid);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(bytes);
        out.write(before,0,p[0]);
        out.writeByte(0xcb); out.writeDouble(.8);
        out.writeByte(0xca); out.writeFloat(.85f);
        out.writeByte(0); out.writeByte(0);
        out.write(before,p[4],before.length-p[4]);
        byte[] mixed=patch(base,bytes.toByteArray());
        MasterTable other=new MasterTable(mixed);
        check(Arrays.equals(mixed,other.encode()),"unmodified table rewritten");
        float[] original={.8f,.85f,0,0};
        check(Arrays.equals(original,other.resourceField(rid,0,true)),"mixed numeric types");
        float[] edit={.75f,.85f,.125f,0};
        other.setResourceField(rid,0,edit);
        MasterTable copy=other.copyForEdit();
        check(copy.changedResourceFields().size()==1,"wrong edit count");
        other.setResourceField(rid,0,null);
        check(!other.fieldsEdited()&&Arrays.equals(other.encode(),mixed),"reset did not restore bytes");
        MasterTable reread=new MasterTable(copy.encode());
        check(Arrays.equals(edit,reread.resourceField(rid,0,false)),"readback mismatch");
        int[] q=positions(reread,rid);byte[] saved=raw(reread);
        check((saved[q[0]]&255)==0xcb&&(saved[q[1]]&255)==0xca&&(saved[q[2]]&255)==0xca&&saved[q[3]]==0,"type markers");
        check(Arrays.equals(Arrays.copyOf(before,p[0]),Arrays.copyOf(saved,q[0])),"touched prefix");
        check(Arrays.equals(Arrays.copyOfRange(before,p[4],before.length),Arrays.copyOfRange(saved,q[4],saved.length)),"touched next state");
        copy.restoreCardFrom(base,base.catalogGroups.keySet().iterator().next());
        byte[] invalid=bytes.toByteArray();invalid[p[0]+14]=(byte)0xc0;
        MasterTable failed=new MasterTable(patch(base,invalid));
        try{failed.resourceField(rid,0,false);throw new AssertionError("nil slot accepted");}catch(IOException expected){}
        check(!failed.fieldsEdited(),"failed read wrote to table");
        System.out.println("PASS "+followers+" followers, "+styles+" alternate resources, 3 states, mixed numbers, exact reset and isolated edits");
    }
}
