package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Run with the same local resources.tsv fixture as HomeRegression plus the
 * game master. No application data or installed files are opened for writing. */
public final class HomeRecoveryTest {
    static final long ID=1005,DONOR=107541102;
    static final String ART=HomeResources.name(ID),BANK="sound/Android/d/Japanese(JP)/dx_home_"+ID+".pck";
    private static void require(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static String sha(byte[] bytes)throws Exception{
        return new HomeRecovery.Signature(new ByteArrayInputStream(bytes)).sha;
    }
    private static void reject(HomeRecovery.Source files,String sha)throws Exception{
        try{HomeRecovery.inspect(files,ID,ART,sha,"");throw new AssertionError("accepted unknown artwork");}
        catch(IOException expected){require(!expected.getMessage().isEmpty(),"missing explanation");}
    }
    public static void main(String[] args)throws Exception{
        Path root=Paths.get(args[0]);
        Map<String,String[]> meta=new HashMap<>();
        for(String line:Files.readAllLines(root.resolve("resources.tsv"))){
            String[] row=line.split("\\t");meta.put(row[0],row);
        }
        Map<String,byte[]> originals=new HashMap<>(),current=new HashMap<>();
        HomeResources.Source game=new HomeResources.Source(){
            public byte[] original(String name)throws Exception{return Files.readAllBytes(root.resolve(meta.get(name)[1]));}
            public long seed(String name){return Long.parseLong(meta.get(name)[2]);}
            public byte[] key()throws Exception{return Files.readAllBytes(Paths.get(args[1]));}
            public List<String> dependencies(String n){
                String[] row=meta.get(n);return Arrays.asList(Arrays.copyOfRange(row,3,row.length));
            }
        };
        HomeRecovery.Source files=new HomeRecovery.Source(){
            public String filename(String name){return meta.get(name)[1];}
            public InputStream current(String name){return new ByteArrayInputStream(current.get(name));}
            public InputStream backup(String name){return originals.containsKey(name)?new ByteArrayInputStream(originals.get(name)):null;}
        };
        byte[] art=game.original(ART),bank=game.original(BANK);
        current.put(ART,art);current.put(BANK,bank);
        HomeRecovery.Plan plan=new HomeRecovery.Plan(ID,DONOR);
        plan.files.put(ART,HomeRecovery.inspect(files,ID,ART,"old-applied",""));
        plan.files.put(BANK,HomeRecovery.inspect(files,ID,BANK,"old-applied",sha(bank)));
        require(plan.pending()&&plan.files.get(ART).original&&plan.files.get(BANK).original,"redownload not detected");
        byte[] other=game.original(HomeResources.name(DONOR));
        current.put(ART,other);reject(files,"");
        current.put(ART,art);originals.put(ART,other);reject(files,"");
        originals.put(ART,art);originals.put(BANK,bank);
        System.out.println("PASS current manifest identity, absent backup, bad backup and unknown file");
        Map<String,File> changes=new LinkedHashMap<>();
        try(VoiceImport voices=new VoiceImport(root.toFile())){
            VoiceImport.Input original=n->new ByteArrayInputStream(game.original(n));
            plan.rebuild(root.toFile(),game,voices,original,changes);
            require(changes.size()==2,"incomplete home recovery");
            byte[] newArt=Files.readAllBytes(changes.get(ART).toPath());
            byte[] newBank=Files.readAllBytes(changes.get(BANK).toPath());
            require(HomeResources.sourceId(newArt,game.key(),game.seed(ART),0)==DONOR,"wrong donor");
            verifyAudio(newBank,game.original(BANK.replace("_"+ID+".pck","_"+DONOR+".pck")));
            current.put(ART,newArt);current.put(BANK,newBank);
            plan.files.put(ART,HomeRecovery.inspect(files,ID,ART,sha(newArt),""));
            plan.files.put(BANK,HomeRecovery.inspect(files,ID,BANK,sha(newBank),sha(bank)));
            require(!plan.pending(),"repeat writes");
            current.put(ART,other);reject(files,sha(newArt));
            current.put(ART,art);originals.remove(ART);
            plan.files.put(ART,HomeRecovery.inspect(files,ID,ART,sha(newArt),""));
            require(plan.pending()&&!plan.files.get(BANK).original,"only art should be missing");
            changes.remove(ART).delete();changes.clear();
            plan.rebuild(root.toFile(),game,voices,original,changes);
            require(changes.size()==1&&changes.containsKey(ART),"changed retained voice");
            System.out.println("PASS artwork rebind, 4 voice events, no repeated replay and retained voice");
        }finally{for(File f:changes.values())f.delete();}
        byte[] bytes=game.original("Master/mastermemory.bytes");
        MasterTable base=new MasterTable(bytes),edited=new MasterTable(bytes);
        edited.setHomeMessages(ID,base.homeMessages(DONOR));
        MasterTable after=new MasterTable(edited.encode());
        require(after.homeMessages(ID).equals(base.homeMessages(DONOR))&&!after.homeMessages(ID).isEmpty(),"missing subtitles");
        after.setHomeMessages(ID,base.homeMessages(ID));
        require(new MasterTable(after.encode()).homeMessages(ID).equals(base.homeMessages(ID)),"incorrect subtitle restore");
        System.out.println("PASS master subtitle replay and restore");
    }
    private static void verifyAudio(byte[] actual,byte[] expected)throws Exception{
        VoiceBank a=new VoiceBank(actual),b=new VoiceBank(expected);
        for(int i=1;i<=4;i++){
            int x=a.labels(Collections.singletonMap("Play_dx_home_"+ID+"_"+i,"line")).keySet().iterator().next();
            int y=b.labels(Collections.singletonMap("Play_dx_home_"+DONOR+"_"+i,"line")).keySet().iterator().next();
            require(Arrays.equals(a.clip(x),b.clip(y)),"wrong event "+i);
        }
    }
}
