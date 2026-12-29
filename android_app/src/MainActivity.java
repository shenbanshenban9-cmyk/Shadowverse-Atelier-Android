package com.atelier.android;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.*;
import android.view.*;
import android.widget.*;
import android.webkit.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.zip.*;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int GAME=1,OUTPUT=2,IMAGE=3,VOICE=4,NAMES=5,BACKUP=6,STAGE_IMAGE=7,DIAGNOSTICS=8,CLASSIC_LIBRARY=9,WALL_IMAGE=10;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService workshopReads=Executors.newFixedThreadPool(3);
    private final WorkshopInventory workshopInventory=new WorkshopInventory();
    private MasterTable master;
    private Map<Long,String> printedNames=new HashMap<>();
    private volatile Map<Long,float[]> printedFields=Collections.emptyMap();
    private Set<String> catalogPacks(long id){
        Set<String> result=new LinkedHashSet<>();
        for(long peer:master.catalogGroups.getOrDefault(id,Collections.singletonList(id))){
            if(master.collectionPack(peer))result.add(hot.pack(master.packIds.get(peer),master.packs.get(peer),globalGame()));
        }
        if(result.isEmpty())result.add("衍生物");
        return result;
    }
    private boolean catalogModified(long id){
        for(long peer:master.catalogAliases.getOrDefault(id,Collections.singleton(id)))
            if(changed.contains(peer)||appliedOwners.contains(peer))return true;
        return false;
    }
    private String catalogSearch(long id){
        StringBuilder text=new StringBuilder();
        for(long peer:master.catalogAliases.getOrDefault(id,Collections.singleton(id)))
            text.append(peer).append(' ').append(master.name(peer)).append(' ').append(printed(peer)).append(' ');
        for(String art:master.styleArt.getOrDefault(id,Collections.emptyList()))
            text.append(master.variantNames.getOrDefault(art,"")).append(' ');
        return text.toString();
    }
    private String printed(long id){return printedNames.getOrDefault(id,master==null?"":master.originalLabels.getOrDefault(master.cardKeys.get(id),""));}
    private volatile Set<Long> pendingHomes=Collections.emptySet();
    private void detectChanges(String hash){
        printedFields=Collections.emptyMap();
        final MasterTable active=master;
        worker.execute(()->{try{
            CardBackups backup=cardBackups();
            MasterTable original=backup.contains(hash)?new MasterTable(backup.read(hash)):active;
            try{
                Map<Long,float[]> defaults=original.fieldDefaults();
                runOnUiThread(()->{if(active==master)printedFields=defaults;});
            }catch(IOException|RuntimeException e){diagnostics.record("WARN","workshop-fields",e.getMessage(),e);}
            Map<Long,String> names=new HashMap<>();
            for(long id:original.cardKeys.keySet())names.put(id,original.name(id));
            MasterTable replay=new MasterTable(active.bytes);
            JSONObject journal=editJournal().read();
            int baseCount=EditJournal.replay(journal,replay,original);
            boolean leaderLost=false;
            try{leaderLost=!Arrays.equals(active.bytes,replayLeaders(active.bytes,journal,false));}
            catch(Exception e){diagnostics.record("WARN","leader-replay",e.getMessage(),e);}
            Set<Long> lostHomes=findPendingHomes(journal,backup);
            boolean lost=!lostHomes.isEmpty()||leaderLost||baseCount>0&&(replay.labelsEdited()||replay.fieldsEdited());
            AppliedResources.Changes check=new AppliedResources.Changes();
            try{
                JSONObject index=new AppliedResources(channelFiles()).index();
                for(Iterator<String> it=index.keys();it.hasNext();){
                    String name=it.next();
                    JSONObject row=index.getJSONObject(name);
                    Asset current=assets.get(name);
                    check.inspect(row,active.modOwner(row.getLong("owner")),current==null?null:current.hash,current==null?0:current.seed);
                }
            }catch(Exception e){diagnostics.record("WARN","catalog","模组资源索引比对未完成",e);}
            String review=check.summary(names);
            String reviewKey="modCatalogNotice"+channelCacheTag();
            String stamp=loadedResourceIndex+"/"+check.owners.hashCode()+"/"+check.changed+"/"+check.missing;
            boolean newlyChanged=!review.isEmpty()&&!stamp.equals(prefs().getString(reviewKey,""));
            String key="lastCatalog"+channelCacheTag();
            boolean changed=!hash.equals(prefs().getString(key,hash));
            prefs().edit().putString(key,hash).apply();
            runOnUiThread(()->{
                if(active!=master)return;
                printedNames=names;
                pendingHomes=lostHomes;
                workshopInventory.clear();
                if(!dirty&&!busy){if(screen.equals("cards"))render();else if(screen.equals("mods"))modPage();}
                if(review.isEmpty())prefs().edit().remove(reviewKey).apply();
                if(lost||changed||newlyChanged){
                    String message=lost?(lostHomes.isEmpty()?"部分本地修改需要恢复。":lostHomes.size()+" 个主界面需要核对画面、预览图或点击语音。")+"一键恢复会重新应用已保存的修改，保留游戏新增内容。请先关闭游戏，也可以稍后从设置恢复。":"";
                    if((changed||newlyChanged)&&!review.isEmpty()){
                        message+=(message.isEmpty()?"":"\n\n")+review;
                        diagnostics.record("WARN","catalog",review,null);
                        prefs().edit().putString(reviewKey,stamp).apply();
                    }
                    AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle(changed||newlyChanged?"检测到游戏资源变动":"有待同步的修改")
                      .setMessage(message.isEmpty()?"游戏资源索引已更新，未发现需要恢复的修改。":message);
                    if(lost)dialog.setPositiveButton("一键恢复",(d,n)->applyMasterRecovery());
                    dialog.setNegativeButton(lost?"稍后":"知道了",null).show();
                }
            });
        }catch(Exception e){diagnostics.record("WARN","catalog","资源比对失败",e);}});
    }
    private android.os.IBinder gameReader;
    private ProgressDialog loading;
    private Dialog guideDialog;
    private Diagnostics diagnostics;
    private Uri lastConfigurationExport;
    private CardBackups persistentBackups;
    private final Set<Long> appliedOwners=new HashSet<>();
    private void refreshAppliedOwners(){
        workshopInventory.clear();
        appliedOwners.clear();try{JSONObject index=new AppliedResources(channelFiles()).index();for(Iterator<String> it=index.keys();it.hasNext();){long owner=Long.parseLong(index.getJSONObject(it.next()).getString("owner"));if(owner>0)appliedOwners.add(owner);}JSONObject names=editJournal().read().optJSONObject("names");if(names!=null)for(Iterator<String> it=names.keys();it.hasNext();)appliedOwners.add(Long.parseLong(it.next()));}catch(Exception e){if(diagnostics!=null)diagnostics.record("WARN","config",e.getMessage(),e);}
    }
    private void invalidateTextures(Collection<String> hashes){File[] files=getCacheDir().listFiles();if(files==null)return;for(File file:files)for(String hash:hashes)if(file.getName().startsWith("web-thumb-"+channelCacheTag()+hash+"-")||file.getName().startsWith("thumb-"+channelCacheTag()+hash+"-")){file.delete();break;}}
    private String channelCacheTag(){return sourceTree==null?"":GameDirectories.tag(sourceTree.getPath());}
    private boolean globalGame(){return sourceTree!=null&&GameDirectories.global(sourceTree.getPath());}
    private File channelFiles(){
        File root=GameDirectories.stateDirectory(getFilesDir(),sourceTree==null?null:sourceTree.getPath());
        if(!root.isDirectory()&&!root.mkdirs())throw new IllegalStateException("无法创建当前渠道的数据目录");
        return root;
    }
    private EditJournal editJournal(){return new EditJournal(channelFiles());}
    private Runnable afterShizuku;
    private boolean readerBinding;
    private String diagnosticDescription="";
    private final rikka.shizuku.Shizuku.OnBinderReceivedListener binderReady=()->{
        if(master==null&&afterShizuku==null&&!this.busy&&!readerBinding&&!prefs().getString("source","").isEmpty())reloadGame();
    };
    private static final String GAME_DIRECTORY=GameDirectories.OFFICIAL;
    private final rikka.shizuku.Shizuku.UserServiceArgs readerArgs=new rikka.shizuku.Shizuku.UserServiceArgs(
        new ComponentName("com.atelier.android",GameReadService.class.getName())).daemon(false).processNameSuffix("game_reader").version(9);
    private final android.os.Handler lookupUi=new android.os.Handler(android.os.Looper.getMainLooper());
    private ServiceConnection readerConnection;
    private ProgressDialog lookupProgress;
    private int scanToken;
    private boolean scanning;
    private void lookupMessage(String message){
        if(lookupProgress==null){
            lookupProgress=new ProgressDialog(this);
            lookupProgress.setIndeterminate(true);
            lookupProgress.setCancelable(false);
        }
        lookupProgress.setMessage(message);
        if(!lookupProgress.isShowing())lookupProgress.show();
    }
    private void closeLookup(){
        lookupUi.removeCallbacksAndMessages(null);
        if(lookupProgress!=null){lookupProgress.dismiss();lookupProgress=null;}
    }
    private void detachReader(){
        ServiceConnection old=readerConnection;
        readerConnection=null;readerBinding=false;gameReader=null;
        if(old!=null)try{rikka.shizuku.Shizuku.unbindUserService(readerArgs,old,false);}catch(Exception ignored){}
    }
    private void lookupFailed(Exception e){
        closeLookup();afterShizuku=null;
        if(scanning){scanning=false;scanToken++;busy=false;updateControls();}
        detachReader();
        if(!isFinishing()&&!isDestroyed())error(e);
    }
    private void readerReady(){
        readerBinding=false;closeLookup();
        diagnostics.record("INFO","shizuku","读取服务已连接",null);
        Runnable next=afterShizuku;afterShizuku=null;
        if(next!=null)next.run();
    }
    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuPermission=(code,result)->{
        if(code!=410||readerBinding||afterShizuku==null)return;
        if(result==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();
        else lookupFailed(new IOException("未获得 Shizuku 授权，尚未读取游戏目录"));
    };
    private void bindGameReader(){
        if(readerBinding)return;
        if(gameReader!=null&&gameReader.isBinderAlive()){readerReady();return;}
        detachReader();readerBinding=true;
        if(lookupProgress!=null)lookupMessage("正在连接 Shizuku 读取服务…");
        lookupUi.removeCallbacksAndMessages(null);
        readerConnection=new ServiceConnection(){
            public void onServiceConnected(ComponentName name,android.os.IBinder binder){
                if(readerConnection!=this||!readerBinding)return;
                if(binder==null||!binder.isBinderAlive()){onServiceDisconnected(name);return;}
                gameReader=binder;readerReady();
            }
            public void onServiceDisconnected(ComponentName name){
                if(readerConnection!=this)return;
                diagnostics.record("WARN","shizuku","读取服务断开",null);
                if(readerBinding||scanning)lookupFailed(new IOException("读取服务已断开，请重新点击自动查找。"));
                else detachReader();
            }
        };
        lookupUi.postDelayed(()->{if(readerBinding)lookupFailed(new IOException("连接读取服务超时。请确认 Shizuku 已授权影之工坊，重新点击自动查找。若仍超时，请重启 Shizuku。"));},12000);
        try{rikka.shizuku.Shizuku.bindUserService(readerArgs,readerConnection);}
        catch(Exception e){lookupFailed(e);}
    }
    private void reloadGame(){
        Uri saved=sourceTree!=null?sourceTree:Uri.parse(prefs().getString("source",""));
        if(Uri.EMPTY.equals(saved)){autoGame();return;}
        if("content".equals(saved.getScheme())){if(canReadGame())load(saved);return;}
        try{
            String path=GameDirectories.manual(saved.getPath());
            withGameReader(()->selectGameDirectory(path));
        }catch(IOException e){error(e);}
    }
    private void gamePathDialog(boolean elevated){
        if(!canReadGame())return;
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(2);input.setMaxLines(5);input.setTextSize(15);
        input.setText(prefs().getString("gameDirectory",GAME_DIRECTORY));input.setSelectAllOnFocus(true);
        LinearLayout panel=stack();panel.setPadding(dp(20),dp(8),dp(20),0);
        panel.addView(text("请输入游戏 files 或 dat 目录的完整路径。",14));
        panel.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("手动输入游戏路径").setView(panel)
            .setNegativeButton("取消",null).setPositiveButton("读取",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                String path=GameDirectories.manual(input.getText().toString());
                dialog.dismiss();
                if(elevated)withGameReader(()->selectGameDirectory(path));
                else if(canReadGame())load(Uri.fromFile(new File(path)));
            }catch(IOException e){input.setError(e.getMessage());input.requestFocus();}
        }));
        dialog.show();
    }
    private InputStream resourceInput(Uri tree,String relative)throws IOException{
        if("file".equals(tree.getScheme())){
            File file=new File(Objects.requireNonNull(tree.getPath()),relative);
            try{return new FileInputStream(file);}
            catch(IOException|SecurityException direct){
                if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("无法直接读取游戏资源。请在设置中选择 Shizuku 读取并授权。",direct);
            }
            android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
            try{
                data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(file.getPath());
                if(!gameReader.transact(1,data,reply,0))throw new IOException("Shizuku 资源读取服务不兼容");
                reply.readException();
                android.os.ParcelFileDescriptor fd=android.os.ParcelFileDescriptor.CREATOR.createFromParcel(reply);
                return new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
            }catch(Exception e){throw new IOException("无法读取 "+relative+"："+e.getMessage(),e);}
            finally{data.recycle();reply.recycle();}
        }
        String parent=DocumentsContract.getTreeDocumentId(tree);Uri doc=null;
        for(String part:relative.split("/")){doc=child(tree,parent,part);parent=DocumentsContract.getDocumentId(doc);}
        return getContentResolver().openInputStream(doc);
    }

    static native boolean decodeWem(String source,String books,String output);
    private Asset voiceAsset;
    private int voiceIndex;
    private android.media.MediaPlayer player;
    private File playing;
    private void stopAudio(){
        if(player!=null){player.release();player=null;}
        if(playing!=null){playing.delete();playing=null;}
    }
    @Override protected void onStart(){super.onStart();if(diagnostics!=null)diagnostics.foreground(true);}
    @Override protected void onResume(){super.onResume();if(home!=null&&!inWorkspace)home.onResume();if(libraryWeb!=null)libraryWeb.onResume();}
    @Override protected void onPause(){if(home!=null)home.onPause();if(libraryWeb!=null)libraryWeb.onPause();super.onPause();}
    @Override protected void onStop(){if(diagnostics!=null)diagnostics.foreground(false);super.onStop();stopAudio();}
    // Keep nonstandard mod containers read-only. Never feed a fallback picture into writes.
    private android.graphics.Bitmap previewBitmap(Asset asset,boolean original)throws Exception{
        return previewBitmap(asset,original,false);
    }
    private android.graphics.Bitmap previewBitmap(Asset asset,boolean original,boolean installed)throws Exception{
        byte[] raw=original?originalResource(asset.path):installed?readAsset(asset):current(asset);
        if(raw.length<8)throw new IOException("贴图文件不完整");
        if(raw[0]!='U'||raw[1]!='n'){
            android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
            if(options.outWidth<1||options.outHeight<1||(long)options.outWidth*options.outHeight>64000000)
                throw new IOException("无法识别 MOD 图片");
            options.inJustDecodeBounds=false;options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>2048)options.inSampleSize*=2;
            android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
            if(image==null)throw new IOException("MOD 图片不完整");
            return image;
        }
        byte[] key=assetKey();
        TextureBundle.crypt(raw,key,asset.seed);
        TextureBundle texture;
        try{texture=new TextureBundle(raw,asset.texture());}
        catch(IOException|RuntimeException first){
            TextureBundle.crypt(raw,key,asset.seed);
            try{texture=new TextureBundle(raw,asset.texture());}
            catch(IOException|RuntimeException second){first.addSuppressed(second);throw first;}
        }
        return texture.bitmap();
    }
    private WebResourceResponse workshopLayers(Asset back,boolean original)throws Exception{
        if(!back.path.startsWith(WorkshopDisplay.FACE)||!back.path.endsWith("_back"))throw new IOException("分层卡面路径无效");
        Asset front=assets.get(back.path.substring(0,back.path.length()-5)+"_front");
        if(front==null)throw new IOException("缺少卡面前景");
        Bitmap image=null;
        android.graphics.Canvas canvas=null;
        android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        try{
            for(Asset layer:new Asset[]{back,front}){
                Bitmap raw=previewBitmap(layer,original);
                try{
                    if(image==null){
                        double scale=Math.min(512d/raw.getWidth(),1024d/raw.getHeight());
                        image=Bitmap.createBitmap(Math.max(1,(int)Math.round(raw.getWidth()*scale)),
                            Math.max(1,(int)Math.round(raw.getHeight()*scale)),Bitmap.Config.ARGB_8888);
                        canvas=new android.graphics.Canvas(image);
                    }
                    canvas.drawBitmap(raw,null,new android.graphics.Rect(0,0,image.getWidth(),image.getHeight()),paint);
                }finally{raw.recycle();}
            }
            ByteArrayOutputStream png=new ByteArrayOutputStream();
            if(!image.compress(Bitmap.CompressFormat.PNG,100,png))throw new IOException("合成卡面预览失败");
            return webThumbnail(new ByteArrayInputStream(png.toByteArray()));
        }finally{if(image!=null)image.recycle();}
    }
    private static WebResourceResponse webThumbnail(InputStream stream){
        WebResourceResponse response=new WebResourceResponse("image/png",null,stream);
        Map<String,String> headers=new HashMap<>();
        headers.put("Access-Control-Allow-Origin","*");
        headers.put("Cache-Control","no-store");
        response.setResponseHeaders(headers);
        return response;
    }
    private byte[] current(Asset asset)throws IOException{
        File file=staged.get(asset.hash);
        return file==null?readAsset(asset):java.nio.file.Files.readAllBytes(file.toPath());
    }
    private Asset voiceAsset(long card){
        String id=master.voices.get(card);
        return voiceForId(id==null||id.isEmpty()?"dx_"+card:id);
    }
    private Asset voiceForId(String id){
        if(id==null||id.isEmpty())return null;
        String prefix="sound/Android/d/Japanese(JP)/";
        Asset pack=assets.get(prefix+id+".pck");
        return pack==null?assets.get(prefix+"dx_"+id+".pck"):pack;
    }
    private Map<String,Asset> cardVoices(long card) {
        Map<String,Asset> result=new LinkedHashMap<>();
        String base=master.artwork.get(card);
        for(CardArtTargets.Target target:cardArtwork(card).values()){
            if(target.state!=0)continue;
            result.put(target.art,target.art.equals(base)?voiceAsset(card):voiceForId(master.artVoices.get(target.art)));
        }
        return result;
    }
    private void selectVoice(Asset asset){
        if(busy)return;
        busy=true;updateControls();
        worker.execute(()->{
            try{
                VoiceBank bank=new VoiceBank(current(asset));
                if(bank.clips.isEmpty())throw new IOException("此语音包中没有独立 WEM 音轨");
                String[] titles=new String[bank.clips.size()];
                for(int i=0;i<titles.length;i++)titles[i]="语音 "+(i+1)+" · "+bank.clips.get(i).id;
                runOnUiThread(()->{busy=false;updateControls();
                    new AlertDialog.Builder(this).setTitle("动作语音").setItems(titles,(d,n)->{
                        voiceAsset=asset;voiceIndex=n;
                        new AlertDialog.Builder(this).setTitle(titles[n]).setItems(new String[]{"试听","替换音频 / WEM"},(dlg,action)->{
                            if(action==0)playClip(bank.clip(n));else{
                                selectFile("*/*",VOICE);
                            }
                        }).setNegativeButton("取消",null).show();
                    }).setNegativeButton("关闭",null).show();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private void playClip(byte[] wem){
        stopAudio();busy=true;updateControls();
        worker.execute(()->{
            File source=null,ogg=null;
            try{
                System.loadLibrary("atelier_voice");
                File books=new File(getCacheDir(),"packed_codebooks_aoTuV_603.bin");
                try(InputStream in=getAssets().open(books.getName());OutputStream out=new FileOutputStream(books)){copy(in,out);}
                source=File.createTempFile("clip-",".wem",getCacheDir());ogg=File.createTempFile("clip-",".ogg",getCacheDir());
                java.nio.file.Files.write(source.toPath(),wem);
                if(!decodeWem(source.toString(),books.toString(),ogg.toString()))throw new IOException("无法解码此音轨");
                File result=ogg;
                runOnUiThread(()->{
                    busy=false;updateControls();if(!inWorkspace||isFinishing()){result.delete();return;}
                    try{
                        stopAudio();playing=result;player=new android.media.MediaPlayer();player.setDataSource(result.getPath());
                        player.setOnPreparedListener(android.media.MediaPlayer::start);
                        player.setOnCompletionListener(mp->stopAudio());
                        player.setOnErrorListener((mp,a,b)->{stopAudio();error(new IOException("系统播放器无法播放此音轨"));return true;});
                        player.prepareAsync();
                    }catch(Exception e){stopAudio();error(e);}
                });
            }catch(Exception|UnsatisfiedLinkError e){if(ogg!=null)ogg.delete();runOnUiThread(()->{busy=false;updateControls();error(new IOException(e));});}
            finally{if(source!=null)source.delete();}
        });
    }
    private void stageVoice(Uri file){stageVoice(file,100);}
    private void stageVoice(Uri file,int percent){
        if(busy||voiceAsset==null)return;
        Asset asset=voiceAsset;int n=voiceIndex;long owner=selected;
        WebView page=libraryWeb;
        LibraryBridge bridge=activeBridge;
        VoiceBank captured=bridge!=null&&bridge.editingVoice==asset?bridge.voiceSource:null;
        if(file==null&&captured==null)return;
        busy=true;updateControls();
        worker.execute(()->{
            File draft=null;
            try{
                VoiceBank bank=new VoiceBank(current(asset));
                // Keep the unamplified source for repeat adjustments, including recovery from mute.
                byte[] base=file==null?captured.clip(n):bank.clip(n);
                byte[] replacement=AudioEncoder.replacement(this,file,base,percent);
                VoiceBank refreshed=file!=null&&captured!=null
                    ?new VoiceBank(captured.replace(n,replacement)):null;
                byte[] next=bank.replace(n,replacement);
                draft=File.createTempFile("voice-",".pck",getCacheDir());java.nio.file.Files.write(draft.toPath(),next);
                File ready=draft;
                runOnUiThread(()->{
                    stagedVoiceOwners.put(asset.hash,owner);
                    File last=staged.put(asset.hash,ready);if(last!=null)last.delete();
                    busy=false;
                    boolean live=page!=null&&page==libraryWeb&&owner==selected&&bridge!=null&&asset==bridge.editingVoice&&bridge.voiceSource!=null;
                    if(live&&refreshed!=null)bridge.voiceSource=refreshed;
                    recordFieldChange(owner,!live);
                    if(live)page.evaluateJavascript("voiceSaved("+n+","+percent+","+(file!=null)+")",null);
                });
            }catch(Exception|UnsatisfiedLinkError e){if(draft!=null)draft.delete();runOnUiThread(()->{
                busy=false;updateControls();
                if(page!=null&&page==libraryWeb&&bridge!=null&&asset==bridge.editingVoice)page.evaluateJavascript("voiceFailed("+n+")",null);
                error(new IOException(e));
            });}
        });
    }
    private Uri sourceTree;
    private String loadedResourceIndex;
    private Asset pickingAsset;
    private final Map<String,Asset> assets=new HashMap<>();
    private final Map<String,List<String>> resourceDependencies=new HashMap<>();
    private long selectedHome;
    private int selectedStage;
    private StageResources.Ref cachedSkyShader;
    private String cachedSkyHash="";
    private final Map<String,Long> stagedVoiceOwners=new HashMap<>();
    private final Map<String,File> staged=new LinkedHashMap<>();
    private static class Asset extends LeaderEngine.Entry {
        Asset(String path,String hash,long seed){super(path,hash,seed);}
        String texture(){return path.substring(path.lastIndexOf('/')+1);}
    }
    private InputStream assetInput(Asset asset)throws IOException{
        return resourceInput(sourceTree,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash);
    }
    private boolean unchangedAsset(Asset asset,byte[] baseline)throws IOException{
        try(InputStream in=assetInput(asset)){
            byte[] buffer=new byte[64*1024];
            int at=0;
            for(int n;(n=in.read(buffer))!=-1;){
                if(n>baseline.length-at)return false;
                for(int j=0;j<n;j++)if(buffer[j]!=baseline[at++])return false;
            }
            return at==baseline.length;
        }
    }
    private byte[] readAsset(Asset asset)throws IOException{
        try(InputStream in=assetInput(asset)){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy(in,bytes);return bytes.toByteArray();
        }
    }
    private byte[] assetKey()throws IOException{
        try(InputStream in=getAssets().open("bundle.bin")){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy(in,bytes);return bytes.toByteArray();
        }
    }
    private void chooseTexture(){
        if(busy)return;
        String base=master.artwork.get(selected);
        if(base==null)return;
        List<Asset> choices=new ArrayList<>();
        List<String> labels=new ArrayList<>();
        String prefix=base.endsWith("00")?base.substring(0,base.length()-2):null;
        Set<String> numbers=new TreeSet<>();numbers.add(base);
        String evo=evolvedArt(selected);
        if(evo!=null)numbers.add(evo);
        if(prefix!=null){
            for(String path:assets.keySet()){
                String start="Card/Header/log_"+prefix;
                if(path.startsWith(start)&&path.substring(start.length()).matches("[0-9]{2}"))numbers.add(path.substring("Card/Header/log_".length()));
            }
        }
        for(String number:numbers){
            String title=number.equals(base)?"进化前":number.equals(evo)||prefix!=null&&number.equals(prefix+"01")?"进化后":"异画 "+number.substring(Math.max(0,number.length()-2));
            String[] paths={"Assets/_Wizard2Resources/Card/Textures/"+number,"Card/Header/log_"+number};
            String[] kinds={"卡面","横幅"};
            for(int i=0;i<paths.length;i++)if(assets.containsKey(paths[i])){
                choices.add(assets.get(paths[i]));labels.add(title+" · "+kinds[i]);
            }
        }
        for(Map.Entry<String,String> icon:cardSymbols(selected,cardArtwork(selected)).entrySet()){
            choices.add(assets.get(icon.getKey()));labels.add(icon.getValue());
        }
        if(choices.isEmpty()){error(new IOException("此卡没有可独立替换的贴图"));return;}
        new AlertDialog.Builder(this).setTitle("选择要替换的贴图").setItems(labels.toArray(new String[0]),(dialog,which)->{
            previewTexture(choices.get(which),labels.get(which));
        }).setNegativeButton("取消",null).show();
    }
    private void previewTexture(Asset asset,String title){
        if(busy)return;
        busy=true;updateControls();File draft=staged.get(asset.hash);
        worker.execute(()->{
            try{
                byte[] data=draft==null?readAsset(asset):java.nio.file.Files.readAllBytes(draft.toPath());
                TextureBundle.crypt(data,assetKey(),asset.seed);
                TextureBundle texture=new TextureBundle(data,asset.texture());
                runOnUiThread(()->{
                    busy=false;updateControls();if(isFinishing()||!inWorkspace)return;
                    float aspect=asset.path.startsWith("Battle/")?740f/416:asset.path.startsWith("Card/Header/")?5f:(asset.path.startsWith("Card/IconCrest/")||asset.path.startsWith("UI/Emblem/"))?1f:.828f;
                    LinearLayout panel=stack();
                    TextView message=text("",14);
                    TextureView preview=new TextureView(this,texture,aspect,message::setText);
                    int h=Math.min(dp(420),(int)(getResources().getDisplayMetrics().heightPixels*.48));
                    panel.addView(preview,new LinearLayout.LayoutParams(-1,h));panel.addView(message);
                    AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setView(panel)
                        .setPositiveButton("选择图片",(d,w)->{
                            pickingAsset=asset;selectFile("image/*",IMAGE);
                        }).setNegativeButton("关闭",null).create();
                    if(!asset.path.startsWith("Assets/")&&!asset.path.startsWith("Battle/"))dialog.setButton(AlertDialog.BUTTON_NEUTRAL,"使用卡面",(d,w)->chooseCropSource(asset));
                    dialog.setOnDismissListener(d->preview.onPause());dialog.show();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private byte[] packBitmap(android.graphics.Bitmap src,TextureBundle bundle,byte[] key,Asset asset)throws IOException{
                android.graphics.Bitmap scaled=android.graphics.Bitmap.createScaledBitmap(src,bundle.width,bundle.height,true);
                byte[] rgba=new byte[bundle.width*bundle.height*4];int[] row=new int[bundle.width];int pos=0;
                for(int y=bundle.height-1;y>=0;y--){
                    scaled.getPixels(row,0,bundle.width,0,y,bundle.width,1);
                    for(int color:row){rgba[pos++]=(byte)(color>>>16);rgba[pos++]=(byte)(color>>>8);rgba[pos++]=(byte)color;rgba[pos++]=(byte)(color>>>24);}
                }
                if(scaled!=src)scaled.recycle();byte[] packed=bundle.replace(rgba);TextureBundle.crypt(packed,key,asset.seed);
                return packed;
    }
    private void chooseCropSource(Asset target){
        String base=master.artwork.get(selected);if(base==null)return;
        String code=target.texture().replaceFirst("^(log_|CRT_|utx_tex_em_)","");
        List<Asset> faces=new ArrayList<>();
        if(target.path.startsWith("Card/Header/")){
            Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+code);if(face!=null)faces.add(face);
        }else{
            CardArtTargets.Target printing=cardArtwork(selected).get(code);
            String group=printing!=null?printing.before:code.matches("[0-9]+")&&code.length()>=2?code:base;
            Asset before=assets.get("Assets/_Wizard2Resources/Card/Textures/"+group);if(before!=null)faces.add(before);
            if(master.types.getOrDefault(selected,0)==1){
                String after=group.equals(base)?master.artwork.get(master.evolved.get(selected)):null;
                if(after==null||after.equals(group))after=String.format(Locale.ROOT,"%0"+group.length()+"d",Long.parseLong(group)+1);
                Asset evolved=assets.get("Assets/_Wizard2Resources/Card/Textures/"+after);if(evolved!=null)faces.add(evolved);
            }
        }
        if(faces.isEmpty()){error(new IOException("资源目录缺少对应卡面"));return;}
        if(faces.size()==1)openCrop(target,faces.get(0),null);
        else new AlertDialog.Builder(this).setTitle("使用卡面").setItems(new String[]{"进化前","进化后"},(d,n)->openCrop(target,faces.get(n),null)).setNegativeButton("取消",null).show();
    }
    private void stageImage(Uri uri){
        Asset asset=pickingAsset;pickingAsset=null;if(asset!=null)openCrop(asset,null,uri);
    }
    private void openCrop(Asset asset,Asset face,Uri uri){
        if(busy)return;
        long card=asset.path.startsWith("Battle/")?0:selected;busy=true;updateControls();
        worker.execute(()->{
            try{
                byte[] key=assetKey();
                TextureBundle bundle=texture(asset,key);
                android.graphics.Bitmap src;
                if(face!=null)src=texture(face,key).bitmap();
                else{
                    android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
                    try(InputStream in=getContentResolver().openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,opts);}
                    if(opts.outWidth<=0||opts.outHeight<=0)throw new IOException("无法读取图片");
                    opts.inJustDecodeBounds=false;opts.inSampleSize=1;
                    while(opts.outWidth/opts.inSampleSize>4096||opts.outHeight/opts.inSampleSize>4096)opts.inSampleSize*=2;
                    try(InputStream in=getContentResolver().openInputStream(uri)){src=android.graphics.BitmapFactory.decodeStream(in,null,opts);}
                }
                if(src==null)throw new IOException("无法解码图片");
                Map<String,CardArtTargets.Target> targets=card>0&&asset.path.startsWith(CardArtTargets.FACE)
                    ?cardArtwork(card):Collections.emptyMap();
                CardArtTargets.Target target=targets.get(asset.texture());
                List<CardArtTargets.Target> peers=CardArtTargets.peers(targets,assets.keySet(),asset.texture());
                boolean full=asset.path.startsWith("Assets/")||asset.path.startsWith("Battle/");
                android.graphics.Bitmap mask=null;
                if(!full){
                    byte[] raw=readAsset(asset);TextureBundle.crypt(raw,key,asset.seed);mask=new TextureBundle(raw,asset.texture()).bitmap();
                }
                android.graphics.Bitmap originalMask=mask;
                runOnUiThread(()->{
                    busy=false;updateControls();
                    ArtCropView crop=new ArtCropView(this,src,originalMask,full?(asset.path.startsWith("Battle/")?740f/416:.828f):asset.path.startsWith("Card/Header/")?5f:1f,face==null?(float)src.getWidth()/src.getHeight():.828f);
                    LinearLayout panel=stack();
                    panel.addView(crop,new LinearLayout.LayoutParams(-1,Math.min(dp(400),(int)(getResources().getDisplayMetrics().heightPixels*.43))));
                    SeekBar zoom=new SeekBar(this);zoom.setMax(350);zoom.setProgress(50);panel.addView(zoom);
                    zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                        public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
                        public void onProgressChanged(SeekBar b,int value,boolean user){crop.setZoom(.5f+value/100f);}
                    });
                    panel.addView(button("重置位置",()->{crop.reset();zoom.setProgress(50);}));
                    CheckBox sync=new CheckBox(this);
                    if(!peers.isEmpty()){
                        String label=peers.size()==1?peers.get(0).label:
                            "其余 "+peers.size()+" 张"+(master.types.getOrDefault(card,0)==1?(target.state==1?"进化后":"进化前"):"")+"卡面";
                        sync.setText("同步卡图到"+label);
                        sync.setChecked(false);
                        panel.addView(sync);
                    }
                    new AlertDialog.Builder(this).setTitle(target==null?"调整取景":target.label+" · 调整取景").setView(panel).setNegativeButton("取消",null)
                        .setPositiveButton("确定",(d,w)->{
                            boolean together=sync.isChecked();
                            android.graphics.Bitmap result=crop.result(bundle.width,bundle.height);
                            busy=true;updateControls();worker.execute(()->{
                                Map<String,File> batch=new LinkedHashMap<>();
                                try{
                                    stageCropFile(batch,asset,packBitmap(result,bundle,key,asset));
                                    syncLayerCopies(asset,result,key,batch);
                                    if(together)for(CardArtTargets.Target peer:peers){
                                        Asset other=assets.get(CardArtTargets.FACE+peer.art);
                                        stageCropFile(batch,other,packBitmap(result,texture(other,key),key,other));
                                    }
                                    finishCrop(card,batch,target!=null&&syncCroppedFoils(card,targets,batch));
                                }catch(Exception|OutOfMemoryError e){
                                    cancelCrop(batch,e);
                                }finally{result.recycle();}
                            });
                        }).setOnDismissListener(d->{src.recycle();if(originalMask!=null)originalMask.recycle();}).show();
                });
            }catch(Exception|UnsatisfiedLinkError e){runOnUiThread(()->{busy=false;updateControls();error(new IOException(e));});}
        });
    }
    private void stageCropFile(Map<String,File> batch,Asset asset,byte[] data)throws IOException{
        if(batch.containsKey(asset.hash))throw new IOException("画版共享同一资源，已取消，请单独替换");
        File file=File.createTempFile("mod-",".dat",getCacheDir());
        batch.put(asset.hash,file);
        java.nio.file.Files.write(file.toPath(),data);
    }
    private void finishCrop(long card,Map<String,File> batch,boolean warn){
        runOnUiThread(()->{
            for(Map.Entry<String,File> entry:batch.entrySet()){
                File last=staged.put(entry.getKey(),entry.getValue());
                if(last!=null)last.delete();
            }
            busy=false;recordFieldChange(card);
            if(warn)Toast.makeText(this,"部分闪卡无法同步，已保留原效果。请检查闪卡预览。",Toast.LENGTH_LONG).show();
        });
    }
    private void cancelCrop(Map<String,File> batch,Throwable e){
        for(File file:batch.values())file.delete();
        Exception failure=e instanceof Exception?(Exception)e:new IOException("内存不足，未更改草稿。请分开替换卡图。",e);
        runOnUiThread(()->{busy=false;updateControls();error(failure);});
    }
    private void copyCurrentArt(String cardId,String art){
        long card=selected;
        if(busy||master==null||card<=0||!Long.toString(card).equals(cardId))return;
        Map<String,CardArtTargets.Target> targets=cardArtwork(card);
        List<CardArtTargets.Target> peers=CardArtTargets.peers(targets,assets.keySet(),art);
        if(peers.isEmpty())return;
        Asset source=assets.get(CardArtTargets.FACE+art);
        StringBuilder prompt=new StringBuilder("将").append(targets.get(art).label).append("的当前卡图复制到以下画版：\n");
        for(CardArtTargets.Target peer:peers)prompt.append("\n").append(peer.label).append("（").append(peer.art).append("）");
        prompt.append("\n\n将替换这些卡图的草稿，保留各自的横幅、取景和闪卡特效。写入后才会影响游戏。");
        new AlertDialog.Builder(this).setTitle("同步当前卡图").setMessage(prompt.toString()).setNegativeButton("取消",null)
            .setPositiveButton("加入草稿",(d,w)->{
                if(busy||card!=selected||source!=assets.get(source.path))return;
                busy=true;updateControls();
                worker.execute(()->{
                    Map<String,File> batch=new LinkedHashMap<>();
                    try{
                        byte[] key=assetKey();
                        TextureBundle donor=texture(source,key);
                        for(CardArtTargets.Target peer:peers){
                            Asset other=assets.get(CardArtTargets.FACE+peer.art);
                            if(source.hash.equals(other.hash))throw new IOException("来源和目标共享同一卡图，已取消同步");
                            byte[] packed=texture(other,key).transplant(donor);
                            TextureBundle.crypt(packed,key,other.seed);
                            stageCropFile(batch,other,packed);
                        }
                        finishCrop(card,batch,syncCroppedFoils(card,targets,batch));
                    }catch(Exception|OutOfMemoryError e){cancelCrop(batch,e);}
                });
            }).show();
    }
    // Only rebind effects authored by the workshop. Official and third-party premium
    // prints may intentionally use a different illustration, even for the same card ID.
    private boolean syncCroppedFoils(long card,Map<String,CardArtTargets.Target> targets,Map<String,File> batch)throws Exception{
        boolean warn=false;
        JSONObject active=new AppliedResources(channelFiles()).index();
        CardBackups backups=cardBackups();
        Map<String,String> premiumOwners=WorkshopFoilSync.materialOwners(targets.keySet(),this::premiumMaterial);
        for(String art:targets.keySet()){
            Asset face=assets.get(CardArtTargets.FACE+art);
            if(face==null||!batch.containsKey(face.hash)||!CardArtTargets.independent(assets.keySet(),art))continue;
            String high=premiumMaterial(art);
            if(!art.equals(premiumOwners.get(high))){warn=true;continue;}
            for(String name:new String[]{high,high.replace("Materials/","MaterialsLow/")}){
                Asset material=assets.get(name);
                if(material==null)continue;
                boolean draft=staged.containsKey(material.hash);
                JSONObject saved=active.optJSONObject(name);
                if(!draft&&saved==null)continue;
                byte[] raw=current(material);
                if(!draft){
                    if(master.modOwner(saved.optLong("owner",-1))!=master.modOwner(card)){warn=true;continue;}
                    CardShelf.Check check=CardShelf.inspect(name,saved,material.hash,material.seed,new ByteArrayInputStream(raw),backups);
                    if(check.detached)continue;
                }
                TextureBundle.crypt(raw,assetKey(),material.seed);
                FoilPreview model=new FoilPreview(raw);
                String mode=FoilRecipe.installed(model);
                TextureBundle edited=modifiedFoilFace(face,batch.get(face.hash));
                if(MaterialResources.followsFace(model,edited))continue;
                if(mode==null){warn=true;continue;}
                stageCropFile(batch,material,MaterialResources.custom(homeSource(),name,edited,new FoilRecipe(mode)));
            }
        }
        return warn;
    }
    private org.json.JSONArray changedAudio(String name,File after)throws Exception{
        Asset asset=assets.get(name);
        File before=cardBackups().originalFile(asset.hash);
        if(!before.isFile())throw new IOException("缺少原始语音备份："+name);
        org.json.JSONArray ids=new org.json.JSONArray();
        for(long id:VoiceBankFile.changes(before,after))ids.put(Long.toString(id));
        return ids;
    }
    private void recordApplied(AppliedResources store,String name,long seed,long owner,InputStream input)throws Exception{
        store.recordBatch(batch->recordApplied(store,batch,name,seed,owner,input,null));
        prefs().edit().putLong("modTime"+channelCacheTag()+owner,System.currentTimeMillis()).apply();
    }
    private void recordApplied(AppliedResources store,AppliedResources.Batch batch,String name,long seed,long owner,InputStream input,org.json.JSONArray media)throws Exception{
        Asset recorded=assets.get(name);
        JSONObject row=batch.record(name,seed,owner,input,recorded==null?null:recorded.hash);
        if(owner>0&&recorded!=null){
            CardBackups originals=cardBackups();
            if(originals.contains(recorded.hash))row.put("cardOriginal",PausedMods.digest(originals.open(recorded.hash)));
        }
        if(owner<0&&owner>-1000000000L&&HomeRecovery.sound(name,-owner)){
            CardBackups originals=cardBackups();
            if(recorded!=null&&originals.contains(recorded.hash))row.put("homeOriginal",PausedMods.digest(originals.open(recorded.hash)));
        }
        if(name.startsWith("sound/")){
            if(media==null)media=changedAudio(name,store.blob(row));
            row.put("media",media);
        }
    }
    private List<Asset> layerCopies(String name){
        List<Asset> copies=new ArrayList<>();if(!name.startsWith("Assets/_Wizard2Resources/Card/Textures/")||!name.endsWith("_front")&&!name.endsWith("_back"))return copies;
        for(Map.Entry<String,List<String>> entry:resourceDependencies.entrySet())if(entry.getKey().startsWith("Card/Materials/")&&entry.getValue().contains(name)){Asset low=assets.get("Card/MaterialsLow/"+entry.getKey().substring(entry.getKey().lastIndexOf('/')+1));if(low!=null)copies.add(low);}return copies;
    }
    private void syncLayerCopies(Asset source,android.graphics.Bitmap image,byte[] key,Map<String,File> batch)throws Exception{
        for(Asset low:layerCopies(source.path)){byte[] bytes=current(low);TextureBundle.crypt(bytes,key,low.seed);byte[] packed=LayerTextures.replace(bytes,source.texture(),image);TextureBundle.crypt(packed,key,low.seed);File file=File.createTempFile("layer-low-",".dat",getCacheDir());batch.put(low.hash,file);java.nio.file.Files.write(file.toPath(),packed);}
    }
    private String resourceHash="",lastQuery="";
    private long selected;
    private int page,cardType;
    private boolean modifiedOnly,alternateOnly;
    private final Map<String,SortedSet<String>> alternates=new HashMap<>();
    private void indexAlternates(){
        alternates.clear();
        for(String path:assets.keySet()){
            if(!path.startsWith("Card/Header/log_"))continue;
            String number=path.substring("Card/Header/log_".length());
            if(!number.matches("[0-9]{3,}"))continue;
            int suffix=Integer.parseInt(number.substring(number.length()-2));
            if(suffix<2||suffix%2!=0)continue;
            String prefix=number.substring(0,number.length()-2);
            if(!assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+number)&&!assets.containsKey("Card/Materials/"+number+"_M"))continue;
            String after=prefix+String.format(Locale.ROOT,"%02d",suffix+1);
            if(assets.containsKey("Card/Header/log_"+prefix+"01")&&(!assets.containsKey("Card/Header/log_"+after)
                ||(!assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+after)&&!assets.containsKey("Card/Materials/"+after+"_M"))))continue;
            alternates.computeIfAbsent(prefix+"00",k->new TreeSet<>()).add(number);
        }
    }
    private void indexStyleAlternates(){
        if(master==null)return;for(long card:master.styleArt.keySet()){String base=master.artwork.get(card);if(base==null)continue;for(String art:master.styleArt.get(card))if(!art.equals(base)&&(assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+art)||assets.containsKey("Card/Materials/"+art+"_M")))alternates.computeIfAbsent(base,k->new TreeSet<>()).add(art);}
    }
    private Map<String,Integer> symbolTypes(MasterTable data,long card){
        return CardArtTargets.symbolTypes(data.artwork.get(card),data.links.getOrDefault(card,Collections.emptySet()),data.types,data.artwork);
    }
    private Map<String,String> cardSymbols(long card,Map<String,CardArtTargets.Target> targets){
        return CardArtTargets.symbols(targets,symbolTypes(master,card),assets.keySet());
    }
    private Map<String,CardArtTargets.Target> cardArtwork(long card){
        return cardArtwork(master,card);
    }
    private Map<String,CardArtTargets.Target> cardArtwork(MasterTable data,long card){
        String base=data.artwork.get(card),evo=evolvedArt(data,card);
        boolean follower=data.types.getOrDefault(card,0)==1;
        if(follower&&evo==null&&base!=null&&base.endsWith("00")&&assets.containsKey("Card/Header/log_"+base.substring(0,base.length()-2)+"01"))
            evo=base.substring(0,base.length()-2)+"01";
        return CardArtTargets.collect(base,evo,follower,alternates.getOrDefault(base,Collections.emptySortedSet()),assets.keySet());
    }
    private String variantArt(long card,int group)throws IOException{
        String base=master.artwork.get(card);if(group==0)return base;String prefix=base.substring(0,base.length()-2);SortedSet<Integer> suffixes=new TreeSet<>();Set<String> known=new HashSet<>();known.add(base);int highest=0;
        for(String path:assets.keySet())if(path.startsWith("Card/Header/log_"+prefix)){String value=path.substring(("Card/Header/log_"+prefix).length());if(value.matches("[0-9]{2}"))suffixes.add(Integer.parseInt(value));}
        for(int n:suffixes)if(n>=2&&n%2==0&&(!suffixes.contains(1)||suffixes.contains(n+1))){String art=prefix+String.format(Locale.ROOT,"%02d",n);if(!assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+art)&&!assets.containsKey("Card/Materials/"+art+"_M"))continue;known.add(art);highest=Math.max(highest,n/2);if(group==n/2)return art;}
        for(String art:master.styleArt.getOrDefault(card,Collections.emptyList()))if(!known.contains(art)){known.add(art);if(++highest==group)return art;}throw new IOException("当前卡牌缺少异画组 "+group);
    }
    private String beforeArt(String art){
        if(master!=null&&master.types.getOrDefault(selected,0)==1){
            String base=master.artwork.get(selected);
            if(base!=null&&(base.equals(art)||art.equals(evolvedArt(selected))))return base;
        }
        if(master!=null)for(String candidate:master.styleArt.getOrDefault(selected,Collections.emptyList()))if(candidate.equals(art)||Long.toString(Long.parseLong(candidate)+1).equals(art))return candidate;
        return art.substring(0,art.length()-2)+String.format(Locale.ROOT,"%02d",Integer.parseInt(art.substring(art.length()-2))/2*2);
    }
    private String evolvedArt(long card){return evolvedArt(master,card);}
    private String evolvedArt(MasterTable data,long card){
        if(data.types.getOrDefault(card,0)!=1)return null;
        String art=data.artwork.get(card);
        if(art!=null&&art.endsWith("00")){
            String after=art.substring(0,art.length()-2)+"01";
            if(assets.containsKey(CardArtTargets.FACE+after)||assets.containsKey("Card/Materials/"+after+"_M")||
                assets.containsKey(CardArtTargets.FACE+after+"_front"))return after;
        }
        return data.artwork.get(data.evolved.get(card));
    }
    private void pickAlternate(long card){
        if(busy)return;
        String base=master.artwork.get(card);
        List<String> groups=new ArrayList<>(alternates.getOrDefault(base,new TreeSet<>()));if(groups.isEmpty())return;
        String[] titles=new String[groups.size()];
        for(int i=0;i<titles.length;i++)titles[i]="异画 · "+groups.get(i);
        if(groups.size()==1)checkAlternate(card,base,groups.get(0));
        else {
            ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);scroll.addView(list);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("选择异画").setView(scroll).setNegativeButton("取消",null).create();
            for(String art:groups){LinearLayout row=new LinearLayout(this);row.setPadding(dp(12),dp(8),dp(12),dp(8));android.widget.ImageView image=new android.widget.ImageView(this);image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);row.addView(image,new LinearLayout.LayoutParams(dp(110),dp(145)));row.addView(text(master.variantNames.getOrDefault(art,"异画"+(groups.indexOf(art)+1)),16));list.addView(row);row.setOnClickListener(v->{dialog.dismiss();checkAlternate(card,base,art);});
                worker.execute(()->{try{Asset a=assets.get("Assets/_Wizard2Resources/Card/Textures/"+art);if(a==null)a=assets.get("Card/Materials/"+art+"_M");android.graphics.Bitmap bitmap=texture(a,assetKey()).bitmap();runOnUiThread(()->image.setImageBitmap(bitmap));}catch(Exception e){diagnostics.record("WARN","alternate-preview",art,e);}});
            }dialog.show();
        }
    }
    private TextureBundle texture(Asset asset,byte[] key)throws IOException{
        byte[] data=current(asset);TextureBundle.crypt(data,key,asset.seed);return new TextureBundle(data,asset.texture());
    }
    private TextureBundle modifiedFoilFace(Asset face,File prepared)throws Exception{
        // A foil-only edit must keep the original illustration of a separate premium printing.
        if(prepared==null&&!staged.containsKey(face.hash)&&!cardBackups().contains(face.hash))return null;
        byte[] data=prepared==null?current(face):java.nio.file.Files.readAllBytes(prepared.toPath());
        if(Arrays.equals(data,originalResource(face.path)))return null;
        TextureBundle.crypt(data,assetKey(),face.seed);
        return new TextureBundle(data,face.texture());
    }
    private HomeResources.Source currentSource(){return new HomeResources.Source(){public byte[] original(String name)throws Exception{Asset a=assets.get(name);if(a==null)throw new IOException("缺少资源 "+name);return current(a);}public List<String> dependencies(String name){return resourceDependencies.getOrDefault(name,Collections.emptyList());}public long seed(String name)throws Exception{return assets.get(name).seed;}public byte[] key()throws Exception{return assetKey();}};}
    private FoilPreview foilModel(String art,String mode)throws Exception{
        String resource=mode.startsWith("common")?FoilPreview.COMMON:premiumMaterial(mode.matches("[0-9]{7,12}")?mode:art);
        HomeResources.Source source=mode.equals("current")?currentSource():homeSource();
        Asset asset=assets.get(resource);
        if(asset==null)throw new IOException("缺少该卡面的闪卡材质");
        if(mode.startsWith(FoilRecipe.PREFIX)){
            // The editor never writes to the game files while previewing.
            byte[] raw=MaterialResources.custom(source,resource,null,new FoilRecipe(mode));
            TextureBundle.crypt(raw,assetKey(),asset.seed);
            return new FoilPreview(raw);
        }
        byte[] bytes=MaterialResources.replacement(source,resource,resource,null);
        TextureBundle.crypt(bytes,assetKey(),asset.seed);
        FoilPreview model=new FoilPreview(bytes);
        if(mode.startsWith("common"))model.preset(mode);
        return model;
    }
    private void stageFoil(String art,String mode){
        diagnostics.record("INFO","foil","样式更改 art="+art+"; mode="+(mode.startsWith(FoilRecipe.PREFIX)?"custom":mode),null);
        if(busy)return;busy=true;long owner=selected;String recoveryServer=channelCacheTag();
        worker.execute(()->{Map<String,File> batch=new LinkedHashMap<>();try{
            FoilRecipe recipe=mode.startsWith(FoilRecipe.PREFIX)?new FoilRecipe(mode):null;
            if(recipe==null&&!mode.equals("original"))throw new IOException("闪卡样式无效");
            String target=premiumMaterial(art);Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+art);if(face==null)throw new IOException("此卡图没有独立主图，暂不可定制特效");
            TextureBundle edited=recipe==null?null:modifiedFoilFace(face,null);
            for(String quality:new String[]{"Card/Materials/","Card/MaterialsLow/"}){String name=quality+target.substring(target.lastIndexOf('/')+1);Asset asset=assets.get(name);if(asset==null)continue;byte[] bytes;
                if(mode.equals("original"))bytes=originalResource(name);
                else bytes=MaterialResources.custom(homeSource(),name,edited,recipe);
                File file=File.createTempFile("foil-edit-",".dat",getCacheDir());batch.put(asset.hash,file);java.nio.file.Files.write(file.toPath(),bytes);
            }
            if(batch.isEmpty())throw new IOException("没有可修改的闪卡材质");
            runOnUiThread(()->{
                for(Map.Entry<String,File> e:batch.entrySet()){File old=staged.put(e.getKey(),e.getValue());if(old!=null)old.delete();}
                busy=false;recordFieldChange(owner);
                if(recipe!=null)FoilPresets.clearRecovery(getFilesDir(),recoveryServer,owner,art);
            });
        }catch(Exception e){for(File f:batch.values())f.delete();runOnUiThread(()->{busy=false;error(e);});}});
    }

    private String premiumMaterial(String art){return premiumMaterial(master,art);}
    private static String premiumMaterial(MasterTable data,String art){
        return "Card/Materials/"+data.premiumArt.getOrDefault(art,Long.toString(Long.parseLong(art)+10))+"_M";
    }
    private boolean materialEffects(String name)throws Exception{Asset asset=assets.get(name);if(asset==null)return false;byte[] bytes=originalResource(name),key=assetKey();if(MaterialResources.hasEffect(bytes,key,asset.seed))return true;Asset common=assets.get(FoilPreview.COMMON);return common!=null&&!MaterialResources.shaderKey(bytes,key,asset.seed).equals(MaterialResources.shaderKey(originalResource(FoilPreview.COMMON),key,common.seed));}

    private void checkAlternate(long card,String base,String alternate){
        if(busy)return;busy=true;worker.execute(()->{try{
            boolean missing=false;int states=master.types.getOrDefault(card,0)==1?2:1;
            for(int i=0;i<states;i++){String src=Long.toString(Long.parseLong(alternate)+i),dst=Long.toString(Long.parseLong(base)+i);if(assets.containsKey(premiumMaterial(dst))&&!materialEffects(premiumMaterial(src)))missing=true;}
            final boolean ask=missing;runOnUiThread(()->{busy=false;if(ask)new AlertDialog.Builder(this).setTitle("此异画缺少专用闪卡特效").setMessage("缺少特效的卡面将保留当前闪卡效果，也可以在闪卡预览中自定义。").setPositiveButton("继续替换",(d,w)->stageAlternate(card,base,alternate)).setNegativeButton("取消",null).show();else stageAlternate(card,base,alternate);});
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private void stageAlternate(long card,String base,String alternate){
        busy=true;updateControls();worker.execute(()->{
            Map<String,File> batch=new LinkedHashMap<>();
            try{
                String prefix=base.substring(0,base.length()-2);
                String before=alternate;
                boolean follower=master.types.getOrDefault(card,0)==1;
                float[][] coords=new float[3][];
                if(follower)for(int i=0;i<3;i++){
                    master.field(card,i,false);coords[i]=master.resourceField(master.resourceForArt.getOrDefault(before,Long.valueOf(before)),i,false);
                    for(float v:coords[i])if(!Float.isFinite(v)||Math.abs(v)>10)throw new IOException("异画取景参数无效");
                    if(coords[i][0]<=0||coords[i][1]<=0)throw new IOException("异画取景范围无效");
                }
                byte[] key=assetKey();
                Map<String,String> symbols=cardSymbols(card,cardArtwork(card));
                for(int i=0;i<(follower?2:1);i++){
                    String src=i==0?alternate:Long.toString(Long.parseLong(alternate)+i);
                    String dst=prefix+String.format(Locale.ROOT,"%02d",i);
                    for(String part:new String[]{"Assets/_Wizard2Resources/Card/Textures/","Card/Header/log_",CardArtTargets.CREST}){
                        if(part.equals(CardArtTargets.CREST)&&(!symbols.containsKey(part+src)||!symbols.containsKey(part+dst)))continue;
                        Asset donor=assets.get(part+src),target=assets.get(part+dst);
                        if(donor==null&&part.endsWith("Textures/"))donor=assets.get("Card/Materials/"+src+"_M");
                        if(target==null||donor==null){
                            if(part.endsWith("Textures/"))throw new IOException("缺少可独立替换的卡面："+src);
                            continue;
                        }
                        byte[] packed=texture(target,key).transplant(texture(donor,key));TextureBundle.crypt(packed,key,target.seed);
                        File draft=File.createTempFile("alternate-",".dat",getCacheDir());batch.put(target.hash,draft);
                        java.nio.file.Files.write(draft.toPath(),packed);
                    }
                    Asset sourceFace=assets.get("Assets/_Wizard2Resources/Card/Textures/"+src);if(sourceFace==null)sourceFace=assets.get("Card/Materials/"+src+"_M");
                    if(sourceFace!=null){String sourceMaterial=premiumMaterial(src),targetMaterial=premiumMaterial(dst);boolean effect=materialEffects(sourceMaterial);
                        if(effect)for(String quality:new String[]{"Card/Materials/","Card/MaterialsLow/"}){String targetName=quality+targetMaterial.substring(targetMaterial.lastIndexOf('/')+1);Asset target=assets.get(targetName);if(target==null)continue;String donorName=quality+sourceMaterial.substring(sourceMaterial.lastIndexOf('/')+1);if(!assets.containsKey(donorName))donorName=sourceMaterial;if(!materialEffects(donorName))continue;
                            byte[] packed=MaterialResources.replacement(homeSource(),targetName,donorName,texture(sourceFace,key));File draft=File.createTempFile("foil-",".dat",getCacheDir());batch.put(target.hash,draft);java.nio.file.Files.write(draft.toPath(),packed);
                        }
                    }
                }
                Asset targetVoice=voiceAsset(card);String voiceId=master.artVoices.get(alternate);
                if(targetVoice!=null&&voiceId!=null){String language="sound/Android/d/Japanese(JP)/";Asset donorVoice=assets.get(language+voiceId+".pck");if(donorVoice==null)donorVoice=assets.get(language+"dx_"+voiceId+".pck");
                    if(donorVoice!=null){
                        VoiceBank donorBank=new VoiceBank(current(donorVoice));byte[] output=current(targetVoice);Map<Integer,String> from=donorBank.labels(master.artEvents.getOrDefault(alternate,Collections.emptyMap()));Map<Integer,String> to=new VoiceBank(output).labels(master.voiceEvents.getOrDefault(card,Collections.emptyMap()));int count=0;
                        for(Map.Entry<Integer,String> targetClip:to.entrySet())for(Map.Entry<Integer,String> donorClip:from.entrySet())if(targetClip.getValue().equals(donorClip.getValue())){output=new VoiceBank(output).replace(targetClip.getKey(),donorBank.clip(donorClip.getKey()));count++;break;}
                        if(count==0)throw new IOException("异画语音事件无法匹配，未写入任何更改");File audio=File.createTempFile("alternate-voice-",".pck",getCacheDir());java.nio.file.Files.write(audio.toPath(),output);batch.put(targetVoice.hash,audio);
                    }
                }
                MasterTable updated=master.copyForEdit();
                String title=master.variantNames.get(alternate);
                if(title!=null&&!title.trim().isEmpty()&&!title.equals(printed(card)))updated.rename(card,title);
                if(follower)for(int i=0;i<3;i++)updated.setField(card,i,coords[i]);
                runOnUiThread(()->{master=updated;for(Map.Entry<String,File> entry:batch.entrySet()){
                    File old=staged.put(entry.getKey(),entry.getValue());if(old!=null)old.delete();
                }busy=false;recordFieldChange(card);Toast.makeText(this,"异画已加入草稿",Toast.LENGTH_SHORT).show();});
            }catch(Exception e){for(File file:batch.values())file.delete();runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private ScrollView cardScroll;
    private volatile boolean busy;
    private boolean dirty,exportAfterPick,originalExport,writeGame;
    private WebView home;
    private FrameLayout pages;
    private final PageMotion pageMotion=new PageMotion();
    private void disposePage(WebView view){
        if(view==null)return;
        view.animate().cancel();
        if(view==savedShelf&&savedShelfBridge!=null)savedShelfBridge.workshopVoices.close();
        if(view==libraryWeb){
            if(activeBridge!=null)activeBridge.workshopVoices.close();
            activeBridge=null;
        }
        if(view.getParent() instanceof ViewGroup)((ViewGroup)view.getParent()).removeView(view);
        view.destroy();
    }
    private boolean inWorkspace;
    private String screen="home",settingsReturn="home";
    private int costFilter=-1,jobFilter=-1,rarityFilter=-1;
    private String packFilter="";
    private LinearLayout root,results,editor,content;
    private EditText query;
    private TextView status;
    private Button source,output,export;
    private final Set<Long> changed=new LinkedHashSet<>();
    private long[] catalog=new long[0];

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        diagnostics=new Diagnostics(this);diagnostics.record("INFO","app","启动安卓工坊",null);
        worker.execute(()->{
            try{WorkshopInbox.cleanup(getCacheDir(),inbox());}
            catch(IOException e){diagnostics.record("WARN","workshop-cleanup","清理中断的下载失败",e);}
        });
        if(prefs().getString("output","").isEmpty())prefs().edit().putString("output","file:///storage/emulated/0/Download/影之工坊").apply();
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermission);
        hot=new ResourceUpdates(this);
        worker.execute(()->{hot.load();runOnUiThread(()->{if(home!=null&&hot.tint().length()+hot.cover(0).length()+hot.cover(1).length()+hot.cover(2).length()>0)home.reload();});});
        showHome();offerUsb(getIntent());
        getWindow().getDecorView().postDelayed(()->checkUpdates(false),1500);
        if(!prefs().getBoolean("hideGuide",false))guide();
        String saved=prefs().getString("source","");
        if(!saved.isEmpty()){prefs().edit().putBoolean("useShizuku",true).apply();rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(binderReady);}
    }
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        // Web pages adapt through media queries. Preserve the current editor and its drafts.
    }
    private void guide(){
        if(guideDialog!=null&&guideDialog.isShowing())return;
        android.app.Dialog dialog=new android.app.Dialog(this);
        guideDialog=dialog;dialog.setOnDismissListener(d->{guideDialog=null;});
        WebView page=new WebView(this);page.setBackgroundColor(Color.TRANSPARENT);page.getSettings().setJavaScriptEnabled(true);
        page.addJavascriptInterface(new Object(){
            @JavascriptInterface public boolean reducedMotion(){return !android.animation.ValueAnimator.areAnimatorsEnabled();}
            @JavascriptInterface public void confirm(boolean hide){runOnUiThread(()->{prefs().edit().putBoolean("hideGuide",hide).apply();dialog.dismiss();});}
            @JavascriptInterface public void link(String id){runOnUiThread(()->openHelp(id));}
        },"Guide");
        dialog.setContentView(page);dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(820),getResources().getDisplayMetrics().widthPixels-dp(28)),(int)(getResources().getDisplayMetrics().heightPixels*.88));
        page.loadUrl("file:///android_asset/guide.html");
    }
    private void openHelp(String id){
        String url=id.equals("mt")?"https://mt.cc/download/":id.equals("download")?"https://shizuku.rikka.app/download/":"https://shizuku.rikka.app/guide/setup/";
        startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));
    }
    private ValueCallback<Uri[]> wallpaperPicker;
    private WebView wallpaperPickerOwner;
    private void finishWallpaperPicker(Uri uri){
        ValueCallback<Uri[]> pending=wallpaperPicker;
        boolean current=libraryWeb!=null&&libraryWeb==wallpaperPickerOwner;
        wallpaperPicker=null;wallpaperPickerOwner=null;
        if(pending!=null)pending.onReceiveValue(current&&uri!=null?new Uri[]{uri}:null);
    }
    private AtelierWall attachAppearance(WebView web,boolean edit){
        AtelierWall wall=new AtelierWall(this,edit,edit?()->runOnUiThread(()->{
            if(home!=null&&!isDestroyed())home.evaluateJavascript("window.WorkshopWall?.refresh()",null);
        }):null);
        web.addJavascriptInterface(wall,"AtelierWall");
        if(edit||web==libraryWeb&&("workshop".equals(screen)||"mods".equals(screen)))web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> cb,FileChooserParams params){
                if(view!=libraryWeb||wallpaperPicker!=null||params.getMode()!=FileChooserParams.MODE_OPEN)return false;
                if(!edit&&!("workshop".equals(screen)||"mods".equals(screen)))return false;
                wallpaperPicker=cb;wallpaperPickerOwner=view;
                try{
                    Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*");
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    try{startActivityForResult(pick,WALL_IMAGE);}
                    catch(android.content.ActivityNotFoundException unavailable){
                        startActivityForResult(pick.setAction(Intent.ACTION_GET_CONTENT),WALL_IMAGE);
                    }
                }catch(Exception e){finishWallpaperPicker(null);error(e);}
                return true;
            }
        });
        return wall;
    }
    @Override protected void onDestroy(){
        workshopReads.shutdownNow();
        if(apkUpdate!=null)apkUpdate.close();
        finishWallpaperPicker(null);releaseShelf();
        stopAudio();if(guideDialog!=null)guideDialog.dismiss();disposePage(home);home=null;disposePage(libraryWeb);libraryWeb=null;
        rikka.shizuku.Shizuku.removeBinderReceivedListener(binderReady);rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermission);
        pairingGeneration++;pairingUi.removeCallbacksAndMessages(null);scanToken++;closeLookup();detachReader();worker.shutdown();super.onDestroy();
    }
    private boolean canReadGame(){
        if(busy||readerBinding||afterShizuku!=null){Toast.makeText(this,"正在处理资源，请稍后再试",Toast.LENGTH_LONG).show();return false;}
        if(dirty){new AlertDialog.Builder(this).setTitle("存在未应用的修改").setMessage("请先应用或返回放弃草稿，再重新读取游戏目录。").setPositiveButton("确定",null).show();return false;}
        return true;
    }
    private void autoGame(){withGameReader(this::discoverGameDirectories);}
    private void withGameReader(Runnable next){
        if(!canReadGame())return;
        if(!rikka.shizuku.Shizuku.pingBinder()){
            new AlertDialog.Builder(this).setTitle("需要 Shizuku 访问游戏目录").setMessage("支持官服、B 服及国际服。请先进入对应游戏完成资源下载，再启动 Shizuku 并授权影之工坊，返回后重新读取。").setPositiveButton("配置教程",(d,w)->openHelp("setup")).setNeutralButton("下载 Shizuku",(d,w)->openHelp("download")).setNegativeButton("取消",null).show();return;
        }
        lookupMessage("正在检查 Shizuku 授权…");
        afterShizuku=next;
        try{if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();else {
            lookupMessage("请在 Shizuku 中授权影之工坊…");
            lookupUi.postDelayed(()->lookupFailed(new IOException("等待授权超时，请在 Shizuku 中授权后重新查找。")),45000);
            rikka.shizuku.Shizuku.requestPermission(410);
        }}catch(Exception e){lookupFailed(e);}
    }
    private void discoverGameDirectories(){
        if(busy){Toast.makeText(this,"正在处理资源，请稍后再查找",Toast.LENGTH_LONG).show();return;}
        busy=true;scanning=true;updateControls();
        final int token=++scanToken;
        final android.os.IBinder reader=gameReader;
        lookupMessage("正在查找官服、B 服和国际服游戏目录…");
        lookupUi.postDelayed(()->{if(scanning&&scanToken==token)lookupFailed(new IOException("查找目录超时，请检查 Shizuku 和游戏资源后重新查找。"));},15000);
        new Thread(()->{
            android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
            try{
                data.writeInterfaceToken(GameReadService.TOKEN);
                data.writeInt(GameDirectoryProbe.PROTOCOL);
                if(reader==null||!reader.transact(5,data,reply,0))throw new IOException("Shizuku 服务需要重新连接，请重启工坊后重试");
                reply.readException();String[] found=reply.createStringArray();
                String[] report=reply.dataAvail()>0?reply.createStringArray():null;
                if(report!=null&&(report.length!=GameDirectories.ROOTS.length||!Arrays.equals(found,GameDirectoryProbe.found(report,true))))
                    throw new IOException("读取服务目录检查结果不一致，请重新连接 Shizuku");
                if(found!=null)for(String path:found)if(path==null||!GameDirectories.known(new File(path)))
                    throw new IOException("读取服务返回了不支持的游戏目录");
                diagnostics.record(found==null||found.length==0?"WARN":"INFO","game-scan",GameDirectoryProbe.summary(report),null);
                runOnUiThread(()->{
                    if(token!=scanToken)return;scanning=false;closeLookup();busy=false;updateControls();
                    if(found==null||found.length==0){error(new IOException(GameDirectoryProbe.problem(report)));return;}
                    if(found.length==1){selectGameDirectory(found[0]);return;}
                    String[] labels=new String[found.length];for(int i=0;i<found.length;i++)labels[i]=GameDirectories.label(found[i])+"\n"+found[i];
                    new AlertDialog.Builder(this).setTitle("选择要编辑的游戏").setItems(labels,(d,n)->selectGameDirectory(found[n])).setNegativeButton("取消",null).show();
                });
            }catch(Exception e){runOnUiThread(()->{if(token==scanToken)lookupFailed(e);});}finally{data.recycle();reply.recycle();}
        },"atelier-directory-scan").start();
    }
    private void selectGameDirectory(String path){
        prefs().edit().putBoolean("useShizuku",true).apply();
        load(Uri.fromFile(new File(path)));
    }
    private String activeGameDirectory()throws IOException{
        if(sourceTree==null||!"file".equals(sourceTree.getScheme()))throw new IOException("请先通过 Shizuku 读取目标游戏目录");
        File root=new File(Objects.requireNonNull(sourceTree.getPath()));
        // The privileged service performs canonical validation. The app process may not be able to stat this path.
        if(!GameDirectories.known(root))throw new IOException("当前目录不是受支持的官服、B 服或国际服游戏目录");
        return root.getPath();
    }
    private void applyGameZip(Uri zip)throws IOException{
        // All callers stage a private ZIP first. Use its central directory to
        // detect truncated streams and require the same game index as imports.
        if(!"file".equals(zip.getScheme())||zip.getPath()==null)throw new IOException("写入包无效，请重新生成");
        applyGameZip(zip,loadedResourceIndex,ResourceTransaction.countEntries(new File(zip.getPath())));
    }
    private void applyGameZip(Uri zip,String index,int expectedCount)throws IOException{
        if(index==null||!index.equals(loadedResourceIndex))throw new IOException("游戏索引已变化，请重新读取游戏目录");
        if(expectedCount<1)throw new IOException("没有可写入的资源");
        if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先启动 Shizuku，并在设置中重新读取游戏后再写入");
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try(android.os.ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(zip,"r")){
            data.writeInterfaceToken(GameReadService.TOKEN);
            data.writeString(activeGameDirectory());
            data.writeString(index);data.writeInt(expectedCount);
            Objects.requireNonNull(fd).writeToParcel(data,0);
            if(!gameReader.transact(14,data,reply,0))throw new IOException("写入服务版本过旧，请重新连接 Shizuku");
            reply.readException();
            int count=reply.readInt();
            if(count!=expectedCount)throw new IOException("写入数与导入清单不符");
        }catch(Exception e){throw new IOException("写入失败："+e.getMessage(),e);}finally{data.recycle();reply.recycle();}
    }
    private ResourceUpdates hot;
    private boolean checkingHot,manualUpdate,launchChecked;
    private AppUpdates.Result pendingUpdate;
    private AlertDialog updateResult;
    private ApkUpdateDialog apkUpdate;
    private void checkUpdates(boolean manual){
        if(apkUpdate!=null&&apkUpdate.active())return;
        if(isFinishing()||isDestroyed()||(!manual&&launchChecked))return;
        launchChecked=true;
        if(updateResult!=null&&updateResult.isShowing())return;
        if(manual){
            manualUpdate=true;
            Toast.makeText(this,"正在检查更新…",Toast.LENGTH_SHORT).show();
        }
        if(checkingHot)return;
        pendingUpdate=null;
        checkingHot=true;
        new Thread(()->{
            AppUpdates.Result update;
            try{
                String local=getPackageManager().getPackageInfo(getPackageName(),0).versionName;
                update=AppUpdates.check(local,hot);
            }catch(Exception e){
                update=new AppUpdates.Result();update.issues="检查更新失败，请稍后重试。";
            }
            AppUpdates.Result result=update;
            runOnUiThread(()->{
                checkingHot=false;
                boolean requested=manualUpdate;manualUpdate=false;
                AppUpdates.Result prompt=result.forPrompt(prefs(),requested);
                if(requested||prompt.available()){
                    pendingUpdate=prompt;showUpdateResult(prompt,requested);
                }
            });
        },"atelier-update-check").start();
    }
    private void showUpdateResult(AppUpdates.Result result,boolean manual){
        if(isDestroyed()||isFinishing()||pendingUpdate!=result)return;
        if(!manual&&(busy||!hasWindowFocus()||(guideDialog!=null&&guideDialog.isShowing()))){
            getWindow().getDecorView().postDelayed(()->showUpdateResult(result,false),1500);
            return;
        }
        pendingUpdate=null;
        AlertDialog.Builder dlg=new AlertDialog.Builder(this)
            .setTitle(result.available()?"发现更新":"检查更新").setMessage(result.summary(manual));
        if(!result.available())dlg.setPositiveButton("确定",null);
        else{
            dlg.setNegativeButton("忽略本次更新",(d,w)->result.ignore(prefs()));
            if(result.program!=null){
                dlg.setPositiveButton("下载新版",(d,w)->{
                    apkUpdate=new ApkUpdateDialog(this,result.program);
                    apkUpdate.start();
                });
            }
            if(result.resource!=null){
                DialogInterface.OnClickListener apply=(d,w)->worker.execute(()->{
                    try{hot.apply(1);runOnUiThread(()->{
                        if(isDestroyed()||isFinishing())return;
                        if(home!=null)home.reload();
                        Toast.makeText(this,"当前资源 · "+hot.version(),Toast.LENGTH_LONG).show();
                    });}catch(Exception e){runOnUiThread(()->error(e));}
                });
                if(result.program==null)dlg.setPositiveButton("应用资源",apply);
                else dlg.setNeutralButton("应用资源",apply);
            }
        }
        updateResult=dlg.show();
        if(result.available()){
            Button ignore=updateResult.getButton(DialogInterface.BUTTON_NEGATIVE);
            ignore.setSingleLine(false);
            ignore.setMaxLines(2);
        }
    }
    static String directoryLabel(String raw){
        if(raw==null||raw.isEmpty())return "尚未选择";
        Uri uri=Uri.parse(raw);
        if("file".equals(uri.getScheme()))return uri.getPath();
        if(!"content".equals(uri.getScheme()))return raw;
        try{
            String id=uri.getPathSegments().contains("document")?DocumentsContract.getDocumentId(uri):DocumentsContract.getTreeDocumentId(uri);
            if("com.android.externalstorage.documents".equals(uri.getAuthority())){
                int colon=id.indexOf(':');
                if(colon>=0){
                    String volume=id.substring(0,colon);
                    return ("primary".equalsIgnoreCase(volume)?"/storage/emulated/0":"/storage/"+volume)+"/"+id.substring(colon+1);
                }
            }
            return id;
        }catch(IllegalArgumentException e){return uri.getLastPathSegment()==null?raw:uri.getLastPathSegment();}
    }
    private String exportLabel(Uri doc){
        if("file".equals(doc.getScheme())||"com.android.externalstorage.documents".equals(doc.getAuthority()))
            return directoryLabel(doc.toString());
        // Other document providers may use opaque numeric IDs, including for renamed duplicates.
        try(Cursor c=getContentResolver().query(doc,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()&&!c.isNull(0))return c.getString(0);
        }catch(RuntimeException ignored){}
        return directoryLabel(doc.toString());
    }
    private String backupLocation(){
        String output=prefs().getString("output","");
        String path=prefs().getString("backup",output);
        return path.isEmpty()?"file:///storage/emulated/0/Download/影之工坊":path;
    }
    private void settingsDialog(){if(!screen.equals("settings"))settingsReturn=screen;showWeb("settings.html","settings");}
    private LinearLayout page(String title){
        LinearLayout body=stack();body.setBackgroundColor(Color.WHITE);body.setPadding(dp(24),dp(16),dp(24),dp(16));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("‹ 返回",this::showHome));
        TextView brand=text("影之工坊",18);brand.setTextColor(0xffb99a61);brand.setPadding(dp(16),0,0,0);header.addView(brand);body.addView(header);
        View line=new View(this);line.setBackgroundColor(0xffd4d9e4);LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,dp(1));rule.setMargins(0,dp(16),0,dp(24));body.addView(line,rule);
        TextView heading=text(title,38);heading.setTypeface(null,android.graphics.Typeface.BOLD);body.addView(heading);
        ScrollView scroll=new ScrollView(this);LinearLayout area=stack();scroll.addView(area);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(body);return area;
    }
    private void backgroundPage(){showWeb("background.html","background");}
    private android.graphics.drawable.GradientDrawable outline(){
        android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();shape.setColor(Color.WHITE);shape.setCornerRadius(dp(7));shape.setStroke(dp(1),0xffc6cedd);return shape;
    }
    private void thumbnail(Asset asset,android.widget.ImageView view){
        worker.execute(()->{try{File draft=staged.get(asset.hash);
        File cached=new File(getCacheDir(),"thumb-"+channelCacheTag()+asset.hash+"-"+(draft==null?0:draft.lastModified())+".png");
        if(cached.isFile()){android.graphics.Bitmap ready=android.graphics.BitmapFactory.decodeFile(cached.getPath());if(ready!=null){runOnUiThread(()->{if(view.isAttachedToWindow())view.setImageBitmap(ready);else ready.recycle();});return;}}
        android.graphics.Bitmap bitmap=texture(asset,assetKey()).bitmap();android.graphics.Bitmap small=android.graphics.Bitmap.createScaledBitmap(bitmap,360,Math.max(1,Math.round(360f*bitmap.getHeight()/bitmap.getWidth())),true);if(bitmap!=small)bitmap.recycle();try(OutputStream out=new FileOutputStream(cached)){small.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}runOnUiThread(()->{if(view.isAttachedToWindow())view.setImageBitmap(small);else small.recycle();});}catch(Exception|UnsatisfiedLinkError e){runOnUiThread(()->view.setContentDescription("预览暂不可用"));}});
    }
    private void chooseSource(){
        if(busy)return;
        if(dirty)new AlertDialog.Builder(this).setMessage("更换目录会放弃尚未导出的修改。").setNegativeButton("取消",null).setPositiveButton("继续",(d,w)->pick(GAME)).show();
        else pick(GAME);
    }
    private boolean split(){return getResources().getConfiguration().screenWidthDp>=700;}
    private void showHome(){
        int direction=pageMotion.enter("home");
        releaseShelf();modTarget=0;
        inWorkspace=false;screen="home";
        disposePage(libraryWeb);libraryWeb=null;
        if(home!=null){
            home.setVisibility(View.VISIBLE);
            home.onResume();
            PageMotion.reveal(home,direction);
            home.requestFocus();
            return;
        }
        pages=new FrameLayout(this);
        pages.setBackgroundColor(0xfff4f6fb);
        setContentView(pages);
        home=new WebView(this);
        home.getSettings().setJavaScriptEnabled(true);
        home.getSettings().setAllowFileAccessFromFileURLs(true);
        AtelierWall wall=attachAppearance(home,false);
        home.setWebViewClient(new WebViewClient(){
            @Override public void onPageFinished(WebView v,String url){
                String tint=hot.tint();if(!tint.isEmpty())v.evaluateJavascript("document.body.style.background='"+tint+"'",null);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest req){
                WebResourceResponse image=wall.intercept(req.getUrl());if(image!=null)return image;
                if(isLeaderUri(req.getUrl()))return leaderResource(req.getUrl());
                String[] files={"cover-card.webp","cover-stage.webp","cover-home.webp"};
                for(int i=0;i<files.length;i++)if(files[i].equals(req.getUrl().getLastPathSegment())&&!hot.cover(i).isEmpty())
                    return new WebResourceResponse("image/webp",null,new ByteArrayInputStream(android.util.Base64.decode(hot.cover(i),0)));
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                if(request.getUrl().toString().equals("https://atelier.invalid/settings")){view.post(MainActivity.this::settingsDialog);return true;}
                String route=request.getUrl().getLastPathSegment();
                if("cards".equals(route)||"workspace".equals(route))view.post(()->{inWorkspace=true;selected=0;render();});
                if("background".equals(route))view.post(MainActivity.this::backgroundPage);
                if("mods".equals(route))view.post(()->{shelfState="";modPage();});
                if("workshop".equals(route))view.post(()->{shelfState="";selected=modTarget=0;releaseShelf();showWeb("mods.html#workshop","workshop");});
                if("leaders".equals(route))view.post(()->leaderPage(0));
                if("homes".equals(route))view.post(MainActivity.this::homesPage);
                return true;
            }
        });
        pages.addView(home);
        home.loadUrl("file:///android_asset/home.html");
    }
    @Override public void onBackPressed(){
        if(busy){Toast.makeText(this,"操作正在进行，请等待完成",Toast.LENGTH_SHORT).show();return;}
        if(libraryWeb!=null&&inWorkspace){
            libraryWeb.evaluateJavascript("(function(){if(window.cardWorkshop&&window.cardWorkshop.back())return true;const modal=document.querySelector('dialog[open]');if(modal){modal.close();return true}if(typeof handlePageBack==='function'&&handlePageBack())return true;const drawer=document.querySelector('.filters.open');if(drawer){toggle(false);return true}return false})()",value->{if(!"true".equals(value))backOneLevel();});
        }else backOneLevel();
    }
    private void backOneLevel(){
        if(screen.equals("workshop")){showHome();return;}
        if(screen.equals("inbox")){modPage();return;}
        if(screen.equals("mods")){
            try{
                List<File> files=new ArrayList<>();
                int count=WorkshopInbox.collectTransfers(inbox(),this::inspectMod,files);
                if(!files.isEmpty()){
                    new AlertDialog.Builder(this).setTitle("还有 "+count+" 项互传模组未导入")
                      .setMessage("返回主页会清空尚未导入的互传模组。")
                      .setNegativeButton("继续处理",(d,n)->showInbox())
                      .setPositiveButton("清空互传并返回",(d,n)->{
                          try{for(File f:files)java.nio.file.Files.deleteIfExists(f.toPath());showHome();}
                          catch(Exception e){refreshMods();error(e);}
                      }).show();return;
                }
            }catch(Exception e){error(e);return;}
        }
        if(modTarget!=0&&!dirty){modPage();return;}
        if(screen.equals("cards")&&selected!=0){
            if(dirty){new AlertDialog.Builder(this).setTitle("放弃未写入的更改？").setMessage("返回将丢弃尚未写入游戏的卡牌草稿。").setPositiveButton("放弃并返回",(d,w)->discardCardDraft()).setNegativeButton("继续编辑",null).show();return;}
            selected=0;render();}
        else if(screen.equals("settings")&&settingsReturn.equals("cards"))render();
        else if(screen.equals("settings")&&settingsReturn.equals("background"))backgroundPage();
        else if(screen.equals("settings")&&settingsReturn.equals("homes"))homesPage();
        else if(inWorkspace)showHome();
        else super.onBackPressed();
    }
    private void discardCardDraft(){
        boolean fromShelf=modTarget!=0;
        busy=true;
        worker.execute(()->{
            try{
                MasterTable disk=new MasterTable(readAsset(byHash(resourceHash)));
                runOnUiThread(()->{
                    master=disk;
                    for(File file:staged.values())file.delete();
                    staged.clear();stagedVoiceOwners.clear();changed.clear();dirty=false;selected=0;saveCardDraft();
                    indexStyleAlternates();
                    catalog=disk.catalogGroups.keySet().stream().sorted().mapToLong(Long::longValue).toArray();
                    busy=false;
                    if(fromShelf)modPage();else showLibrary();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}
        });
    }
    private android.content.SharedPreferences prefs(){return getSharedPreferences("atelier",MODE_PRIVATE);}
    private int dp(float n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String label,int size){
        TextView view=new TextView(this);view.setText(label);view.setTextSize(size);view.setTextColor(0xff101622);
        return view;
    }
    private Button button(String label,Runnable action){
        Button button=new Button(this);button.setText(label);button.setAllCaps(false);button.setTextColor(0xff101622);button.setTextSize(15);button.setMinHeight(dp(48));button.setBackground(outline());button.setPadding(dp(16),dp(10),dp(16),dp(10));button.setOnClickListener(v->action.run());
        return button;
    }
    private LinearLayout stack(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private void renameDialog(){
        if(master==null||selected==0||busy)return;
        EditText name=new EditText(this);name.setText(master.name(selected));
        new AlertDialog.Builder(this).setTitle("自定义卡名").setView(name).setNegativeButton("取消",null)
            .setPositiveButton("保存",(d,w)->{try{String next=name.getText().toString().trim();if(next.isEmpty()||next.length()>60)throw new IOException("卡名须为 1–60 个字符");master.rename(selected,next);recordFieldChange(selected);}catch(Exception e){error(e);}})
            .setNeutralButton("恢复默认卡名",(d,w)->{try{master.rename(selected,printed(selected));recordFieldChange(selected);}catch(Exception e){error(e);}}).show();
    }
    private OutputStream encryptedOutput(File file,long seed)throws IOException{
        byte[] key=assetKey();return new FilterOutputStream(new FileOutputStream(file)){long position;final byte[] buffer=new byte[65536];
            public void write(int b)throws IOException{if(position>=256)b^=(key[(int)((position/8)%key.length)]^(byte)(seed>>>(8*(position%8))))&255;position++;out.write(b);}
            public void write(byte[] bytes,int offset,int length)throws IOException{while(length>0){int n=Math.min(length,buffer.length);System.arraycopy(bytes,offset,buffer,0,n);for(int i=0;i<n;i++,position++)if(position>=256)buffer[i]^=key[(int)((position/8)%key.length)]^(byte)(seed>>>(8*(position%8)));out.write(buffer,0,n);offset+=n;length-=n;}}
        };
    }
    private File stageImageFile(int stage){return new File(channelFiles(),"stage-"+stage+".png");}
    private int[] savedStagePreview(int stage,AppliedResources applied,JSONObject index)throws Exception{
        String name=StagePreview.name(stage);
        JSONObject row=index.optJSONObject(name);
        if(row==null||row.getLong("owner")!=-1000000000L-stage)
            throw new IOException("未找到此场地的预览，请重新编辑预览");
        File saved=applied.blob(row);
        if(saved.length()<=0||saved.length()>8*1024*1024)throw new IOException("场地预览资源大小无效");
        byte[] bytes=java.nio.file.Files.readAllBytes(saved.toPath());
        if(!digest(bytes).equals(row.getString("sha256")))throw new IOException("已保存的场地预览损坏");
        TextureBundle.crypt(bytes,assetKey(),Long.parseLong(row.getString("seed")));
        return StagePreview.extract(new TextureBundle(bytes,name.substring(name.lastIndexOf('/')+1)));
    }
    private float landscapeScreenAspect(){
        int width,height;
        if(android.os.Build.VERSION.SDK_INT>=30){android.graphics.Rect bounds=getWindowManager().getMaximumWindowMetrics().getBounds();width=bounds.width();height=bounds.height();}
        else{android.util.DisplayMetrics display=new android.util.DisplayMetrics();getWindowManager().getDefaultDisplay().getRealMetrics(display);width=display.widthPixels;height=display.heightPixels;}
        if(width<=0||height<=0)throw new IllegalStateException("无法获取屏幕尺寸");
        return (float)Math.max(width,height)/Math.min(width,height);
    }
    private void cropStage(Uri uri){
        if(busy)return;busy=true;
        worker.execute(()->{try{
            android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,bounds);}
            if(bounds.outWidth<=0||bounds.outHeight<=0)throw new IOException("无法读取图片");
            android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();options.inSampleSize=1;
            while((long)(bounds.outWidth/options.inSampleSize)*(bounds.outHeight/options.inSampleSize)>8*1024*1024)options.inSampleSize*=2;
            android.graphics.Bitmap bitmap;try(InputStream in=getContentResolver().openInputStream(uri)){bitmap=android.graphics.BitmapFactory.decodeStream(in,null,options);}
            if(bitmap==null)throw new IOException("图片解码失败");
            runOnUiThread(()->{
                busy=false;float screenAspect=landscapeScreenAspect();ArtCropView crop=new ArtCropView(this,bitmap,null,screenAspect,(float)bitmap.getWidth()/bitmap.getHeight());crop.cropGuides();
                LinearLayout panel=stack();panel.addView(text(String.format(Locale.ROOT,"横屏取景 · %.2f:1",screenAspect),16));panel.addView(crop,new LinearLayout.LayoutParams(-1,dp(330)));
                SeekBar zoom=new SeekBar(this);zoom.setMax(300);zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}public void onProgressChanged(SeekBar b,int p,boolean u){crop.setZoom(1+p/100f);}});panel.addView(zoom);
                AlertDialog dialog=new AlertDialog.Builder(this).setTitle("背景取景").setView(panel).setNegativeButton("取消",null).setPositiveButton("保存取景",(d,w)->{
                    android.graphics.Bitmap result=crop.result(2048,Math.max(1,Math.round(2048/screenAspect)));
                    try(FileOutputStream out=new FileOutputStream(stageImageFile(selectedStage))){result.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageImageReady()",null);}catch(Exception e){error(e);}finally{result.recycle();}
                }).create();dialog.setOnDismissListener(d->bitmap.recycle());dialog.show();
            });
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private StageResources.Ref skyShader()throws Exception{
        Asset shader=assets.get("shader");if(shader==null)throw new IOException("资源索引缺少着色器");
        if(cachedSkyShader!=null&&shader.hash.equals(cachedSkyHash))return cachedSkyShader;
        try(InputStream in=resourceInput(sourceTree,"dat/"+shader.hash.substring(0,2)+"/"+shader.hash);DiskBundle bundle=new DiskBundle(in,assetKey(),shader.seed,getCacheDir())){cachedSkyShader=StageResources.skyShader(bundle);cachedSkyHash=shader.hash;return cachedSkyShader;}
    }
    private void stageWrite(int stage,boolean compatibility,int size,float exposure,boolean neutral,boolean restore){
        stageWrite(stage,compatibility,size,exposure,neutral,restore,0);
    }
    private void stageWrite(int stage,boolean compatibility,int size,float exposure,boolean neutral,boolean restore,double white){
        stageWrite(stage,compatibility,size,exposure,neutral,restore,white,null);
    }
    private void stageWrite(int stage,boolean compatibility,int size,float exposure,boolean neutral,boolean restore,double white,String previewJson){
        if(!Double.isFinite(white)||white<0||white>100){error(new IOException("白化程度须在 0 到 100 之间"));return;}
        diagnostics.record("INFO","background","写入请求 stage="+stage+"; compatibility="+compatibility+"; size="+size+"; exposure="+exposure+"; neutral="+neutral+"; white="+white+"; restore="+restore,null);
        if(busy)return;
        if(master==null||gameReader==null){error(new IOException("请先通过 Shizuku 读取游戏"));return;}
        if(dirty){error(new IOException("请先写入或还原卡牌草稿"));return;}
        busy=true;worker.execute(()->{
            Map<String,File> changes=new LinkedHashMap<>();File payload=null,faces=null;android.graphics.Bitmap image=null;
            try{
                CardBackups backups=cardBackups();List<Asset> scenes=new ArrayList<>();String pattern=String.format(Locale.ROOT,"Scenes/BGb%05d",stage);
                for(Asset a:assets.values())if(a.path.equals(pattern+"_Reduction")||a.path.equals(pattern+"_FullBake_Reduction"))scenes.add(a);
                if(scenes.isEmpty())throw new IOException("没有找到此场地的对局资源");
                Asset cover=assets.get(StagePreview.name(stage));
                AppliedResources applied=new AppliedResources(channelFiles());
                JSONObject index=applied.index(),preview=null;
                JSONObject prior=index.optJSONObject(StagePreview.name(stage));
                if(prior!=null&&prior.getLong("owner")!=-1000000000L-stage)throw new IOException("场地预览已被其他模组使用");
                if(restore&&prior!=null){
                    if(cover==null||!backups.contains(cover.hash))throw new IOException("缺少当前版本的场地预览备份");
                    File file=File.createTempFile("stage-cover-",".dat",getCacheDir());
                    changes.put(cover.path,file);
                    java.nio.file.Files.write(file.toPath(),backups.read(cover.hash));
                }

                if(!restore){
                    File source=stageImageFile(stage);if(!source.isFile())throw new IOException("请先导入背景图片并调整取景");

                    image=android.graphics.BitmapFactory.decodeFile(source.getPath());if(image==null)throw new IOException("背景图片损坏");
                    if(cover!=null){
                        StagePreview.Crop crop=StagePreview.Crop.read(previewJson==null?null:new JSONObject(previewJson));
                        int[] art=crop.fixed?savedStagePreview(stage,applied,index):StagePreview.render(image,crop,white);
                        File file=File.createTempFile("stage-cover-",".dat",getCacheDir());
                        changes.put(cover.path,file);
                        java.nio.file.Files.write(file.toPath(),StagePreview.replacement(homeSource(),stage,art));
                        preview=crop.json();
                    }
                    faces=File.createTempFile("stage-faces-",".bin",getCacheDir());
                    generateStageFaces(image,stage,size,compatibility,white,faces);
                    image.recycle();image=null;
                }
                StageResources.Ref shader=restore?null:skyShader();
                for(Asset scene:scenes){
                    File file=File.createTempFile("stage-write-",".dat",getCacheDir());changes.put(scene.path,file);
                    if(restore){
                        if(!backups.contains(scene.hash))throw new IOException("此场地没有当前版本的原始备份");
                        try(InputStream in=backups.open(scene.hash);OutputStream out=new FileOutputStream(file)){copy(in,out);}
                    }else rebuildScene(scene,file,faces,shader,stage,size,compatibility,exposure,neutral);
                }
                Set<String> hashes=new LinkedHashSet<>();
                for(String name:changes.keySet()){
                    Asset asset=assets.get(name);
                    if(!backups.contains(asset.hash))backups.captureFrom(asset.hash,assetInput(asset),null);
                    hashes.add(asset.hash);
                }
                backups.record(Collections.singletonMap(-1000000000L-stage,hashes));
                String directory=prefs().getString("backup",prefs().getString("output",""));if(directory.isEmpty())directory=Uri.fromFile(new File("/storage/emulated/0/Download/影之工坊")).toString();
                saveOriginals("背景备份-"+stage,backups,hashes,null);
                payload=File.createTempFile("stage-commit-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){for(Map.Entry<String,File> e:changes.entrySet()){Asset asset=assets.get(e.getKey());zip.putNextEntry(new ZipEntry("dat/"+asset.hash.substring(0,2)+"/"+asset.hash));try(InputStream in=new FileInputStream(e.getValue())){copy(in,zip);}zip.closeEntry();}}
                applyGameZip(Uri.fromFile(payload));
                invalidateTextures(hashes);
                editJournal().stage(stage,compatibility,size,exposure,neutral,restore,white,preview);
                if(restore)stageImageFile(stage).delete();
                for(Map.Entry<String,File> e:changes.entrySet()){if(restore)applied.remove(e.getKey());else recordApplied(applied,e.getKey(),assets.get(e.getKey()).seed,-1000000000L-stage,new FileInputStream(e.getValue()));}
                runOnUiThread(()->{shelfWritten(-1000000000L-stage);busy=false;if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageFinished(true,"+JSONObject.quote(restore?"已恢复背景，重启游戏查看。":"已备份并替换背景，重启游戏查看。")+")",null);});
            }catch(Exception|OutOfMemoryError e){diagnostics.record("ERROR","background",e.getMessage(),e);runOnUiThread(()->{busy=false;if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageFinished(false,"+JSONObject.quote(e instanceof OutOfMemoryError?"应用内存不足，请选择 1024 兼容分辨率后重试。":String.valueOf(e.getMessage()))+")",null);});}
            finally{if(image!=null)image.recycle();if(faces!=null)faces.delete();if(payload!=null)payload.delete();for(File f:changes.values())f.delete();}
        });
    }

    private String homeName(long id){return master==null?"主界面 "+id:master.homeNames.getOrDefault(id,"主界面 "+id);}
    private HomeRecovery.Source homeFiles(CardBackups originals){
        return new HomeRecovery.Source(){
            private Asset required(String name)throws IOException{
                Asset a=assets.get(name);
                if(a==null)throw new IOException("游戏更新后缺少主界面资源，请先下载完整资源："+name);
                return a;
            }
            public String filename(String name)throws Exception{return required(name).hash;}
            public InputStream current(String name)throws Exception{return assetInput(required(name));}
            public InputStream backup(String name)throws Exception{
                String hash=filename(name);
                return originals.contains(hash)?originals.open(hash):null;
            }
        };
    }
    private HomeRecovery.Plan inspectHome(long id,long donor,JSONObject index,CardBackups originals)throws Exception{
        HomeRecovery.Source files=homeFiles(originals);
        HomeRecovery.Plan plan=new HomeRecovery.Plan(id,donor);
        Set<String> names=new LinkedHashSet<>();
        names.add(HomeResources.name(id));
        if(donor>0)for(String name:HomeResources.previews(id)){
            if(assets.containsKey(name)&&assets.containsKey(HomeResources.previewSource(name,id,donor)))names.add(name);
        }
        for(Iterator<String> keys=index.keys();keys.hasNext();){
            String name=keys.next();
            if(index.getJSONObject(name).getLong("owner")==-id)names.add(name);
        }
        for(String name:names){
            JSONObject entry=index.optJSONObject(name);
            if(entry!=null&&entry.getLong("owner")!=-id)throw new IOException("主界面 "+id+" 的资源已被其他模组使用");
            if(entry!=null&&HomeRecovery.sound(name,id)&&entry.optJSONArray("media")!=null
                    &&entry.getJSONArray("media").length()==0&&donor>0)continue;
            plan.files.put(name,HomeRecovery.inspect(files,id,name,entry==null?"":entry.optString("sha256"),
                entry==null?"":entry.optString("homeOriginal")));
        }
        return plan;
    }
    private Set<Long> findPendingHomes(JSONObject journal,CardBackups originals)throws Exception{
        Set<Long> result=new LinkedHashSet<>();
        JSONObject homes=journal.optJSONObject("homes");
        if(homes==null||homes.length()==0)return result;
        JSONObject index=new AppliedResources(channelFiles()).index();
        for(Iterator<String> keys=homes.keys();keys.hasNext();){
            String key=keys.next();long id=Long.parseLong(key);
            try{
                if(inspectHome(id,homes.getLong(key),index,originals).pending())result.add(id);
            }catch(Exception e){
                result.add(id);
                diagnostics.record("WARN","home-check","主界面 "+id+" 需核对："+e.getMessage(),e);
            }
        }
        return result;
    }
    private void homeResolved(long id){
        if(!pendingHomes.contains(id))return;
        Set<Long> remaining=new LinkedHashSet<>(pendingHomes);
        remaining.remove(id);pendingHomes=remaining;
    }
    private boolean verifiedOriginal(Asset a,CardBackups originals)throws Exception{
        boolean backed=originals.contains(a.hash);
        if(!a.hash.matches("[A-Z2-7]{26}"))return backed;
        if(backed)try(InputStream in=originals.open(a.hash)){
            if(HomeRecovery.matchesPicture(in,a.hash))return true;
        }
        try(InputStream in=assetInput(a)){return HomeRecovery.matchesPicture(in,a.hash);}
    }
    private byte[] originalResource(String name)throws Exception{
        Asset asset=assets.get(name);if(asset==null)throw new IOException("当前版本缺少资源："+name);
        CardBackups backups=cardBackups();
        if(!backups.contains(asset.hash))return readAsset(asset);
        byte[] saved=backups.read(asset.hash);
        if(name.startsWith(WorkshopDisplay.FACE)&&asset.hash.matches("[A-Z2-7]{26}")
            &&!HomeRecovery.matchesPicture(new ByteArrayInputStream(saved),asset.hash)){
            byte[] current=readAsset(asset);
            if(HomeRecovery.matchesPicture(new ByteArrayInputStream(current),asset.hash))return current;
        }
        return saved;
    }
    private HomeResources.Source homeSource(){return new HomeResources.Source(){
        public byte[] original(String name)throws Exception{return originalResource(name);}
        public List<String> dependencies(String name){return resourceDependencies.getOrDefault(name,Collections.emptyList());}
        public long seed(String name)throws Exception{Asset asset=assets.get(name);if(asset==null)throw new IOException("缺少资源："+name);return asset.seed;}
        public byte[] key()throws Exception{return assetKey();}
    };}
    private Map<String,byte[]> homePreviews(long target,long donor)throws Exception{
        Map<String,byte[]> result=new LinkedHashMap<>();
        HomeResources.Source source=homeSource();
        for(String name:HomeResources.previews(target)){
            if(!assets.containsKey(name))continue;
            if(!assets.containsKey(HomeResources.previewSource(name,target,donor)))
                throw new IOException("缺少来源主界面预览，请先下载完整游戏资源");
            result.put(name,HomeResources.replacementPreview(source,name,target,donor));
        }
        return result;
    }
    private void homesPage(){selectedHome=0;showWeb("homes.html","homes");}
    private void homeResult(boolean ok,String message){
        if(diagnostics!=null)diagnostics.record(ok?"INFO":"ERROR","home",message,null);
        if(libraryWeb!=null&&screen.equals("homes"))libraryWeb.evaluateJavascript("homeFinished("+ok+","+JSONObject.quote(message)+")",null);
        else Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }
    private int prepareHomeAudio(VoiceImport voices,Map<String,File> changes,long targetId,long donorId,
                                 boolean restore,CardBackups backups)throws Exception{
        int count=0;
        VoiceImport.Input original=name->{
            Asset asset=assets.get(name);
            return backups.contains(asset.hash)?backups.open(asset.hash):assetInput(asset);
        };
        for(Asset target:assets.values()){
            if(!target.path.startsWith("sound/Android/d/")||!target.path.endsWith("/dx_home_"+targetId+".pck"))continue;
            String donor=target.path.replace("/dx_home_"+targetId+".pck","/dx_home_"+donorId+".pck");
            if(restore||!assets.containsKey(donor)){
                if(!backups.contains(target.hash))continue;
                donor=null;
            }
            count+=voices.home(changes,original,target.path,donor,targetId,donorId);
        }
        return count;
    }
    private void replaceHome(long targetId,long donorId,boolean restore){
        diagnostics.record("INFO","home","写入请求 target="+targetId+"; source="+donorId+"; restore="+restore,null);
        if(busy)return;
        if(master==null){homeResult(false,"请先在设置中通过 Shizuku 读取游戏目录");return;}
        if(gameReader==null||!gameReader.isBinderAlive()){homeResult(false,"请先启动 Shizuku，并在设置中连接游戏目录");return;}
        if(dirty){homeResult(false,"存在未写入的卡牌草稿，请先写入或还原草稿后再替换主界面");return;}
        busy=true;worker.execute(()->{
            File payload=null;
            try(VoiceImport mapper=new VoiceImport(getCacheDir())){
                CardBackups backups=cardBackups();Asset target=assets.get(HomeResources.name(targetId));if(target==null)throw new IOException("此版本缺少目标主界面");
                if(restore){
                    MasterTable updated=removeShelfFiles(-targetId,new boolean[1]);
                    runOnUiThread(()->{master=updated;shelfWritten(-targetId);busy=false;homeResult(true,"已恢复当前版本的原主界面、点击语音和台词。重启游戏查看。");});
                    return;
                }
                inspectHome(targetId,donorId,new AppliedResources(channelFiles()).index(),backups);
                Map<String,byte[]> changes=new LinkedHashMap<>();
                changes.put(target.path,HomeResources.replacement(homeSource(),targetId,donorId));
                changes.putAll(homePreviews(targetId,donorId));
                MasterTable currentMaster=new MasterTable(readAsset(assets.get("Master/mastermemory.bytes")));
                MasterTable defaults=new MasterTable(backups.contains(resourceHash)?backups.read(resourceHash):currentMaster.bytes);
                currentMaster.setHomeMessages(targetId,defaults.homeMessages(donorId));
                if(currentMaster.labelsEdited())changes.put("Master/mastermemory.bytes",currentMaster.encode());
                Map<String,File> audio=new LinkedHashMap<>();
                int audioCount=prepareHomeAudio(mapper,audio,targetId,donorId,false,backups);
                Set<String> hashes=new LinkedHashSet<>(),names=new LinkedHashSet<>(changes.keySet());
                names.addAll(audio.keySet());
                for(String name:names){
                    Asset asset=assets.get(name);
                    if(!backups.contains(asset.hash))backups.captureFrom(asset.hash,assetInput(asset),null);
                    hashes.add(asset.hash);
                }
                backups.record(Collections.singletonMap(-targetId,hashes));
                saveOriginals("主界面备份-"+targetId,backups,hashes,null);
                payload=File.createTempFile("home-write-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){
                    for(Map.Entry<String,byte[]> entry:changes.entrySet()){
                        Asset asset=assets.get(entry.getKey());
                        zipEntry(zip,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,entry.getValue());
                    }
                    for(Map.Entry<String,File> entry:audio.entrySet()){
                        Asset asset=assets.get(entry.getKey());
                        zip.putNextEntry(new ZipEntry("dat/"+asset.hash.substring(0,2)+"/"+asset.hash));
                        java.nio.file.Files.copy(entry.getValue().toPath(),zip);
                        zip.closeEntry();
                    }
                }
                applyGameZip(Uri.fromFile(payload));
                invalidateTextures(hashes);
                editJournal().home(targetId,donorId,false);
                AppliedResources applied=new AppliedResources(channelFiles());
                for(Map.Entry<String,byte[]> entry:changes.entrySet()){
                    String name=entry.getKey();
                    if(!name.equals(LeaderEngine.MASTER))recordApplied(applied,name,assets.get(name).seed,-targetId,new ByteArrayInputStream(entry.getValue()));
                }
                for(Map.Entry<String,File> entry:audio.entrySet()){
                    String name=entry.getKey();
                    recordApplied(applied,name,assets.get(name).seed,-targetId,new FileInputStream(entry.getValue()));
                }
                final MasterTable updated=new MasterTable(currentMaster.encode());final int voices=audioCount;
                runOnUiThread(()->{master=updated;homeResolved(targetId);shelfWritten(-targetId);busy=false;homeResult(true,"已替换主界面，已映射 "+voices+" 条点击语音。备份已保存，重启游戏查看。");});
            }catch(OutOfMemoryError e){diagnostics.record("ERROR","memory","生成主界面时 Java 堆内存不足",e);runOnUiThread(()->{busy=false;homeResult(false,"生成主界面时应用内存不足，请重启工坊后重试，并导出日志反馈。");});
            }catch(Exception e){diagnostics.record("ERROR","home",e.getMessage(),e);runOnUiThread(()->{busy=false;homeResult(false,e.getMessage()==null?e.toString():e.getMessage());});}
            finally{if(payload!=null)payload.delete();}
        });
    }


    private final Object leaderLock=new Object();
    private int leaderTarget;
    private File leaderRoot(Uri tree)throws IOException{
        File root=new File(getCacheDir(),GameDirectories.tag(tree.getPath())+"leader-engine");
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("主战者预览缓存不可用");
        return root;
    }
    private LeaderEngine leaderEngine()throws Exception{
        if(sourceTree==null||master==null)throw new IOException("请先到设置中读取游戏目录");
        System.loadLibrary("atelier_leaders");
        File root=leaderRoot(sourceTree);
        if(!new File(root,"meta").isFile()||!new File(root,"bundle.bin").isFile())throw new IOException("资源索引已过期，请重新读取游戏目录");
        Uri tree=sourceTree;
        CardBackups originals=cardBackups();
        return new LeaderEngine(root,LeaderLibrary.location(getFilesDir()),assets,resourceDependencies,new LeaderEngine.Source(){
            @Override public InputStream open(String hash)throws Exception{
                return resourceInput(tree,"dat/"+hash.substring(0,2)+"/"+hash);
            }
            @Override public byte[] original(String hash)throws Exception{
                return originals.contains(hash)?originals.read(hash):null;
            }
        });
    }
    private void leaderPage(int target){
        leaderTarget=target;
        showWeb("leaders.html","leaders");
    }
    private static boolean isLeaderUri(Uri uri){
        return "https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/leader/");
    }
    private static WebResourceResponse leaderResponse(String mime,InputStream stream,int code){
        Map<String,String> headers=new HashMap<>();
        headers.put("Cache-Control","no-store");headers.put("Access-Control-Allow-Origin","*");
        headers.put("X-Content-Type-Options","nosniff");
        if(mime.equals("text/html"))headers.put("Content-Security-Policy","default-src 'self' data: blob:; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'");
        return new WebResourceResponse(mime,mime.startsWith("image/")||mime.startsWith("audio/")?null:"utf-8",code,code==200?"OK":"Unavailable",headers,stream);
    }
    private WebResourceResponse leaderResource(Uri uri){
        try{
            String op=uri.getPath().substring("/leader/".length());
            if(Arrays.asList("leaders.html","leaders.js","wallpaper.js","wallpaper.css","navigation.js","navigation.css","hero/spine-player.min.js","hero/spine-player.min.css").contains(op)){
                return leaderResponse(op.endsWith(".js")?"application/javascript":op.endsWith(".css")?"text/css":"text/html",getAssets().open(op),200);
            }
            if(!Arrays.asList("leader-picture","leader-list","leader-spine","leader-detail","leader-wav","classic-model","classic-thumb","classic-page","classic-deck","classic-wav","classic-list").contains(op))
                throw new IOException("无效的主战者资源");
            int id=op.endsWith("-list")?0:Integer.parseInt(uri.getQueryParameter("id"));
            int slot=uri.getQueryParameter("slot")==null?0:Integer.parseInt(uri.getQueryParameter("slot"));
            int variant=uri.getQueryParameter("variant")==null?0:Integer.parseInt(uri.getQueryParameter("variant"));
            if(id<0||id>999999||slot<0||slot>9999||variant<0||variant>2)throw new IOException("编号无效");
            byte[] raw;
            synchronized(leaderLock){
                File dir=LeaderLibrary.location(getFilesDir());
                if(op.equals("classic-model")||op.equals("classic-thumb")||op.equals("classic-deck")){
                    String path=op.equals("classic-deck")?"Extras/"+id+"/deck.png":id+(op.equals("classic-model")?".json":".png");
                    return leaderResponse(path.endsWith(".png")?"image/png":"application/json",new FileInputStream(new File(dir,path)),200);
                }
                if(op.equals("classic-wav"))raw=java.nio.file.Files.readAllBytes(new File(dir,"Extras/"+id+"/"+slot+".wem").toPath());
                else{
                    JSONObject request=new JSONObject().put("op",op).put("id",id).put("slot",slot).put("variant",variant)
                            .put("original","1".equals(uri.getQueryParameter("original")));
                    if(!op.endsWith("-wav"))
                        return leaderResponse(op.equals("leader-picture")||op.equals("classic-page")?"image/png":"application/json",leaderEngine().stream(request),200);
                    raw=leaderEngine().read(request);
                }
            }
            File ogg=File.createTempFile("leader-voice-",".ogg",getCacheDir());
            try{AudioEncoder.unpack(this,raw,ogg);return leaderResponse("audio/ogg",new FileInputStream(ogg),200);}
            finally{ogg.delete();}
        }catch(Exception|LinkageError|OutOfMemoryError e){
            String reason=e instanceof OutOfMemoryError?"可用内存不足，请关闭其他应用后重试":String.valueOf(e.getMessage());
            return leaderResponse("text/plain",new ByteArrayInputStream(reason.getBytes(java.nio.charset.StandardCharsets.UTF_8)),404);
        }
    }
    private void installLeaderLibrary(Uri uri){
        if(busy||!"leaders".equals(screen))return;
        busy=true;
        ProgressDialog progress=ProgressDialog.show(this,"导入一代主战者","正在核对图集和语音，请保持工坊开启…",true,false);
        worker.execute(()->{
            try(InputStream in=getContentResolver().openInputStream(uri)){
                int count;
                synchronized(leaderLock){count=LeaderLibrary.install(getFilesDir(),Objects.requireNonNull(in));}
                runOnUiThread(()->{
                    busy=false;progress.dismiss();
                    if(libraryWeb!=null&&"leaders".equals(screen))libraryWeb.evaluateJavascript("leaders.reloadClassic()",null);
                    Toast.makeText(this,"已导入 "+count+" 位一代主战者",1).show();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;progress.dismiss();error(e);});}
        });
    }
    private static String asText(byte[] raw){return new String(raw,java.nio.charset.StandardCharsets.UTF_8);}
    private static JSONObject findLeader(org.json.JSONArray list,int id)throws Exception{
        for(int n=0;n<list.length();n++){JSONObject row=list.getJSONObject(n);if(id==row.getInt("id"))return row;}
        throw new IOException("找不到编号 "+id+" 的主战者，请确认游戏和本地资源库已下载");
    }
    private byte[] replayLeaders(byte[] raw,JSONObject journal,boolean restore)throws Exception{
        JSONObject records=journal.optJSONObject("leaders");
        if(records==null||records.length()==0)return raw;
        synchronized(leaderLock){return leaderEngine().replay(raw,records,restore);}
    }

    /** Merge master edits once and submit a single checked game transaction, also for imported mappings. */
    private String applyLeaderPlan(JSONObject plan)throws Exception{
        synchronized(leaderLock){
            if(plan.length()<1||plan.length()>128)throw new IOException("请选择 1 至 128 个主战者");
            if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先连接 Shizuku");
            activeGameDirectory();
            LeaderEngine engine=leaderEngine();
            org.json.JSONArray list=new org.json.JSONArray(asText(engine.read(new JSONObject().put("op","leader-list")))),classicList=null;
            CardBackups backups=cardBackups();
            JSONObject state=editJournal().read(),records=state.optJSONObject("leaders");
            if(records==null)records=new JSONObject();
            state.put("leaders",records);
            Asset main=assets.get(LeaderEngine.MASTER);
            byte[] initial=readAsset(main),merged=initial;
            Set<String> hashes=new LinkedHashSet<>();
            Map<Long,Set<String>> owners=new LinkedHashMap<>();
            Map<String,byte[]> expected=new HashMap<>();
            File payload=File.createTempFile("leader-change-",".zip",getCacheDir());
            String message="";
            try{
                try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(payload))){
                    for(Iterator<String> it=plan.keys();it.hasNext();){
                        String key=it.next();
                        int target=Integer.parseInt(key);
                        if(!Integer.toString(target).equals(key))throw new IOException("主战者编号无效");
                        JSONObject row=findLeader(list,target),legacy=plan.optJSONObject(key);
                        int donor=legacy==null?plan.getInt(key):legacy.getInt("classic");
                        boolean restore=legacy==null&&donor==0;
                        if(restore&&!records.has(key))throw new IOException("此主战者没有可还原的修改记录");
                        if(legacy!=null&&classicList==null)classicList=new org.json.JSONArray(asText(engine.read(new JSONObject().put("op","classic-list"))));
                        JSONObject source=restore?null:findLeader(legacy==null?list:classicList,donor);
                        if(legacy!=null&&!source.optBoolean("ready"))throw new IOException("此一代主战者缺少完整的语音或立绘，仅支持预览");
                        JSONObject req=new JSONObject().put("op",restore?"leader-restore":"leader-apply")
                                .put("target",target).put("donor",donor).put("classic",legacy!=null);
                        diagnostics.record("INFO","leaders",req.getString("op")+" target="+target+" donor="+donor+" classic="+(legacy!=null),null);
                        Set<String> subset=new LinkedHashSet<>();
                        try(LeaderEngine.Job job=engine.new Job()){
                            JSONObject result=new JSONObject(asText(job.run(req,merged)));
                            message=result.getString("message");
                            for(Map.Entry<String,LeaderEngine.Entry> changed:job.changes().entrySet()){
                                String hash=changed.getKey();
                                if(hash.equals(main.hash))continue;
                                if(!hashes.add(hash))throw new IOException("所选主战者共享资源，请分开处理");
                                job.verify(hash);
                                byte[] bytes=readAsset(assets.get(changed.getValue().path));
                                expected.put(hash,MessageDigest.getInstance("SHA-256").digest(bytes));
                                if(!backups.contains(hash))backups.capture(hash,bytes);
                                out.putNextEntry(new ZipEntry("dat/"+hash.substring(0,2)+"/"+hash));
                                java.nio.file.Files.copy(job.file(hash).toPath(),out);out.closeEntry();
                                subset.add(hash);
                            }
                            merged=java.nio.file.Files.readAllBytes(job.file(main.hash).toPath());
                            if(restore)records.remove(key);
                            else records.put(key,new JSONObject().put("donor",donor).put("classic",legacy!=null)
                                .put("record",result.getJSONObject("record")).put("job",row.getInt("job"))
                                .put("name",row.getString("name")).put("alias",source.getString("name"))
                                .put("modified",System.currentTimeMillis()));
                        }
                        owners.put(LeaderEngine.owner(target),subset);
                    }
                    if(!Arrays.equals(merged,initial)){
                        hashes.add(main.hash);
                        if(!backups.contains(main.hash))backups.capture(main.hash,initial);
                        zipEntry(out,"dat/"+main.hash.substring(0,2)+"/"+main.hash,merged);
                        for(Set<String> subset:owners.values())subset.add(main.hash);
                    }
                }
                MasterTable updated=new MasterTable(merged);
                if(!hashes.isEmpty()){
                    backups.record(owners);
                    saveOriginals("主战者备份-"+(plan.length()==1?plan.keys().next():"0"),backups,hashes,null);
                    if(!Arrays.equals(initial,readAsset(main)))throw new IOException("游戏主数据已变化，请重新读取目录");
                    for(String hash:expected.keySet())if(!Arrays.equals(expected.get(hash),MessageDigest.getInstance("SHA-256").digest(readAsset(byHash(hash)))))
                        throw new IOException("游戏资源已变化，请重新读取目录");
                    applyGameZip(Uri.fromFile(payload));
                    invalidateTextures(hashes);
                }
                editJournal().write(state);
                runOnUiThread(()->master=updated);
                return plan.length()==1?message:"已处理 "+plan.length()+" 位主战者，重启游戏后生效。";
            }finally{payload.delete();}
        }
    }
    private void leaderChange(JSONObject plan,boolean shelf){
        if(busy||dirty||master==null){
            String message="请先读取游戏目录并处理未保存的修改";
            leaderFailure(new IOException(message),shelf);
            return;
        }
        busy=true;worker.execute(()->{
            try{
                String result=applyLeaderPlan(plan);
                runOnUiThread(()->{
                    for(Iterator<String> it=plan.keys();it.hasNext();)shelfWritten(LeaderEngine.owner(Integer.parseInt(it.next())));
                    busy=false;if(shelf){modPage();Toast.makeText(this,result,1).show();}else leaderResult(true,result);
                });
            }catch(Exception|OutOfMemoryError|LinkageError e){
                runOnUiThread(()->{busy=false;leaderFailure(e,shelf);});
            }
        });
    }
    private void leaderFailure(Throwable cause,boolean shelf){
        String message=cause instanceof OutOfMemoryError?"设备内存不足，请关闭其他应用后重试":cause.getMessage();
        if(message==null||message.trim().isEmpty())message="主战者操作未完成";
        if(shelf){error(new IOException(message,cause));return;}
        String id=diagnostics.record("ERROR","leaders",message,cause);
        leaderResult(false,errorAdvice(message)+"\n错误编号 "+id);
    }
    private void leaderResult(boolean ok,String text){
        if(libraryWeb!=null&&"leaders".equals(screen))libraryWeb.evaluateJavascript("leaderResult("+ok+","+JSONObject.quote(text)+")",null);
    }
    private String libraryState="";
    private WebView libraryWeb;
    private LibraryBridge activeBridge;
    private String shelfState="";
    private long modTarget=0;
    // Only the shelf that launched the editor is retained. It owns the decoded
    // thumbnails, scroll position and selection for this one navigation.
    private WebView savedShelf;
    private LibraryBridge savedShelfBridge;
    private String savedShelfServer;
    private final Set<Long> shelfEdits=new LinkedHashSet<>(),shelfArtEdits=new LinkedHashSet<>();
    private void releaseShelf(){
        disposePage(savedShelf);
        savedShelf=null;savedShelfBridge=null;savedShelfServer=null;shelfEdits.clear();shelfArtEdits.clear();
    }
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        // A document picker hides the UI too. Keep the shelf alive across normal file selection.
        if(level==TRIM_MEMORY_RUNNING_LOW||level==TRIM_MEMORY_RUNNING_CRITICAL||level>=TRIM_MEMORY_BACKGROUND){
            workshopInventory.clear();
            releaseShelf();
        }
    }
    private void retainShelf(){
        releaseShelf();
        savedShelf=libraryWeb;savedShelfBridge=activeBridge;savedShelfServer=channelCacheTag();
        libraryWeb=null;activeBridge=null;
        PageMotion.reset(savedShelf);
        savedShelf.clearFocus();savedShelf.onPause();savedShelf.setVisibility(View.INVISIBLE);
    }
    private void shelfWritten(long owner){shelfWritten(owner,true);}
    private void shelfWritten(long owner,boolean refreshImage){
        workshopInventory.clear();
        if(owner!=0&&master!=null)prefs().edit().putLong("modTime"+channelCacheTag()+master.modOwner(owner),System.currentTimeMillis()).apply();
        if(savedShelf==null||owner==0)return;
        long key=master.modOwner(owner);
        shelfEdits.add(key);
        if(refreshImage)shelfArtEdits.add(key);
    }
    private void modPage(){
        boolean resume=modTarget!=0&&savedShelf!=null&&master!=null&&channelCacheTag().equals(savedShelfServer);
        selected=0;modTarget=0;
        if(!resume){releaseShelf();showWeb("mods.html","mods");return;}
        disposePage(libraryWeb);
        libraryWeb=savedShelf;activeBridge=savedShelfBridge;
        savedShelf=null;savedShelfBridge=null;savedShelfServer=null;
        screen="mods";inWorkspace=true;
        org.json.JSONArray keys=new org.json.JSONArray(),art=new org.json.JSONArray();
        for(long id:shelfEdits)keys.put(Long.toString(id));
        for(long id:shelfArtEdits)art.put(Long.toString(id));
        shelfEdits.clear();shelfArtEdits.clear();
        libraryWeb.setVisibility(View.VISIBLE);libraryWeb.onResume();
        PageMotion.reveal(libraryWeb,pageMotion.enter("mods"));
        String revision=keys.length()>0?"window.modInventoryRevision=(window.modInventoryRevision||0)+1;":"";
        libraryWeb.evaluateJavascript(revision+"modShelf.resumeEdit("+keys+","+art+");if(window.updateInbox)window.updateInbox();void 0",null);
    }
    private final class LibraryBridge {
        private final WorkshopVoices workshopVoices=new WorkshopVoices();
        private void libraryReply(String token,JSONObject value){
            if(isDestroyed()||activeBridge!=this||libraryWeb==null)return;
            String json=JSONObject.quote(value.toString()).replace("\u2028","\\u2028").replace("\u2029","\\u2029");
            libraryWeb.evaluateJavascript("window.modLibraryResult?.("+JSONObject.quote(token)+",JSON.parse("+json+"));void 0",null);
        }
        @JavascriptInterface public void modLibrary(String payload,String token){
            if(token==null||token.length()>128)return;
            runOnUiThread(()->{
                if(isDestroyed()||activeBridge!=this)return;
                if(!"mods".equals(screen)||busy||payload==null||payload.length()>5*1024*1024){
                    libraryReply(token,workshopError(busy?"请等待当前操作完成":"当前页面无法操作模组库"));return;
                }
                busy=true;
                worker.execute(()->{
                    JSONObject result;
                    try{
                        result=libraryAction(new JSONObject(payload),this).put("ok",true);
                    }catch(Exception|OutOfMemoryError|LinkageError e){
                        diagnostics.record("WARN","mod-library","模组库操作未完成",e);
                        result=workshopError(e instanceof OutOfMemoryError?"设备内存不足":e.getMessage()==null?"模组库操作未完成":e.getMessage());
                    }
                    JSONObject response=result;
                    runOnUiThread(()->{busy=false;libraryReply(token,response);});
                });
            });
        }
        @JavascriptInterface public int leaderStart(){return master==null?-1:leaderTarget;}
        @JavascriptInterface public void leaderExit(){runOnUiThread(()->{if(activeBridge==this&&!busy){if(leaderTarget>0)modPage();else showHome();}});}
        @JavascriptInterface public void leaderLibrary(){runOnUiThread(()->{
            if(activeBridge!=this||busy||!"leaders".equals(screen))return;
            new AlertDialog.Builder(MainActivity.this).setTitle("导入一代主战者资源库")
              .setMessage("导入 ZIP 需预留 4 GB 空间，将替换现有资源库。\n\n资源交流 QQ 群 1107761091")
              .setNegativeButton("取消",null).setPositiveButton("选择文件",(d,w)->selectFile("application/zip",CLASSIC_LIBRARY)).show();
        });}
        @JavascriptInterface public void leaderApply(String request,boolean restore){runOnUiThread(()->{
            if(activeBridge!=this||!"leaders".equals(screen))return;
            try{
                JSONObject req=new JSONObject(request);
                int target=req.getInt("target"),donor=restore?0:req.getInt("donor");
                if(!restore&&donor<=0)throw new IOException("请选择替换来源");
                JSONObject plan=new JSONObject().put(Integer.toString(target),!restore&&req.optBoolean("classic")?new JSONObject().put("classic",donor):donor);
                leaderChange(plan,false);
            }catch(Exception e){leaderFailure(e,false);}
        });}

        @JavascriptInterface public boolean isInbox(){return screen.equals("inbox");}
        @JavascriptInterface public boolean inboxBusy(){return busy;}
        @JavascriptInterface public String inboxList(){try{return inboxData().toString();}catch(Exception e){return "{\"error\":"+JSONObject.quote(e.toString())+"}";}}
        @JavascriptInterface public void inboxAction(String id,String action,String keys){runOnUiThread(()->{try{
            if(busy)return;File file=incoming(id);
            if(action.equals("apply"))confirmMod(file,keys);
            else if(action.equals("delete"))new AlertDialog.Builder(MainActivity.this).setMessage("删除此待导入包？").setNegativeButton("取消",null).setPositiveButton("删除",(a,b)->{if(file.delete())refreshInbox(false);else error(new IOException("删除失败"));}).show();
        }catch(Exception e){error(e);}});}
        @JavascriptInterface public void inboxBatch(String raw,String action){
            runOnUiThread(()->{try{
                if(busy)return;
                org.json.JSONArray jobs=new org.json.JSONArray(raw);
                if(jobs.length()<2||jobs.length()>500)throw new IOException("请分批处理");
                Set<String> ids=new HashSet<>(),selected=new HashSet<>();
                List<File> files=new ArrayList<>();
                String group=null;
                for(int i=0;i<jobs.length();i++){
                    JSONObject job=jobs.getJSONObject(i);
                    String id=job.getString("id");File file=incoming(id);
                    JSONObject pack=inspectMod(file);
                    String source=pack.optString("publishedPlatform")+":"+pack.optString("publishedServer")+":"+pack.optString("sourceServer");
                    if(!ids.add(id)||!pack.optBoolean("workshop")||group!=null&&!group.equals(source))
                        throw new IOException("请重新选择同来源的工坊下载包");
                    group=source;
                    org.json.JSONArray keys=job.getJSONArray("keys");
                    if(action.equals("apply"))for(int n=0;n<keys.length();n++)
                        if(!selected.add(keys.getString(n)))throw new IOException("同一卡牌只能选择一个版本");
                    files.add(file);
                }
                if(action.equals("delete"))new AlertDialog.Builder(MainActivity.this)
                    .setMessage("删除所选的 "+files.size()+" 个完整下载包？包内全部项目都会移除。")
                    .setNegativeButton("取消",null).setPositiveButton("删除",(d,b)->{
                        if(busy)return;
                        for(File f:files)if(!f.delete()){error(new IOException("删除失败，已停止"));break;}
                        refreshInbox(false);
                    }).show();
                else if(action.equals("apply"))confirmNext(files,jobs,0);
            }catch(Exception e){error(e);}});
        }
        private void confirmNext(List<File> files,org.json.JSONArray jobs,int pos){
            if(pos==files.size()||busy){
                if(pos==files.size())Toast.makeText(MainActivity.this,"已导入 "+pos+" 个下载包，重启游戏后生效",Toast.LENGTH_LONG).show();
                refreshInbox(pos>0);return;
            }
            try{
                confirmMod(files.get(pos),jobs.getJSONObject(pos).getJSONArray("keys").toString(),
                    ()->confirmNext(files,jobs,pos+1), "第 "+(pos+1)+" / "+files.size()+" 包 · ");
            }catch(Exception e){error(e);}
        }
        @JavascriptInterface public int inboxCount(){try{return inbox().list((d,n)->n.endsWith(".zip")).length;}catch(Exception e){return 0;}}
        @JavascriptInterface public boolean paired(){return !pairedPc.isEmpty();}
        @JavascriptInterface public boolean usbReady(){return !usbLink.isEmpty();}
        @JavascriptInterface public void connectMod(String method,String keys){runOnUiThread(()->{try{
            if(method.equals("inbox")){showInbox();return;}
            scanSelection.clear();org.json.JSONArray a=new org.json.JSONArray(keys);
            for(int i=0;i<a.length();i++)scanSelection.add(a.getLong(i));
            if(method.equals("paired")){
                if(!paired()){refreshMods();throw new IOException("二维码已过期，请重新连接电脑");}
                linkTransfer(pairedPc,false);
            }else if(method.equals("usb"))linkTransfer(usbLink,true);
            else{scanToSend=method.equals("scanSend");startActivityForResult(new Intent(MainActivity.this,ScanActivity.class),57);}
        }catch(Exception e){error(e);}});}
        @JavascriptInterface public String modState(){return shelfState;}
        @JavascriptInterface public void refreshWorkshop(){workshopInventory.clear();}
        private String workshopSnapshot(boolean cards,java.util.function.Supplier<String> load){
            if(master==null||dirty||busy||!("workshop".equals(screen)||"mods".equals(screen)))return load.get();
            return workshopInventory.read(cards,master,channelFiles(),hot.version(),load);
        }
        @JavascriptInterface public String modList(){return workshopSnapshot(false,()->readMods(null));}
        @JavascriptInterface public String modItems(String raw){
            try{
                org.json.JSONArray keys=new org.json.JSONArray(raw);
                Set<Long> only=new LinkedHashSet<>();
                for(int i=0;i<keys.length();i++){
                    long owner=Long.parseLong(keys.getString(i));
                    if(owner==0)throw new IllegalArgumentException("模组编号无效");
                    only.add(owner);
                }
                return readMods(only);
            }catch(Exception e){return "{\"error\":"+JSONObject.quote(e.toString())+"}";}
        }
        private String readMods(Set<Long> only){
            try{
                JSONObject result=new JSONObject().put("connected",master!=null).put("server",channelCacheTag());
                org.json.JSONArray items=new org.json.JSONArray();
                result.put("items",items);
                if(only==null)result.put("favorites",new org.json.JSONArray(prefs().getString("modStars"+channelCacheTag(),"[]")));
                if(master==null)return result.toString();
                Map<Long,Set<String>> tags=new LinkedHashMap<>();
                JSONObject stored=new AppliedResources(channelFiles()).index(),edits=editJournal().read();
                for(Iterator<String> it=stored.keys();it.hasNext();){
                    String path=it.next();
                    long owner=stored.getJSONObject(path).getLong("owner");
                    if(!assets.containsKey(path)&&owner<=0)continue;
                    if(owner==0||(only!=null&&!only.contains(master.modOwner(owner))))continue;
                    String label=modPart(path,owner);
                    if(owner<0&&owner>-1000000000L&&pendingHomes.contains(-owner)&&!path.startsWith("sound/"))label="主界面待恢复";
                    tags.computeIfAbsent(owner,k->new LinkedHashSet<>()).add(label);
                }
                for(String section:new String[]{"names","homes","stages"}){
                    JSONObject obj=edits.optJSONObject(section);if(obj==null)continue;
                    for(Iterator<String> it=obj.keys();it.hasNext();){
                        long id=Long.parseLong(it.next());
                        long owner=section.equals("stages")?-1000000000L-id:section.equals("homes")?-id:id;
                        if(only!=null&&!only.contains(master.modOwner(owner)))continue;
                        tags.computeIfAbsent(owner,k->new LinkedHashSet<>()).add(owner>0?"卡名":section.equals("homes")?(pendingHomes.contains(id)?"主界面待恢复":"主界面画面"):"战斗背景");
                        if(owner==10734120L)tags.get(owner).add("召唤物");
                    }
                }
                JSONObject fields=edits.optJSONObject("fields");
                if(fields!=null&&fields.length()>0)for(long card:only==null?master.catalogGroups.keySet():only){
                    if(card<=0||!master.catalogGroups.containsKey(card))continue;
                    for(long rid:master.ownedFieldsFor(card)){
                        if(fields.has(Long.toString(rid))){tags.computeIfAbsent(card,k->new LinkedHashSet<>()).add("战场取景");break;}
                    }
                }
                Map<Long,Set<String>> merged=new LinkedHashMap<>();
                for(Map.Entry<Long,Set<String>> entry:tags.entrySet())
                    merged.computeIfAbsent(master.modOwner(entry.getKey()),k->new LinkedHashSet<>()).addAll(entry.getValue());
                tags=merged;
                Map<Long,org.json.JSONArray> aliases=new HashMap<>();
                for(long alias:master.cardKeys.keySet()){
                    long owner=master.modOwner(alias);
                    if(owner!=alias&&tags.containsKey(owner))
                        aliases.computeIfAbsent(owner,k->new org.json.JSONArray()).put(alias);
                }
                for(long owner:tags.keySet()){
                    long id=owner;String title,group,cover,alias="",fallback;int type=0;
                    String thumb="https://atelier.invalid/thumb/";
                    if(owner>0){
                        if(!master.cardKeys.containsKey(owner))continue;
                        group="cards";title=master.name(id);alias=printed(id);
                        type=master.types.getOrDefault(id,0);String art=master.artwork.get(id);
                        String face="Assets/_Wizard2Resources/Card/Textures/"+art;
                        fallback=thumb+"Card/Header/log_"+art;
                        cover=assets.containsKey(face)?thumb+face:fallback;
                    }else if(owner<=-1000000000L){
                        id=-1000000000L-owner;group="stages";title="场地 "+id;
                        fallback=thumb+String.format(Locale.ROOT,"Battle/Textures/FieldLow/Field%02d",id);
                        cover=stageImageFile((int)id).isFile()?"https://atelier.invalid/stage-image/"+id+"?v="+stageImageFile((int)id).lastModified():fallback;
                    }else{
                        id=-owner;group="homes";title=homeName(id);
                        String donor=edits.optJSONObject("homes")==null?Long.toString(id):edits.getJSONObject("homes").optString(Long.toString(id),Long.toString(id));
                        cover=stored.has(HomeResources.GALLERY+id)?thumb+HomeResources.GALLERY+id:
                            "https://atelier.invalid/original/"+HomeResources.GALLERY+donor;
                        fallback=thumb+"UI/Home/utx_pict_Illustration_"+id;
                    }
                    items.put(new JSONObject().put("index",items.length()).put("key",Long.toString(owner)).put("id",id).put("group",group).put("aliasIds",aliases.get(owner))
                        .put("typ",type).put("cost",master.costs.getOrDefault(id,0)).put("job",master.jobs.getOrDefault(id,0))
                        .put("attack",type==1?master.attack.getOrDefault(id,0):null)
                        .put("health",type==1?master.health.getOrDefault(id,0):null)
                        .put("rar",master.rarities.getOrDefault(id,1)).put("packId",master.packIds.get(id))
                        .put("catalogPacks",owner>0?new org.json.JSONArray(catalogPacks(id)):null)
                        .put("search",owner>0?catalogSearch(id):null)
                        .put("alternate",owner>0&&alternates.containsKey(master.artwork.get(id)))
                        .put("originalCover",owner>0?cover:owner<=-1000000000L?fallback:thumb+"UI/ArtCollection/Textures/BG/bg_artcollection_home_illustration_"+id)
                        .put("name",title).put("alias",alias).put("cover",cover).put("fallback",fallback)
                        .put("modified",prefs().getLong("modTime"+channelCacheTag()+owner,0)).put("tags",new org.json.JSONArray(tags.get(owner))));
                }
                JSONObject leaders=edits.optJSONObject("leaders");
                if(leaders!=null)for(Iterator<String> it=leaders.keys();it.hasNext();){
                    String key=it.next();int id=Integer.parseInt(key);
                    if(only!=null&&!only.contains(LeaderEngine.owner(id)))continue;
                    JSONObject plan=leaders.getJSONObject(key);
                    String cover="https://atelier.invalid/leader/leader-picture?id="+id+"&slot=0";
                    items.put(new JSONObject().put("index",items.length()).put("key",Long.toString(LeaderEngine.owner(id))).put("id",id)
                        .put("group","leaders").put("job",plan.optInt("job",0)).put("typ",0)
                        .put("name",(plan.optBoolean("classic")?"一代 · ":"")+plan.optString("alias",key)).put("alias",plan.optString("name",""))
                        .put("cover",cover).put("originalCover",cover).put("fallback",cover)
                        .put("modified",plan.optLong("modified",0))
                        .put("tags",new org.json.JSONArray(Arrays.asList(plan.optBoolean("classic")?"一代主战者":"主战者","立绘","动作","语音"))));
                }
                new PausedMods(channelFiles()).append(items,only);
                return result.toString();
            }catch(Exception e){return "{\"error\":"+JSONObject.quote(e.toString())+"}";}
        }
        private WorkshopHttp.Download currentDownload;
        @JavascriptInterface public void workshop(String requestId,String action,String paramsJson){
            if(requestId==null||!requestId.matches("[0-9]{1,16}")||action==null)return;
            runOnUiThread(()->{
                if(isDestroyed()||activeBridge!=this||!("mods".equals(screen)||"workshop".equals(screen)))return;
                boolean transfer=action.equals("recoverInventory")||action.equals("publish")||action.equals("resubmit")||action.equals("download");
                if(transfer&&busy){workshopReply(requestId,workshopError("请等待当前操作完成"));return;}
                WorkshopHttp.Download job;
                try{
                    if("cancel_download".equals(action)){
                        String key=new JSONObject(paramsJson).getString("progressId");
                        workshopReply(requestId,currentDownload!=null&&currentDownload.id.equals(key)
                            ?new JSONObject().put("cancelled",currentDownload.cancel())
                            :new JSONObject().put("missing",true));
                        return;
                    }
                    job="download".equals(action)?new WorkshopHttp.Download(new JSONObject(paramsJson).getString("progressId")):null;
                }catch(Exception e){workshopReply(requestId,workshopError("下载编号无效"));return;}
                if(job!=null)currentDownload=job;
                if(transfer)busy=true;
                String server=workshopRegion();
                (transfer?worker:workshopReads).execute(()->{
                    JSONObject result;
                    try{
                        if(paramsJson==null||paramsJson.length()>WorkshopHttp.META_LIMIT+1024)
                            throw new IOException("发布信息过大");
                        result=workshopAction(requestId,action,new JSONObject(paramsJson),server,job);
                    }catch(WorkshopHttp.Rejected e){
                        String error=e.getMessage();
                        try{error=new JSONObject(e.response).optString("error",error);}catch(Exception ignored){}
                        result=workshopError(error);
                    }catch(java.net.SocketTimeoutException e){
                        result=workshopError("连接卡牌创意工坊超时，请稍后重试");
                    }catch(java.net.UnknownHostException|java.net.SocketException e){
                        result=workshopError(BuildInfo.WORKSHOP_URL.startsWith("http://127.0.0.1:")
                            ?"请先启动电脑上的卡牌创意工坊测试版，再通过 USB 连接并映射 18790 端口。":"暂时无法连接卡牌创意工坊，请稍后重试");
                    }catch(OutOfMemoryError e){
                        result=workshopError("当前可用内存不足，操作未完成");
                    }catch(Exception e){
                        result=workshopError(e instanceof IOException&&e.getMessage()!=null&&e.getMessage().matches(".*[一-龥].*")
                            ?e.getMessage():"卡牌创意工坊操作未完成，请刷新后重试");
                    }
                    String data=result.toString();
                    runOnUiThread(()->{
                        if(job!=null)currentDownload=null;
                        if(transfer)busy=false;
                        if(isDestroyed()||activeBridge!=this||libraryWeb==null)return;
                        if(job!=null&&job.cancelled){
                            workshopReply(requestId,new JSONObject(Collections.singletonMap("cancelled",true)));
                            return;
                        }
                        if("download".equals(action))refreshMods();
                        workshopReply(requestId,data);
                    });
                });
            });
        }
        private JSONObject workshopError(String msg){
            return new JSONObject(Collections.singletonMap("error",msg));
        }
        private void workshopReply(String requestId,JSONObject data){workshopReply(requestId,data.toString());}
        private void workshopReply(String requestId,String data){
            if(data.contains("ws1_"))data=data.replaceAll("ws1_[a-f0-9]{64}","[REDACTED]");
            String quoted=JSONObject.quote(data).replace("\u2028","\\u2028").replace("\u2029","\\u2029");
            libraryWeb.evaluateJavascript("window.cardWorkshop&&window.cardWorkshop.reply("+JSONObject.quote(requestId)+",JSON.parse("+quoted+"));void 0",null);
        }
        private void workshopProgress(String requestId,long received,long total,String stage){
            runOnUiThread(()->{
                if(isDestroyed()||activeBridge!=this||libraryWeb==null)return;
                libraryWeb.evaluateJavascript("window.cardWorkshop?.progress?.("+JSONObject.quote(requestId)
                    +",{received:"+received+",total:"+total+",stage:"+JSONObject.quote(stage)+"});void 0",null);
            });
        }
        private JSONObject workshopAction(String requestId,String action,JSONObject p,String server,WorkshopHttp.Download job)throws Exception{
            if("recoverInventory".equals(action))return new JSONObject().put("count",recoverCardIndex());
            if("inventory".equals(action))return new JSONObject(modList());
            if("display".equals(action))return workshopDisplay(p.optString("cardId"),p.optBoolean("light"),
                p.optBoolean("local"),p.optBoolean("voiceIndex"));
            if("voice".equals(action))return workshopVoice(p,server);
            if("foil".equals(action))return workshopFoil(p,server);
            if("info".equals(action))return workshopInfo(server);
            if("installed".equals(action))return WorkshopInstall.installed(channelFiles());
            WorkshopHttp service=workshopClient();
            switch(action){
                case "account":return service.account(p);
                case "updates":return service.updates(p);
                case "report":return service.report(p);
                case "list":{
                    if(p.has("authorId")&&!(p.opt("authorId") instanceof String))throw new IOException("作者编号无效");
                    if(p.has("following")&&!(p.opt("following") instanceof Boolean))throw new IOException("关注筛选条件无效");
                    String[] ids=null;
                    if(p.has("cardIds")){
                        org.json.JSONArray selected=p.optJSONArray("cardIds");
                        if(selected==null||selected.length()>WorkshopHttp.MAX_CARD_IDS)throw new IOException("筛选条件无效");
                        ids=new String[selected.length()];
                        for(int i=0;i<ids.length;i++){
                            Object id=selected.opt(i);
                            if(!(id instanceof String))throw new IOException("筛选卡牌编号无效");
                            ids[i]=(String)id;
                        }
                    }
                    WorkshopCache cache=new WorkshopCache(getCacheDir());
                    return cache.attach(service.listPage(p.optString("platform"),p.optString("server"),
                        p.optString("q").trim(),p.optInt("page",1),p.optBoolean("mine"),ids,p.optString("scope"),
                        p.optString("sort","published"),p.optString("order","desc"),p.optString("kind"),
                        p.optBoolean("favorites"),p.has("workIds")?p.getJSONArray("workIds"):null,p.optString("authorId"),cache.hints(),
                        p.optBoolean("following")));
                }
                case "comments":return service.comments(p);
                case "heart":return service.heart(p);
                case "resubmit":return new JSONObject(service.resubmit(p));
                case "preview":{
                    String variant=p.optString("variant");
                    String url=service.preview(p.getString("id"),variant,WorkshopHttp.member(p));
                    if("thumb".equals(variant))new WorkshopCache(getCacheDir()).remember(p.optString("thumbHash"),url);
                    return new JSONObject().put("url",url);
                }
                case "remove":return new JSONObject(service.remove(p.getString("id")));
                case "download":{
                    WorkshopSelection selection=WorkshopTransfer.validateRequest(p,server);
                    MasterTable data=master;
                    if(data==null)throw new IOException("请先在设置中读取目标游戏，再下载模组");
                    Map<String,Long> cards=new LinkedHashMap<>();
                    for(String key:selection.selected){
                        long source=Long.parseLong(key),card=data.modOwner(source);
                        if(!data.cardKeys.containsKey(source)||!data.catalogGroups.containsKey(card))
                            throw new IOException("当前游戏没有卡牌 "+key+"，请检查游戏版本或区服");
                        if(cards.containsValue(card))throw new IOException("整合包中有多张卡牌对应同一个本地模组");
                        cards.put(key,card);
                    }
                    // The ZIP contains only the selected owners, in original order.
                    p.put("cardIds",new org.json.JSONArray(selection.selected)).put("cardId",selection.selected.iterator().next());
                    boolean added=WorkshopInbox.receive(getCacheDir(),inbox(),(tmp,converted)->{
                        service.selected(p,tmp,job,
                            (received,size,stage)->workshopProgress(requestId,received,size,stage));
                        if(isDestroyed()||data!=master||!workshopRegion().equals(server))throw new IOException("游戏资源已切换，请重新下载");
                        job.convert();
                        workshopProgress(requestId,job.size,job.size,"convert");
                        WorkshopTransfer.convert(tmp,converted,p,server,cards,card->new WorkshopTransfer.Target(){
                            public String variant(int group)throws Exception{return variantArt(card,group);}
                            public Set<String> fieldArts(String art)throws Exception{return data.workshopFieldArts(card,art);}
                            public String material(String art,String mode)throws Exception{
                                if(!assets.containsKey(WorkshopDisplay.FACE+art))throw new IOException("当前游戏缺少闪卡主图 "+art);
                                if(mode.startsWith(FoilRecipe.PREFIX))new FoilRecipe(mode);
                                else if(mode.matches("[0-9]{7,12}")){
                                    if(!assets.containsKey(premiumMaterial(mode)))throw new IOException("当前游戏缺少闪卡来源 "+mode);
                                }else if(!mode.matches("common(?::frost|:silk)?"))throw new IOException("此版本暂不支持该闪卡配方");
                                return premiumMaterial(art);
                            }
                        });
                        JSONObject pack=inspectMod(converted);
                        Set<String> expected=new HashSet<>();
                        for(long id:cards.values())expected.add(Long.toString(id));
                        verifyWorkshopOwners(pack,WorkshopPackage.verifyAll(converted,pack,server,expected));
                        verifyWorkshopClips(pack.getJSONArray("resources"));
                        if(isDestroyed()||data!=master||!workshopRegion().equals(server))throw new IOException("游戏资源已切换，请重新下载");
                    });
                    boolean counted=service.acknowledge(p.getString("id"),job);
                    return new JSONObject().put("counted",counted).put("inbox",true).put("message",added
                        ?"已转换并放入模组管理器的「待导入」，尚未写入游戏":"该模组已在「待导入」中");
                }
                case "publish":{
                    if(master==null||dirty||!workshopRegion().equals(server))throw new IOException("请先读取游戏并保存卡牌改动");
                    MasterTable data=master;
                    List<String> keys=WorkshopPackage.ids(p,true);
                    Set<Long> ids=new LinkedHashSet<>();
                    for(String key:keys){
                        long id=Long.parseLong(key);
                        if(!data.catalogGroups.containsKey(id)||data.modOwner(id)!=id)throw new IOException("模组状态已变化，请重新选择");
                        ids.add(id);
                    }
                    Set<String> expectedVoices=verifyCardAudio(ids);
                    JSONObject info=WorkshopPackage.metadata(workshopInfo(server),p,keys,new JSONObject(readMods(ids)).getJSONArray("items"));
                    File tmp=File.createTempFile("workshop-",".zip",getCacheDir());
                    try{
                        packPortable(tmp,ids,server);
                        JSONObject pack=inspectMod(tmp);
                        verifyWorkshopOwners(pack,WorkshopPackage.verifyAll(tmp,pack,server,keys));
                        WorkshopPackage.verifyPublication(info,pack);
                        WorkshopPackage.verifyVoiceSet(pack,expectedVoices);
                        if(data!=master||dirty||!workshopRegion().equals(server))throw new IOException("游戏资源已变化，请重新选择模组");
                        return new JSONObject(service.publish(info,tmp,p));
                    }finally{tmp.delete();}
                }
                default:throw new IOException("卡牌创意工坊操作无效");
            }
        }
        private JSONObject workshopInfo(String server)throws Exception{
            return new JSONObject().put("platform","android").put("server",server).put("version",BuildInfo.VERSION);
        }
        private Map<String,List<Integer>> workshopBanks(MasterTable data,long card){
            String base=data.artwork.get(card);
            Map<Integer,String> groups=WorkshopDisplay.groups(assets.keySet(),base,data.styleArt.getOrDefault(card,Collections.emptyList()));
            return WorkshopVoices.groupBanks(groups,art->{
                Asset asset=art.equals(base)?voiceAsset(card):voiceForId(data.artVoices.get(art));
                return asset==null?null:asset.path;
            });
        }
        private WorkshopVoices.Tracks workshopTracks(JSONObject index,MasterTable data,long card,Set<String> modified)throws Exception{
            WorkshopVoices.Tracks tracks=new WorkshopVoices.Tracks();
            long owner=data.modOwner(card);
            Map<String,List<Integer>> groups=workshopBanks(data,card);
            for(Iterator<String> it=index.keys();it.hasNext();){
                String path=it.next();
                JSONObject row=index.optJSONObject(path);
                if(row==null||data.modOwner(row.optLong("owner"))!=owner)continue;
                if(modified!=null)modified.add(path);
                if(path.startsWith("sound/Android/d/"))tracks.addGroups(row,groups.get(path));
            }
            return tracks;
        }
        private JSONObject workshopFoil(JSONObject request,String server)throws Exception{
            if(request.has("id"))return workshopClient().foil(request.getString("id"),WorkshopHttp.member(request));
            MasterTable data=master;
            String key=request.optString("cardId");
            if(data==null||!key.matches("[1-9][0-9]{7}"))throw new IOException("请先读取本地卡牌资源");
            long card=Long.parseLong(key);
            if(!data.cardKeys.containsKey(card))throw new IOException("未找到本地卡牌");
            long owner=data.modOwner(card);
            AppliedResources applied=new AppliedResources(channelFiles());
            JSONObject index=applied.index();
            org.json.JSONArray effects=new org.json.JSONArray();
            int total=0;
            for(Iterator<String> it=index.keys();it.hasNext();){
                String name=it.next();
                if(!name.matches("Card/Materials/[0-9]{7,12}_M"))continue;
                JSONObject entry=index.getJSONObject(name);
                if(data.modOwner(entry.getLong("owner"))!=owner)continue;
                byte[] bytes=java.nio.file.Files.readAllBytes(applied.blob(entry).toPath());
                if(!digest(bytes).equals(entry.getString("sha256")))throw new IOException("已保存的闪卡模组损坏");
                JSONObject foil=portableFoil(data,owner,name,entry,bytes);
                if(foil==null)continue;
                total+=FoilRecipe.compactJson(foil).length;
                if(total>WorkshopHttp.FOIL_LIMIT)throw new IOException("闪卡预览数据过大");
                effects.put(foil);
            }
            if(data!=master||!workshopRegion().equals(server))throw new IOException("游戏资源已切换，请重新预览");
            return new JSONObject().put("cardId",key).put("effects",effects);
        }
        private JSONObject workshopVoice(JSONObject request,String server)throws Exception{
            Object value=request.opt("index");
            if(!(value instanceof Integer)||(int)value<0||(int)value>=500)throw new IOException("无效的音轨序号");
            int index=(int)value;
            byte[] clip;
            if(request.has("id"))clip=workshopClient().voice(request.getString("id"),index,WorkshopHttp.member(request));
            else{
                MasterTable data=master;
                if(data==null||!request.optString("cardId").matches("[1-9][0-9]{7}"))
                    throw new IOException("请先读取本地卡牌资源");
                long card=request.getLong("cardId");
                if(!data.cardKeys.containsKey(card))throw new IOException("未找到本地卡牌");
                AppliedResources applied=new AppliedResources(channelFiles());
                clip=workshopTracks(applied.index(),data,card,null).clip(applied,index);
                if(data!=master||!workshopRegion().equals(server))throw new IOException("游戏资源已切换，请重新试听");
            }
            File ogg=File.createTempFile("workshop-voice-",".ogg",getCacheDir());
            try{
                AudioEncoder.unpack(MainActivity.this,clip,ogg);
                String url=workshopVoices.keep(ogg);
                ogg=null;
                return new JSONObject().put("url",url);
            }catch(LinkageError e){throw new IOException("设备未能加载语音解码器",e);}
            finally{if(ogg!=null)ogg.delete();}
        }
        private JSONObject workshopDisplay(String key,boolean light,boolean local,boolean voiceIndex)throws Exception{
            if(!key.matches("[1-9][0-9]{7}"))throw new IOException("卡牌编号无效，请刷新列表");
            long id=Long.parseLong(key);
            MasterTable data=master;
            if(data==null)throw new IOException("请先读取游戏资源");
            String base=data.artwork.get(id);
            int type=data.types.getOrDefault(id,0),rarity=data.rarities.getOrDefault(id,1);
            if(base==null||!data.cardKeys.containsKey(id)||type<1||type>4)
                throw new IOException("当前游戏中未找到这张卡牌");
            org.json.JSONArray voices=null;
            Set<String> modified=light||!local?null:new HashSet<>();
            if(!light&&local){
                try{
                    voices=workshopTracks(new AppliedResources(channelFiles()).index(),data,id,modified).list();
                }catch(Exception e){diagnostics.record("WARN","workshop-index",e.getMessage(),e);}
            }
            Map<Long,float[]> defaults=printedFields;
            JSONObject result=WorkshopDisplay.collect(assets.keySet(),base,evolvedArt(id),symbolTypes(data,id),type,rarity,
                data.styleArt.getOrDefault(id,Collections.emptyList()),modified,
                light?null:(art,original)->data.previewField(id,art,original?defaults:null));
            if(!light){
                if(local)result.put("voices",voices==null?new org.json.JSONArray():voices);
                else if(voiceIndex)result.put("voiceIndex",WorkshopVoices.index(getCacheDir(),workshopBanks(data,id),path->{
                    Asset bank=assets.get(path);
                    if(bank==null)throw new FileNotFoundException();
                    return assetInput(bank);
                }));
                CardBackups originals=cardBackups();
                org.json.JSONArray visuals=result.getJSONArray("visuals");
                for(int i=0;i<visuals.length();i++){
                    JSONObject v=visuals.getJSONObject(i);
                    Asset a=assets.get(v.optString("original").replace("https://atelier.invalid/original/","").split("[?]",2)[0]);
                    boolean baseline=false;
                    if(a!=null && !light && ("before".equals(v.optString("kind"))||"after".equals(v.optString("kind")))){
                        try{
                            baseline=verifiedOriginal(a,originals);
                            if(baseline && a.path.endsWith("_back")){
                                Asset front=assets.get(a.path.substring(0,a.path.length()-5)+"_front");
                                baseline=front!=null && verifiedOriginal(front,originals);
                            }
                        }catch(Exception missing){baseline=false;}
                    }
                    v.put("hasBaseline",baseline);
                    if(baseline){
                        String url=v.getString("original");
                        v.put("original",url+(url.contains("?")?"&":"?")+"verified=1");
                    }
                }
            }
            String name=data.name(id),original=printed(id);
            if(data!=master)throw new IOException("游戏资源已变更，请刷新后重试");
            return result.put("cardId",key).put("name",name).put("originalName",original.isEmpty()?name:original)
                .put("typ",type).put("rar",rarity).put("cost",data.costs.getOrDefault(id,0))
                .put("attack",data.attack.getOrDefault(id,0)).put("health",data.health.getOrDefault(id,0));
        }
        @JavascriptInterface public void toggleMod(String key,String action,String state){
            runOnUiThread(()->{
                if(activeBridge!=this||busy||master==null||!"mods".equals(screen))return;
                try{
                    long owner=Long.parseLong(key);
                    if(!Long.toString(owner).equals(key)||owner==0||master.modOwner(owner)!=owner)
                        throw new IOException("无效的模组编号");
                    if(dirty)throw new IOException("请先保存或取消未提交的修改");
                    changeShelfState(owner,action,state,this);
                }catch(Exception e){error(e);}
            });
        }
        @JavascriptInterface public void modStars(String keys){prefs().edit().putString("modStars"+channelCacheTag(),keys).apply();workshopInventory.clear();}
        @JavascriptInterface public void modExport(String keys){runOnUiThread(()->{try{
            org.json.JSONArray a=new org.json.JSONArray(keys);Set<Long> ids=new HashSet<>();
            for(int i=0;i<a.length();i++)ids.add(a.getLong(i));
            if(!ids.isEmpty())exportConfiguration(0,ids);
        }catch(Exception e){error(e);}});}
        @JavascriptInterface public void uninstallMods(String items,String state){
            runOnUiThread(()->{
                if(activeBridge!=this||busy||master==null||!"mods".equals(screen))return;
                try{
                    if(dirty)throw new IOException("请先保存或取消未提交的修改");
                    ShelfDeletion plan=new ShelfDeletion(new org.json.JSONArray(items),new JSONObject(modList()));
                    JSONObject resume=new JSONObject(state);
                    if(plan.needsGame&&(gameReader==null||!gameReader.isBinderAlive()))throw new IOException("请先连接 Shizuku");
                    AlertDialog dialog=new AlertDialog.Builder(MainActivity.this)
                        .setTitle("删除所选的 "+plan.rows.size()+" 个模组？").setMessage(plan.summary)
                        .setNegativeButton("取消",null)
                        .setPositiveButton("确认删除",(d,n)->deleteShelfSelection(plan,resume,this)).show();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xffca2639);
                }catch(Exception e){error(e);}
            });
        }
        @JavascriptInterface public void uninstallMod(String key,String state){runOnUiThread(()->{
            if(busy||master==null||!"mods".equals(screen))return;
            try{
                long owner=Long.parseLong(key);
                int target=LeaderEngine.id(owner);
                if(target!=0){
                    new AlertDialog.Builder(MainActivity.this).setTitle("还原主战者 "+target+"？")
                        .setMessage("仅还原这位主战者，保留备份。请先关闭游戏。").setNegativeButton("取消",null)
                        .setPositiveButton("确认还原",(d,n)->{try{shelfState=state;leaderChange(new JSONObject().put(Integer.toString(target),0),true);}catch(Exception e){error(e);}}).show();
                    return;
                }
                if(owner==0||master.modOwner(owner)!=owner)return;
                if(dirty)throw new IOException("请先保存或取消未提交的修改");
                if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先连接 Shizuku");
                boolean stage=owner<=-1000000000L;
                long id=stage?-1000000000L-owner:Math.abs(owner);
                String label=owner>0?master.name(owner):stage?"战斗背景 "+id:homeName(id);
                AlertDialog dialog=new AlertDialog.Builder(MainActivity.this).setTitle("卸载「"+label+"」？")
                    .setMessage("编号 "+id+"。请先关闭游戏。将从备份还原此项目的全部修改，保留原始备份。其他勾选项不会一起卸载。")
                    .setNegativeButton("取消",null).setPositiveButton("确认卸载",(d,n)->restoreShelfItem(owner,state)).show();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xffca2639);
            }catch(Exception e){error(e);}
        });}
        @JavascriptInterface public void modEdit(String key,String state){runOnUiThread(()->{
            if(activeBridge!=this||busy||master==null||!"mods".equals(screen))return;
            long owner=Long.parseLong(key);shelfState=state;modTarget=owner;
            retainShelf();
            if(LeaderEngine.id(owner)!=0){leaderPage(LeaderEngine.id(owner));return;}
            if(owner>0){selected=owner;render();}
            else if(owner<=-1000000000L)backgroundPage();else homesPage();
        });}
        @JavascriptInterface public String modTarget(){return Long.toString(modTarget);}

        volatile VoiceBank voiceSource;
        volatile Asset editingVoice;
        volatile long editingVoiceCard;
        @JavascriptInterface public String voiceOptions(){
            org.json.JSONArray list=new org.json.JSONArray();
            try{
                Map<String,Integer> groups=new HashMap<>();
                int group=0;
                for(Map.Entry<String,Asset> e:cardVoices(selected).entrySet()){
                    Asset asset=e.getValue();
                    int target=asset==null?-1:groups.computeIfAbsent(asset.path,k->list.length());
                    list.put(new JSONObject().put("art",e.getKey()).put("group",group++).put("target",target));
                }
            }catch(Exception e){diagnostics.record("WARN","voice","无法读取画版语音",e);}
            return list.toString();
        }
        @JavascriptInterface public void volume(int index,int percent){runOnUiThread(()->{
            if(activeBridge!=this||libraryWeb==null)return;
            if(busy||voiceSource==null||master==null||selected!=editingVoiceCard||editingVoice==null){
                libraryWeb.evaluateJavascript("voiceFailed("+index+")",null);return;
            }
            voiceAsset=editingVoice;voiceIndex=index;stageVoice(null,percent);
        });}
        synchronized WebResourceResponse previewVoice(int index,String art)throws Exception{
            if(!Objects.equals(art,voiceArt)||voiceSource==null)throw new IOException("语音画版已切换");
            File ogg=File.createTempFile("wave-",".ogg",getCacheDir());
            try{
                AudioEncoder.unpack(MainActivity.this,voiceSource.clip(index),ogg);
                WebResourceResponse response=new WebResourceResponse("audio/ogg",null,new FileInputStream(ogg));
                Map<String,String> headers=new HashMap<>();
                headers.put("Access-Control-Allow-Origin","*");headers.put("Cache-Control","no-store");
                response.setResponseHeaders(headers);return response;
            }finally{ogg.delete();} // Android keeps the open stream readable until WebView closes it.
        }
        @JavascriptInterface public String homes(){
            org.json.JSONArray list=new org.json.JSONArray();
            JSONObject history=null;
            try{history=editJournal().read().optJSONObject("homes");}catch(Exception ignored){}
            if(master!=null)for(Map.Entry<Long,String> entry:master.homeNames.entrySet())if(assets.containsKey(HomeResources.name(entry.getKey()))){
                try{list.put(new JSONObject().put("id",entry.getKey()).put("name",entry.getValue())
                    .put("modified",history!=null&&history.has(entry.getKey().toString())).put("pending",pendingHomes.contains(entry.getKey()))
                    .put("cover","UI/Home/utx_pict_Illustration_"+entry.getKey()).put("preview","UI/ArtCollection/Textures/BG/bg_artcollection_home_illustration_"+entry.getKey()));}catch(Exception ignored){}
            }
            return list.toString();
        }
        @JavascriptInterface public String homeCurrent(String value){
            try{long id=Long.parseLong(value);Asset asset=assets.get(HomeResources.name(id));return Long.toString(HomeResources.sourceId(readAsset(asset),assetKey(),asset.seed,id));}catch(Exception e){return value;}
        }
        @JavascriptInterface public void homeWrite(String target,String donor,boolean restore){runOnUiThread(()->{try{replaceHome(Long.parseLong(target),Long.parseLong(donor),restore);}catch(Exception e){homeResult(false,e.getMessage());}});}

        @JavascriptInterface public String catalog(){return workshopSnapshot(true,this::readCatalog);}
        private String readCatalog(){
            JSONObject out=new JSONObject();org.json.JSONArray list=new org.json.JSONArray();
            try{
                out.put("connected",master!=null);
                if(master!=null)for(long id:catalog){
                    int type=master.types.getOrDefault(id,0);String art=master.artwork.get(id);String evo=evolvedArt(id);
                    org.json.JSONArray packs=new org.json.JSONArray(catalogPacks(id));
                    String image="Assets/_Wizard2Resources/Card/Textures/"+art;if(!assets.containsKey(image))image="Card/Header/log_"+art;
                    list.put(new JSONObject().put("id",Long.toString(id)).put("name",master.name(id)).put("original",printed(id))
                        .put("catalogIds",new org.json.JSONArray(master.catalogAliases.getOrDefault(id,Collections.singleton(id))))
                        .put("cost",master.costs.getOrDefault(id,0)).put("job",master.jobs.getOrDefault(id,0))
                        .put("rarity",master.rarities.getOrDefault(id,1)).put("pack",packs.getString(0)).put("packId",master.packIds.get(id)).put("search",catalogSearch(id))
                        .put("packs",packs).put("evoImage",type==1&&evo!=null?"Assets/_Wizard2Resources/Card/Textures/"+evo:"").put("type",type==1?1:type==4?2:3).put("alternate",alternates.containsKey(art)).put("modified",catalogModified(id)).put("image",image));
                }
                out.put("cards",list);
            }catch(Exception e){android.util.Log.e("Atelier","catalog",e);return "{\"error\":\"读取卡牌筛选信息失败\",\"cards\":[]}";}
            return out.toString();
        }
        private JSONObject cardInfo(long id)throws Exception{
            long evo=master.evolved.getOrDefault(id,id);
            return new JSONObject().put("id",""+id).put("name",master.name(id)).put("art",master.artwork.get(id))
                .put("type",master.types.getOrDefault(id,0)).put("rarity",master.rarities.getOrDefault(id,1))
                .put("cost",master.costs.getOrDefault(id,0)).put("attack",master.attack.getOrDefault(id,0)).put("health",master.health.getOrDefault(id,0))
                .put("rule",master.originalLabels.getOrDefault(master.descriptions.get(id),master.originalLabels.getOrDefault("SD_"+id+"_01","")))
                .put("evo",master.originalLabels.getOrDefault(master.descriptions.get(evo),""));
        }
        @JavascriptInterface public void editRelated(String key){runOnUiThread(()->{
            if(master==null||busy||dirty){Toast.makeText(MainActivity.this,"请先处理当前草稿",0).show();return;}
            long id=Long.parseLong(key);if(master.cardKeys.containsKey(id)){selected=id;render();}
        });}
        @JavascriptInterface public String details(){
            JSONObject data=new JSONObject();org.json.JSONArray slots=new org.json.JSONArray();
            try{
                data.put("id",Long.toString(selected)).put("recoveryServer",channelCacheTag()).put("name",master==null?"":master.name(selected)).put("original",printed(selected)).put("connected",master!=null)
                    .put("gamePath",directoryLabel(prefs().getString("source",""))).put("output",directoryLabel(prefs().getString("output",""))).put("backup",directoryLabel(backupLocation())+(prefs().getString("backup","").isEmpty()?"（与导出目录相同）":""));
                if(master!=null&&selected!=0){
                    String base=master.artwork.get(selected);
                    data.put("card",cardInfo(selected));
                    org.json.JSONArray related=new org.json.JSONArray();Set<Long> links=new LinkedHashSet<>(master.links.getOrDefault(selected,Collections.emptySet()));
                    for(long id:new ArrayList<>(links))if(master.types.getOrDefault(id,0)>=5)links.addAll(master.links.getOrDefault(id,Collections.emptySet()));
                    for(long id:links)if(id!=selected&&master.cardKeys.containsKey(id))related.put(cardInfo(id));
                    data.put("related",related);
                    data.put("description",master.descriptions.getOrDefault(selected,"")).put("follower",master.types.getOrDefault(selected,0)==1)
                        .put("alternate",alternates.containsKey(base)).put("voice",voiceAsset(selected)!=null);
                    JSONObject styles=new JSONObject();
                    Map<String,CardArtTargets.Target> targets=cardArtwork(selected);
                    for(CardArtTargets.Target target:targets.values()){
                        String number=target.art,currentBase=target.before;
                        if(!currentBase.equals(base))styles.put(number,new JSONObject().put("black",master.blackArt.contains(currentBase)).put("name",master.variantNames.get(currentBase)));
                        int imageState=target.state;String title=target.label;
                        String[] paths={CardArtTargets.FACE+number,"Card/Header/log_"+number};
                        if(!assets.containsKey(paths[0])&&assets.containsKey("Card/Materials/"+number+"_M"))paths[0]="Card/Materials/"+number+"_M";
                        String[] labels={"卡面","横幅 / 记牌器小图"};
                        boolean layered=assets.containsKey(paths[0]+"_back")&&assets.containsKey(paths[0]+"_front");
                        if(layered)for(String role:new String[]{"back","front"})slots.put(new JSONObject().put("path",paths[0]+"_"+role).put("label",title+" · "+(role.equals("back")?"后景图层":"前景图层")).put("kind",0).put("art",number).put("state",imageState).put("layer",role));
                        for(int i=0;i<2;i++)if((i!=0||!layered)&&assets.containsKey(paths[i]))slots.put(new JSONObject()
                            .put("path",paths[i]).put("label",title+" · "+labels[i]).put("kind",i).put("art",number).put("state",imageState)
                            .put("foil",i==0&&assets.containsKey(premiumMaterial(number)))
                            .put("syncAvailable",i==0&&!CardArtTargets.peers(targets,assets.keySet(),number).isEmpty()));
                    }
                    for(Map.Entry<String,String> icon:cardSymbols(selected,targets).entrySet()){
                        String path=icon.getKey();
                        String art=path.substring(CardArtTargets.CREST.length());
                        Map<String,Integer> kinds=symbolTypes(master,selected);
                        boolean faith=Integer.valueOf(7).equals(kinds.getOrDefault(art,kinds.get(master.artwork.get(selected))));
                        slots.put(new JSONObject().put("path",path).put("label",icon.getValue())
                            .put("kind",faith?3:2).put("art",art));
                    }
                    data.put("styles",styles);
                }
                data.put("rarity",master==null?1:master.rarities.getOrDefault(selected,1));data.put("slots",slots);
            }catch(Exception e){android.util.Log.e("Atelier","details",e);}
            return data.toString();
        }
        @JavascriptInterface public String fields(String art){
            JSONObject data=new JSONObject();
            try{
                String before=beforeArt(art);
                boolean base=before.equals(master.artwork.get(selected));
                org.json.JSONArray current=new org.json.JSONArray(),original=new org.json.JSONArray();
                for(int state=0;state<3;state++){
                    for(float value:base?master.field(selected,state,false):master.resourceField(master.resourceForArt.getOrDefault(before,Long.parseLong(before)),state,false))current.put(value);
                    for(float value:base?master.field(selected,state,true):master.resourceField(master.resourceForArt.getOrDefault(before,Long.parseLong(before)),state,true))original.put(value);
                }
                data.put("current",current).put("original",original);
            }catch(Exception e){
                diagnostics.record("WARN","field","取景读取失败 card="+selected+" art="+art,e);
                try{data.put("error",e instanceof IOException&&e.getMessage()!=null?e.getMessage():"无法读取战场取景参数");}catch(Exception ignored){}
            }
            return data.toString();
        }
        @JavascriptInterface public void saveFields(String art,String json){
            long owner=selected;
            runOnUiThread(()->{try{
                if(master==null||owner!=selected)return;
                org.json.JSONArray values=new org.json.JSONArray(json);if(values.length()!=12)throw new IOException("取景参数无效");
                String before=beforeArt(art);
                MasterTable next=master.copyForEdit();
                for(int state=0;state<3;state++){
                    float[] row=new float[4];for(int i=0;i<4;i++)row[i]=(float)values.getDouble(state*4+i);
                    if(before.equals(master.artwork.get(owner)))next.setField(owner,state,row);else next.setStyleField(owner,before,state,row);
                }
                master=next;recordFieldChange(owner);Toast.makeText(MainActivity.this,"取景已加入待导出的修改",Toast.LENGTH_SHORT).show();
            }catch(Exception e){error(e);}});
        }
        @JavascriptInterface public void chooseImage(String path){runOnUiThread(()->{if(!busy&&assets.containsKey(path)){pickingAsset=assets.get(path);selectFile("image/*",IMAGE);}});}
        @JavascriptInterface public void syncCurrentArt(String card,String art){runOnUiThread(()->copyCurrentArt(card,art));}
        volatile String voiceArt;
        @JavascriptInterface public synchronized String voices(String art){
            org.json.JSONArray list=new org.json.JSONArray();
            editingVoice=null;voiceSource=null;voiceArt=null;
            try{
                long card=selected;
                MasterTable table=master;
                Map<String,Asset> choices=cardVoices(card);
                Asset asset=choices.get(art);
                if(asset==null||!art.equals(choices.entrySet().stream().filter(e->e.getValue()==asset).findFirst().get().getKey()))return "[]";
                VoiceBank bank=new VoiceBank(current(asset));
                Map<Integer,String> labels=bank.labels(VoiceTitles.events(table,card,art));
                editingVoiceCard=card;voiceArt=art;voiceSource=bank;editingVoice=asset;
                List<Integer> order=new ArrayList<>();
                for(int i=0;i<bank.clips.size();i++)order.add(i);
                order.sort(Comparator.comparingInt(i->VoiceTitles.rank(labels.getOrDefault(i,"其他语音"))));
                for(int i:order){
                    String label=labels.getOrDefault(i,"其他语音");
                    int rank=VoiceTitles.rank(label);
                    String group=rank==6?"技能语音":rank==7?"其他语音":"动作语音";
                    list.put(new JSONObject().put("index",i).put("id",Long.toString(bank.clips.get(i).id)).put("label",label).put("group",group));
                }
            }catch(Exception e){android.util.Log.e("Atelier","voices",e);}
            return list.toString();
        }
        @JavascriptInterface public void voice(int index,boolean replace){runOnUiThread(()->{
            if(busy||master==null)return;
            Asset asset=editingVoice;
            if(activeBridge!=this||asset==null||editingVoiceCard!=selected||voiceSource==null)return;
            if(replace){voiceAsset=asset;voiceIndex=index;selectFile("*/*",VOICE);}
            else{
                busy=true;worker.execute(()->{try{byte[] clip=new VoiceBank(current(asset)).clip(index);runOnUiThread(()->{busy=false;playClip(clip);});}
                catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
            }
        });}
        @JavascriptInterface public String foilPresets(String request){
            try{
                JSONObject req=new JSONObject(request);
                if("recovery".equals(req.optString("action")))
                    return FoilPresets.recovery(getFilesDir(),channelCacheTag(),selected,req).toString();
                return FoilPresets.request(getFilesDir(),req).toString();
            }
            catch(Exception e){return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}
        }
        @JavascriptInterface public String foilLibrary(String art){
            try{
                if(!art.matches("[0-9]{5,13}"))throw new IOException("卡面编号无效");
                String target=premiumMaterial(art);
                Asset a=assets.get(target);if(a==null)throw new IOException("找不到闪卡材质");
                List<String> ids=new ArrayList<>();
                for(String path:assets.keySet())if(path.startsWith(FoilRecipe.FOLDER)){
                    String id=path.substring(FoilRecipe.FOLDER.length());
                    if(FoilRecipe.valid(id))ids.add(id);
                }
                Collections.sort(ids);
                byte[] bytes=current(a);TextureBundle.crypt(bytes,assetKey(),a.seed);
                return new JSONObject().put("textures",new org.json.JSONArray(ids)).put("mode",FoilRecipe.installed(new FoilPreview(bytes))).toString();
            }catch(Exception e){return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}
        }
        @JavascriptInterface public String foilTexture(String id){
            try{
                byte[] raw=FoilRecipe.texture(homeSource(),id);
                Bitmap bitmap=new TextureBundle(raw,id).pngBitmap();
                try{
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,bytes))throw new IOException("预览素材压缩失败");
                    return "data:image/png;base64,"+android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP);
                }finally{bitmap.recycle();}
            }catch(Exception|UnsatisfiedLinkError e){return String.valueOf(e.getMessage());}
        }
        @JavascriptInterface public String foilNative(String art,String mode){try{
            FoilPreview model=foilModel(art,mode);UnityTree.Value pointer=model.material.get("m_Shader");int fileId=(int)pointer.get("m_FileID").number();if(fileId<1)throw new IOException("材质未引用共享着色器");String cab=model.files.get(model.materialFile).externals.get(fileId-1);cab=cab.substring(cab.lastIndexOf('/')+1);long shaderId=pointer.get("m_PathID").number();Asset shader=assets.get("shader");if(shader==null)throw new IOException("当前游戏缺少着色器资源");Set<String> keywords=new HashSet<>();UnityTree.Value valid=model.material.optional("m_ValidKeywords");if(valid!=null)for(UnityTree.Value k:valid.array().children)keywords.add(k.text);
            File folder=new File(getCacheDir(),"native-foil");folder.mkdirs();UnityTree.Value tree;

            // Shader type metadata is needed with its body; cache only the selected final program.
            if(!keywords.contains("_UINORMAL_MODE_ON")&&!keywords.contains("_UINORMAL_MODE_OFF")){UnityTree.Value normal=model.floats.get("_UiNormal_Mode");keywords.add(normal!=null&&normal.decimal()!=0?"_UINORMAL_MODE_ON":"_UINORMAL_MODE_OFF");}
            List<String> sorted=new ArrayList<>(keywords);Collections.sort(sorted);File program=new File(folder,"source-v2-"+shader.hash+"-"+Long.toUnsignedString(shaderId)+"-"+Integer.toHexString(sorted.toString().hashCode())+".json");JSONObject result;
            if(program.isFile())result=new JSONObject(new String(java.nio.file.Files.readAllBytes(program.toPath()),"UTF-8"));else{
                byte[] key=assetKey();InputStream encrypted=resourceInput(sourceTree,"dat/"+shader.hash.substring(0,2)+"/"+shader.hash);InputStream decoded=new FilterInputStream(encrypted){long offset;public int read(byte[] b,int off,int len)throws IOException{int n=in.read(b,off,len);for(int i=0;i<n;i++){long p=offset+i;if(p>=256)b[off+i]^=key[(int)((p/8)%key.length)]^(byte)(shader.seed>>>(8*(p%8)));}if(n>0)offset+=n;return n;}public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}public long skip(long n)throws IOException{byte[] b=new byte[8192];long count=0;while(count<n){int k=read(b,0,(int)Math.min(b.length,n-count));if(k<0)break;count+=k;}return count;}};
                tree=NativeFoil.extract(decoded,cab,shaderId,folder);result=NativeFoil.programs(tree,keywords);java.nio.file.Files.write(program.toPath(),result.toString().getBytes("UTF-8"));
            }
            JSONObject inputs=model.nativeInputs();result.put("values",inputs.getJSONObject("values")).put("textures",inputs.getJSONObject("textures"));return result.toString();
        }catch(Throwable e){diagnostics.record("ERROR","native-foil",e.getMessage(),e);return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}}
        @JavascriptInterface public String foilPreview(String art,String mode){try{return foilModel(art,mode).preview().toString();}catch(Exception e){diagnostics.record("ERROR","foil",e.getMessage(),e);return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}}
        @JavascriptInterface public void foilStage(String art,String mode){runOnUiThread(()->stageFoil(art,mode));}
        @JavascriptInterface public String stages(){
            org.json.JSONArray list=new org.json.JSONArray();
            try{List<String> paths=new ArrayList<>(assets.keySet());Collections.sort(paths);for(String path:paths)if(path.startsWith("Battle/Textures/FieldLow/Field"))list.put(new JSONObject().put("path",path).put("name","场地 "+path.substring(path.lastIndexOf("Field")+5)));}catch(Exception e){android.util.Log.e("Atelier","stages",e);}
            return list.toString();
        }
        @JavascriptInterface public void stageImage(String value){runOnUiThread(()->{try{selectedStage=Integer.parseInt(value);if(!busy)selectFile("image/*",STAGE_IMAGE);}catch(Exception e){error(e);}});}
        @JavascriptInterface public boolean stageHasImage(String value){try{return stageImageFile(Integer.parseInt(value)).isFile();}catch(Exception e){return false;}}
        @JavascriptInterface public boolean stageHasPreview(String value){try{return assets.containsKey(StagePreview.name(Integer.parseInt(value)));}catch(Exception e){return false;}}
        @JavascriptInterface public String stageRecipe(String value){try{JSONObject stages=editJournal().read().optJSONObject("stages");JSONObject recipe=stages==null?null:stages.optJSONObject(Integer.toString(Integer.parseInt(value)));return recipe==null?"{}":recipe.toString();}catch(Exception e){diagnostics.record("WARN","background","读取背景设置失败",e);return "{}";}}
        @JavascriptInterface public void stageApply(String value,boolean compatibility,int size,double exposure,boolean neutral,boolean restore,double white){runOnUiThread(()->{try{if(!Double.isFinite(exposure)||exposure< -5||exposure>5)throw new IOException("曝光须在 -5 到 5 之间");stageWrite(Integer.parseInt(value),compatibility,size,(float)exposure,neutral,restore,white);}catch(Exception e){error(e);}});}
        @JavascriptInterface public void stageApplyPreview(String value,boolean compatibility,int size,double exposure,boolean neutral,boolean restore,double white,String preview){
            runOnUiThread(()->{try{
                if(!Double.isFinite(exposure)||Math.abs(exposure)>5||!(size==1024||size==2048))throw new IOException("背景参数无效");
                stageWrite(Integer.parseInt(value),compatibility,size,(float)exposure,neutral,restore,white,preview);
            }catch(Exception e){error(e);}});
        }
        @JavascriptInterface public void action(String value){runOnUiThread(()->{diagnostics.record("INFO","action",value+"; screen="+screen+"; card="+selected,null);
            if(value.equals("back")){if(modTarget!=0)backOneLevel();else{selected=0;showLibrary();}}
            else if(value.equals("game"))autoGame();
            else if(value.equals("manualGame"))gamePathDialog(true);
            else if(value.equals("reloadGame"))reloadGame();
            else if(value.equals("write"))new AlertDialog.Builder(MainActivity.this).setTitle("备份并写入").setMessage("请先关闭游戏。将自动备份并写入全部待应用的卡牌修改，完成后重新启动游戏。").setNegativeButton("取消",null).setPositiveButton("确认写入",(d,w)->{writeGame=true;startExport(false);}).show();
            else if(value.equals("output"))pick(OUTPUT);
            else if(value.equals("backup"))pick(BACKUP);
            else if(value.equals("cleanBackups"))checkBackupCopies(backupLocation(),null);
            else if(value.equals("exportOriginals"))backupTask(backupLocation(),null,true,null);
            else if(value.equals("import"))new AlertDialog.Builder(MainActivity.this).setTitle("导入配置").setMessage("安卓配置将自动备份并写入当前游戏。请关闭游戏后继续；PC 图片配置将先导入草稿。") .setNegativeButton("取消",null).setPositiveButton("选择配置",(d,w)->pickNames()).show();
            else if(value.equals("updates"))checkUpdates(true);else if(value.equals("guide"))guide();
            else if(value.equals("cache")&&"settings".equals(screen))cacheManager(-1);
            else if(value.equals("logs"))exportDiagnostics();
            else if(value.equals("recover"))recoverMaster();
            else if(value.equals("export"))exportConfiguration(0);
            else if(value.equals("restore"))restoreAllChanges();
            else if(master!=null&&selected!=0){
                if(value.equals("exportCard"))exportConfiguration(selected);
                else if(value.equals("restoreCard"))confirmRestoreCard();
                else if(value.equals("alternate"))pickAlternate(selected);
                else if(value.equals("voice")){Asset a=voiceAsset(selected);if(a!=null)selectVoice(a);}
                else if(value.startsWith("field:"))editField(selected,Integer.parseInt(value.substring(6)));
                else if(value.equals("rename"))renameDialog();
            }
        });}
        @JavascriptInterface public void image(String path){runOnUiThread(()->{Asset a=assets.get(path);if(a!=null)previewTexture(a,a.texture());});}
        @JavascriptInterface public String filterState(){return libraryState;}
        @JavascriptInterface public void saveFilters(String state){libraryState=state;}
        @JavascriptInterface public void openCard(String value){runOnUiThread(()->{try{long id=Long.parseLong(value);if(master!=null&&master.cardKeys.containsKey(id)){selected=id;render();}}catch(Exception e){error(e);}});}
        @JavascriptInterface public void back(){runOnUiThread(MainActivity.this::onBackPressed);}
        @JavascriptInterface public void home(){runOnUiThread(MainActivity.this::showHome);}
        @JavascriptInterface public void settings(){runOnUiThread(MainActivity.this::settingsDialog);}
    }
    private void showLibrary(){showWeb("library.html","cards");}
    private void showWeb(String filename,String pageScreen){
        int direction=pageMotion.enter("detail.html".equals(filename)?"detail":pageScreen);
        if(home!=null&&home.getVisibility()==View.VISIBLE){PageMotion.reset(home);home.onPause();home.setVisibility(View.INVISIBLE);}
        screen=pageScreen;inWorkspace=true;
        disposePage(libraryWeb);libraryWeb=null;
        libraryWeb=new WebView(this);libraryWeb.setBackgroundColor(Color.WHITE);libraryWeb.getSettings().setJavaScriptEnabled(true);
        if("mods".equals(pageScreen)||"workshop".equals(pageScreen))
            libraryWeb.getSettings().setMediaPlaybackRequiresUserGesture(false);
        LibraryBridge bridge=new LibraryBridge();
        activeBridge=bridge;
        libraryWeb.addJavascriptInterface(bridge,"Atelier");
        AtelierWall wall=attachAppearance(libraryWeb,"settings".equals(pageScreen));
        libraryWeb.setWebViewClient(new WebViewClient(){
            private boolean entered;
            @Override public void onPageCommitVisible(WebView view,String url){
                if(!entered&&view==libraryWeb){
                    entered=true;
                    PageMotion.reveal(view,direction);
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                Uri uri=req.getUrl();
                WebResourceResponse wallpaper=wall.intercept(uri);if(wallpaper!=null)return wallpaper;
                if(isLeaderUri(uri))return leaderResource(uri);
                if("https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith(WorkshopVoices.PATH)){
                    try{return leaderResponse("audio/ogg",bridge.workshopVoices.open(uri.getPath()),200);}
                    catch(IOException e){return leaderResponse("audio/ogg",new ByteArrayInputStream(new byte[0]),404);}
                }
                if("https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/voice/")){
                    try{return bridge.previewVoice(Integer.parseInt(uri.getLastPathSegment()),uri.getQueryParameter("art"));}
                    catch(Exception|UnsatisfiedLinkError e){return new WebResourceResponse("audio/ogg",null,new ByteArrayInputStream(new byte[0]));}
                }
                if("https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/mod-version/")){
                    try{
                        List<String> segments=uri.getPathSegments();
                        if(segments.size()!=3)throw new IOException();
                        return new WebResourceResponse("image/png",null,new ModLibrary(channelFiles()).cover(
                            Long.parseLong(segments.get(1)),segments.get(2)));
                    }catch(Exception e){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
                }
                if("https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/paused/")){
                    try{
                        File dir=new PausedMods(channelFiles()).folder(Long.parseLong(uri.getLastPathSegment()));
                        return new WebResourceResponse("image/png",null,new FileInputStream(new File(dir,"cover.png")));
                    }catch(Exception e){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
                }
                if("atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/incoming/")){
                    try{
                        File file=incoming(uri.getPathSegments().get(1));JSONObject row=inspectMod(file).getJSONArray("resources").getJSONObject(Integer.parseInt(uri.getLastPathSegment()));
                        String kind=row.getString("kind");if(!kind.equals("scene")&&!kind.equals("image"))throw new IOException();
                        String path=kind.equals("image")?row.getString("file"):"stages/"+(-1000000000L-row.getLong("owner"))+".png";
                        try(ZipFile zip=new ZipFile(file)){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(zipBytes(zip,path,32*1024*1024)));}
                    }catch(Exception e){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
                }
                if("atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/stage-image/")){
                    try{return new WebResourceResponse("image/png",null,new FileInputStream(stageImageFile(Integer.parseInt(uri.getLastPathSegment()))));}catch(Exception e){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
                }
                if(!"https".equals(uri.getScheme())||!"atelier.invalid".equals(uri.getHost())||!(uri.getPath().startsWith("/thumb/")||uri.getPath().startsWith("/original/")||uri.getPath().startsWith("/frame/")))return null;
                try{
                    boolean original=uri.getPath().startsWith("/original/")||"1".equals(uri.getQueryParameter("original")),frame=uri.getPath().startsWith("/frame/");
                    String name=uri.getPath().substring(uri.getPath().indexOf("/",1)+1);if(frame)name="Card/Frame/000/TexturesLow/"+name;Asset asset=assets.get(name);
                    if(asset==null)throw new IOException("未知贴图");
                    File draft=original?null:staged.get(asset.hash);File cache=new File(getCacheDir(),"web-thumb-"+channelCacheTag()+asset.hash+"-"+(original?("1".equals(uri.getQueryParameter("verified"))?"verified-original":"original"):draft==null?"0":Long.toString(draft.lastModified()))+".png");
                    synchronized(MainActivity.this){
                        if("1".equals(uri.getQueryParameter("layers")))return workshopLayers(asset,original);
                        if(cache.length()==0){
                            android.graphics.Bitmap bitmap=previewBitmap(asset,original);
                            android.graphics.Bitmap small=null;
                            File temp=null;
                            try{
                                double scale=name.startsWith(StagePreview.PREFIX)||name.startsWith(HomeResources.GALLERY)
                                    ||name.startsWith(HomeResources.THUMB)?1:
                                    Math.min((frame?256d:512d)/bitmap.getWidth(),1024d/bitmap.getHeight());
                                int w=Math.max(1,(int)Math.round(bitmap.getWidth()*scale));
                                int h=Math.max(1,(int)Math.round(bitmap.getHeight()*scale));
                                small=android.graphics.Bitmap.createScaledBitmap(bitmap,w,h,true);
                                temp=File.createTempFile("preview-", ".tmp", getCacheDir());
                                try(OutputStream out=new FileOutputStream(temp)){
                                    if(!small.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))throw new IOException("保存缩略图失败");
                                }
                                if(!temp.renameTo(cache))throw new IOException("更新缩略图失败");
                            }finally{
                                if(temp!=null)temp.delete();
                                if(small!=null&&small!=bitmap)small.recycle();
                                bitmap.recycle();
                            }
                        }
                    }
                    return webThumbnail(new FileInputStream(cache));
                }catch(Exception|UnsatisfiedLinkError|OutOfMemoryError e){
                    diagnostics.record("WARN","preview",uri.getPath(),e);
                    return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
            }
        });
        pages.addView(libraryWeb);libraryWeb.loadUrl("leaders".equals(pageScreen)?"https://atelier.invalid/leader/leaders.html":"file:///android_asset/"+filename);
    }
    private void render(){
        if(selected==0)showLibrary();else showWeb("detail.html","cards");
        offerCardDraft();
    }
    private String offeredDraft="";
    private boolean draftWarning;
    private void draftFailure(Exception e){
        diagnostics.record("WARN","card-draft","卡名和取景草稿暂存失败",e);
        runOnUiThread(()->{
            if(!isDestroyed()&&!draftWarning){
                draftWarning=true;
                Toast.makeText(this,"卡牌草稿暂存失败，请及时保存更改并检查剩余空间",Toast.LENGTH_LONG).show();
            }
        });
    }
    private void saveCardDraft(){
        if(master==null||loadedResourceIndex==null||worker.isShutdown())return;
        try{
            final CardDraft store=new CardDraft(channelFiles(),loadedResourceIndex);
            final byte[] baseline=master.bytes;
            JSONObject snapshot=dirty?CardDraft.snapshot(master,changed,selected,staged.size()):null;
            worker.execute(()->{
                try{store.save(snapshot,baseline);}
                catch(Exception e){draftFailure(e);}
            });
        }catch(Exception e){draftFailure(e);}
    }
    private void offerCardDraft(){
        if(master==null||dirty||busy||loadedResourceIndex==null||worker.isShutdown())return;
        String key=channelCacheTag()+loadedResourceIndex;
        if(key.equals(offeredDraft))return;
        offeredDraft=key;
        final CardDraft store;
        try{
            store=new CardDraft(channelFiles(),loadedResourceIndex);
            if(!store.exists())return;
        }catch(Exception e){draftFailure(e);return;}
        MasterTable active=master;
        new AlertDialog.Builder(this).setTitle("发现未写入的卡牌草稿")
            .setMessage("可恢复上次暂存的卡名和战场取景。卡图、语音和闪卡文件不包含在内。恢复后仍需你确认写入。")
            .setPositiveButton("恢复到编辑器",(d,n)->{
                if(busy||dirty||active!=master){offeredDraft="";return;}
                busy=true;
                worker.execute(()->{
                    try{
                        JSONObject draft=store.load(active.bytes);
                        Set<Long> owners=new LinkedHashSet<>();
                        MasterTable restored=CardDraft.replay(draft,active,owners);
                        long card=draft.optLong("selected",0);
                        runOnUiThread(()->{
                            busy=false;
                            if(isDestroyed()||active!=master||dirty||!screen.equals("cards")){offeredDraft="";return;}
                            master=restored;changed.addAll(owners);dirty=true;
                            selected=owners.contains(card)?card:owners.iterator().next();
                            render();
                            int omitted=draft.optInt("omitted",0);
                            Toast.makeText(this,"已恢复卡名和取景草稿，尚未写入游戏"+(omitted>0?"。另有 "+omitted+" 个临时资源需重新添加":""),Toast.LENGTH_LONG).show();
                        });
                    }catch(Exception|OutOfMemoryError e){
                        runOnUiThread(()->{busy=false;if(!isDestroyed())error(new IOException(e instanceof OutOfMemoryError?"内存不足，已保留草稿":e.getMessage(),e));});
                    }
                });
            })
            .setNegativeButton("丢弃草稿",(d,n)->{
                if(active!=master||dirty||busy)return;
                worker.execute(()->{try{store.clear();}catch(IOException e){runOnUiThread(()->error(e));}});
            }).setOnCancelListener(d->offeredDraft="").show();
    }
    private void updateControls(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||source==null)return;
        source.setEnabled(!busy);output.setEnabled(!busy);query.setEnabled(master!=null&&!busy);export.setEnabled(dirty&&!busy);
        status.setText(busy?"正在处理资源…":master==null?"请在设置中直接选择游戏 files 目录，受限时使用 Shizuku 读取。":
            "已读取 "+catalog.length+" 张卡牌 · 已编辑 "+changed.size()+" 张");
    }
    private void filterPanel(){
        if(master==null)return;
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);
        panel.addView(button("分类",this::pickCardType));
        addFilter(panel,"费用",new String[]{"全部","0","1","2","3","4","5","6","7","8+"},costFilter+1,n->costFilter=n-1);
        addFilter(panel,"职业",new String[]{"全部","中立","精灵","皇家护卫","巫师","龙族","梦魔","主教","超越者"},jobFilter+1,n->jobFilter=n-1);
        addFilter(panel,"稀有度",new String[]{"全部","铜卡","银卡","金卡","虹卡"},rarityFilter+1,n->rarityFilter=n-1);
        List<String> packs=new ArrayList<>();
        for(long id:catalog)for(String pack:catalogPacks(id))if(!packs.contains(pack))packs.add(pack);
        if(packs.remove("衍生物"))packs.add("衍生物");
        packs.add(0,"全部");
        addFilter(panel,"卡包",packs.toArray(new String[0]),packFilter.isEmpty()?0:packs.indexOf(packFilter),n->packFilter=n==0?"":packs.get(n));
        panel.addView(button("重置筛选",()->{costFilter=-1;jobFilter=-1;rarityFilter=-1;packFilter="";cardType=0;alternateOnly=false;modifiedOnly=false;page=0;render();}));
        new AlertDialog.Builder(this).setTitle("筛选卡牌").setView(panel).setPositiveButton("完成",(d,w)->{page=0;showCards();}).show();
    }
    private void addFilter(LinearLayout panel,String label,String[] options,int current,java.util.function.IntConsumer apply){
        panel.addView(button(label+" · "+options[Math.max(0,current)],()->new AlertDialog.Builder(this).setTitle(label).setSingleChoiceItems(options,current,(d,n)->{apply.accept(n);page=0;showCards();d.dismiss();}).setNegativeButton("取消",null).show()));
    }
    private void pickCardType(){
        String[] labels={"全部","随从","法术","护符"};

        new AlertDialog.Builder(this).setTitle("卡牌分类").setSingleChoiceItems(labels,cardType,(dialog,choice)->{
            cardType=choice;page=0;showCards();dialog.dismiss();
        }).setNegativeButton("取消",null).show();
    }
    private void goToCardPage(int index){
        page=index;
        showCards();
        cardScroll.scrollTo(0,0);
    }
    private void showCards(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||results==null)return;
        results.removeAllViews();if(master==null)return;
        String filter=lastQuery.trim().toLowerCase(Locale.ROOT);
        List<Long> matches=new ArrayList<>();
        for(long id:catalog){
            String name=master.name(id);
            if(!catalogSearch(id).toLowerCase(Locale.ROOT).contains(filter))continue;
            int type=master.types.getOrDefault(id,0);
            int category=type==1?1:type==4?2:type==2||type==3?3:0;
            if(cardType!=0&&category!=cardType)continue;
            if(costFilter>=0&&Math.min(8,master.costs.getOrDefault(id,0))!=costFilter)continue;
            if(jobFilter>=0&&master.jobs.getOrDefault(id,0)!=jobFilter)continue;
            if(rarityFilter>=0&&master.rarities.getOrDefault(id,1)!=rarityFilter+1)continue;
            if(!packFilter.isEmpty()&&!catalogPacks(id).contains(packFilter))continue;
            if(alternateOnly&&!alternates.containsKey(master.artwork.get(id)))continue;
            if(modifiedOnly&&!catalogModified(id))continue;
            matches.add(id);
        }
        int pages=Math.max(1,(matches.size()+35)/36);
        page=Math.min(page,pages-1);
        int columns=getResources().getConfiguration().screenWidthDp>=1000?3:2;
        LinearLayout line=null;int cell=0;
        for(long id:matches.subList(page*36,Math.min((page+1)*36,matches.size()))){
            if(cell%columns==0){line=new LinearLayout(this);results.addView(line);}
            LinearLayout tile=stack();tile.setBackground(outline());tile.setPadding(dp(10),dp(10),dp(10),dp(12));
            android.widget.ImageView image=new android.widget.ImageView(this);image.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);tile.addView(image,new LinearLayout.LayoutParams(-1,dp(95)));
            Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+master.artwork.get(id));if(face!=null)thumbnail(face,image);
            TextView label=text(master.name(id),16);label.setTypeface(null,android.graphics.Typeface.BOLD);label.setPadding(0,dp(10),0,0);tile.addView(label);if(!printed(id).equals(master.name(id)))tile.addView(text("原名 · "+printed(id),12));tile.addView(text(Long.toString(id),12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(4),dp(6),dp(4),dp(6));line.addView(tile,lp);
            tile.setOnClickListener(v->{selected=id;if(!split())render();else{showCards();showEditor();}});
            cell++;
        }
        if(line!=null&&cell%columns!=0)for(int i=cell%columns;i<columns;i++)line.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        if(matches.isEmpty())results.addView(text("没有匹配的卡牌",15));
        if(pages>1){
            LinearLayout pagination=new LinearLayout(this);pagination.setGravity(Gravity.CENTER);
            Button previous=button("上一页",()->goToCardPage(page-1));
            Button next=button("下一页",()->goToCardPage(page+1));
            previous.setEnabled(page>0);next.setEnabled(page+1<pages);
            pagination.addView(previous);pagination.addView(text("  "+(page+1)+" / "+pages+"  ",14));pagination.addView(next);
            results.addView(pagination);
            LinearLayout jump=new LinearLayout(this);jump.setGravity(Gravity.CENTER);
            EditText input=new EditText(this);input.setHint("页码");input.setSingleLine();
            input.setRawInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
            input.setGravity(Gravity.CENTER);input.setSelectAllOnFocus(true);
            input.setContentDescription("跳转到第几页，共 "+pages+" 页");
            Runnable submit=()->{
                if(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(input.getText())>=0)return;
                String value=input.getText().toString().trim();
                int target=value.matches("[0-9０-９]{1,9}")?Integer.parseInt(value):0;
                if(target<1||target>pages){input.setError("请输入 1 到 "+pages+" 的整数");return;}
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(),0);
                goToCardPage(target-1);
            };
            input.setOnEditorActionListener((v,action,event)->{
                if(action==android.view.inputmethod.EditorInfo.IME_ACTION_GO
                        ||event!=null&&event.getKeyCode()==KeyEvent.KEYCODE_ENTER&&event.getAction()==KeyEvent.ACTION_DOWN){
                    submit.run();return true;
                }
                return false;
            });
            jump.addView(input,new LinearLayout.LayoutParams(dp(92),-2));
            jump.addView(button("跳转",submit));results.addView(jump);
        }
    }
    private void showEditor(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||editor==null)return;
        editor.removeAllViews();if(selected==0||master==null)return;
        editor.addView(text(master.name(selected),21));if(!printed(selected).equals(master.name(selected)))editor.addView(text("原名 · "+printed(selected),14));
        EditText name=new EditText(this);name.setSingleLine();name.setText(master.name(selected));name.setHint("自定义卡名");editor.addView(name);
        editor.addView(button("暂存卡名",()->{
            if(busy)return;
            try{
                String next=name.getText().toString().trim();
                if(master.namesMatch(selected,next))return;
                master.rename(selected,next);changed.add(selected);dirty=true;saveCardDraft();
                updateControls();showCards();showEditor();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(name.getWindowToken(),0);
            }catch(Exception e){error(e);}
        }));
        editor.addView(button("恢复默认卡名",()->{
            if(busy)return;
            try{
                String original=printed(selected);
                if(!master.namesMatch(selected,original)){master.rename(selected,original);recordFieldChange(selected);}
                showEditor();
            }catch(Exception e){error(e);}
        }));
        if(alternates.containsKey(master.artwork.get(selected)))editor.addView(button("替换异画卡图与取景",()->pickAlternate(selected)));
        Asset audio=voiceAsset(selected);if(audio!=null)editor.addView(button("动作语音",()->selectVoice(audio)));
        editor.addView(text("卡面与衍生图像",22));
        String[] faceIds={master.artwork.get(selected),master.artwork.get(master.evolved.get(selected))};
        for(int n=0;n<faceIds.length;n++){
            String faceId=faceIds[n];if(faceId==null)continue;
            String[] paths={"Assets/_Wizard2Resources/Card/Textures/"+faceId,"Card/Header/log_"+faceId};
            String[] labels={"卡面","预览横幅 / 记牌器小图"};
            for(int k=0;k<paths.length;k++){
                Asset asset=assets.get(paths[k]);if(asset==null)continue;
                String label=(n==0?"进化前":"进化后")+" · "+labels[k];
                LinearLayout tile=stack();tile.setPadding(dp(12),dp(12),dp(12),dp(12));tile.setBackground(outline());
                android.widget.ImageView preview=new android.widget.ImageView(this);preview.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);tile.addView(preview,new LinearLayout.LayoutParams(-1,dp(k==0?240:90)));thumbnail(asset,preview);
                tile.addView(text(label,18));tile.setOnClickListener(v->previewTexture(asset,label));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(12),0,dp(12));editor.addView(tile,lp);
            }
        }
        editor.addView(button("更多异画和图像",this::chooseTexture));
        if(master.types.getOrDefault(selected,0)==1){
            editor.addView(button("战场取景",()->new AlertDialog.Builder(this)
                .setTitle("战场取景").setItems(new String[]{"常态","进化","超进化"},(d,state)->editField(selected,state)).show()));
        }
    }
    private void editField(long card,int state){
        if(busy)return;
        try{
            float[] values=master.field(card,state,false);
            LinearLayout fields=stack();
            fields.setPadding(dp(20),dp(8),dp(20),0);
            String[] labels={"取景宽度","取景高度","水平偏移","垂直偏移"};
            EditText[] inputs=new EditText[4];
            for(int i=0;i<4;i++){
                LinearLayout row=new LinearLayout(this);
                row.addView(text(labels[i],14),new LinearLayout.LayoutParams(0,-2,1));
                inputs[i]=new EditText(this);
                inputs[i].setSingleLine();
                inputs[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                inputs[i].setText(Float.toString(values[i]));
                row.addView(inputs[i],new LinearLayout.LayoutParams(0,-2,1));
                fields.addView(row);
            }
            ScrollView scroll=new ScrollView(this);scroll.addView(fields);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(new String[]{"常态取景","进化取景","超进化取景"}[state])
                .setView(scroll).setNegativeButton("取消",null).setNeutralButton("恢复默认位置",null).setPositiveButton("保存取景",null).create();
            dialog.show();
            dialog.getButton(-3).setOnClickListener(v->{
                try{master.setField(card,state,null);recordFieldChange(card);dialog.dismiss();}
                catch(Exception e){error(e);}
            });
            dialog.getButton(-1).setOnClickListener(v->{
                try{
                    float[] next=new float[4];
                    for(int i=0;i<4;i++)next[i]=Float.parseFloat(inputs[i].getText().toString());
                    master.setField(card,state,next);recordFieldChange(card);dialog.dismiss();
                }catch(NumberFormatException e){Toast.makeText(this,"请输入完整的小数",Toast.LENGTH_SHORT).show();}
                catch(Exception e){error(e);}
            });
        }catch(Exception e){error(e);}
    }
    private void recordFieldChange(long card){recordFieldChange(card,true);}
    private void recordFieldChange(long card,boolean reload){
        diagnostics.record("INFO","card","草稿更改；card="+card+"; resources="+staged.size(),null);
        if(card!=0)changed.add(card);dirty=true;if(master!=null&&!master.labelsEdited()&&!master.fieldsEdited()&&staged.isEmpty()){changed.clear();dirty=false;}saveCardDraft();updateControls();showCards();if(reload&&screen.equals("cards")&&selected!=0)render();
    }
    private void pick(int request){
        if(request==GAME){
            new AlertDialog.Builder(this).setTitle("读取游戏目录").setItems(new String[]{"直接填写游戏目录","通过 Shizuku 读取","MT 管理器选择目录","系统目录选择器"},(d,n)->{
                if(n<2)gamePathDialog(n==1);
                else if(n==2)openMtDirectoryHelp(request);
                else systemDirectory(request);
            }).setNegativeButton("取消",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle(request==BACKUP?"选择备份目录":"选择导出目录").setItems(new String[]{"系统目录选择器","打开 MT 管理器查看目录"},(d,n)->{
            if(n==0)systemDirectory(request);else openMtDirectoryHelp(request);
        }).setNegativeButton("取消",null).show();
    }
    private void systemDirectory(int request){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(!MtPicker.tryStart(i->startActivityForResult(i,request),intent))
            error(new IOException("无法打开系统目录选择器，请检查系统的「文件」应用是否已启用。"));
    }
    private void openMtDirectoryHelp(int request){
        List<String> editions=MtPicker.installed(getPackageManager());
        if(editions.size()>1){
            String[] names=new String[editions.size()];
            for(int i=0;i<names.length;i++)names[i]=MtPicker.title(editions.get(i));
            new AlertDialog.Builder(this).setTitle("选择 MT 管理器").setItems(names,
                (d,n)->openMtDirectory(request,editions.get(n))).setNegativeButton("取消",null).show();
        }else openMtDirectory(request,editions.isEmpty()?null:editions.get(0));
    }
    private void openMtDirectory(int request,String pkg){
        if(pkg==null||!MtPicker.openApp(this,pkg)){
            Toast.makeText(this,"无法打开 MT，已改用系统目录选择器",Toast.LENGTH_SHORT).show();
            systemDirectory(request);
            return;
        }
        if(request==GAME){gamePathDialog(true);return;}
        EditText input=new EditText(this);input.setSingleLine();input.setText(prefs().getString(request==BACKUP?"backupDirectory":"exportDirectory",request==BACKUP?"/storage/emulated/0/Download/影之工坊备份":"/storage/emulated/0/Download/影之工坊"));
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);panel.addView(input);
        new AlertDialog.Builder(this).setTitle(request==BACKUP?"MT 备份目录":"MT 导出目录").setView(panel).setPositiveButton("保存",(d,w)->{
            String path=input.getText().toString().trim();
            try{String canonical=new File(path).getCanonicalPath();if(!canonical.startsWith("/storage/emulated/0/")||canonical.startsWith("/storage/emulated/0/Android/"))throw new IOException("请选择共享存储中的导出文件夹");
                Runnable save=()->{prefs().edit().putString(request==BACKUP?"backupDirectory":"exportDirectory",canonical).putString(request==BACKUP?"backup":"output",Uri.fromFile(new File(canonical)).toString()).apply();settingsDialog();if(request==OUTPUT&&exportAfterPick){exportAfterPick=false;exportZip();}};
                if(gameReader!=null&&gameReader.isBinderAlive())save.run();
                else{
                    if(!rikka.shizuku.Shizuku.pingBinder())throw new IOException("请先启动 Shizuku");
                    afterShizuku=save;
                    if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();else rikka.shizuku.Shizuku.requestPermission(410);
                }
            }catch(Exception e){error(e);}
        }).setNegativeButton("取消",null).setNeutralButton("改用系统授权",(d,w)->systemDirectory(request)).show();
    }
    // Exports run on the serial worker. Only the URI instance opened for this attempt may be discarded.
    private Uri openedExport;
    private OutputStream exportOutput(Uri target)throws IOException{
        if(!"file".equals(target.getScheme()))return getContentResolver().openOutputStream(target,"w");
        if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("Shizuku 已断开，请重新连接游戏目录或重新选择导出目录");
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try{
            data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(target.getPath());
            if(!gameReader.transact(2,data,reply,0))throw new IOException("导出服务不兼容");
            reply.readException();
            OutputStream stream=new android.os.ParcelFileDescriptor.AutoCloseOutputStream(android.os.ParcelFileDescriptor.CREATOR.createFromParcel(reply));
            openedExport=target;
            return stream;
        }catch(Exception e){throw new IOException(e.getMessage(),e);}
        finally{data.recycle();reply.recycle();}
    }
    private void discardExport(Uri target)throws Exception{
        if(!"file".equals(target.getScheme())){DocumentsContract.deleteDocument(getContentResolver(),target);return;}
        if(gameReader==null||openedExport!=target)return;
        openedExport=null;
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try{data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(target.getPath());gameReader.transact(3,data,reply,0);reply.readException();}
        finally{data.recycle();reply.recycle();}
    }
    private void selectFile(String mime,int request){
        List<String> editions=MtPicker.installed(getPackageManager());
        boolean hidden=editions.isEmpty();
        List<String> names=new ArrayList<>();
        for(String pkg:editions)names.add(MtPicker.title(pkg));
        if(hidden)names.add("MT 管理器");
        names.add("系统文件选择器");
        new AlertDialog.Builder(this).setTitle("选择文件管理器").setItems(names.toArray(new String[0]),(d,n)->{
            MtPicker.Starter start=i->startActivityForResult(i,request);
            if(n<names.size()-1){
                if(hidden){
                    if(MtPicker.openMt(start,MtPicker.STANDARD,mime)||MtPicker.openMt(start,MtPicker.CLONE,mime))return;
                }else if(MtPicker.openMt(start,editions.get(n),mime))return;
                Toast.makeText(this,"无法打开 MT，已改用系统文件选择器",Toast.LENGTH_SHORT).show();
            }
            if(!MtPicker.openSystem(start,mime))error(new IOException("无法打开文件选择器，请检查系统的「文件」应用是否已启用。"));
        }).setNegativeButton("取消",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        if(request==ApkUpdateDialog.INSTALL_PERMISSION){
            if(apkUpdate!=null)apkUpdate.permissionResult();
            return;
        }
        if(request==WALL_IMAGE){
            Uri chosen=result==RESULT_OK?MtPicker.result(intent):null;
            finishWallpaperPicker(chosen!=null&&"content".equals(chosen.getScheme())?chosen:null);
            return;
        }
        if(request==57){if(result==RESULT_OK&&intent!=null)pairPc(intent.getStringExtra("code"),false,scanToSend);return;}
        Uri chosen=result==RESULT_OK?MtPicker.result(intent):null;
        if(chosen==null){
            if(request==OUTPUT)exportAfterPick=false;
            return;
        }
        if(request==CLASSIC_LIBRARY){installLeaderLibrary(chosen);return;}
        if(request==DIAGNOSTICS){writeDiagnostics(chosen,diagnosticDescription);return;}
        if(request==NAMES){importNames(chosen);return;}
        if(request==VOICE){stageVoice(chosen);return;}
        if(request==IMAGE){stageImage(chosen);return;}
        if(request==STAGE_IMAGE){cropStage(chosen);return;}
        Uri folder=chosen;
        try{
            int mask=intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if(!DocumentsContract.isTreeUri(folder))throw new IOException("请选择可授权的目录。当前管理器没有返回目录授权，请使用系统目录选择器。");
            getContentResolver().takePersistableUriPermission(folder,mask);
            if(request==GAME)load(folder);
            if(request==OUTPUT||request==BACKUP){
                if((mask&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0)throw new IOException("此目录不支持写入，请换一个目录");
                prefs().edit().putString(request==BACKUP?"backup":"output",folder.toString()).apply();
                Toast.makeText(this,request==BACKUP?"已保存备份目录":"已保存导出目录",Toast.LENGTH_SHORT).show();if(screen.equals("settings"))settingsDialog();
                if(request==OUTPUT&&exportAfterPick){exportAfterPick=false;exportZip();}
            }
        }catch(Exception e){error(e);}
    }
    private Uri child(Uri tree,String parent,String name)throws IOException {
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try(Cursor cursor=getContentResolver().query(children,columns,null,null,null)){
            while(cursor!=null&&cursor.moveToNext())if(name.equals(cursor.getString(1)))
                return DocumentsContract.buildDocumentUriUsingTree(tree,cursor.getString(0));
        }
        throw new FileNotFoundException("未找到 "+name);
    }
    private void load(Uri tree){
        diagnostics.record("INFO","index","读取游戏索引；shizuku="+(gameReader!=null),null);
        if(busy)return;
        busy=true;updateControls();
        loading=new ProgressDialog(this);loading.setMessage("正在读取游戏资源…");loading.setIndeterminate(true);loading.setCancelable(false);loading.show();
        worker.execute(()->{
            try{
                File db=File.createTempFile("asset-index",".db",getCacheDir());
                String hash,indexFingerprint;MasterTable loaded;
                Map<String,Asset> found=new HashMap<>();Map<String,List<String>> foundDependencies=new HashMap<>();
                try{
                    try(InputStream in=resourceInput(tree,"meta");OutputStream out=new FileOutputStream(db)){copy(in,out);}
                    catch(IOException e){
                        if(GameDirectoryProbe.denied(e))throw new IOException("系统拒绝读取该目录的 meta。请检查 Shizuku 授权，部分手机需要在游戏所在的分身空间运行工坊。",e);
                        if(e.getMessage()!=null&&e.getMessage().contains("ENOENT"))throw new IOException("该路径下未找到 meta。请检查用户编号、游戏包名和资源位置，部分系统会隐藏其他空间的文件。",e);
                        throw e;
                    }
                    indexFingerprint=PausedMods.digest(new FileInputStream(db));
                    try(SQLiteDatabase sqlite=SQLiteDatabase.openDatabase(db.getPath(),null,SQLiteDatabase.OPEN_READONLY);
                        Cursor c=sqlite.rawQuery("SELECT h FROM a WHERE n=?",new String[]{"Master/mastermemory.bytes"})){
                        if(!c.moveToFirst())throw new IOException("索引缺少卡牌主数据");
                        hash=c.getString(0);
                        try(Cursor textures=sqlite.rawQuery("SELECT n,h,e FROM a",null)){
                            while(textures.moveToNext()){
                                String path=textures.getString(0),file=textures.getString(1);
                                if(file!=null&&file.matches("[A-Za-z0-9]{16,128}"))found.put(path,new Asset(path,file,textures.getLong(2)));
                            }
                        }
                        try(Cursor deps=sqlite.rawQuery("SELECT a.n,b.n FROM r JOIN a ON a.i=r.f JOIN a b ON b.i=r.t",null)){
                            while(deps.moveToNext())foundDependencies.computeIfAbsent(deps.getString(0),k->new ArrayList<>()).add(deps.getString(1));
                        }
                    }
                    if(hash==null||!hash.matches("[A-Za-z0-9]{16,128}"))throw new IOException("资源索引包含无效文件名");
                    ByteArrayOutputStream buffer=new ByteArrayOutputStream();
                    try(InputStream in=resourceInput(tree,"dat/"+hash.substring(0,2)+"/"+hash)){copy(in,buffer);}
                    catch(IOException e){
                        if(GameDirectoryProbe.denied(e))throw new IOException("系统拒绝读取 dat 中的卡牌主数据。请检查 Shizuku 授权和游戏所在用户空间。",e);
                        throw new IOException("无法读取索引对应的卡牌主数据。请确认服务器选择正确，进入对应游戏完成资源下载后重试。",e);
                    }
                    loaded=new MasterTable(buffer.toByteArray());
                    File engineDir=leaderRoot(tree);
                    java.nio.file.Files.copy(db.toPath(),new File(engineDir,"meta").toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    java.nio.file.Files.write(new File(engineDir,"bundle.bin").toPath(),assetKey());
                }finally{db.delete();}
                // Third-party changes can keep the same catalog hash across launches.
                String cachePrefix="web-thumb-"+GameDirectories.tag(tree.getPath());
                File[] stale=getCacheDir().listFiles();
                if(stale!=null)for(File f:stale){
                    String file=f.getName();
                    if(file.startsWith(cachePrefix)&&file.endsWith(".png")&&
                       file.substring(cachePrefix.length()).matches("[A-Za-z0-9]{16,128}-.*"))f.delete();
                }
                runOnUiThread(()->{
                    assets.clear();assets.putAll(found);resourceDependencies.clear();resourceDependencies.putAll(foundDependencies);indexAlternates();sourceTree=tree;loadedResourceIndex=indexFingerprint;persistentBackups=null;cachedSkyShader=null;cachedSkyHash=null;
                    for(File f:staged.values())f.delete();staged.clear();stagedVoiceOwners.clear();
                    if(loading!=null){loading.dismiss();loading=null;}
                    releaseShelf();modTarget=0;shelfState="";pendingHomes=Collections.emptySet();
                    master=loaded;printedNames=new HashMap<>();detectChanges(hash);indexStyleAlternates();resourceHash=hash;selected=0;page=0;dirty=false;changed.clear();refreshAppliedOwners();libraryState="";
                    android.util.Log.i("Atelier","Game resources loaded");
                    catalog=loaded.catalogGroups.keySet().stream().sorted().mapToLong(Long::longValue).toArray();
                    prefs().edit().putString("source",tree.toString()).putString("gameDirectory",tree.getPath()).apply();busy=false;updateControls();showCards();showEditor();if(screen.equals("leaders"))leaderPage(0);else if(screen.equals("mods"))modPage();else if(screen.equals("settings"))settingsDialog();else if(screen.equals("background"))backgroundPage();else if(screen.equals("cards"))render();
                });
            }catch(OutOfMemoryError e){
                diagnostics.record("ERROR","memory","读取索引时 Java 堆内存不足",e);
                runOnUiThread(()->{if(loading!=null){loading.dismiss();loading=null;}busy=false;updateControls();error(new IOException("读取游戏资源时应用内存不足，请重启工坊后重试。此次未写入游戏。",e));});
            }catch(Exception e){runOnUiThread(()->{if(loading!=null){loading.dismiss();loading=null;}busy=false;updateControls();error(e);});}
        });
    }
    private static void copy(InputStream in,OutputStream out)throws IOException{
        if(in==null)throw new IOException("无法打开资源文件");
        byte[] buffer=new byte[65536];
        for(int n;(n=in.read(buffer))!=-1;)out.write(buffer,0,n);
    }
    private void pickNames(){
        if(busy||master==null)return;
        selectFile("*/*",NAMES);
    }
    private void importNames(Uri uri){
        diagnostics.record("INFO","config","选择导入配置；provider="+uri.getAuthority(),null);
        if(busy||master==null)return;
        busy=true;updateControls();
        ProgressDialog progress=ProgressDialog.show(this,"导入模组","正在读取配置文件…",true,false);
        worker.execute(()->{
            File file=null;Map<String,File> pending=new LinkedHashMap<>();
            try{
                file=File.createTempFile("config-",".zip",getCacheDir());
                try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(file)){copy(in,out);}
                MasterTable draft;Set<Long> owners=new LinkedHashSet<>();
                JSONObject importedNames=new JSONObject(),importedFields=new JSONObject();
                try(ZipFile zip=new ZipFile(file);VoiceImport voices=new VoiceImport(getCacheDir())){
                    if(zip.size()==1&&zip.getEntry(LEADER_CONFIG)!=null){
                        confirmLeaderImport(new JSONObject(zipText(zip,LEADER_CONFIG,65536)));return;
                    }
                    if(zip.getEntry("atelier-android.json")!=null){
                        JSONObject m=new JSONObject(zipText(zip,"atelier-android.json",8388608));
                        JSONObject plan=portableLeaderPlan(m.getJSONArray("resources"));
                        if(plan.length()>0){confirmLeaderImport(plan);return;}
                        importAndroidConfiguration(zip,m,progress);return;
                    }
                    if(zip.getEntry("manifest.json")!=null){
                        try(InputStream history=getAssets().open("legacy-card-index.bin")){
                            JSONObject legacy=LegacyCardPack.read(zip,history,assets,master);
                            if(legacy!=null){
                                diagnostics.record("INFO","config","读取旧版安卓 MOD，资源数 "+legacy.getJSONArray("resources").length(),null);
                                importAndroidConfiguration(zip,legacy,progress);return;
                            }
                        }
                        if(zip.getEntry("manifest")==null)throw new IOException("此旧包没有卡图或可迁移配置，不能用旧版整表覆盖当前游戏");
                    }
                    draft=master.copyForEdit();
                    org.json.JSONArray items=new org.json.JSONArray(zipText(zip,"manifest",8*1024*1024));
                    for(int i=0;i<items.length();i++){
                        JSONObject item=items.getJSONObject(i);
                        String kind=item.getString("kind");
                        String resource=item.getString("name");long card=Long.parseLong(item.getString("owner"));
                        if(!draft.cardKeys.containsKey(card))throw new IOException("缺少卡牌："+card);
                        if(kind.equals("resource")&&item.has("image")||kind.equals("voice")){
                            String path=resource.replace("sound/Windows/","sound/Android/");
                            Asset target=assets.get(path);if(target==null)throw new IOException("安卓版缺少资源："+path);
                            byte[] packed;
                            if(kind.equals("voice")){
                                org.json.JSONArray media=item.getJSONArray("media");
                                if(!media.isNull(1))throw new IOException("尚不支持嵌入式语音轨");
                                if(!path.startsWith("sound/Android/")||!path.endsWith(".pck"))
                                    throw new IOException("配置中的语音路径无效");
                                voices.clip(target.hash,media.getLong(0),zip,String.valueOf(i),null);
                                owners.add(card);continue;
                            }else{
                                byte[] png=zipBytes(zip,item.getString("image"),16*1024*1024);
                                android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                                android.graphics.BitmapFactory.decodeByteArray(png,0,png.length,bounds);
                                if(bounds.outWidth<1||bounds.outHeight<1||(long)bounds.outWidth*bounds.outHeight>16000000)throw new IOException("配置贴图尺寸无效");
                                android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(png,0,png.length);
                                if(image==null)throw new IOException("配置贴图损坏");
                                byte[] key=assetKey();try{packed=packBitmap(image,texture(target,key),key,target);syncLayerCopies(target,image,key,pending);}finally{image.recycle();}
                            }
                            File temp=File.createTempFile("import-",".dat",getCacheDir());
                            File previous=pending.put(target.hash,temp);if(previous!=null)previous.delete();
                            java.nio.file.Files.write(temp.toPath(),packed);
                            owners.add(card);continue;
                        }
                        if(!resource.equals("Master/mastermemory.bytes"))throw new IOException("此配置缺少可转换的资源："+resource);
                        Object value=new org.json.JSONTokener(zipText(zip,String.valueOf(i),4096)).nextValue();
                        if(kind.equals("card-name")){
                            if(!(value instanceof String))throw new IOException("卡名配置格式无效："+card);
                            draft.rename(card,(String)value);
                            importedNames.put(Long.toString(card),true);
                        }else if(kind.equals("summon-name")&&card==10734120){
                            if(!Objects.equals(draft.byLabel.get("ENT_107341200").get(1),value))throw new IOException("召唤物名称与卡名配置不一致");
                        }else if(kind.equals("field")){
                            for(long resourceId:master.ownedFieldsFor(card))importedFields.put(Long.toString(resourceId),true);
                            org.json.JSONArray before=item.getJSONArray("before");
                            if(!(value instanceof org.json.JSONArray)||before.length()!=12||((org.json.JSONArray)value).length()!=12)throw new IOException("取景配置无效");
                            for(int state=0;state<3;state++){
                                float[] original=draft.field(card,state,true),next=new float[4];
                                for(int j=0;j<4;j++){
                                    
                                    next[j]=(float)((org.json.JSONArray)value).getDouble(state*4+j);
                                }
                                int group=item.optInt("group",0);if(group==0)draft.setField(card,state,next);else{String art=variantArt(card,group);draft.setStyleField(card,art,state,next);}
                            }
                        }else throw new IOException("此配置项暂未支持："+kind);
                        owners.add(card);
                    }
                    voices.prepare(pending,hash->{
                        File stagedBank=staged.get(hash);
                        return stagedBank==null?assetInput(byHash(hash)):new FileInputStream(stagedBank);
                    });
                }
                if(owners.isEmpty())throw new IOException("ZIP 中没有卡牌修改");
                Set<String> incoming=new LinkedHashSet<>();
                for(String key:pending.keySet())incoming.add(byHash(key).path);
                confirmLocalConflicts(incoming,new JSONObject().put("names",importedNames).put("fields",importedFields),true);
                runOnUiThread(()->{for(Map.Entry<String,File> e:pending.entrySet()){File prev=staged.put(e.getKey(),e.getValue());if(prev!=null)prev.delete();}
                    master=draft;changed.addAll(owners);busy=false;dirty=true;saveCardDraft();updateControls();showEditor();showCards();
                    Toast.makeText(this,"已导入 "+owners.size()+" 张卡的配置",Toast.LENGTH_SHORT).show();});
            }catch(ImportCancelled e){
                for(File f:pending.values())f.delete();
                runOnUiThread(()->{busy=false;updateControls();});
            }catch(Exception|OutOfMemoryError e){
                for(File f:pending.values())f.delete();
                Exception failure=e instanceof Exception?(Exception)e:new IOException("导入配置时应用内存不足，请分批导入。",e);
                runOnUiThread(()->{busy=false;updateControls();error(failure);});
            }
            finally{
                if(file!=null)file.delete();
                runOnUiThread(()->{if(!isDestroyed()&&progress.isShowing())progress.dismiss();});
            }
        });
    }
    private static String zipText(ZipFile zip,String name,int limit)throws IOException{
        return new String(zipBytes(zip,name,limit),java.nio.charset.StandardCharsets.UTF_8);
    }
    private static byte[] zipBytes(ZipFile zip,String name,int limit)throws IOException{
        ZipEntry entry=zip.getEntry(name);
        if(entry==null||entry.getSize()<0||entry.getSize()>limit)throw new IOException("ZIP 配置项无效");
        try(DataInputStream in=new DataInputStream(zip.getInputStream(entry))){
            byte[] data=new byte[(int)entry.getSize()];in.readFully(data);
            return data;
        }
    }
    private synchronized CardBackups cardBackups()throws Exception{
        if(persistentBackups==null){File root=new File(channelFiles(),"original-card-resources");CardBackups next=new CardBackups(new File(root,globalGame()?"global-android":"cn-android"));next.migrate(root);persistentBackups=next;}return persistentBackups;
    }
    private Uri createZip(Uri folder,String filename)throws IOException{
        if("file".equals(folder.getScheme()))return Uri.fromFile(new File(folder.getPath(),filename));
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(folder,DocumentsContract.getTreeDocumentId(folder));
        Uri file=DocumentsContract.createDocument(getContentResolver(),parent,"application/zip",filename);
        if(file==null)throw new IOException("目录无法创建 ZIP");return file;
    }
    private static void zipEntry(ZipOutputStream zip,String path,byte[] bytes)throws IOException{
        zip.putNextEntry(new ZipEntry(path));zip.write(bytes);zip.closeEntry();
    }
    private Asset byHash(String hash)throws IOException{
        for(Asset asset:assets.values())if(asset.hash.equals(hash))return asset;
        throw new IOException("当前资源索引缺少备份对应文件，请使用相同游戏版本："+hash);
    }
    private Set<String> cardAssetHashes(long card){
        return cardAssetHashes(card,assets.values());
    }
    private Set<String> cardAssetHashes(long card,Collection<Asset> candidates){
        Set<String> result=new LinkedHashSet<>();
        Set<String> art=new HashSet<>(cardArtwork(card).keySet());String base=master.artwork.get(card);
        if(base!=null){art.add(base);String evo=master.artwork.get(master.evolved.get(card));if(evo!=null)art.add(evo);art.addAll(master.styleArt.getOrDefault(card,Collections.emptyList()));}
        for(long linked:master.links.getOrDefault(card,Collections.emptySet())){
            String number=master.artwork.get(linked);if(number!=null)art.add(number);
        }
        Asset standardVoice=voiceAsset(card);
        if(standardVoice!=null)result.add(standardVoice.hash);
        for(Asset voice:cardVoices(card).values())if(voice!=null)result.add(voice.hash);
        Set<String> exact=CardArtTargets.resources(art,this::premiumMaterial);
        String prefix=base==null?null:base.substring(0,base.length()-2);
        for(Asset asset:candidates){
            String path=asset.path;
            boolean owned=exact.contains(path)||prefix!=null&&(path.startsWith(CardArtTargets.FACE+prefix)
                ||path.startsWith("Card/Header/log_"+prefix)||path.startsWith("Card/Materials/"+prefix)
                ||path.startsWith("Card/MaterialsLow/"+prefix));
            if(owned){
                result.add(asset.hash);
                if(path.startsWith(CardArtTargets.FACE))for(Asset low:layerCopies(path))result.add(low.hash);
            }else if(path.startsWith("Card/IconCrest/CRT_")||path.startsWith("UI/Emblem/utx_tex_em_")){
                for(String number:art){
                    String stem=number.length()>2?number.substring(0,number.length()-2):number;
                    if(path.startsWith("Card/IconCrest/CRT_"+stem)||path.startsWith("UI/Emblem/utx_tex_em_"+stem)){
                        result.add(asset.hash);break;
                    }
                }
            }
        }
        return result;
    }
    // Reconcile only the selected owners. Compare track bytes, never infer changes
    // from the PCK filename. A shared bank needs a unique owner or a stored binding.
    private Set<String> verifyCardAudio(Set<Long> ids)throws Exception{
        CardBackups originals=cardBackups();
        Map<Long,Set<String>> bindings=originals.byOwner();
        Map<String,Set<Long>> owners=new HashMap<>();
        for(Map.Entry<Long,Set<String>> link:bindings.entrySet()){
            if(link.getKey()<=0)continue;
            long owner=master.modOwner(link.getKey());
            for(String hash:link.getValue())owners.computeIfAbsent(hash,k->new HashSet<>()).add(owner);
        }
        Set<String> expected=new HashSet<>(),checked=new HashSet<>();
        AppliedResources store=new AppliedResources(channelFiles());
        JSONObject index=store.index();
        PausedMods paused=new PausedMods(channelFiles());
        boolean[] repaired={false};
        store.recordBatch(batch->{
            for(long id:ids){
                if(id<=0||paused.folder(id).isDirectory())continue;
                Map<String,Asset> banks=new LinkedHashMap<>();
                for(Asset bank:cardVoices(id).values())if(bank!=null)banks.put(bank.path,bank);
                Asset main=voiceAsset(id);if(main!=null)banks.put(main.path,main);
                for(Asset bank:banks.values()){
                    JSONObject row=index.optJSONObject(bank.path);
                    Set<Long> bound=owners.getOrDefault(bank.hash,Collections.emptySet());
                    if(row!=null && master.modOwner(row.optLong("owner"))!=id)continue;
                    if(row==null&&!bound.contains(id))continue;
                    if(!checked.add(bank.path))continue;
                    if(row!=null && (!bank.hash.equals(row.optString("gameHash",bank.hash))||row.optLong("seed")!=bank.seed))
                        throw new IOException("卡牌 "+id+" 的语音资源已更新，请核对后重新保存");
                    File copy=File.createTempFile("voice-audit-",".pck",getCacheDir());
                    try{
                        try(InputStream in=assetInput(bank);OutputStream out=new FileOutputStream(copy)){
                            byte[] buf=new byte[65536];int n,total=0;
                            while((n=in.read(buf))!=-1){
                                if((total+=n)>VoiceBankFile.LIMIT)throw new IOException("语音包过大");
                                out.write(buf,0,n);
                            }
                        }
                        String live=PausedMods.digest(new FileInputStream(copy));
                        if(row!=null&&!live.equals(row.optString("sha256")))
                            throw new IOException("卡牌 "+id+" 的游戏语音和保存记录不一致，请核对后重新保存");
                        org.json.JSONArray recorded=row==null?null:row.optJSONArray("media");
                        org.json.JSONArray media;
                        if(originals.contains(bank.hash)){
                            if(row!=null&&row.has("cardOriginal")&&!PausedMods.digest(originals.open(bank.hash)).equals(row.getString("cardOriginal")))
                                throw new IOException("卡牌 "+id+" 的原始语音备份已变化");
                            media=changedAudio(bank.path,copy);
                        }else{
                            if(recorded==null || recorded.length()==0)throw new IOException("卡牌 "+id+" 缺少原始语音和音轨记录，请重新保存");
                            media=recorded;
                        }
                        Set<Long> changed=WorkshopPackage.trackIds(media);
                        Set<Long> saved=WorkshopPackage.trackIds(recorded);
                        if(!changed.containsAll(saved))throw new IOException("卡牌 "+id+" 的语音记录与实际改动不一致");
                        if(changed.isEmpty())continue;
                        if(row==null&&bound.size()!=1)throw new IOException("卡牌 "+id+" 共用语音包，无法确认归属，请重新保存");
                        if(!changed.equals(saved)){
                            recordApplied(store,batch,bank.path,bank.seed,id,new FileInputStream(copy),media);
                            repaired[0]=true;
                        }
                        for(long track:changed)expected.add(WorkshopPackage.trackKey(""+id,bank.path,track));
                    }finally{copy.delete();}
                }
            }
            for(Iterator<String> it=index.keys();it.hasNext();){
                String path=it.next();
                if(!path.startsWith("sound/Android/d/")||checked.contains(path))continue;
                JSONObject saved=index.optJSONObject(path);
                if(saved==null||saved.optLong("owner")<=0)continue;
                long owner=master.modOwner(saved.optLong("owner"));
                if(ids.contains(owner)&&!paused.folder(owner).isDirectory())
                    throw new IOException("卡牌 "+owner+" 的语音与当前资源不匹配，请先核对语音再投稿");
            }
        });
        if(repaired[0]){workshopInventory.clear();refreshAppliedOwners();}
        return expected;
    }
    // Explicit local repair. Never take a live file as its own baseline or guess a shared bank.
    private int recoverCardIndex()throws Exception{
        if(master==null||dirty||!staged.isEmpty())throw new IOException("请先读取游戏并保存当前修改");
        CardBackups originals=cardBackups();
        AppliedResources store=new AppliedResources(channelFiles());
        JSONObject index=store.index();
        PausedMods paused=new PausedMods(channelFiles());
        Map<String,Asset> paths=new HashMap<>();
        for(Asset asset:assets.values())paths.put(asset.hash,asset);
        Map<String,Long> owners=new HashMap<>();
        for(Map.Entry<Long,Set<String>> e:originals.byOwner().entrySet()){
            long id=e.getKey();
            if(id<=0||!master.cardKeys.containsKey(id))continue;
            long owner=master.modOwner(id);
            Map<String,CardArtTargets.Target> targets=cardArtwork(id);
            Set<String> exact=CardArtTargets.resources(targets.keySet(),this::premiumMaterial);
            exact.addAll(cardSymbols(id,targets).keySet());
            for(Asset voice:cardVoices(id).values())if(voice!=null)exact.add(voice.path);
            Asset base=voiceAsset(id);
            if(base!=null)exact.add(base.path);
            for(String hash:e.getValue()){
                Asset a=paths.get(hash);
                if(a==null||!exact.contains(a.path)||hash.equals(resourceHash))continue;
                owners.merge(hash,owner,(x,y)->x.equals(y)?x:0L);
            }
        }
        int[] count={0};
        store.recordBatch(batch->{
            for(Map.Entry<String,Long> e:owners.entrySet()){
                long owner=e.getValue();Asset a=paths.get(e.getKey());
                if(owner==0||paused.folder(owner).isDirectory()||!originals.contains(a.hash))continue;
                JSONObject row=index.optJSONObject(a.path);
                boolean voice=a.path.startsWith("sound/Android/d/");
                if(row!=null){
                    long existing=master.modOwner(row.optLong("owner"));
                    if(existing!=0&&(existing!=owner||!voice||row.optJSONArray("media")!=null&&row.optJSONArray("media").length()>0))continue;
                    if(!a.hash.equals(row.optString("gameHash"))||row.optLong("seed")!=a.seed)continue;
                }
                String baseline=PausedMods.digest(originals.open(a.hash));
                String live=PausedMods.digest(assetInput(a));
                if(live.equals(baseline)||row!=null&&!live.equals(row.optString("sha256")))continue;
                if(voice){
                    File copy=File.createTempFile("voice-check-",".pck",getCacheDir());
                    try{
                        try(InputStream in=assetInput(a)){java.nio.file.Files.copy(in,copy.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
                        org.json.JSONArray media=changedAudio(a.path,copy);
                        if(media.length()==0||!live.equals(PausedMods.digest(new FileInputStream(copy))))continue;
                        recordApplied(store,batch,a.path,a.seed,owner,new FileInputStream(copy),media);
                    }finally{copy.delete();}
                }else recordApplied(store,batch,a.path,a.seed,owner,assetInput(a),null);
                count[0]++;
            }
        });
        if(count[0]>0)refreshAppliedOwners();
        return count[0];
    }
    private String backupBeforeExport(CardBackups backups,MasterTable data)throws Exception{
        // First-seen blobs are durable app data, never a cache and never overwritten by later exports.
        backups.capture(resourceHash,data.bytes);
        for(String hash:staged.keySet())if(!backups.contains(hash))backups.capture(hash,readAsset(byHash(hash)));
        Map<Long,Set<String>> owners=new LinkedHashMap<>();
        for(long card:changed){
            Set<String> hashes=cardAssetHashes(card);hashes.retainAll(staged.keySet());hashes.add(resourceHash);owners.put(card,hashes);
        }
        Set<String> hashes=new TreeSet<>(staged.keySet());hashes.add(resourceHash);
        String filename=saveOriginals("自动备份",backups,hashes,new TreeSet<>(owners.keySet()));
        backups.record(owners);
        return filename;
    }
    private String saveOriginals(String category,CardBackups backups,Set<String> hashes,Set<Long> cards)throws Exception{
        if(hashes.isEmpty())return "";
        Uri folder=Uri.parse(backupLocation());
        org.json.JSONArray files=new org.json.JSONArray();
        if(cards!=null)for(String hash:new TreeSet<>(hashes)){
            String path="dat/"+hash.substring(0,2)+"/"+hash,sha=PausedMods.digest(backups.open(hash));
            files.put(new JSONObject().put("path",path).put("sha256",sha));
        }
        byte[] info=null;
        if(cards!=null){
            JSONObject manifest=new JSONObject().put("type","original-backup").put("master_hash",resourceHash).put("cards",new org.json.JSONArray(cards)).put("files",files);
            info=manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        String filename="影之工坊-"+category+"-"+System.currentTimeMillis()+".zip";
        File draft=File.createTempFile("originals-",".zip",getCacheDir());
        try{
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(draft)))){
                // Staging only, the library compresses new objects once.
                out.setLevel(0);
                for(String hash:new TreeSet<>(hashes)){
                    out.putNextEntry(new ZipEntry("dat/"+hash.substring(0,2)+"/"+hash));
                    try(InputStream input=backups.open(hash)){copy(input,out);}
                    out.closeEntry();
                }
                if(info!=null)zipEntry(out,"backup.json",info);
            }
            boolean saved=new BackupAccess(this,folder,gameReader).save(filename,draft);
            return saved?"已存入原件库":"已核验并复用原件库中的记录";
        }catch(Exception e){throw new IOException("原件备份未完成，已停止写入。"+e.getMessage(),e);}
        finally{draft.delete();}
    }
    private void checkBackupCopies(String location,String token){
        backupTask(location,token,false,null);
    }
    private void backupTask(String location,String token,boolean export,String record){
        if(busy||!location.equals(backupLocation()))return;
        String output=prefs().getString("output","");
        Uri dest=Uri.parse(output.isEmpty()?"file:///storage/emulated/0/Download/影之工坊":output);
        if(("file".equals(Uri.parse(location).getScheme())||(record!=null&&"file".equals(dest.getScheme())))&&(gameReader==null||!gameReader.isBinderAlive())){
            try{
                if(!rikka.shizuku.Shizuku.pingBinder())throw new IOException("请先启动 Shizuku 或通过系统选择备份目录");
                afterShizuku=()->backupTask(location,token,export,record);
                if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();else rikka.shizuku.Shizuku.requestPermission(410);
            }catch(Exception e){afterShizuku=null;error(e);}
            return;
        }
        busy=true;
        ProgressDialog progress=ProgressDialog.show(this,export?"导出还原包":"清理重复备份",
            export?(record==null?"正在读取还原记录…":"正在校验原件并生成独立 ZIP…"):token==null?"正在逐一核对原件内容…":"正在整理并复核原件库，请勿移动备份…",true,false);
        worker.execute(()->{try{
            BackupAccess access=new BackupAccess(this,Uri.parse(location),gameReader);
            if(export&&record==null){
                String[] names=access.names();
                String[] labels=new String[names.length];
                for(int i=0;i<names.length;i++){
                    String text=names[i].substring("影之工坊-".length(),names[i].length()-4);
                    int cut=text.lastIndexOf('-');
                    if(cut>0&&text.substring(cut+1).matches("[0-9]{13}"))
                        text=text.substring(0,cut)+" · "+new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA).format(new Date(Long.parseLong(text.substring(cut+1))));
                    labels[i]=text;
                }
                runOnUiThread(()->{
                    busy=false;progress.dismiss();if(isDestroyed())return;
                    AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("选择还原记录");
                    if(names.length==0)dialog.setMessage("原件库暂无记录。旧版 ZIP 可直接使用，或先用“清理重复备份”将其整理到原件库。");
                    else dialog.setItems(labels,(d,n)->backupTask(location,null,true,names[n]));
                    dialog.setNegativeButton("取消",null).show();
                });
                return;
            }
            if(export){
                File draft=File.createTempFile("restore-",".zip",getCacheDir());
                Uri doc=null;
                try{
                    access.export(record,draft);
                    doc=createZip(dest,"影之工坊-还原包-"+System.currentTimeMillis()+".zip");
                    try(InputStream in=new FileInputStream(draft);OutputStream out=exportOutput(doc)){copy(in,out);}
                    String message=exportLabel(doc);
                    runOnUiThread(()->{busy=false;progress.dismiss();if(!isDestroyed())new AlertDialog.Builder(this)
                        .setTitle("已导出独立还原包").setMessage(message+"\n\n仅导出原件，未写入游戏。").setPositiveButton("确定",null).show();});
                }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}throw e;}
                finally{draft.delete();}
                return;
            }
            OriginalStore.Report r=access.migrate(token);
            runOnUiThread(()->{
                busy=false;progress.dismiss();if(isDestroyed())return;
                String size=android.text.format.Formatter.formatFileSize(this,Math.abs(r.bytes));
                String warning=r.skipped>0?"\n有 "+r.skipped+" 个无法核验或处理的包，已保留。":"";
                AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("清理重复备份");
                if(token!=null)dialog.setMessage("已整理 "+r.count+" 个旧包，"+(r.bytes>=0?"节省 ":"新增占用 ")+size+"。可按记录导出独立还原包。"+warning).setPositiveButton("完成",null);
                else if(r.count==0)dialog.setMessage("当前目录没有需要整理的旧备份。"+warning).setPositiveButton("确定",null);
                else dialog.setMessage(directoryLabel(location)+"\n\n共 "+r.count+" 个旧包，含 "+r.duplicates+" 份重复原件，重复部分约 "+size+"。将保留每条还原记录，逐项校验后移除已迁移的旧 ZIP。请一起保存所有原件库分卷。"+warning)
                    .setNegativeButton("取消",null).setPositiveButton("确认整理",(d,w)->checkBackupCopies(location,r.token));
                dialog.show();
            });
        }catch(Exception e){runOnUiThread(()->{busy=false;progress.dismiss();error(e);});}});
    }
    private byte[] shelfPreview(JSONObject row){
        Bitmap image=null,thumb=null;
        try{
            Uri cover=Uri.parse(row.getString("cover"));
            if(isLeaderUri(cover)){
                try(InputStream data=leaderResource(cover).getData()){image=android.graphics.BitmapFactory.decodeStream(data);}
            }else if(cover.getPath().startsWith("/stage-image/")){
                File file=stageImageFile(row.getInt("id"));
                android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
                options.inJustDecodeBounds=true;
                android.graphics.BitmapFactory.decodeFile(file.getPath(),options);
                options.inJustDecodeBounds=false;options.inSampleSize=1;
                while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1100)options.inSampleSize*=2;
                image=android.graphics.BitmapFactory.decodeFile(file.getPath(),options);
            }else if(cover.getPath().startsWith("/thumb/")||cover.getPath().startsWith("/original/")){
                boolean original=cover.getPath().startsWith("/original/");
                Asset asset=assets.get(cover.getPath().substring(original?10:7));
                if(asset!=null)image=previewBitmap(asset,original,true);
            }
            if(image==null)return null;
            double s=Math.min(1,560d/Math.max(image.getWidth(),image.getHeight()));
            thumb=Bitmap.createScaledBitmap(image,Math.max(1,(int)(image.getWidth()*s)),Math.max(1,(int)(image.getHeight()*s)),true);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            if(thumb.compress(Bitmap.CompressFormat.PNG,100,bytes))return bytes.toByteArray();
        }catch(Exception|OutOfMemoryError ignored){
            // The editable copy takes precedence over an optional thumbnail.
        }finally{
            if(thumb!=null&&thumb!=image)thumb.recycle();
            if(image!=null)image.recycle();
        }
        return null;
    }
    private String shelfDigest(Asset a)throws Exception{
        return PausedMods.digest(resourceInput(sourceTree,"dat/"+a.hash.substring(0,2)+"/"+a.hash));
    }
    private static String modPart(String path,long owner){
        if(path.startsWith("sound/"))return "语音";
        if(owner<=-1000000000L)return "战斗背景";
        if(owner<0)return "主界面画面";
        if(path.contains("Materials"))return "闪卡";
        return WorkshopSelection.imagePart(path);
    }
    // Read the installed state, not the user's staged artwork. Remember only local revisions that
    // actually exist. The previous-version pointer advances only after the game accepted the write.
    private Map<Long,String> preserveCards(Collection<Long> ids)throws Exception{
        Set<Long> targets=new LinkedHashSet<>();
        for(long id:ids)if(id>0)targets.add(master.modOwner(id));
        Map<Long,String> saved=new LinkedHashMap<>();
        if(targets.isEmpty())return saved;
        ModLibrary library=new ModLibrary(channelFiles());
        Map<Long,JSONObject> rows=activeRows(new LibraryBridge(),targets);
        for(Map.Entry<Long,JSONObject> entry:rows.entrySet()){
            long key=entry.getKey();
            JSONObject item=entry.getValue();
            String title=item.getString("name");
            if(dirty){
                JSONObject names=editJournal().read().optJSONObject("names");
                title=names==null?printed(key):names.optString(Long.toString(key),printed(key));
                if(title.isEmpty())title=Long.toString(key);
                item.put("name",title);
            }
            saved.put(key,archiveShelf(library,key,item,"覆盖前 · "+title,true));
        }
        return saved;
    }
    private void finishCardHistory(Map<Long,String> saved)throws Exception{
        if(saved.isEmpty())return;
        ModLibrary library=new ModLibrary(channelFiles());
        for(Map.Entry<Long,String> card:saved.entrySet())library.markPrevious(card.getKey(),card.getValue());
    }
    private void retireDetached(AppliedResources.Batch batch,Map<Long,String> saved)throws Exception{
        for(Map.Entry<Long,String> card:saved.entrySet()){
            long id=card.getKey();
            JSONObject snapshot=new PausedMods(channelFiles(),id,card.getValue()).read(id);
            if(snapshot.optBoolean("detached"))batch.retire(snapshot.getJSONArray("resources"));
        }
    }
    // Incoming resources carry local targets after conversion. Compare target names as well as
    // semantic master edits, never treating the shared master file as a conflict for every card.
    private String overwriteSummary(Collection<String> names,JSONObject incoming)throws Exception{
        Map<Long,Set<String>> conflicts=new LinkedHashMap<>();
        JSONObject active=new AppliedResources(channelFiles()).index(),current=editJournal().read();
        for(String name:names){
            JSONObject old=active.optJSONObject(name);
            if(old==null)continue;
            long owner=master.modOwner(old.getLong("owner"));
            if(owner!=0)conflicts.computeIfAbsent(owner,k->new LinkedHashSet<>()).add(modPart(name,owner));
        }
        for(String section:new String[]{"names","fields","homes","stages"}){
            JSONObject before=current.optJSONObject(section),after=incoming.optJSONObject(section);
            if(before==null||after==null)continue;
            Set<Long> overlap=new HashSet<>();
            for(Iterator<String> it=after.keys();it.hasNext();){
                String raw=it.next();
                long key=Long.parseLong(raw);
                if("names".equals(section)){
                    key=master.modOwner(key);
                    if(!before.has(raw)&&!before.has(Long.toString(key)))continue;
                    conflicts.computeIfAbsent(key,k->new LinkedHashSet<>()).add("卡名");
                }else if(before.has(raw))overlap.add(key);
            }
            if(overlap.isEmpty())continue;
            if("fields".equals(section)){
                for(long card:master.catalogGroups.keySet())if(!Collections.disjoint(overlap,master.ownedFieldsFor(card)))
                    conflicts.computeIfAbsent(master.modOwner(card),k->new LinkedHashSet<>()).add("战场取景");
            }else for(long id:overlap){
                boolean stage="stages".equals(section);
                conflicts.computeIfAbsent(stage?-1000000000L-id:-id,k->new LinkedHashSet<>()).add(stage?"战斗背景":"主界面画面");
            }
        }
        StringBuilder details=new StringBuilder();
        for(Map.Entry<Long,Set<String>> item:conflicts.entrySet()){
            long owner=item.getKey();
            details.append("\n").append(owner>0?master.name(owner)+" · "+owner:owner<=-1000000000L?
                "场地 "+(-1000000000L-owner):"主界面 "+(-owner)).append("　").append(TextUtils.join("、",item.getValue()));
        }
        return details.toString();
    }
    // For local files there is no inbox selection page. Pause the worker with the already checked
    // ZIP still open, so the file cannot be swapped between confirmation and import.
    private void confirmLocalConflicts(Collection<String> names,JSONObject incoming,boolean draft)throws Exception{
        String conflicts=overwriteSummary(names,incoming);
        if(conflicts.isEmpty())return;
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        boolean[] accepted={false};
        runOnUiThread(()->{
            if(isDestroyed()||isFinishing()){done.countDown();return;}
            new AlertDialog.Builder(this).setTitle("确认覆盖已有修改")
                .setMessage("以下项目已有本地修改。"+conflicts+"\n\n"+
                    (draft?"将先导入编辑草稿，写入时自动保留原卡牌模组。":"覆盖前会自动保留原卡牌模组。请先关闭游戏。"))
                .setNegativeButton("取消",null).setPositiveButton("继续导入",(dialog,which)->accepted[0]=true)
                .setOnDismissListener(dialog->done.countDown()).show();
        });
        while(!done.await(500,java.util.concurrent.TimeUnit.MILLISECONDS))
            if(isDestroyed()||isFinishing())throw new ImportCancelled();
        if(!accepted[0]||isDestroyed()||isFinishing())throw new ImportCancelled();
    }
    private static final class ImportCancelled extends IOException{}
    private Map<Long,JSONObject> activeRows(LibraryBridge bridge,Set<Long> owners)throws Exception{
        Map<Long,JSONObject> rows=new LinkedHashMap<>();
        if(owners.isEmpty())return rows;
        JSONObject result=new JSONObject(bridge.readMods(owners));
        if(result.has("error"))throw new IOException(result.getString("error"));
        org.json.JSONArray items=result.getJSONArray("items");
        for(int i=0;i<items.length();i++){
            JSONObject row=items.getJSONObject(i);
            if(row.optBoolean("enabled",true)&&owners.contains(row.getLong("key")))
                rows.put(row.getLong("key"),row);
        }
        return rows;
    }
    private JSONObject libraryAction(JSONObject request,LibraryBridge bridge)throws Exception{
        String action=request.getString("action");
        ModLibrary library=new ModLibrary(channelFiles());
        JSONObject result=new JSONObject();
        if("read".equals(action))return library.read();
        if("write".equals(action)){library.write(request.getJSONObject("data"));return result;}
        if("stats".equals(action)){
            Map<Long,Long> fieldOwners=new HashMap<>();
            if(master!=null)for(long card:master.catalogGroups.keySet())
                for(long field:master.ownedFieldsFor(card))fieldOwners.put(field,master.modOwner(card));
            return library.stats(cardBackups(),k->master==null?k:master.modOwner(k),fieldOwners,getCacheDir())
                .put("connected",master!=null);
        }
        String key=request.getString("key");
        long owner=Long.parseLong(key);
        if(owner==0||owner==Long.MIN_VALUE||!Long.toString(owner).equals(key))throw new IOException("无效的模组编号");
        if("versions".equals(action))return library.versions(owner);
        if("exportVersion".equals(action)){
            PausedMods history=new PausedMods(channelFiles(),owner,request.getString("id"));
            JSONObject pack=history.read(owner);
            if(!channelCacheTag().equals(pack.getString("server")))throw new IOException("该版本属于其他区服");
            String name="影之工坊-存档-"+owner+"-"+System.currentTimeMillis()+".zip";
            Uri doc=createZip(exportFolder(),name);
            try{CardShelf.exportVersion(history.folder(owner),pack,exportOutput(doc));}
            catch(Exception|OutOfMemoryError e){discardExport(doc);throw e;}
            lastConfigurationExport=doc;
            return result.put("file",exportLabel(doc));
        }
        if("remove".equals(action)){library.remove(owner,request.getString("id"));return result;}
        boolean switching="switch".equals(action),saving="save".equals(action),disable="disable".equals(action);
        if(!saving&&!switching&&!disable&&!"enable".equals(action))throw new IOException("未知的模组操作");
        if((saving||switching)&&owner<0)throw new IOException("请选择卡牌模组");
        if(saving&&request.optBoolean("paused"))return result.put("id",library.savePaused(owner,request.optString("name"),false));
        if(master==null||gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先连接 Shizuku 并读取游戏");
        if(dirty)throw new IOException("请先保存或取消未提交的修改");
        if(master.modOwner(owner)!=owner||owner>0&&!master.cardKeys.containsKey(owner))throw new IOException("卡牌已变化，请重新读取游戏");
        activeGameDirectory();
        JSONObject active=activeRows(bridge,Collections.singleton(owner)).get(owner);
        if(saving){
            if(active==null)throw new IOException("请先启用该卡牌模组");
            return result.put("id",archiveShelf(library,owner,active,request.optString("name"),false));
        }
        boolean[] written={false};
        boolean snapshot=false;
        PausedMods paused=new PausedMods(channelFiles());
        try{
            MasterTable next=null;
            if(switching){
                PausedMods target=new PausedMods(channelFiles(),owner,request.getString("id"));
                JSONObject destination=target.read(owner);
                String previous=null;JSONObject replacing=null;
                boolean wasPaused=active==null&&paused.folder(owner).isDirectory();
                if(active!=null){
                    replacing=captureShelf(owner,active);
                    // Applying a preset should not turn an already active card into its own rollback.
                    if(ModLibrary.same(destination,replacing))return result;
                    previous=library.store(owner,"切换前 · "+active.getString("name"),true,replacing,
                        new AppliedResources(channelFiles()),shelfPreview(active),null);
                }else if(wasPaused&&!ModLibrary.same(destination,paused.read(owner)))
                    previous=library.savePaused(owner,"切换前 · 已停用",true);
                next=resumeShelf(target,owner,written,replacing);
                if(next!=null)master=next;
                if(previous!=null)library.markPrevious(owner,previous);
                if(wasPaused)paused.forget(owner);
                prefs().edit().putLong("modTime"+channelCacheTag()+owner,System.currentTimeMillis()).apply();
            }else if(disable){
                if(active==null)throw new IOException("此模组未启用");
                pauseShelf(paused,owner,active);snapshot=true;
                int id=LeaderEngine.id(owner);
                if(id!=0){
                    applyLeaderPlan(new JSONObject().put(Integer.toString(id),0));
                    written[0]=true;
                }else next=removeShelfFiles(owner,written);
            }else{
                if(active!=null)throw new IOException("此资源已有新修改，请先处理当前模组");
                next=resumeShelf(paused,owner,written);
                written[0]=true;
                if(next!=null)master=next;
                paused.forget(owner);
            }
            if(next!=null)master=next;
            return result;
        }catch(Exception|OutOfMemoryError|LinkageError e){
            if(snapshot&&!written[0])try{paused.forget(owner);}catch(Exception ignored){}
            if(written[0])throw new IOException("游戏已写入，更新记录失败。请重新读取游戏。"+e.getMessage(),e);
            throw e;
        }finally{if(written[0])refreshAppliedOwners();}
    }
    private void pauseShelf(PausedMods paused,long owner,JSONObject item)throws Exception{
        JSONObject pack=captureShelf(owner,item);
        File stage=owner<=-1000000000L&&LeaderEngine.id(owner)==0?stageImageFile(item.getInt("id")):null;
        paused.save(owner,pack,new AppliedResources(channelFiles()),stage,pack.optBoolean("detached")?null:shelfPreview(item));
    }
    private String archiveShelf(ModLibrary library,long owner,JSONObject item,String title,boolean automatic)throws Exception{
        JSONObject pack=captureShelf(owner,item);
        boolean detached=pack.optBoolean("detached");
        return library.store(owner,detached&&automatic?"更新前 · "+item.getString("name"):title,
            automatic,pack,new AppliedResources(channelFiles()),detached?null:shelfPreview(item),null);
    }
    private JSONObject captureShelf(long owner,JSONObject item)throws Exception{
        return captureShelf(owner,item,false);
    }
    private JSONObject captureShelf(long owner,JSONObject item,boolean untrack)throws Exception{
        if(owner<0&&owner>-1000000000L&&pendingHomes.contains(-owner))
            throw new IOException("此主界面有尚未恢复的修改，请先在设置中恢复更新后的主界面");
        JSONObject edits=editJournal().read(),subset=new JSONObject();
        org.json.JSONArray rows=new org.json.JSONArray();
        JSONObject pack=new JSONObject().put("item",item).put("edits",subset).put("resources",rows)
            .put("server",channelCacheTag()).put("master",resourceHash);
        AppliedResources applied=new AppliedResources(channelFiles());
        int leader=LeaderEngine.id(owner);
        if(owner>0)pack.put("installed",WorkshopInstall.snapshot(channelFiles(),owner));
        if(leader!=0){
            JSONObject entry=edits.getJSONObject("leaders").getJSONObject(Integer.toString(leader));
            pack.put("leader",entry.optBoolean("classic")?new JSONObject().put("classic",entry.getInt("donor")):entry.getInt("donor"));
        }else{
            Set<Long> resources=new HashSet<>();
            if(owner>0)resources.addAll(master.ownedFieldsFor(owner));
            for(String section:new String[]{"names","fields","stages","homes"}){
                JSONObject source=edits.optJSONObject(section),dest=new JSONObject();
                if(source==null)continue;
                for(Iterator<String> it=source.keys();it.hasNext();){
                    String key=it.next();long id=Long.parseLong(key);
                    boolean match=section.equals("fields")?resources.contains(id):section.equals("names")?master.modOwner(id)==owner:
                        section.equals("stages")?-1000000000L-id==owner:-id==owner;
                    if(match)dest.put(key,source.get(key));
                }
                if(dest.length()>0)subset.put(section,dest);
            }
            JSONObject index=applied.index();
            CardBackups backups=cardBackups();
            Set<String> seen=new HashSet<>();
            for(Iterator<String> it=index.keys();it.hasNext();){
                String name=it.next();JSONObject info=index.getJSONObject(name);
                if(master.modOwner(info.getLong("owner"))!=owner)continue;
                Asset a=assets.get(name);
                if(owner>0){
                    if(a!=null&&(a.hash.equals(resourceHash)||!seen.add(a.hash)))
                        throw new IOException("卡牌资源映射异常，未覆盖当前版本");
                    CardShelf.Check check;
                    try{
                        check=untrack||a==null?new CardShelf.Check("","",true):
                            CardShelf.inspect(name,info,a.hash,a.seed,assetInput(a),backups);
                    }catch(IOException problem){
                        if(problem instanceof FileNotFoundException||String.valueOf(problem.getMessage()).contains("ENOENT"))
                            throw new CardShelf.Conflict(name);
                        throw problem;
                    }
                    CardShelf.append(pack,info,name,a==null?"":a.hash,check);
                    continue;
                }
                if(a==null||a.hash.equals(resourceHash)||!backups.contains(a.hash))throw new IOException("找不到当前版本的原件，未停用");
                if(!seen.add(a.hash))throw new IOException("资源记录重复，未覆盖当前版本");
                if(!shelfDigest(a).equals(info.getString("sha256")))throw new IOException("游戏资源已有变化，已保留当前文件。请重新读取游戏");
                rows.put(info.put("name",name).put("target",a.hash).put("baseline",PausedMods.digest(backups.open(a.hash))));
            }
            if(rows.length()==0&&subset.length()==0)throw new IOException("当前修改已经变化，请刷新列表");
            pack.put("homeText",owner<0&&subset.has("homes")&&backups.contains(resourceHash));
        }
        return pack;
    }
    private static String datPath(String hash){return "dat/"+hash.substring(0,2)+"/"+hash;}
    private MasterTable resumeShelf(PausedMods paused,long owner,boolean[] written)throws Exception{
        return resumeShelf(paused,owner,written,null);
    }
    private MasterTable resumeShelf(PausedMods paused,long owner,boolean[] written,JSONObject replacing)throws Exception{
        File folder=paused.folder(owner);
        JSONObject pack=paused.read(owner);
        if(!channelCacheTag().equals(pack.getString("server")))throw new IOException("此记录属于其他区服");
        if(pack.optBoolean("detached"))throw new IOException("此版本对应旧游戏资源。请从「卡牌版本」导出配置，再按当前版本导入。");
        if(owner>0)WorkshopInstall.validateSnapshot(pack.optJSONObject("installed"));
        int leader=LeaderEngine.id(owner);
        if(leader!=0){
            applyLeaderPlan(new JSONObject().put(Integer.toString(leader),pack.get("leader")));
            return null;
        }
        JSONObject journal=editJournal().read(),edits=pack.getJSONObject("edits");
        org.json.JSONArray rows=pack.getJSONArray("resources");
        CardBackups backups=cardBackups();
        AppliedResources applied=new AppliedResources(channelFiles());
        JSONObject active=applied.index();
        Set<String> hashes=new LinkedHashSet<>();
        Set<String> retired=new LinkedHashSet<>(),restore=new LinkedHashSet<>(),detached=new LinkedHashSet<>();
        JSONObject oldEdits=null;
        if(replacing!=null){
            if(owner<=0||!Long.toString(owner).equals(replacing.getJSONObject("item").getString("key")))
                throw new IOException("切换前存档与卡牌不符");
            oldEdits=replacing.getJSONObject("edits");
            org.json.JSONArray old=replacing.getJSONArray("resources");
            for(int i=0;i<old.length();i++){
                JSONObject row=old.getJSONObject(i);
                String name=row.getString("name");
                Asset asset=assets.get(name);
                if(row.optBoolean("detached")){
                    if(master.modOwner(active.getJSONObject(name).getLong("owner"))!=owner||
                            asset!=null&&!CardShelf.inspect(name,row,asset.hash,asset.seed,assetInput(asset),backups).detached)
                        throw new IOException("失效记录已变化，请重新核对");
                    retired.add(name);detached.add(name);
                    continue;
                }
                if(asset==null||!asset.hash.equals(row.getString("target"))||asset.hash.equals(resourceHash)
                    ||master.modOwner(active.getJSONObject(name).getLong("owner"))!=owner
                    ||!row.getString("sha256").equals(shelfDigest(asset))
                    ||!row.getString("baseline").equals(PausedMods.digest(backups.open(asset.hash))))
                    throw new IOException("当前模组或原件已变更，请重新读取游戏");
                retired.add(name);restore.add(asset.hash);
            }
            for(String section:new String[]{"names","fields"}){
                JSONObject before=oldEdits.optJSONObject(section);
                if(before!=null)for(Iterator<String> it=before.keys();it.hasNext();)
                    journal.getJSONObject(section).remove(it.next());
            }
        }
        for(int i=0;i<rows.length();i++){
            JSONObject info=rows.getJSONObject(i);
            String name=info.getString("name");
            Asset a=assets.get(name);
            if(master.modOwner(info.getLong("owner"))!=owner||a==null||a.hash.equals(resourceHash)
                    ||!a.hash.equals(info.getString("target"))||!hashes.add(a.hash)||!backups.contains(a.hash))
                throw new IOException("当前版本的资源已变化，已保留停用记录");
            if(retired.contains(name)&&!detached.contains(name)){
                if(!info.getString("baseline").equals(PausedMods.digest(backups.open(a.hash))))
                    throw new IOException("卡牌原件已变化，未覆盖当前版本");
                restore.remove(a.hash);
            }else if(active.has(name)&&!detached.contains(name)||!info.getString("baseline").equals(shelfDigest(a)))
                throw new IOException("此资源已有新修改，请先处理当前模组");
            if(java.nio.file.Files.isSymbolicLink(PausedMods.blob(folder,i).toPath())||
                !info.getString("sha256").equals(PausedMods.digest(new FileInputStream(PausedMods.blob(folder,i)))))
                throw new IOException("停用文件校验失败，未写入游戏");
        }
        File stage=new File(folder,"stage.png");
        if(pack.has("stageDigest")&&!pack.getString("stageDigest").equals(PausedMods.digest(new FileInputStream(stage))))
            throw new IOException("保存的背景源图不完整");
        for(String section:new String[]{"names","fields","stages","homes"}){
            JSONObject src=edits.optJSONObject(section);if(src==null)continue;
            JSONObject dst=journal.optJSONObject(section);if(dst==null){dst=new JSONObject();journal.put(section,dst);}
            for(Iterator<String> it=src.keys();it.hasNext();){
                String k=it.next();
                if(owner>0&&!("names".equals(section)&&master.modOwner(Long.parseLong(k))==owner||
                        "fields".equals(section)&&master.ownedFieldsFor(owner).contains(Long.parseLong(k))))
                    throw new IOException("存档中的文本或取景与当前卡牌不符");
                if(dst.has(k))throw new IOException("文本或取景已有新修改，未覆盖");
                dst.put(k,src.get(k));
            }
        }
        boolean restoreMaster=oldEdits!=null&&(oldEdits.has("names")||oldEdits.has("fields"));
        boolean editMaster=restoreMaster||edits.has("names")||edits.has("fields")||(edits.has("homes")&&pack.optBoolean("homeText"));
        byte[] masterBytes=null;
        MasterTable next=master;
        if(editMaster){
            if(!resourceHash.equals(pack.getString("master"))||!backups.contains(resourceHash))
                throw new IOException("游戏文本已更新，请先核对该模组");
            MasterTable current=new MasterTable(readAsset(byHash(resourceHash)));
            MasterTable original=new MasterTable(backups.read(resourceHash));
            if(restoreMaster)restoreRecordedEdits(oldEdits,current,original);
            EditJournal.checkTokenRecovery(edits,current,original);
            int expected=0;
            for(String section:new String[]{"names","fields","homes"})if(edits.has(section))expected+=edits.getJSONObject(section).length();
            if(EditJournal.replay(edits,current,original)!=expected)
                throw new IOException("文本或取景无法完整还原，已保留停用记录");
            masterBytes=current.encode();next=new MasterTable(masterBytes);
            hashes.add(resourceHash);
        }
        hashes.addAll(restore);
        if(hashes.isEmpty())throw new IOException("没有可启用的资源");
        File payload=File.createTempFile("resume-",".zip",getCacheDir());
        try{
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(payload)))){
                out.setLevel(Deflater.BEST_SPEED);
                for(int i=0;i<rows.length();i++){
                    String name=rows.getJSONObject(i).getString("name");
                    out.putNextEntry(new ZipEntry(datPath(assets.get(name).hash)));
                    java.nio.file.Files.copy(PausedMods.blob(folder,i).toPath(),out);out.closeEntry();
                }
                for(String hash:restore){
                    out.putNextEntry(new ZipEntry(datPath(hash)));
                    try(InputStream input=backups.open(hash)){copy(input,out);}out.closeEntry();
                }
                if(masterBytes!=null)zipEntry(out,datPath(resourceHash),masterBytes);
            }
            applyGameZip(Uri.fromFile(payload));written[0]=true;
            invalidateTextures(hashes);
            applied.reactivate(folder,rows,retired);
            editJournal().write(journal);
            if(owner>0)WorkshopInstall.restore(channelFiles(),owner,pack.optJSONObject("installed"));
            if(owner<=-1000000000L&&pack.has("stageDigest"))
                java.nio.file.Files.copy(stage.toPath(),stageImageFile(pack.getJSONObject("item").getInt("id")).toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return next;
        }finally{payload.delete();}
    }
    private Set<Long> pausedOnlyCards(LibraryBridge bridge,Set<Long> owners){
        if(owners.isEmpty())return Collections.emptySet();
        try{return WorkshopInstall.pausedOnlyCards(new JSONObject(bridge.readMods(owners)));}
        catch(Exception e){
            diagnostics.record("WARN","workshop","无法核对启用状态，已保留模组更新记录",e);
            return Collections.emptySet();
        }
    }
    private void changeShelfState(long owner,String action,String state,LibraryBridge bridge){
        if(busy||!"mods".equals(screen))return;
        boolean forget="forget".equals(action),enable="enable".equals(action),disable="disable".equals(action);
        if(!(forget||enable||disable||"uninstall".equals(action)))return;
        String label=forget?"删除停用记录":enable?"启用":disable?"停用":"卸载";
        busy=true;
        ProgressDialog progress=ProgressDialog.show(this,label+"模组",forget?"正在移除已保存的修改…":"正在核对资源并"+label+"…",true,false);
        worker.execute(()->{
            boolean[] written={false};
            boolean untracked=false;
            boolean snapshot=false;
            PausedMods paused=new PausedMods(channelFiles());
            try{
                MasterTable next=null;
                if(forget){
                    boolean removeRecord=owner>0&&pausedOnlyCards(bridge,Collections.singleton(owner)).contains(owner);
                    paused.forget(owner);
                    if(removeRecord)forgetWorkshop(owner);
                }else{
                    if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先连接 Shizuku");
                    activeGameDirectory();
                    JSONObject result=new JSONObject(bridge.modList());
                    if(result.has("error"))throw new IOException(result.getString("error"));
                    org.json.JSONArray list=result.getJSONArray("items");
                    JSONObject item=null;
                    for(int i=0;i<list.length();i++){
                        JSONObject row=list.getJSONObject(i);
                        if(row.optBoolean("enabled",true)&&Long.toString(owner).equals(row.getString("key"))){item=row;break;}
                    }
                    if(enable){
                        if(item!=null)throw new IOException("此资源已有新修改，请先处理当前模组");
                        next=resumeShelf(paused,owner,written);
                        written[0]=true;
                        paused.forget(owner);
                    }else{
                        if(item==null)throw new IOException("模组列表已变化，请刷新");
                        if(disable){pauseShelf(paused,owner,item);snapshot=true;}
                        int id=LeaderEngine.id(owner);
                        if(id!=0){
                            applyLeaderPlan(new JSONObject().put(Integer.toString(id),0));
                            written[0]=true;
                        }else{
                            try{next=removeShelfFiles(owner,written);}
                            catch(CardShelf.Conflict conflict){
                                if(owner<=0||disable||written[0])throw conflict;
                                if(!confirmUntrack(item.getString("name"),bridge)){
                                    runOnUiThread(()->{progress.dismiss();busy=false;});
                                    return;
                                }
                                next=removeShelfFiles(owner,written,true);
                                untracked=true;
                            }
                        }
                    }
                }
                if("uninstall".equals(action))forgetWorkshop(owner);
                MasterTable updated=next;
                String message=untracked?"已解除旧记录，游戏文件未修改。旧配置可在「卡牌版本」导出。":
                    "已"+label+(forget?"":"，重启游戏查看");
                runOnUiThread(()->{
                    progress.dismiss();busy=false;if(updated!=null)master=updated;
                    refreshAppliedOwners();shelfState=state;modPage();
                    Toast.makeText(this,message,Toast.LENGTH_LONG).show();
                });
            }catch(Exception|OutOfMemoryError|LinkageError e){
                if(snapshot&&!written[0])try{paused.forget(owner);}catch(Exception ignored){}
                String reason=e instanceof OutOfMemoryError?"设备内存不足":String.valueOf(e.getMessage());
                IOException failure=new IOException((written[0]?"游戏已写入，更新记录失败。":label+"失败。")+reason,e);
                runOnUiThread(()->{progress.dismiss();busy=false;error(failure);});
            }
        });
    }
    private void deleteShelfSelection(ShelfDeletion plan,JSONObject state,LibraryBridge bridge){
        if(busy||activeBridge!=bridge||dirty||master==null||!"mods".equals(screen))return;
        busy=true;
        ProgressDialog progress=ProgressDialog.show(this,"删除所选","正在核对模组…",true,false);
        worker.execute(()->{
            PausedMods paused=new PausedMods(channelFiles());
            List<String> failures=new ArrayList<>();
            Set<Long> removed=new HashSet<>();
            List<ShelfDeletion.Item> retry=new ArrayList<>();
            Set<Long> pausedCards=new HashSet<>();
            for(ShelfDeletion.Item item:plan.rows)if(!item.enabled&&item.owner>0)pausedCards.add(item.owner);
            Set<Long> removeRecords=pausedOnlyCards(bridge,pausedCards);
            int done=0;
            for(ShelfDeletion.Item item:plan.rows){
                String message="正在删除 "+(++done)+" / "+plan.rows.size()+"\n"+item.label;
                runOnUiThread(()->progress.setMessage(message));
                boolean[] written={false};
                try{
                    if(!item.enabled){
                        paused.forget(item.owner);
                        if(removeRecords.contains(item.owner))forgetWorkshop(item.owner);
                        continue;
                    }
                    if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先连接 Shizuku");
                    activeGameDirectory();
                    int leader=LeaderEngine.id(item.owner);
                    if(leader>0)applyLeaderPlan(new JSONObject().put(Integer.toString(leader),0));
                    else removeShelfFiles(item.owner,written);
                    forgetWorkshop(item.owner);
                    removed.add(item.owner);
                }catch(Exception|OutOfMemoryError|LinkageError e){
                    retry.add(item);
                    String reason=e instanceof OutOfMemoryError?"设备内存不足":String.valueOf(e.getMessage());
                    failures.add(item.label+"\n"+(written[0]?"游戏已写入，更新记录失败。":"")+reason);
                }
            }
            MasterTable fresh=null;
            try{
                org.json.JSONArray pending=new org.json.JSONArray();
                for(ShelfDeletion.Item item:retry)
                    pending.put(!item.enabled&&removed.contains(item.owner)?Long.toString(item.owner):item.key);
                state.put("selected",pending);
                if(plan.needsGame)fresh=new MasterTable(readAsset(byHash(resourceHash)));
            }catch(Exception e){failures.add("请重新读取游戏目录。"+e.getMessage());}
            MasterTable next=fresh;
            String title="已删除 "+(plan.rows.size()-retry.size())+" / "+plan.rows.size()+" 个模组";
            runOnUiThread(()->{
                progress.dismiss();busy=false;if(isDestroyed())return;
                if(next!=null)master=next;
                refreshAppliedOwners();shelfState=state.toString();modPage();
                if(!failures.isEmpty())new AlertDialog.Builder(this).setTitle(title)
                    .setMessage(TextUtils.join("\n\n",failures)).setPositiveButton("关闭",null).show();
                else Toast.makeText(this,title,Toast.LENGTH_LONG).show();
            });
        });
    }
    private void restoreShelfItem(long owner,String state){
        changeShelfState(owner,"uninstall",state,activeBridge);
    }
    // Only a single, explicit uninstall may detach an unrecognised file. Never
    // interpret a batch operation, preset or incoming ZIP as permission to do so.
    private boolean confirmUntrack(String name,LibraryBridge bridge)throws InterruptedException{
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        boolean[] accepted={false};
        runOnUiThread(()->{
            if(isDestroyed()||isFinishing()||activeBridge!=bridge||dirty){done.countDown();return;}
            new AlertDialog.Builder(this).setTitle("保留游戏文件，解除旧记录？")
                .setMessage("「"+name+"」的部分资源已变化或没有可核对的原件，无法正常卸载。\n\n将把这张卡的旧配置存入「卡牌版本」，并从启用列表移除。游戏文件不会改动，现有修改可能依然生效。以后导入新配置可能覆盖这些文件。")
                .setNegativeButton("取消",null).setPositiveButton("保留文件并解除记录",(d,w)->accepted[0]=true)
                .setOnDismissListener(d->done.countDown()).show();
        });
        while(!done.await(500,java.util.concurrent.TimeUnit.MILLISECONDS))
            if(isDestroyed()||isFinishing())return false;
        return accepted[0]&&!isDestroyed()&&!isFinishing()&&activeBridge==bridge&&!dirty;
    }
    private MasterTable removeShelfFiles(long owner,boolean[] written)throws Exception{
        return removeShelfFiles(owner,written,false);
    }
    // Restore only journal fields. A card may contain independent third-party
    // edits even when its replacement texture was already restored by the game.
    private void restoreRecordedEdits(JSONObject saved,MasterTable current,MasterTable original)throws Exception{
        JSONObject names=saved.optJSONObject("names"),fields=saved.optJSONObject("fields");
        if(names!=null)for(Iterator<String> it=names.keys();it.hasNext();){
            String key=it.next();long id=Long.parseLong(key);
            if(!current.cardKeys.containsKey(id)||!original.cardKeys.containsKey(id))continue;
            for(long target:current.nameTargets(id)){
                String live=current.name(target);
                if(!Objects.equals(live,original.name(target))&&!Objects.equals(live,names.getString(key)))
                    throw new CardShelf.Conflict("卡名 "+target);
            }
        }
        if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();){
            String key=it.next();long id=Long.parseLong(key);
            for(long peer:current.fieldPeers(id)){
                org.json.JSONArray recorded=fields.optJSONArray(Long.toString(peer));
                if(recorded==null)recorded=fields.getJSONArray(key);
                if(recorded.length()!=12)throw new CardShelf.Conflict("战场取景 "+key);
                for(int state=0;state<3;state++){
                    float[] live=current.resourceField(peer,state,false);
                    if(Arrays.equals(live,original.resourceField(peer,state,false)))continue;
                    for(int axis=0;axis<4;axis++)if(live[axis]!=(float)recorded.getDouble(4*state+axis))
                        throw new CardShelf.Conflict("战场取景 "+key);
                }
            }
        }
        EditJournal.restore(new JSONObject(saved.toString()),current,original);
    }
    private MasterTable removeShelfFiles(long owner,boolean[] written,boolean untrack)throws Exception{
        File payload=null;
        try{
            CardBackups backups=cardBackups();
            AppliedResources applied=new AppliedResources(channelFiles());
            JSONObject index=applied.index(),edits=editJournal().read();
            Set<String> paths=new LinkedHashSet<>(),hashes=new LinkedHashSet<>();
            boolean home=owner<0&&owner>-1000000000L;
            JSONObject snapshot=null;
            Map<String,String> expected=new LinkedHashMap<>();
            if(owner>0){
                JSONObject item=activeRows(new LibraryBridge(),Collections.singleton(owner)).get(owner);
                if(item==null)throw new IOException("模组列表已变化，请刷新");
                snapshot=captureShelf(owner,item,untrack);
                org.json.JSONArray rows=snapshot.getJSONArray("resources");
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.getJSONObject(i);
                    String path=row.getString("name");paths.add(path);
                    if(row.optBoolean("detached"))continue;
                    hashes.add(row.getString("target"));
                    expected.put(path,row.getString("sha256"));
                }
            }else if(home){
                HomeRecovery.Plan plan=inspectHome(-owner,0,index,backups);
                for(Map.Entry<String,HomeRecovery.Check> e:plan.files.entrySet()){
                    if(!e.getValue().original)hashes.add(assets.get(e.getKey()).hash);
                    paths.add(e.getKey());
                }
            }else for(Iterator<String> it=index.keys();it.hasNext();){
                String path=it.next();
                if(master.modOwner(index.getJSONObject(path).getLong("owner"))!=owner)continue;
                Asset a=assets.get(path);
                if(a==null||!backups.contains(a.hash)||a.hash.equals(resourceHash))
                    throw new IOException("无法核对当前版本的原始备份，未卸载："+path);
                paths.add(path);hashes.add(a.hash);
            }
            boolean stage=owner<=-1000000000L;
            long id=stage?-1000000000L-owner:Math.abs(owner);
            boolean editMaster=false;
            if(owner>0){
                JSONObject names=edits.optJSONObject("names"),fields=edits.optJSONObject("fields");
                if(names!=null)for(Iterator<String> it=names.keys();it.hasNext();){
                    if(master.modOwner(Long.parseLong(it.next()))==owner){it.remove();editMaster=true;}
                }
                if(fields!=null)for(long rid:master.ownedFieldsFor(owner))
                    if(fields.remove(Long.toString(rid))!=null)editMaster=true;
            }else{
                JSONObject section=edits.optJSONObject(stage?"stages":"homes");
                if(paths.isEmpty())throw new IOException("找不到此项目的资源记录，未卸载");
                if(section!=null&&section.remove(Long.toString(id))!=null&&!stage)
                    editMaster=backups.contains(resourceHash);
            }
            byte[] updated=null;
            if(owner>0&&editMaster&&!untrack){
                byte[] bytes=readAsset(byHash(resourceHash));
                if(!backups.contains(resourceHash)){
                    if(!new HomeRecovery.Signature(new ByteArrayInputStream(bytes)).content.equals(resourceHash))
                        throw new CardShelf.Conflict("卡名与战场取景");
                    snapshot.put("detached",true);
                }else{
                    MasterTable current=new MasterTable(bytes);
                    MasterTable original=new MasterTable(backups.read(resourceHash));
                    restoreRecordedEdits(snapshot.getJSONObject("edits"),current,original);
                    if(current.labelsEdited()||current.fieldsEdited()){
                        updated=current.encode();
                        expected.put(byHash(resourceHash).path,digest(bytes));
                    }
                }
            }else if(editMaster&&!untrack){
                if(!backups.contains(resourceHash))throw new IOException("缺少当前版本的文本备份，未卸载");
                MasterTable current=new MasterTable(readAsset(byHash(resourceHash)));
                MasterTable original=new MasterTable(backups.read(resourceHash));
                current.setHomeMessages(id,original.homeMessages(id));
                if(current.labelsEdited())updated=current.encode();
            }
            if(snapshot!=null&&(untrack||snapshot.optBoolean("detached"))){
                snapshot.put("detached",true);
                new ModLibrary(channelFiles()).store(owner,"更新前 · "+snapshot.getJSONObject("item").getString("name"),
                    true,snapshot,applied,null,null);
            }
            if(!home&&updated==null&&hashes.isEmpty()&&paths.isEmpty()&&!editMaster)
                throw new IOException("模组列表已变化，请刷新后重试");
            final MasterTable next=updated==null?master:new MasterTable(updated);
            payload=File.createTempFile("uninstall-",".zip",getCacheDir());
            try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(payload)))){
                zip.setLevel(Deflater.BEST_SPEED);
                if(updated!=null)hashes.add(resourceHash);
                for(String hash:hashes){
                    if(hash.equals(resourceHash))zipEntry(zip,datPath(hash),updated);
                    else{
                        zip.putNextEntry(new ZipEntry(datPath(hash)));
                        try(InputStream original=backups.open(hash)){copy(original,zip);}
                        zip.closeEntry();
                    }
                }
            }
            if(owner>0){
                verifyBaselines(expected);
                if(!loadedResourceIndex.equals(PausedMods.digest(resourceInput(sourceTree,"meta"))))
                    throw new IOException("游戏索引已变化，请重新读取游戏");
            }
            if(!hashes.isEmpty())applyGameZip(Uri.fromFile(payload));
            written[0]=true;
            invalidateTextures(hashes);
            editJournal().write(edits);
            applied.removeAll(paths);
            if(home)homeResolved(id);
            if(stage)stageImageFile((int)id).delete();
            return next;
        }finally{if(payload!=null)payload.delete();}
    }
    private void confirmRestoreCard(){
        if(busy||master==null||selected==0)return;
        long card=selected;
        new AlertDialog.Builder(this).setTitle("恢复原卡牌数据")
            .setMessage("恢复「"+master.name(card)+"」首次备份的卡面、横幅、纹章、信仰、语音、卡名及战场取景，并生成单卡还原 ZIP。共享卡名引用会同步恢复。\n\n请先关闭游戏。确认后会直接写回游戏资源，尚未应用的该卡草稿也会清除。")
            .setNegativeButton("取消",null).setPositiveButton("确认恢复",(d,w)->restoreCardBackup(card)).show();
    }
    private void restoreCardBackup(long card){
        String output=prefs().getString("output","");
        if(output.isEmpty()){error(new IOException("请先在设置中选择导出目录"));return;}
        if(busy)return;busy=true;updateControls();
        ProgressDialog progress=ProgressDialog.show(this,"恢复原卡牌数据","正在核对备份并生成还原 ZIP…",true,false);
        worker.execute(()->{
            Uri doc=null;File localZip=null;
            try{
                CardBackups backups=cardBackups();Set<String> hashes=backups.hashes(card);
                if(hashes.isEmpty())throw new IOException("此卡没有原始资源备份");Set<String> indexed=new HashSet<>();for(Asset a:assets.values())indexed.add(a.hash);hashes.retainAll(indexed);hashes.add(resourceHash);
                byte[] disk;
                try(InputStream in=resourceInput(sourceTree,"dat/"+resourceHash.substring(0,2)+"/"+resourceHash);ByteArrayOutputStream out=new ByteArrayOutputStream()){copy(in,out);disk=out.toByteArray();}
                MasterTable baseline=new MasterTable(backups.contains(resourceHash)?backups.read(resourceHash):disk);
                MasterTable restored=new MasterTable(disk);restored.restoreCardFrom(baseline,card);
                MasterTable draft=master.rebaseEditsOnto(new MasterTable(restored.encode()),card);
                String filename="影之工坊-单卡还原-"+card+"-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS",Locale.ROOT).format(new Date())+".zip";
                doc=createZip(Uri.parse(output),filename);
                localZip=File.createTempFile("card-restore-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(localZip))){
                    org.json.JSONArray files=new org.json.JSONArray();
                    for(String hash:hashes){
                        byte[] bytes=hash.equals(resourceHash)?restored.encode():backups.read(hash);
                        if(!hash.equals(resourceHash))byHash(hash);
                        String path="dat/"+hash.substring(0,2)+"/"+hash;zipEntry(zip,path,bytes);files.put(path);
                    }
                    JSONObject manifest=new JSONObject().put("type","card-restore").put("card",Long.toString(card)).put("master_hash",resourceHash).put("files",files);
                    zipEntry(zip,"restore.json",manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                try(InputStream in=new FileInputStream(localZip);OutputStream out=exportOutput(doc)){copy(in,out);}
                applyGameZip(Uri.fromFile(localZip));
                invalidateTextures(hashes);editJournal().removeCard(card,master);AppliedResources applied=new AppliedResources(channelFiles());for(String hash:hashes)if(!hash.equals(resourceHash))applied.remove(byHash(hash).path);
                forgetWorkshop(master.modOwner(card));
                runOnUiThread(()->{
                    master=draft;shelfWritten(card);refreshAppliedOwners();Set<String> remove=cardAssetHashes(card);remove.addAll(hashes);remove.remove(resourceHash);
                    for(String hash:remove){File file=staged.remove(hash);stagedVoiceOwners.remove(hash);if(file!=null)file.delete();}
                    changed.remove(card);dirty=!staged.isEmpty()||master.labelsEdited()||master.fieldsEdited();saveCardDraft();
                    progress.dismiss();busy=false;updateControls();render();
                    new AlertDialog.Builder(this).setTitle("已恢复原卡牌数据").setMessage(filename+"\n\n已恢复原卡并清空草稿，请重启游戏。").setPositiveButton("确定",null).show();
                });
            }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}runOnUiThread(()->{progress.dismiss();busy=false;updateControls();error(e);});}finally{if(localZip!=null)localZip.delete();}
        });
    }
    private void startExport(boolean original){
        originalExport=original;exportZip();
    }
    private void exportZip(){
        String setting=prefs().getString("output","");
        if(setting.isEmpty()){exportAfterPick=true;pick(OUTPUT);return;}
        if(busy||!dirty){writeGame=false;return;}
        busy=true;updateControls();
        Uri tree=Uri.parse(setting);
        MasterTable data=master;String hash=resourceHash;boolean original=originalExport;
        ProgressDialog progress=new ProgressDialog(this);
        progress.setTitle(original?"正在导出还原 ZIP":"正在导出 MOD ZIP");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progress.setCancelable(false);
        progress.setMax(staged.size()+2);progress.show();
        worker.execute(()->{
            Uri doc=null;File localZip=null;
            try{
                CardBackups backups=cardBackups();
                String backupName=original?null:backupBeforeExport(backups,data);
                byte[] patch=original&&backups.contains(hash)?backups.read(hash):original?data.bytes:data.encode();
                boolean writeMaster=original?(data.labelsEdited()||data.fieldsEdited()):patch!=data.bytes;
                String relative="dat/"+hash.substring(0,2)+"/"+hash;
                JSONObject manifest=new JSONObject();
                String filename=(original?"影之工坊-原资源-":"影之工坊-MOD-")+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date())+".zip";
                if("file".equals(tree.getScheme()))doc=Uri.fromFile(new File(tree.getPath(),filename));
                else{
                    Uri folder=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
                    doc=DocumentsContract.createDocument(getContentResolver(),folder,"application/zip",filename);
                }
                if(doc==null)throw new IOException("目录无法创建 ZIP");
                localZip=File.createTempFile("card-export-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(localZip))){
                    if(writeMaster){
                        manifest.put("target",relative).put("original_sha256",digest(data.bytes)).put("replacement_sha256",digest(patch));
                        zip.putNextEntry(new ZipEntry(relative));zip.write(patch);zip.closeEntry();
                    }
                    runOnUiThread(()->progress.incrementProgressBy(1));
                    org.json.JSONArray textures=new org.json.JSONArray();
                    JSONObject portableFiles=new JSONObject();
                    for(Map.Entry<String,File> entry:staged.entrySet()){
                        String name=entry.getKey(),path="dat/"+name.substring(0,2)+"/"+name;
                        zip.putNextEntry(new ZipEntry(path));
                        if(original){
                            Asset asset=null;
                            for(Asset candidate:assets.values())if(candidate.hash.equals(name)){asset=candidate;break;}
                            if(asset==null)throw new IOException("资源索引缺少 "+name);
                            zip.write(backups.contains(name)?backups.read(name):readAsset(asset));
                        }else try(InputStream in=new FileInputStream(entry.getValue())){copy(in,zip);}
                        runOnUiThread(()->progress.incrementProgressBy(1));
                        zip.closeEntry();textures.put(path);
                        Asset source=byHash(name);
                        if(!original&&source!=null){
                            portableFiles.put(name,new JSONObject().put("name",source.path).put("seed",Long.toString(source.seed))
                                    .put("sha256",PausedMods.digest(new FileInputStream(entry.getValue()))));
                        }
                    }
                    org.json.JSONArray portable=new org.json.JSONArray();
                    if(!original)for(long card:changed){
                        String before=data.originalLabels.get(data.cardKeys.get(card)),after=data.name(card);
                        if(before==null||before.equals(after))continue;
                        zip.putNextEntry(new ZipEntry(String.valueOf(portable.length())));
                        zip.write(JSONObject.quote(after).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                        portable.put(new JSONObject().put("owner",String.valueOf(card)).put("name","Master/mastermemory.bytes").put("kind","card-name").put("before",before));
                        if(card==10734120){
                            zip.putNextEntry(new ZipEntry(String.valueOf(portable.length())));
                            zip.write(JSONObject.quote(after).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                            portable.put(new JSONObject().put("owner",String.valueOf(card)).put("name","Master/mastermemory.bytes").put("kind","summon-name").put("before",data.originalLabels.get("ENT_107341200")));
                        }
                    }
                    if(portable.length()>0){
                        zip.putNextEntry(new ZipEntry("manifest"));zip.write(portable.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                    }
                    manifest.put("textures",textures);
                    if(!original)manifest.put("androidResources",portableFiles);
                    else manifest.put("original",true);
                    zip.putNextEntry(new ZipEntry("manifest.json"));zip.write(manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                }
                try(InputStream in=new FileInputStream(localZip);OutputStream out=exportOutput(doc)){copy(in,out);}
                boolean applied=writeGame;
                if(applied){
                    Map<Long,String> previous=original?Collections.emptyMap():preserveCards(
                        changed.isEmpty()?Collections.singleton(selected):changed);
                    applyGameZip(Uri.fromFile(localZip));
                    finishCardHistory(previous);
                    if(!original){
                        editJournal().master(data);
                        AppliedResources resources=new AppliedResources(channelFiles());
                        SharedPreferences.Editor times=prefs().edit();
                        resources.recordBatch(batch->{
                            retireDetached(batch,previous);
                            for(Map.Entry<String,File> e:staged.entrySet()){
                                Asset asset=byHash(e.getKey());long owner=0;
                                Long assigned=stagedVoiceOwners.get(asset.hash);
                                if(assigned!=null&&changed.contains(assigned)&&cardAssetHashes(assigned).contains(asset.hash))owner=assigned;
                                if(owner==0)for(long card:changed)if(cardAssetHashes(card).contains(asset.hash)){owner=card;break;}
                                if(owner==0&&changed.isEmpty()&&selected>0&&cardAssetHashes(selected).contains(asset.hash))owner=selected;
                                recordApplied(resources,batch,asset.path,asset.seed,owner,new FileInputStream(e.getValue()),null);
                                times.putLong("modTime"+channelCacheTag()+owner,System.currentTimeMillis());
                            }
                        });
                        times.apply();
                    }
                }
                writeGame=false;
                Set<String> written=new HashSet<>(staged.keySet());MasterTable committed=applied?new MasterTable(data.encode()):data;
                if(applied)invalidateTextures(written);
                runOnUiThread(()->{if(applied){master=committed;
                    if(changed.isEmpty())shelfWritten(selected,!staged.isEmpty());
                    else for(long owner:changed)shelfWritten(owner,!staged.isEmpty());
                    for(File file:staged.values())file.delete();staged.clear();stagedVoiceOwners.clear();changed.clear();dirty=false;saveCardDraft();refreshAppliedOwners();if(screen.equals("cards"))render();}progress.setProgress(progress.getMax());progress.dismiss();busy=false;updateControls();new AlertDialog.Builder(this).setTitle(applied?"已备份并写入游戏":original?"已导出还原 ZIP":"已导出 MOD")
                    .setMessage(filename+(backupName==null?"":"\n\n原始文件已自动备份：\n"+backupName)+(applied?"\n\n重新启动游戏即可生效。":"\n\n按 ZIP 中的 dat 路径手动替换游戏文件。")).setPositiveButton("确定",null).show();});
            }catch(Exception e){
                runOnUiThread(progress::dismiss);
                writeGame=false;
                if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}
                runOnUiThread(()->{busy=false;updateControls();error(e);});
            }finally{if(localZip!=null)localZip.delete();}
        });
    }
    private static String digestStream(InputStream in,long limit)throws Exception{MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[65536];int n;long count=0;while((n=in.read(buffer))!=-1){count+=n;if(count>limit)throw new IOException("配置资源过大");sha.update(buffer,0,n);}StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();}
    private static String digest(byte[] data)throws Exception{
        StringBuilder hex=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(data))hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }
    private void restoreAllChanges(){
        if(busy||master==null)return;
        new AlertDialog.Builder(this).setTitle("一键还原所有更改").setMessage("将还原卡牌、背景、主界面和主战者的当前版本备份，并清除未应用草稿及保存的恢复配置。原始备份会保留。请先关闭游戏。").setNegativeButton("取消",null).setPositiveButton("还原",(d,w)->{
            busy=true;worker.execute(()->{File payload=null;try{
                CardBackups backups=cardBackups();AppliedResources applied=new AppliedResources(channelFiles());JSONObject index=applied.index();Set<String> names=new LinkedHashSet<>();
                JSONObject history=editJournal().read(),homes=history.optJSONObject("homes");
                Set<Long> ids=new LinkedHashSet<>();
                if(homes!=null)for(Iterator<String> keys=homes.keys();keys.hasNext();)ids.add(Long.parseLong(keys.next()));
                for(Iterator<String> it=index.keys();it.hasNext();){
                    String name=it.next();Asset a=assets.get(name);long owner=index.getJSONObject(name).getLong("owner");
                    if(owner<0&&owner>-1000000000L)ids.add(-owner);
                    else if(a!=null&&backups.contains(a.hash))names.add(name);
                }
                for(long owner:backups.owners()){
                    if(owner<0&&owner>-1000000000L)continue;
                    for(String hash:backups.hashes(owner))try{Asset a=byHash(hash);if(!a.path.equals("Master/mastermemory.bytes"))names.add(a.path);}catch(IOException ignored){}
                }
                Map<String,String> verified=new LinkedHashMap<>();
                for(long id:ids){
                    HomeRecovery.Plan plan=inspectHome(id,0,index,backups);
                    for(Map.Entry<String,HomeRecovery.Check> row:plan.files.entrySet()){
                        verified.put(row.getKey(),row.getValue().sha);
                        if(!row.getValue().original)names.add(row.getKey());
                    }
                }
                Asset main=assets.get("Master/mastermemory.bytes");byte[] current=readAsset(main);MasterTable next=new MasterTable(current),baseline=new MasterTable(backups.contains(main.hash)?backups.read(main.hash):current);EditJournal.restore(history,next,baseline);
                byte[] restoredMaster=replayLeaders(next.encode(),history,true);boolean masterChanged=!Arrays.equals(current,restoredMaster);
                payload=File.createTempFile("restore-all-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){for(String name:names){Asset asset=assets.get(name);zipEntry(zip,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,backups.read(asset.hash));}if(masterChanged)zipEntry(zip,"dat/"+main.hash.substring(0,2)+"/"+main.hash,restoredMaster);}
                verified.put(main.path,digest(current));verifyBaselines(verified);
                if(!names.isEmpty()||masterChanged)applyGameZip(Uri.fromFile(payload));
                pendingHomes=Collections.emptySet();
                applied.clear();editJournal().write(new JSONObject().put("schema",1));List<String> hashes=new ArrayList<>();for(String name:names)hashes.add(assets.get(name).hash);invalidateTextures(hashes);MasterTable updated=new MasterTable(restoredMaster);
                forgetWorkshop(0);
                runOnUiThread(()->{master=updated;for(File f:staged.values())f.delete();staged.clear();stagedVoiceOwners.clear();changed.clear();appliedOwners.clear();dirty=false;saveCardDraft();busy=false;updateControls();settingsDialog();new AlertDialog.Builder(this).setTitle("已还原所有更改").setMessage("当前版本原始资源已恢复，备份仍保留。重启游戏查看。").setPositiveButton("确定",null).show();});
            }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}finally{if(payload!=null)payload.delete();}});
        }).show();
    }

    private void exportConfiguration(long single){exportConfiguration(single,null);}
    private static final String LEADER_CONFIG="atelier-leaders-v1.json";
    private static boolean containsLeaders(Set<Long> ids){
        if(ids!=null)for(long id:ids)if(LeaderEngine.id(id)>0)return true;
        return false;
    }
    private JSONObject leaderMapping(Set<Long> owners)throws Exception{
        JSONObject all=editJournal().read().getJSONObject("leaders"),plan=new JSONObject();
        for(long owner:owners){
            int id=LeaderEngine.id(owner);
            if(id==0)throw new IOException("主战者配置请单独选择");
            JSONObject entry=all.getJSONObject(""+id);int donor=entry.getInt("donor");
            plan.put(""+id,entry.optBoolean("classic")?new JSONObject().put("classic",donor):donor);
        }
        return plan;
    }
    private void exportLeaders(Set<Long> owners,String filename){
        busy=true;
        worker.execute(()->{
            Uri doc=null;
            try{
                JSONObject mappings=leaderMapping(owners);
                String output=prefs().getString("output","");
                if(output.isEmpty())output="file:///storage/emulated/0/Download/影之工坊";
                doc=createZip(Uri.parse(output),filename);
                try(ZipOutputStream zip=new ZipOutputStream(exportOutput(doc))){
                    zipEntry(zip,LEADER_CONFIG,mappings.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                lastConfigurationExport=doc;String saved=exportLabel(doc);
                runOnUiThread(()->{busy=false;new AlertDialog.Builder(this).setTitle("主战者配置已导出")
                    .setMessage(saved+"\n\n共 "+owners.size()+" 项，包含对应关系。使用一代角色的设备还需导入一代资源库。").setPositiveButton("确定",null).show();});
            }catch(Exception e){
                if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}
                runOnUiThread(()->{busy=false;error(e);});
            }
        });
    }
    private static String describeLeaderPlan(JSONObject plan)throws Exception{
        if(plan.length()<1||plan.length()>128)throw new IOException("主战者配置数量无效");
        List<String> text=new ArrayList<>();
        for(Iterator<String> it=plan.keys();it.hasNext();){
            String key=it.next();JSONObject source=plan.optJSONObject(key);
            int donor=source==null?plan.getInt(key):source.getInt("classic");
            if(!key.matches("[1-9][0-9]{0,5}")||donor<1||donor>999999)throw new IOException("主战者编号无效");
            text.add(key+" → "+(source==null?"":"一代 ")+donor);
        }
        return TextUtils.join("、",text);
    }
    private void confirmLeaderImport(JSONObject plan)throws Exception{
        String summary=describeLeaderPlan(plan);
        runOnUiThread(()->{
            busy=false;updateControls();
            new AlertDialog.Builder(this).setTitle("导入 "+plan.length()+" 项主战者配置？")
                .setMessage(summary+"\n请关闭游戏。确认后将备份原件，再写入当前渠道。")
                .setNegativeButton("取消",null).setPositiveButton("备份并导入",(d,n)->leaderChange(plan,true)).show();
        });
    }
    private static JSONObject portableLeaderPlan(org.json.JSONArray rows)throws Exception{
        JSONObject plan=new JSONObject();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(!"leader".equals(row.optString("kind")))continue;
            int id=LeaderEngine.id(row.getLong("owner")),donor=row.getInt("donor");
            if(id<=0||plan.has(""+id))throw new IOException("无效或重复的主战者编号");
            plan.put(""+id,row.getBoolean("classic")?new JSONObject().put("classic",donor):donor);
        }
        if(plan.length()>0){
            if(plan.length()!=rows.length())throw new IOException("主战者配置请单独导入");
            describeLeaderPlan(plan);
        }
        return plan;
    }
    private void exportConfiguration(long single,Set<Long> selection){
        if(busy||master==null)return;
        boolean leaders=containsLeaders(selection);
        String kind=leaders?"主战者":selection!=null?"模组合集-"+selection.size():single==0?"所有更改":"单卡-"+single;
        EditText name=new EditText(this);
        name.setSingleLine();name.setTextSize(16);name.setSelectAllOnFocus(true);
        String stamp=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
        String suggested="影之工坊-"+kind+"-"+stamp,datName="影之工坊-dat-"+stamp;
        name.setText(suggested);
        LinearLayout line=new LinearLayout(this);line.setGravity(android.view.Gravity.CENTER_VERTICAL);
        line.addView(name,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        line.addView(text(".zip",16));
        LinearLayout panel=stack();panel.setPadding(dp(20),dp(6),dp(20),0);
        RadioButton dat=new RadioButton(this);
        if(selection!=null){
            RadioGroup formats=new RadioGroup(this);
            RadioButton config=new RadioButton(this);
            config.setId(View.generateViewId());config.setText("工坊配置 ZIP");
            dat.setId(View.generateViewId());dat.setText("游戏 dat 目录 ZIP");
            formats.addView(config);formats.addView(dat);formats.check(config.getId());
            panel.addView(formats);
            TextView note=text("仅适用于同区服、同资源版本的安卓游戏。解压覆盖前请备份。主数据、语音包会整文件替换，可能覆盖其他修改。",14);
            note.setVisibility(View.GONE);panel.addView(note);
            formats.setOnCheckedChangeListener((group,id)->{
                boolean raw=id==dat.getId();
                note.setVisibility(raw?View.VISIBLE:View.GONE);
                if(name.getText().toString().equals(raw?suggested:datName))name.setText(raw?datName:suggested);
            });
        }
        panel.addView(line);
        panel.addView(text(directoryLabel(exportFolder().toString()),14));
        ScrollView scroll=new ScrollView(this);scroll.addView(panel);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(selection==null?"导出配置":"导出所选").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("导出",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                String filename=ExportNames.zip(name.getText().toString());
                if(busy||master==null)return;
                dialog.dismiss();
                if(selection!=null&&dat.isChecked())exportDat(selection,filename);
                else if(leaders)exportLeaders(selection,filename);
                else writeConfiguration(single,selection,filename);
            }catch(IOException e){name.setError(e.getMessage());name.requestFocus();}
        }));
        dialog.show();
    }
    private Uri exportFolder(){
        String output=prefs().getString("output","");
        return Uri.parse(output.isEmpty()?"file:///storage/emulated/0/Download/影之工坊":output);
    }
    private void exportDat(Set<Long> selection,String filename){
        if(busy||master==null)return;
        busy=true;
        ProgressDialog progress=ProgressDialog.show(this,"导出 dat","正在核对并打包所选资源…",true,false);
        worker.execute(()->{
            File tmp=null;Uri doc=null;
            try{
                String index=loadedResourceIndex;
                if(index==null||!index.equals(PausedMods.digest(resourceInput(sourceTree,"meta"))))
                    throw new IOException("游戏资源已更新，请重新读取游戏后再导出");
                PausedMods paused=new PausedMods(channelFiles());
                for(long owner:selection){
                    if(paused.folder(owner).isDirectory())throw new IOException("请先启用所选模组，再导出 dat");
                    if(owner<0&&owner>-1000000000L&&pendingHomes.contains(-owner))
                        throw new IOException("主界面有尚未恢复的修改，请先在设置中恢复");
                }
                tmp=File.createTempFile("dat-export-",".zip",getCacheDir());
                DatArchive archive=new DatArchive(assets,master,cardBackups(),new AppliedResources(channelFiles()),
                    name->assetInput(assets.get(name)),(bytes,journal)->replayLeaders(bytes,journal,false));
                int count=archive.write(tmp,selection,editJournal().read());
                if(!index.equals(PausedMods.digest(resourceInput(sourceTree,"meta"))))
                    throw new IOException("打包期间游戏资源已更新，请重新读取游戏后再导出");
                doc=createZip(exportFolder(),filename);
                try(InputStream in=new FileInputStream(tmp);OutputStream out=exportOutput(doc)){copy(in,out);}
                String saved=exportLabel(doc);
                runOnUiThread(()->{progress.dismiss();busy=false;new AlertDialog.Builder(this)
                    .setTitle("已导出 "+count+" 个 dat 文件").setMessage(saved).setPositiveButton("确定",null).show();});
            }catch(Exception|OutOfMemoryError failure){
                if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}
                Exception problem=failure instanceof Exception?(Exception)failure:new IOException("内存不足，请减少所选模组后重试",failure);
                runOnUiThread(()->{progress.dismiss();busy=false;error(problem);});
            }finally{if(tmp!=null)tmp.delete();}
        });
    }
    private void writeConfiguration(long single,Set<Long> selection,String filename){
        if(busy||master==null)return;busy=true;worker.execute(()->{Uri doc=null;try{
            AppliedResources applied=new AppliedResources(channelFiles());JSONObject stored=applied.index(),edits=selection==null?editJournal().snapshot(master):EditJournal.selected(editJournal().read(),master,selection,true);Map<String,File> files=new LinkedHashMap<>();Map<String,JSONObject> rows=new LinkedHashMap<>();
            for(Iterator<String> it=stored.keys();it.hasNext();){String name=it.next();JSONObject row=stored.getJSONObject(name);long owner=Long.parseLong(row.getString("owner"));if(selection!=null&&!selection.contains(master.modOwner(owner))||single!=0&&owner!=single)continue;files.put(name,applied.blob(row));rows.put(name,row);}
            Set<String> singleHashes=single==0?Collections.emptySet():cardAssetHashes(single);
            if(selection==null)for(Map.Entry<String,File> e:staged.entrySet()){if(single!=0&&!singleHashes.contains(e.getKey()))continue;Asset asset=byHash(e.getKey());files.put(asset.path,e.getValue());rows.put(asset.path,new JSONObject().put("seed",Long.toString(asset.seed)).put("owner",Long.toString(single==0?selected:single)).put("sha256",digest(java.nio.file.Files.readAllBytes(e.getValue().toPath()))));}
            if(single!=0){JSONObject names=new JSONObject(),fields=new JSONObject();Set<Long> owners=new HashSet<>(master.catalogGroups.getOrDefault(single,Collections.singletonList(single)));JSONObject allNames=edits.optJSONObject("names"),allFields=edits.optJSONObject("fields");if(allNames!=null)for(long owner:owners)if(allNames.has(Long.toString(owner)))names.put(Long.toString(owner),allNames.get(Long.toString(owner)));if(allFields!=null)for(long resource:master.ownedFieldsFor(single))if(allFields.has(Long.toString(resource)))fields.put(Long.toString(resource),allFields.get(Long.toString(resource)));edits=new JSONObject().put("schema",1).put("names",names).put("fields",fields);}
            doc=createZip(exportFolder(),filename);
            org.json.JSONArray manifest=new org.json.JSONArray();JSONObject pack=new JSONObject().put("format","atelier-android").put("schema",1).put("version","1.1").put("edits",edits).put("resources",manifest);
            try(ZipOutputStream zip=new ZipOutputStream(exportOutput(doc))){int index=0;for(Map.Entry<String,File> e:files.entrySet()){String file="resources/"+index++;JSONObject row=new JSONObject(rows.get(e.getKey()).toString()).put("name",e.getKey()).put("file",file);row.remove("blob");row.remove("gameHash");manifest.put(row);zip.putNextEntry(new ZipEntry(file));try(InputStream in=new FileInputStream(e.getValue())){copy(in,zip);}zip.closeEntry();}
                JSONObject stages=edits.optJSONObject("stages");
                if(stages!=null)for(Iterator<String> it=stages.keys();it.hasNext();){
                    String key=it.next();int stage=Integer.parseInt(key);
                    File image=stageImageFile(stage);
                    if(image.isFile()){
                        zip.putNextEntry(new ZipEntry("stages/"+key+".png"));
                        try(InputStream in=new FileInputStream(image)){copy(in,zip);}
                        zip.closeEntry();
                    }
                    JSONObject crop=stages.getJSONObject(key).optJSONObject("preview");
                    if(crop!=null&&crop.optBoolean("fixed"))
                        zipEntry(zip,StagePreview.path(stage),StagePreview.png(savedStagePreview(stage,applied,stored)));
                }
                zipEntry(zip,"atelier-android.json",pack.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            lastConfigurationExport=doc;String saved=exportLabel(doc);diagnostics.record("INFO","config","导出配置，资源数 "+manifest.length(),null);runOnUiThread(()->{busy=false;new AlertDialog.Builder(this).setTitle("配置已导出").setMessage(saved).setPositiveButton("确定",null).show();});
        }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}runOnUiThread(()->{busy=false;error(e);});}});
    }
    private DiskBundle openOriginalBundle(Asset asset)throws Exception{
        CardBackups backups=cardBackups();
        byte[] key=assetKey();
        File cache=getCacheDir();
        // DiskBundle consumes and closes the source even when validation fails.
        return new DiskBundle(backups.contains(asset.hash)?backups.open(asset.hash):assetInput(asset),key,asset.seed,cache);
    }
    private float[] stageBasis(int stage)throws Exception{
        if(stage==101)return new float[]{1,0,0,0,0,-1,0,1,0};
        String name=String.format(Locale.ROOT,"Work/FieldTest/BattleViewCameraSetting/BattleView_BGb%05d",stage);
        Asset camera=assets.get(name);
        if(camera==null)throw new IOException("当前版本缺少资源："+name);
        try(DiskBundle disk=openOriginalBundle(camera)){
            return new StageResources(disk).cameraBasis(stage);
        }
    }
    private void generateStageFaces(android.graphics.Bitmap image,int stage,int size,boolean compatible,double white,File file)throws Exception{
        generateStageFaces(image,stage,size,compatible,white,file,false);
    }
    private void generateStageFaces(android.graphics.Bitmap image,int stage,int size,boolean compatible,double white,File file,boolean owned)throws Exception{
        float[] basis=stageBasis(stage);
        int w=image.getWidth(),h=image.getHeight();
        if(w<1||h<1||(long)w*h>16000000)throw new IOException("背景图片尺寸无效");
        int[] pixels=new int[w*h];
        image.getPixels(pixels,0,w,0,0,w,h);
        if(owned)image.recycle();
        BackgroundImage.whiten(pixels,white);
        System.loadLibrary("atelier_voice");
        StageResources.generateFaces(pixels,w,h,basis,size,compatible,file);
    }
    private void rebuildScene(Asset scene,File target,File faces,StageResources.Ref shader,int stage,int size,
                              boolean compatible,float exposure,boolean neutral)throws Exception{
        try(DiskBundle bundle=openOriginalBundle(scene);
            OutputStream out=new BufferedOutputStream(encryptedOutput(target,scene.seed),65536)){
            new StageResources(bundle).rebuildTo(shader,faces,size,compatible,stage,exposure,neutral,out);
        }
    }
    private void rebuildImportedStage(String name,JSONObject recipe,ZipFile zip,Map<Integer,File> cachedFaces,File target)throws Exception{
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("Scenes/BGb([0-9]+)(?:_FullBake)?_Reduction").matcher(name);
        if(!match.matches())throw new IOException("背景资源名称无效");
        int stage=Integer.parseInt(match.group(1)),size=recipe.optInt("size",1024);
        boolean compatible=recipe.optBoolean("compatible",false);
        if(size!=1024&&size!=2048)throw new IOException("背景分辨率无效");
        float exposure=(float)recipe.optDouble("exposure",0);
        if(!Float.isFinite(exposure)||Math.abs(exposure)>5)throw new IOException("背景曝光参数无效");
        File faces=cachedFaces.get(stage);
        if(faces==null){
            faces=File.createTempFile("imported-faces-",".bin",getCacheDir());
            cachedFaces.put(stage,faces);
            android.graphics.Bitmap image=StagePreview.decode(zipBytes(zip,"stages/"+stage+".png",16*1024*1024),false);
            try{generateStageFaces(image,stage,size,compatible,recipe.optDouble("white",0),faces,true);}
            finally{if(!image.isRecycled())image.recycle();}
        }
        rebuildScene(assets.get(name),target,faces,skyShader(),stage,size,compatible,exposure,recipe.optBoolean("neutral",false));
    }
    private String workshopRegion(){return globalGame()?"global":"cn";}
    private void forgetWorkshop(long owner){
        try{WorkshopInstall.forget(channelFiles(),owner);}
        catch(Exception e){diagnostics.record("WARN","workshop","清理模组更新记录失败",e);}
    }
    private void verifyWorkshopClips(org.json.JSONArray rows)throws Exception{
        Map<String,List<Long>> requested=new HashMap<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if("voice".equals(row.getString("kind")))
                requested.computeIfAbsent(row.getString("name"),k->new ArrayList<>()).add(row.getLong("media"));
        }
        for(String name:requested.keySet()){
            File local=File.createTempFile("workshop-bank-",".tmp",getCacheDir());
            try{
                try(InputStream input=assetInput(assets.get(name));OutputStream out=new FileOutputStream(local)){
                    int left=VoiceBankFile.LIMIT;
                    byte[] buffer=new byte[65536];
                    for(int n;(n=input.read(buffer))!=-1;){
                        if((left-=n)<0)throw new IOException("当前语音包过大，无法核对音轨");
                        out.write(buffer,0,n);
                    }
                }
                try(VoiceBankFile bank=new VoiceBankFile(local)){bank.checkClips(requested.get(name));}
            }finally{local.delete();}
        }
    }
    // The public service has no access to the current game's card-to-asset mappings.
    private void verifyWorkshopOwners(JSONObject pack,Set<String> owners)throws Exception{
        for(String key:owners){
            long id=Long.parseLong(key);
            if(!master.cardKeys.containsKey(id)||master.modOwner(id)!=id)
                throw new IOException("当前游戏没有卡牌 "+key+"，请先更新游戏资源");
        }
        JSONObject fields=pack.optJSONObject("artFields");
        if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();){
            String art=it.next();
            long id=pack.getJSONObject("fieldOwners").getLong(art);
            if(!master.ownedFieldsFor(id).contains(master.resourceForArt.get(art)))
                throw new IOException("战场取景不属于卡牌 "+id);
        }
        org.json.JSONArray rows=pack.getJSONArray("resources");
        Map<Long,Set<Asset>> byOwner=new HashMap<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            String name=row.getString("name");
            if("foil".equals(row.getString("kind"))&&!name.equals(premiumMaterial(row.getString("art"))))
                throw new IOException("闪卡资源与当前游戏不一致");
            Asset asset=assets.get(name);
            if(asset==null)throw new IOException("当前游戏缺少模组资源 "+name);
            byOwner.computeIfAbsent(row.getLong("owner"),k->new LinkedHashSet<>()).add(asset);
        }
        for(Map.Entry<Long,Set<Asset>> group:byOwner.entrySet()){
            Set<String> hashes=cardAssetHashes(group.getKey(),group.getValue());
            for(Asset asset:group.getValue())if(!hashes.contains(asset.hash))
                throw new IOException("模组资源与卡牌 "+group.getKey()+" 不匹配，请检查游戏版本");
        }
    }
    private static javax.crypto.SecretKey workshopSessionKey(String alias)throws java.security.GeneralSecurityException,IOException{
        java.security.KeyStore store=java.security.KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key key=store.getKey(alias,null);
        if(key!=null)return (javax.crypto.SecretKey)key;
        javax.crypto.KeyGenerator generator=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT|android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    private static WorkshopHttp workshopTransport;
    private WorkshopHttp workshopClient()throws IOException{return workshopClient(getApplicationContext());}
    private static synchronized WorkshopHttp workshopClient(Context app)throws IOException{
        if(workshopTransport!=null)return workshopTransport;
        SharedPreferences secrets=app.getSharedPreferences("workshop-device",MODE_PRIVATE);
        String token=secrets.getString(BuildInfo.WORKSHOP_URL,null);
        if(token==null){
            token=WorkshopHttp.createToken();
            if(!secrets.edit().putString(BuildInfo.WORKSHOP_URL,token).commit())throw new IOException("未能保存卡牌创意工坊发布凭据");
        }
        WorkshopSession session=new WorkshopSession(app.getNoBackupFilesDir(),BuildInfo.WORKSHOP_URL,MainActivity::workshopSessionKey);
        workshopTransport=new WorkshopHttp(BuildInfo.WORKSHOP_URL,token,BuildInfo.WORKSHOP_TEST_CODE,BuildInfo.WORKSHOP_CA,session);
        return workshopTransport;
    }
    private volatile String usbLink="",pairedPc="";
    private int pairingGeneration;
    private boolean scanToSend;
    private final android.os.Handler pairingUi=new android.os.Handler(android.os.Looper.getMainLooper());
    private void forgetPc(){
        pairingGeneration++;pairingUi.removeCallbacksAndMessages(null);
        usbLink="";pairedPc="";refreshMods();
    }
    private void pairPc(String code,boolean usb,boolean sendNow){
        forgetPc();int generation=pairingGeneration;
        Toast.makeText(this,"正在连接电脑…",0).show();
        probePc(code,usb,generation,true,sendNow);
    }
    private void probePc(String code,boolean usb,int generation,boolean first,boolean sendNow){
        if(generation!=pairingGeneration||isDestroyed())return;
        worker.execute(()->{
            try{
                ModLink link=new ModLink(code,usb);boolean offered=link.pair();
                runOnUiThread(()->{
                    if(generation!=pairingGeneration||isDestroyed())return;
                    if(offered&&!busy){linkTransfer(code.replace("|put|","|get|"),usb);return;}
                    if(first){
                        if(link.mode.equals("put")){
                            if(usb)usbLink=code;else pairedPc=code;
                            refreshMods();Toast.makeText(this,"已连接电脑，请从底栏发送模组",0).show();
                        }
                        if(sendNow||link.mode.equals("get"))linkTransfer(code,usb);
                    }
                    if(generation==pairingGeneration)pairingUi.postDelayed(()->probePc(code,usb,generation,false,false),4000);
                });
            }catch(Exception e){runOnUiThread(()->{
                if(generation!=pairingGeneration||isDestroyed())return;
                forgetPc();
                if(first)error(new IOException("连接失败，请确认两端均已更新，电脑连接窗口仍打开，且二维码未过期。"+(usb?"请检查 USB 调试。":"请检查局域网和防火墙。")));
                else Toast.makeText(this,"电脑连接已断开，请重新连接",0).show();
            });}
        });
    }
    private Set<Long> scanSelection=new LinkedHashSet<>();
    private File inbox()throws IOException{
        File f=new File(getFilesDir(),"mod-inbox");if(!f.isDirectory()&&!f.mkdirs())throw new IOException("待导入目录不可用");return f;
    }
    private JSONObject inspectMod(File file)throws Exception{
        try(ZipFile zip=new ZipFile(file)){
            JSONObject m=new JSONObject(zipText(zip,"atelier-android.json",8388608));
            if(m.optInt("usb")!=1||m.optInt("schema")!=1||!"atelier-android".equals(m.optString("format"))||m.getInt("count")<1)throw new IOException("无效的跨端模组");
            return m;
        }
    }
    private void queueMod(File file)throws Exception{
        inspectMod(file);java.nio.file.Files.move(file.toPath(),new File(inbox(),UUID.randomUUID()+".zip").toPath());
    }
    private File incoming(String id)throws IOException{
        if(!id.matches("[a-f0-9-]{36}"))throw new IOException("模组标识无效");
        return new File(inbox(),id+".zip");
    }
    private JSONObject inboxData()throws Exception{
        org.json.JSONArray list=new org.json.JSONArray();
        File[] files=inbox().listFiles((dir,name)->name.matches("[a-f0-9-]{36}[.]zip"));
        if(files!=null){
            Arrays.sort(files,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
            for(File file:files){
                String token=file.getName().substring(0,36);
                JSONObject m=inspectMod(file),edits=m.getJSONObject("edits"),names=edits.getJSONObject("names");
                org.json.JSONArray rows=m.getJSONArray("resources");
                Map<Long,JSONObject> cards=new LinkedHashMap<>();String thumb="https://atelier.invalid/thumb/";
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.getJSONObject(i);long key=row.getLong("owner");
                    JSONObject item=cards.get(key);
                    if(item==null){item=new JSONObject().put("tags",new org.json.JSONArray());cards.put(key,item);}
                    String name=row.getString("name"),kind=row.optString("kind");
                    if(kind.equals("leader")){
                        int donor=row.getInt("donor");boolean classic=row.getBoolean("classic");
                        item.put("name","主战者 "+LeaderEngine.id(key)+" → "+(classic?"一代 ":"")+donor);
                        item.put("cover","https://atelier.invalid/leader/"+(classic?"classic-thumb?id=":"leader-picture?slot=0&original=1&id=")+donor);
                    }
                    String tag=kind.equals("leader")?"主战者":kind.equals("scene")?"战斗背景":kind.equals("home")?"主界面":kind.equals("voice")?"语音":kind.equals("foil")?"闪卡":name.contains("Header/")?"横幅":name.contains("IconCrest")||name.startsWith("UI/Emblem/")?"纹章与信仰":"卡图";
                    if(!item.getJSONArray("tags").toString().contains(tag))item.getJSONArray("tags").put(tag);
                    if(kind.equals("image")&&(!item.has("cover")||master!=null&&name.endsWith("/"+master.artwork.get(key)))||kind.equals("scene"))
                        item.put("cover","https://atelier.invalid/incoming/"+token+"/"+i);
                }
                for(Iterator<String> it=names.keys();it.hasNext();){
                    long key=Long.parseLong(it.next());if(!cards.containsKey(key))cards.put(key,new JSONObject().put("tags",new org.json.JSONArray()));
                    cards.get(key).getJSONArray("tags").put("卡名");
                }
                JSONObject fields=m.optJSONObject("fieldOwners");
                if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();){
                    long key=fields.getLong(it.next());if(!cards.containsKey(key))cards.put(key,new JSONObject().put("tags",new org.json.JSONArray()));
                    if(!cards.get(key).getJSONArray("tags").toString().contains("取景"))cards.get(key).getJSONArray("tags").put("取景");
                }
                for(Map.Entry<Long,JSONObject> entry:cards.entrySet()){
                    long key=entry.getKey();JSONObject x=entry.getValue();
                    if(key>0){
                        boolean known=master!=null&&master.cardKeys.containsKey(key);
                        x.put("group","cards").put("id",key).put("ownerId",master==null?key:master.modOwner(key)).put("name",names.optString(""+key,known?master.name(key):"卡牌 "+key));
                        if(known)x.put("original",printed(key)).put("typ",master.types.get(key)).put("fallback",thumb+"Card/Header/log_"+master.artwork.get(key));
                    }else if(LeaderEngine.id(key)>0){
                        x.put("id",LeaderEngine.id(key)).put("group","leaders");
                    }else if(key<=-1000000000L){
                        long id=-1000000000L-key;x.put("id",id).put("group","stages").put("name","场地 "+id);
                    }else{
                        String donor=edits.getJSONObject("homes").getString(""+(-key));
                        x.put("id",-key).put("group","homes").put("name",homeName(-key)).put("cover","https://atelier.invalid/original/"+HomeResources.GALLERY+donor);
                    }
                }
                list.put(new JSONObject().put("id",token).put("workshop",m.optBoolean("workshop"))
                        .put("publishedPlatform",m.optString("publishedPlatform")).put("publishedServer",m.optString("publishedServer"))
                        .put("targetServer",m.optString("sourceServer")).put("size",file.length()).put("time",file.lastModified()).put("count",m.getInt("count")).put("items",new org.json.JSONArray(cards.values())).put("warnings",m.optJSONArray("warnings")==null?new org.json.JSONArray():m.getJSONArray("warnings")));
            }
        }
        return new JSONObject().put("rows",list);
    }
    private void showInbox(){showWeb("mods.html","inbox");}
    private void confirmMod(File file,String keys){confirmMod(file,keys,null,"");}
    private void confirmMod(File file,String keys,Runnable next,String title){
        try{
            JSONObject full=inspectMod(file);
            IncomingSelection split=new IncomingSelection(full,keys);JSONObject m=split.selected;
            if(m.optBoolean("workshop")&&!workshopRegion().equals(m.optString("sourceServer")))throw new IOException("此卡牌创意工坊模组属于其他区服，请切换后导入");
            StringBuilder msg=new StringBuilder((m.optBoolean("workshop")?"来自卡牌创意工坊":"来自电脑")+" · "+m.getInt("count")+" 项\n");
            Set<String> labels=new LinkedHashSet<>();JSONObject edits=m.getJSONObject("edits");
            for(Iterator<String> it=edits.getJSONObject("names").keys();it.hasNext();){String id=it.next();labels.add(id+" · "+edits.getJSONObject("names").getString(id));}
            org.json.JSONArray rows=m.getJSONArray("resources");
            Set<String> incoming=new LinkedHashSet<>();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                incoming.add("foil".equals(row.optString("kind"))&&master!=null?premiumMaterial(row.getString("art")):row.optString("name"));
                long id=rows.getJSONObject(i).getLong("owner");
                labels.add(LeaderEngine.id(id)>0?"主战者 "+LeaderEngine.id(id)+" → "+(rows.getJSONObject(i).optBoolean("classic")?"一代 ":"")+rows.getJSONObject(i).getInt("donor"):id<=-1000000000L?"场地 "+(-id-1000000000L):id<0?"主界面 "+(-id):"卡牌 "+id);
            }
            JSONObject uv=m.optJSONObject("fieldOwners");
            if(uv!=null)for(Iterator<String> it=uv.keys();it.hasNext();)labels.add("取景 "+uv.getString(it.next()));
            msg.append(TextUtils.join("、",labels));org.json.JSONArray skipped=m.optJSONArray("warnings");
            if(master!=null){
                String conflicts=overwriteSummary(incoming,edits);
                if(!conflicts.isEmpty())msg.append("\n\n将覆盖已有修改，原卡牌模组会自动存档。").append(conflicts);
            }
            if(skipped!=null&&skipped.length()>0)msg.append("\n注意 · ").append(skipped.join("、"));
            msg.append("\n\n请先关闭游戏。确认后会备份并写入当前渠道的游戏资源。");
            new AlertDialog.Builder(this).setTitle(title+"确认导入").setMessage(msg)
             .setOnCancelListener(d->{if(next!=null)refreshInbox(true);})
             .setNegativeButton("稍后",(d,n)->{if(next!=null)refreshInbox(true);})
             .setPositiveButton("备份并导入",(d,n)->{
                if(busy||dirty||master==null||gameReader==null){error(new IOException("请先连接 Shizuku、读取游戏并处理未保存草稿。文件仍在待导入。"));return;}
                busy=true;updateControls();worker.execute(()->{File rest=null;try{
                    if(m.optBoolean("workshop")){
                        verifyWorkshopOwners(full,WorkshopPackage.verifyAll(file,full,workshopRegion(),null));
                        WorkshopInstall.checkVersion(channelFiles(),m);
                    }
                    try(ZipFile z=new ZipFile(file)){
                        if(split.remaining!=null){rest=File.createTempFile("remaining-",".tmp",inbox());split.saveRemainder(z,rest);}
                        JSONObject plan=portableLeaderPlan(m.getJSONArray("resources"));
                        if(plan.length()>0){
                            String result=applyLeaderPlan(plan);
                            runOnUiThread(()->{busy=false;updateControls();Toast.makeText(this,result,1).show();});
                        }else importAndroidConfiguration(z,m,null,true,next!=null);
                    }
                    if(rest!=null)java.nio.file.Files.move(rest.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    else java.nio.file.Files.delete(file.toPath());
                    runOnUiThread(()->{if(next!=null)next.run();else refreshInbox(true);});
                }
                    catch(Exception|OutOfMemoryError e){
                        Exception failure=e instanceof Exception?(Exception)e:new IOException("导入配置时应用内存不足，请分批导入。",e);
                        runOnUiThread(()->{busy=false;updateControls();error(failure);});
                    }finally{if(rest!=null)rest.delete();}});
             }).show();
        }catch(Exception e){error(e);}
    }
    private void refreshMods(){if(screen.equals("inbox")){showInbox();return;}if(screen.equals("mods")&&libraryWeb!=null)libraryWeb.evaluateJavascript("if(window.updateInbox)updateInbox()",null);}
    private void refreshInbox(boolean imported){
        refreshMods();
        if(("workshop".equals(screen)||"mods".equals(screen))&&libraryWeb!=null)
            libraryWeb.evaluateJavascript("window.cardWorkshop?.refreshInbox("+imported+");void 0",null);
    }
    private void received(){refreshMods();new AlertDialog.Builder(this).setTitle("已放入待导入").setMessage("模组已保存，尚未写入游戏。").setPositiveButton("查看待导入",(d,n)->showInbox()).setNegativeButton("稍后",null).show();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);offerUsb(intent);}
    private void offerUsb(Intent intent){
        if(intent==null||!"com.atelier.android.USB_IMPORT".equals(intent.getAction()))return;
        setIntent(new Intent());String token=intent.getStringExtra("token"),sha=intent.getStringExtra("digest"),link=intent.getStringExtra("link");
        if(link!=null&&link.matches("ATELIER1_127[.]0[.]0[.]1_[0-9]{1,5}_put_[a-f0-9]{64}")){
            pairPc(link.replace('_','|'),true,false);return;
        }
        if(token==null||!token.matches("[a-f0-9]{32}")||sha==null||!sha.matches("[a-f0-9]{64}"))return;
        File dir=getExternalFilesDir(null);if(dir==null)return;
        File src=new File(dir,"usb-"+token+".zip"),receipt=new File(dir,"usb-"+token+".txt");
        worker.execute(()->{
            File tmp=null;String result;
            try{
                if(src.length()>2147483648L||!src.isFile())throw new IOException("模组文件无效");
                tmp=File.createTempFile("usb-",".tmp",inbox());java.nio.file.Files.copy(src.toPath(),tmp.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                try(InputStream in=new FileInputStream(tmp)){if(!sha.equals(digestStream(in,2147483648L)))throw new IOException("模组校验失败");}
                queueMod(tmp);result="已送达安卓「待导入」，请在设备上确认。";runOnUiThread(this::received);
            }catch(Exception e){result="接收失败 · "+e.getMessage();runOnUiThread(()->error(e));}
            finally{if(tmp!=null)tmp.delete();src.delete();}
            try{java.nio.file.Files.write(receipt.toPath(),result.getBytes("UTF-8"));}catch(IOException ignored){}
        });
    }
    private void linkTransfer(String code,boolean usb){
        try{
            ModLink link=new ModLink(code,usb);boolean sending=link.mode.equals("put");Set<Long> selection=new LinkedHashSet<>(scanSelection);
            if(sending&&(selection.isEmpty()||master==null))throw new IOException("请先在安卓端勾选要发送的模组，再扫码或通过 USB 发送");
            new AlertDialog.Builder(this).setTitle(sending?"发送至电脑":"接收电脑模组").setMessage((usb?"USB":link.host)+" · "+(sending?"发送已选的 "+selection.size()+" 项已保存模组？":"接收到待导入？"))
            .setOnCancelListener(d->{if(!sending)forgetPc();}).setNegativeButton("取消",(d,n)->{if(!sending)forgetPc();}).setPositiveButton(sending?"发送":"接收",(d,n)->{
                if(busy){Toast.makeText(this,"当前有任务正在执行，请稍后重试",1).show();return;}
                busy=true;updateControls();Toast.makeText(this,"正在传输…",0).show();
                int generation=pairingGeneration;
                worker.execute(()->{String stage="准备临时文件";try{
                    File file=File.createTempFile("link-",".tmp",inbox());
                    try{
                        if(sending){stage="转换安卓模组";packPc(file,selection);}
                        stage=sending?"发送至电脑":"接收电脑模组";
                        link.transfer(file,()->queueMod(file));
                    }finally{file.delete();}
                    runOnUiThread(()->{busy=false;updateControls();
                        if(!sending&&generation==pairingGeneration){
                            String original=code.replace("|get|","|put|");
                            if(original.equals(usb?usbLink:pairedPc))probePc(original,usb,generation,false,false);
                            else forgetPc();
                        }
                        if(sending){Toast.makeText(this,"已送达电脑待导入",1).show();}else received();});
                }catch(Exception|OutOfMemoryError e){
                    IOException failure=new IOException(stage+"失败 · "+e,e);
                    runOnUiThread(()->{busy=false;updateControls();if(!sending&&generation==pairingGeneration)forgetPc();error(failure);});
                }});
            }).show();
        }catch(Exception e){error(e);}
    }
    private void packPc(File file,Set<Long> ids)throws Exception{
        verifyCardAudio(ids);
        packPortable(file,ids,null);
    }
    private JSONObject portableFoil(MasterTable data,long id,String name,JSONObject entry,byte[] bytes)throws Exception{
        TextureBundle.crypt(bytes,assetKey(),Long.parseLong(entry.getString("seed")));
        String mode=FoilRecipe.installed(new FoilPreview(bytes));
        if(mode==null)return null;
        String art=null;
        for(Map.Entry<String,String> pair:data.premiumArt.entrySet()){
            if(name.equals("Card/Materials/"+pair.getValue()+"_M")&&data.resourcesFor(id).contains(data.resourceForArt.get(pair.getKey()))){art=pair.getKey();break;}
        }
        if(art==null)art=Long.toString(Long.parseLong(name.substring(name.lastIndexOf('/')+1,name.length()-2))-10);
        if(!name.equals(premiumMaterial(data,art)))throw new IOException("闪卡编号已变化，请刷新");
        return new JSONObject().put("art",art).put("mode",mode);
    }
    private void packPortable(File file,Set<Long> ids,String workshopServer)throws Exception{
        if(workshopServer!=null&&(ids.isEmpty()||ids.size()>WorkshopPackage.MAX_CARDS||Collections.min(ids)<=0))
            throw new IOException("请选择 1 至 100 张卡牌发布");
        if(containsLeaders(ids))leaderMapping(ids);
        AppliedResources applied=new AppliedResources(channelFiles());JSONObject index=applied.index(),journal=editJournal().read();
        org.json.JSONArray rows=new org.json.JSONArray(),labels=new org.json.JSONArray(),warnings=new org.json.JSONArray();
        JSONObject fields=journal.optJSONObject("fields"),names=journal.optJSONObject("names");
        Set<Long> editedFields=new HashSet<>();
        if(fields!=null)for(Iterator<String> it=fields.keys();it.hasNext();)editedFields.add(Long.parseLong(it.next()));
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file))){
            WorkshopPackage workshop=workshopServer==null?null:new WorkshopPackage(out,ids,workshopServer);
            for(long id:ids){
                if(workshop!=null&&file.length()>WorkshopUpload.DRAFT_LIMIT)throw new IOException("整合包过大，请分批发布");
                int start=rows.length();String key=Long.toString(id);
                if(LeaderEngine.id(id)>0){
                    int target=LeaderEngine.id(id);JSONObject plan=journal.getJSONObject("leaders").getJSONObject(""+target);
                    labels.put("主战者 "+target+" → "+plan.getInt("donor"));
                    rows.put(new JSONObject().put("kind","leader").put("id",target).put("donor",plan.getInt("donor")).put("classic",plan.getBoolean("classic")));
                }else if(id<=-1000000000L){
                    int stage=(int)(-1000000000L-id);labels.put("场地 "+stage);
                    JSONObject r=journal.getJSONObject("stages").getJSONObject(""+stage);
                    String path="stage/"+stage+".png";zipEntry(out,path,java.nio.file.Files.readAllBytes(stageImageFile(stage).toPath()));
                    if(index.has(StagePreview.name(stage)))
                        zipEntry(out,"stage/"+stage+"-preview.png",StagePreview.png(savedStagePreview(stage,applied,index)));
                    rows.put(new JSONObject().put("kind","stage").put("id",stage).put("file",path).put("white",r.optDouble("white",0)).put("exposure",r.optDouble("exposure",0)).put("neutral",r.optBoolean("neutral",false)));
                }else if(id<0){
                    labels.put(homeName(-id));rows.put(new JSONObject().put("kind","home").put("id",-id).put("donor",journal.getJSONObject("homes").getLong(""+(-id))));
                }else{
                    labels.put(master.name(id));
                    if(names!=null&&!names.has(key))for(Iterator<String> it=names.keys();it.hasNext();){
                        String other=it.next();if(master.modOwner(Long.parseLong(other))==id){names.put(key,names.getString(other));break;}
                    }
                    if(names!=null&&names.has(key))rows.put(new JSONObject().put("kind","name").put("id",id).put("title",names.getString(key)));
                    if(fields!=null)for(Map.Entry<String,Long> e:master.exportFields(id,editedFields).entrySet()){
                        rows.put(new JSONObject().put("kind","field").put("id",id).put("art",e.getKey()).put("values",fields.getJSONArray(""+e.getValue())));
                    }
                    Set<String> symbols=workshop==null?Collections.emptySet():cardSymbols(id,cardArtwork(id)).keySet();
                    for(Iterator<String> it=index.keys();it.hasNext();){
                        String name=it.next();JSONObject entry=index.getJSONObject(name);if(master.modOwner(entry.getLong("owner"))!=id)continue;
                        if(workshop!=null&&(name.startsWith("UI/Emblem/")||name.startsWith("Card/IconCrest/")&&!symbols.contains(name)))continue;
                        File blob=applied.blob(entry);
                        if(workshop!=null&&name.startsWith("sound/Android/d/")){
                            try(InputStream in=new FileInputStream(blob)){
                                if(!digestStream(in,VoiceBankFile.LIMIT).equals(entry.getString("sha256")))throw new IOException("已保存的语音损坏");
                            }
                            org.json.JSONArray media=entry.optJSONArray("media");
                            if(media==null||media.length()==0)throw new IOException("语音缺少修改记录，请重新保存");
                            try(VoiceBankFile bank=new VoiceBankFile(blob)){
                                for(int m=0;m<media.length();m++){
                                    long mid=media.getLong(m);
                                    workshop.resource(key,new JSONObject().put("kind","voice").put("name",name).put("media",mid),stream->bank.exportClip(mid,stream));
                                }
                            }
                            continue;
                        }
                        byte[] data=java.nio.file.Files.readAllBytes(blob.toPath());
                        if(!digest(data).equals(entry.getString("sha256")))throw new IOException("已保存的模组损坏 "+name);
                        if(name.startsWith("sound/Android/d/Japanese(JP)/")){
                            VoiceBank bank=new VoiceBank(data);org.json.JSONArray media=entry.optJSONArray("media");
                            if(media==null)throw new IOException("语音缺少修改记录 "+name);
                            for(int m=0;m<media.length();m++){
                                long mid=media.getLong(m);int slot=-1;
                                for(int i=0;i<bank.clips.size();i++)if(bank.clips.get(i).id==mid)slot=i;
                                if(slot<0)throw new IOException("语音轨道不存在");
                                String path="voice/"+rows.length();zipEntry(out,path,bank.clip(slot));
                                rows.put(new JSONObject().put("kind","voice").put("media",mid).put("id",id).put("name",name).put("file",path));
                            }
                        }else if(name.startsWith("Card/Materials/")&&name.endsWith("_M")){
                            JSONObject foil=portableFoil(master,id,name,entry,data);
                            if(foil==null){
                                if(workshop!=null)throw new IOException("无法识别此闪卡材质，请重新保存闪卡后再发布");
                                warnings.put("已跳过非自定义材质 "+name);continue;
                            }
                            foil.put("kind","foil");
                            if(workshop!=null)workshop.resource(key,foil.put("name",name),stream->{});
                            else rows.put(foil.put("id",id));
                        }else if(name.startsWith("Card/MaterialsLow/")&&(workshop!=null||index.has(name.replace("MaterialsLow/","Materials/")))){
                            continue;
                        }else if(portableImage(name)){
                            TextureBundle.crypt(data,assetKey(),Long.parseLong(entry.getString("seed")));
                            android.graphics.Bitmap bmp=new TextureBundle(data,assets.get(name).texture()).bitmap();
                            WorkshopPackage.Body body=stream->{if(!bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream))throw new IOException("卡图编码失败");};
                            JSONObject image=new JSONObject().put("kind","image").put("name",name);
                            try{
                                if(workshop!=null)workshop.resource(key,image,body);
                                else{
                                    String path="image/"+rows.length();out.putNextEntry(new ZipEntry(path));
                                    body.write(out);out.closeEntry();
                                    rows.put(image.put("id",id).put("file",path));
                                }
                            }finally{bmp.recycle();}
                        }else if(workshop!=null)throw new IOException("该卡牌包含暂不支持发布的资源");
                        else warnings.put("已跳过非通用资源 "+name);
                    }
                }
                if(workshop==null&&start==rows.length())throw new IOException("没有可转换的改动 "+key);
            }
            if(workshop!=null)workshop.finish(rows);
            else zipEntry(out,"atelier-pc.json",FoilRecipe.compactJson(new JSONObject().put("schema",1).put("count",ids.size()).put("labels",labels).put("warnings",warnings).put("items",rows)));
        }
    }
    private static boolean portableImage(String name){return name.startsWith("Assets/_Wizard2Resources/Card/Textures/")||name.startsWith("Card/Header/log_")||name.startsWith("Card/IconCrest/CRT_")||name.startsWith("UI/Emblem/utx_tex_em_");}
    private void storeMod(String name,long owner,byte[] bytes,Map<String,File> prepared,Map<String,Long> owners)throws Exception{
        File file=File.createTempFile("mod-import-",".dat",getCacheDir());File previous=prepared.put(name,file);
        if(previous!=null)previous.delete();owners.put(name,owner);java.nio.file.Files.write(file.toPath(),bytes);
    }
    private void prepareImportedPreviews(ZipFile zip,JSONObject edits,Set<Integer> stages,Map<String,File> prepared,
                                         Map<String,Long> owners)throws Exception{
        for(int stage:stages){
            String name=StagePreview.name(stage);
            long owner=-1000000000L-stage;
            JSONObject recipe=edits.getJSONObject("stages").getJSONObject(Integer.toString(stage));
            if(!assets.containsKey(name)){recipe.remove("preview");continue;}
            if(owners.containsKey(name)&&owners.get(name)!=owner)throw new IOException("场地预览归属不匹配");
            String companion=StagePreview.path(stage);
            int[] pixels;StagePreview.Crop crop;
            if(zip.getEntry(companion)!=null){
                pixels=StagePreview.fromPng(zipBytes(zip,companion,1024*1024));
                crop=new StagePreview.Crop(.5,.5,1,true);
            }else{
                crop=StagePreview.Crop.read(recipe.optJSONObject("preview"));
                Bitmap source=StagePreview.decode(zipBytes(zip,"stages/"+stage+".png",16*1024*1024),false);
                try{pixels=StagePreview.render(source,crop,recipe.optDouble("white",0));}
                finally{source.recycle();}
            }
            recipe.put("preview",crop.json());
            storeMod(name,owner,StagePreview.replacement(homeSource(),stage,pixels),prepared,owners);
        }
        JSONObject homes=edits.optJSONObject("homes");
        if(homes!=null)for(Iterator<String> keys=homes.keys();keys.hasNext();){
            String id=keys.next();long target=Long.parseLong(id);
            if(!prepared.containsKey(HomeResources.name(target)))continue;
            if(owners.get(HomeResources.name(target))!=-target)throw new IOException("主界面归属不匹配");
            for(Map.Entry<String,byte[]> item:homePreviews(target,homes.getLong(id)).entrySet()){
                String name=item.getKey();
                if(owners.containsKey(name)&&owners.get(name)!=-target)throw new IOException("主界面预览归属不匹配");
                storeMod(name,-target,item.getValue(),prepared,owners);
            }
        }
    }
    private void prepareMod(JSONObject row,String name,byte[] bytes,Map<String,File> prepared,Map<String,Long> owners,JSONObject edits,Map<String,File> audio)throws Exception{
        String kind=row.getString("kind");long owner=row.getLong("owner");Asset target=assets.get(name);
        byte[] key=assetKey();
        if(owner>0&&!master.cardKeys.containsKey(owner))throw new IOException("当前游戏没有卡牌 "+owner);
        if(kind.equals("image")&&owner>0&&portableImage(name)){
            android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            if(bounds.outWidth<1||bounds.outHeight<1||(long)bounds.outWidth*bounds.outHeight>16777216)throw new IOException("卡图尺寸无效");
            android.graphics.Bitmap bmp=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            if(bmp==null)throw new IOException("无法读取卡图");
            Map<String,File> batch=new HashMap<>();
            try{
                storeMod(name,owner,packBitmap(bmp,texture(target,key),key,target),prepared,owners);
                syncLayerCopies(target,bmp,key,batch);
                for(Map.Entry<String,File> e:batch.entrySet()){
                    String path=byHash(e.getKey()).path;storeMod(path,owner,java.nio.file.Files.readAllBytes(e.getValue().toPath()),prepared,owners);
                }
            }finally{bmp.recycle();for(File f:batch.values())f.delete();}
        }else if(kind.equals("home")&&owner<0&&name.equals(HomeResources.name(-owner))){
            storeMod(name,owner,HomeResources.replacement(homeSource(),-owner,edits.getJSONObject("homes").getLong(""+(-owner))),prepared,owners);
            for(String n:audio.keySet())if(n.endsWith("/dx_home_"+(-owner)+".pck")){
                if(prepared.containsKey(n))throw new IOException("主界面语音重复");
                prepared.put(n,audio.get(n));owners.put(n,owner);
            }
        }else if(kind.equals("foil")&&owner>0&&name.equals(premiumMaterial(row.getString("art")))){
            Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+row.getString("art"));
            String mode=row.getString("mode");boolean common=mode.equals("common")||mode.equals("common:frost")||mode.equals("common:silk");
            FoilRecipe recipe=mode.startsWith(FoilRecipe.PREFIX)?new FoilRecipe(mode):null;
            if(recipe==null&&!common&&!mode.matches("[0-9]+"))throw new IOException("闪卡来源无效");
            if(face==null)throw new IOException("缺少闪卡主图 "+row.getString("art"));
            TextureBundle mainTexture;
            if(recipe!=null)mainTexture=modifiedFoilFace(face,prepared.get(face.path));
            else if(prepared.containsKey(face.path)){byte[] imageBytes=java.nio.file.Files.readAllBytes(prepared.get(face.path).toPath());TextureBundle.crypt(imageBytes,key,face.seed);mainTexture=new TextureBundle(imageBytes,face.texture());}
            else mainTexture=texture(face,key);
            for(String n:new String[]{name,name.replace("Materials/","MaterialsLow/")}){
                Asset a=assets.get(n);if(a==null)continue;
                if(recipe!=null){
                    storeMod(n,owner,MaterialResources.custom(homeSource(),n,mainTexture,recipe),prepared,owners);
                    continue;
                }
                String donor=common?FoilPreview.COMMON:premiumMaterial(mode);
                if(!common&&n.contains("MaterialsLow/"))donor=donor.replace("Materials/","MaterialsLow/");
                if(!assets.containsKey(donor))throw new IOException("当前安卓游戏未下载闪卡来源 "+mode);
                byte[] raw=MaterialResources.replacement(homeSource(),n,donor,mainTexture);
                if(common){TextureBundle.crypt(raw,key,a.seed);FoilPreview model=new FoilPreview(raw);model.preset(mode);raw=model.encode();TextureBundle.crypt(raw,key,a.seed);}
                storeMod(n,owner,raw,prepared,owners);
            }
        }else throw new IOException("无法转换 "+name);
    }
    // A face-only update can leave the previous picture embedded in a local custom foil.
    // Stage the repair with the face, without claiming the foil in the incoming receipt.
    private Map<String,String> syncWorkshopFoils(Map<String,File> prepared,Map<String,Long> owners,
                                                  CardBackups backups,MasterTable data)throws Exception{
        Map<String,String> expected=new LinkedHashMap<>();
        JSONObject active=new AppliedResources(channelFiles()).index();
        Map<String,String> targets=WorkshopFoilSync.targets(owners,active,art->premiumMaterial(data,art),
            owner->cardArtwork(data,data.modOwner(owner)).keySet());
        for(Map.Entry<String,String> pair:targets.entrySet()){
            String name=pair.getKey(),image=pair.getValue();
            if(!CardArtTargets.independent(assets.keySet(),image.substring(CardArtTargets.FACE.length())))continue;
            Asset material=assets.get(name);
            if(material==null)continue;
            JSONObject saved=active.getJSONObject(name);
            byte[] raw=readAsset(material);
            CardShelf.Check check=CardShelf.inspect(name,saved,material.hash,material.seed,new ByteArrayInputStream(raw),backups);
            if(check.detached)continue;
            String before=check.current;
            TextureBundle.crypt(raw,assetKey(),material.seed);
            FoilPreview model=new FoilPreview(raw);
            String mode=FoilRecipe.installed(model);
            if(mode==null)continue;
            TextureBundle edited=modifiedFoilFace(assets.get(image),prepared.get(image));
            if(MaterialResources.followsFace(model,edited))continue;
            if(!backups.contains(material.hash))throw new IOException("缺少本地闪卡原件，已取消导入："+name);
            byte[] rebound=MaterialResources.custom(homeSource(),name,edited,new FoilRecipe(mode));
            if(before.equals(digest(rebound)))continue;
            storeMod(name,owners.get(image),rebound,prepared,owners);
            expected.put(name,before);
        }
        return expected;
    }
    private void importAndroidConfiguration(ZipFile zip)throws Exception{
        importAndroidConfiguration(zip,new JSONObject(zipText(zip,"atelier-android.json",8*1024*1024)));
    }
    private void verifyBaselines(Map<String,String> expected)throws Exception{
        for(Map.Entry<String,String> row:expected.entrySet()){
            if(!row.getValue().equals(shelfDigest(assets.get(row.getKey()))))
                throw new IOException("资源已变化，已保留当前版本："+row.getKey());
        }
    }
    private void importNotice(ProgressDialog dialog,String label){
        if(dialog!=null)runOnUiThread(()->{
            if(!isDestroyed()&&dialog.isShowing())dialog.setMessage(label);
        });
    }
    private void importAndroidConfiguration(ZipFile zip,JSONObject pack)throws Exception{
        importAndroidConfiguration(zip,pack,null);
    }
    private void importAndroidConfiguration(ZipFile zip,JSONObject pack,ProgressDialog progress)throws Exception{
        importAndroidConfiguration(zip,pack,progress,false,false);
    }
    private void importAndroidConfiguration(ZipFile zip,JSONObject pack,ProgressDialog progress,boolean fromInbox,boolean queued)throws Exception{
        if(dirty||!staged.isEmpty())throw new IOException("尚有未写入的卡牌草稿。请先写入，或在卡牌详情导出配置并处理草稿后再导入。");
        importNotice(progress,"正在核对本机资源…");
        String index=loadedResourceIndex;
        if(index==null||!index.equals(PausedMods.digest(resourceInput(sourceTree,"meta"))))
            throw new IOException("游戏资源索引已更新，请在设置中重新读取游戏后导入。");
        if(pack.optInt("schema")!=1||!pack.optString("format").equals("atelier-android"))throw new IOException("不支持的安卓配置版本");
        JSONObject edits=pack.getJSONObject("edits");org.json.JSONArray entries=pack.getJSONArray("resources");if(entries.length()>10000)throw new IOException("配置资源过多");
        CardBackups backups=cardBackups();
        Asset main=assets.get("Master/mastermemory.bytes");
        MasterTable loaded=master;
        byte[] current=loaded!=null&&unchangedAsset(main,loaded.bytes)?loaded.bytes:readAsset(main);
        boolean portable=pack.optInt("usb")==1;
        // The byte snapshot is immutable. Never replay edits on the active UI model.
        MasterTable next=new MasterTable(current);
        if(portable){
            // Build the face before any material that needs to embed its pixels, in either ZIP order.
            org.json.JSONArray ordered=new org.json.JSONArray();
            for(int pass=0;pass<2;pass++)for(int i=0;i<entries.length();i++){
                JSONObject row=entries.getJSONObject(i);
                if("foil".equals(row.optString("kind"))==(pass==1))ordered.put(row);
            }
            entries=ordered;
            JSONObject fields=edits.getJSONObject("fields"),arts=pack.optJSONObject("artFields");
            if(arts!=null)for(Iterator<String> it=arts.keys();it.hasNext();){
                String art=it.next();Long id=next.resourceForArt.get(art);
                if(id==null)throw new IOException("缺少取景资源 "+art);
                org.json.JSONArray values=arts.getJSONArray(art);
                for(int i=0;i<12;i++)if(!Double.isFinite(values.getDouble(i))||Math.abs(values.getDouble(i))>10)throw new IOException("取景参数无效");
                fields.put(""+id,values);
            }
            for(Iterator<String> it=edits.getJSONObject("names").keys();it.hasNext();)if(!next.cardKeys.containsKey(Long.parseLong(it.next())))throw new IOException("找不到对应卡牌");
        }
        Map<String,String> baselines=new LinkedHashMap<>();
        JSONObject savedLeaders=editJournal().read().optJSONObject("leaders");
        if(!portable)for(int i=0;i<entries.length();i++){
            JSONObject row=entries.getJSONObject(i);
            String name=row.getString("name");
            int leader=LeaderEngine.id(row.getLong("owner"));
            if(row.has("baselineSha256")){
                String expected=row.getString("baselineSha256");
                if(!expected.matches("[a-f0-9]{64}")||!assets.containsKey(name)||baselines.put(name,expected)!=null)
                    throw new IOException("恢复包资源无效："+name);
            }
            if(leader>0){
                JSONObject saved=savedLeaders==null?null:savedLeaders.optJSONObject(Integer.toString(leader));
                if(!baselines.containsKey(name)||!LeaderEngine.ownedArtwork(name,leader)||saved==null||
                    saved.optBoolean("classic")||saved.getInt("donor")!=row.getInt("donor"))
                    throw new IOException("主战者替换记录已变动，请单独重新应用该主战者");
            }
        }
        verifyBaselines(baselines);
        JSONObject homeRecipes=edits.optJSONObject("homes");
        // Only home text needs the original master. Do not retain an extra catalogue during import.
        EditJournal.replay(edits,next,homeRecipes!=null&&homeRecipes.length()>0
                ?new MasterTable(backups.contains(main.hash)?backups.read(main.hash):current):next);
        Map<String,File> prepared=new LinkedHashMap<>();Map<String,Long> owners=new HashMap<>();Map<Integer,File> cachedFaces=new HashMap<>();File payload=null;long total=0;
        try(VoiceImport voices=new VoiceImport(getCacheDir())){
            Map<String,File> homeAudio=new HashMap<>();
            if(homeRecipes!=null)for(Iterator<String> it=homeRecipes.keys();it.hasNext();){
                String id=it.next();
                prepareHomeAudio(voices,homeAudio,Long.parseLong(id),homeRecipes.getLong(id),false,backups);
            }
            for(int i=0;i<entries.length();i++){
                if(i%4==0||i+1==entries.length())importNotice(progress,"正在准备资源  "+(i+1)+" / "+entries.length());
                JSONObject row=entries.getJSONObject(i);String name=row.getString("name");if(portable&&"foil".equals(row.optString("kind")))name=premiumMaterial(row.getString("art"));Asset target=assets.get(name);if(target==null||name.equals("Master/mastermemory.bytes"))throw new IOException("当前游戏缺少配置资源："+name);if(prepared.containsKey(name)&&!(portable&&("voice".equals(row.optString("kind"))||"foil".equals(row.optString("kind")))))throw new IOException("配置资源重复："+name);
                if(name.startsWith("Scenes/BGb")){
                    java.util.regex.Matcher stage=java.util.regex.Pattern.compile("Scenes/BGb([0-9]+)(?:_FullBake)?_Reduction").matcher(name);
                    if(stage.matches()){
                        String id=Integer.toString(Integer.parseInt(stage.group(1)));
                        JSONObject stages=edits.optJSONObject("stages");
                        JSONObject recipe=stages==null?null:stages.optJSONObject(id);
                        boolean rebuild=recipe!=null&&zip.getEntry("stages/"+id+".png")!=null;
                        if(!rebuild&&portable)throw new IOException("跨端场地配置缺少背景配方或原图，请重新导出");
                        File file=File.createTempFile("config-scene-",".dat",getCacheDir());
                        prepared.put(name,file);
                        owners.put(name,Long.parseLong(row.getString("owner")));
                        total=StagePackage.prepare(zip,row.getString("file"),row.getString("sha256"),total,
                                rebuild?null:file,assetKey(),rebuild?0:Long.parseLong(row.getString("seed")),target.seed,getCacheDir());
                        if(rebuild)rebuildImportedStage(name,recipe,zip,cachedFaces,file);
                        continue;
                    }
                }
                if(name.startsWith("sound/")&&(!portable||"voice".equals(row.optString("kind")))){
                    long owner=row.getLong("owner");
                    String fileName=row.getString("file"),sha=row.getString("sha256");
                    if(!name.endsWith(".pck"))throw new IOException("无效语音包路径");
                    if(portable){
                        if(!name.startsWith("sound/Android/d/")||owner<=0||!master.cardKeys.containsKey(owner))
                            throw new IOException("无法转换语音："+name);
                        total+=voices.clip(name,row.getLong("media"),zip,fileName,sha);
                    }else if(homeAudio.containsKey(name)){
                        ZipEntry stored=zip.getEntry(fileName);
                        if(stored==null||stored.getSize()<=0||stored.getSize()>VoiceBankFile.LIMIT)
                            throw new IOException("语音包大小无效");
                        total+=stored.getSize();
                        try(InputStream in=zip.getInputStream(stored)){
                            if(!sha.equals(digestStream(in,VoiceBankFile.LIMIT)))throw new IOException("语音资源校验失败");
                        }
                        prepared.put(name,homeAudio.get(name));
                    }else{
                        Set<Long> ids=null;
                        if(row.has("media")){
                            org.json.JSONArray media=row.getJSONArray("media");
                            ids=new LinkedHashSet<>();
                            for(int m=0;m<media.length();m++)ids.add(media.getLong(m));
                        }
                        total+=voices.bank(name,zip,fileName,sha,ids);
                    }
                    if(total>2L*1024*1024*1024)throw new IOException("配置包过大");
                    owners.put(name,owner);
                    continue;
                }
                byte[] bytes=zipBytes(zip,row.getString("file"),192*1024*1024);total+=bytes.length;if(total>2L*1024*1024*1024)throw new IOException("配置包过大");if(!digest(bytes).equals(row.getString("sha256")))throw new IOException("配置资源校验失败："+name);
                if(portable){prepareMod(row,name,bytes,prepared,owners,edits,homeAudio);continue;}
                CardPackage.rebind(bytes,assetKey(),Long.parseLong(row.getString("seed")),target);
                if(name.startsWith("Prefabs/UI/HomeIllustration/hi_")){String id=name.substring(name.lastIndexOf('_')+1);JSONObject homes=edits.optJSONObject("homes");if(homes!=null&&homes.has(id))bytes=HomeResources.replacement(homeSource(),Long.parseLong(id),Long.parseLong(homes.getString(id)));}
                File file=File.createTempFile("config-resource-",".dat",getCacheDir());prepared.put(name,file);owners.put(name,Long.parseLong(row.getString("owner")));java.nio.file.Files.write(file.toPath(),bytes);
            }
            // A local or legacy card ZIP can replace the same ordinary illustration.
            // Never add generated materials to a baseline-controlled restoration.
            Map<String,String> localFoils=baselines.isEmpty()
                ?syncWorkshopFoils(prepared,owners,backups,next):Collections.emptyMap();
            prepareImportedPreviews(zip,edits,cachedFaces.keySet(),prepared,owners);
            voices.prepare(prepared,name->assetInput(assets.get(name)));
            if(!fromInbox)confirmLocalConflicts(prepared.keySet(),edits,false);
            if(next.labelsEdited()||next.fieldsEdited()){
                File file=File.createTempFile("config-master-",".dat",getCacheDir());
                prepared.put(main.path,file);owners.put(main.path,0L);
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(file),65536)){
                    next.encodeTo(out);
                }
            }
            if(prepared.isEmpty()){
                MasterTable unchanged=next;
                List<Object> summon=unchanged.byLabel.get("ENT_107341200");
                if(!fromInbox||!portable||!WorkshopInstall.matchesMasterOnly(pack,unchanged::name,
                        (resource,state)->unchanged.resourceField(resource,state,false),summon==null?null:(String)summon.get(1)))
                    throw new IOException("配置包没有可应用的更改");
                if(!index.equals(PausedMods.digest(resourceInput(sourceTree,"meta")))||!unchangedAsset(main,current))
                    throw new IOException("游戏资源已变化，请重新读取目录");
                Set<Long> keys=new LinkedHashSet<>();
                JSONObject updatedCards=pack.getJSONObject("workshopReceipt").getJSONObject("cards");
                for(Iterator<String> it=updatedCards.keys();it.hasNext();)keys.add(Long.parseLong(it.next()));
                Map<Long,String> previous=preserveCards(keys);
                WorkshopInstall.record(channelFiles(),pack);
                finishCardHistory(previous);
                new AppliedResources(channelFiles()).recordBatch(batch->retireDetached(batch,previous));
                workshopInventory.clear();
                runOnUiThread(()->{busy=false;updateControls();Toast.makeText(this,"本地内容已一致，已更新模组版本记录",Toast.LENGTH_LONG).show();});
                return;
            }
            // Drop the edit model, including the unpacked UV table, before validating its encoding.
            if(prepared.containsKey(main.path))next=null;
            MasterTable updated=prepared.containsKey(main.path)
                    ?new MasterTable(java.nio.file.Files.readAllBytes(prepared.get(main.path).toPath())):next;
            importNotice(progress,"正在备份原始资源…");
            Set<String> originals=new TreeSet<>();
            for(String name:prepared.keySet()){
                Asset asset=assets.get(name);
                if(!backups.contains(asset.hash)||baselines.containsKey(name)){
                    String file="dat/"+asset.hash.substring(0,2)+"/"+asset.hash;
                    backups.captureFrom(asset.hash,resourceInput(sourceTree,file),baselines.get(name));
                }
                originals.add(asset.hash);
            }
            saveOriginals("配置导入备份",backups,originals,null);
            if(!backups.contains(main.hash))backups.captureFrom(main.hash,new ByteArrayInputStream(current),null);
            Map<Long,Set<String>> backupOwners=new LinkedHashMap<>();for(String name:prepared.keySet()){long owner=owners.getOrDefault(name,0L);Set<String> hashes=backupOwners.computeIfAbsent(owner,k->new LinkedHashSet<>());hashes.add(assets.get(name).hash);if(owner>0)hashes.add(main.hash);}JSONObject savedNames=edits.optJSONObject("names");if(savedNames!=null)for(Iterator<String> it=savedNames.keys();it.hasNext();){long owner=Long.parseLong(it.next());backupOwners.computeIfAbsent(owner,k->new LinkedHashSet<>()).add(main.hash);}
            JSONObject uv=edits.optJSONObject("fields");
            if(uv!=null&&uv.length()>0)for(long card:updated.cardKeys.keySet())for(long rid:updated.resourcesFor(card))if(uv.has(""+rid))backupOwners.computeIfAbsent(card,k->new LinkedHashSet<>()).add(main.hash);
            if(homeRecipes!=null)for(Iterator<String> keys=homeRecipes.keys();keys.hasNext();)
                backupOwners.computeIfAbsent(-Long.parseLong(keys.next()),k->new LinkedHashSet<>()).add(main.hash);
            backups.record(backupOwners);
            importNotice(progress,"正在打包已核对的资源…");
            payload=File.createTempFile("config-apply-",".zip",getCacheDir());try(ZipOutputStream out=new ZipOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(payload),131072))){out.setLevel(java.util.zip.Deflater.BEST_SPEED);for(Map.Entry<String,File> e:prepared.entrySet()){Asset asset=assets.get(e.getKey());out.putNextEntry(new ZipEntry("dat/"+asset.hash.substring(0,2)+"/"+asset.hash));try(InputStream in=new FileInputStream(e.getValue())){copy(in,out);}out.closeEntry();}}
            if(!unchangedAsset(main,current))throw new IOException("游戏主数据已变化，请重新读取目录");
            verifyBaselines(baselines);
            verifyBaselines(localFoils);
            Map<String,org.json.JSONArray> media=new HashMap<>();
            for(String name:prepared.keySet())if(name.startsWith("sound/")&&LeaderEngine.id(owners.get(name))==0)
                media.put(name,changedAudio(name,prepared.get(name)));
            String summary=CardPackage.summary(prepared.keySet());
            importNotice(progress,"正在保存已安装的卡牌版本…");
            Map<Long,String> previous=preserveCards(backupOwners.keySet());
            diagnostics.record("INFO","config","待写入 "+prepared.size()+" 项，"+summary,null);
            importNotice(progress,"正在写入并回读校验，请保持工坊开启…");
            applyGameZip(Uri.fromFile(payload),index,prepared.size());
            try{
                finishCardHistory(previous);
                diagnostics.record("INFO","config","已回读校验 "+prepared.size()+" 项，"+summary,null);
                importNotice(progress,"正在更新模组列表…");
                List<String> written=new ArrayList<>();
                for(String name:prepared.keySet())written.add(assets.get(name).hash);
                invalidateTextures(written);
                AppliedResources saved=new AppliedResources(channelFiles());
                SharedPreferences.Editor times=prefs().edit();
                String timeKey="modTime"+channelCacheTag();
                saved.recordBatch(batch->{
                    retireDetached(batch,previous);
                    for(Map.Entry<String,File> e:prepared.entrySet()){
                        String name=e.getKey();
                        if(name.equals(main.path))continue;
                        long owner=owners.get(name);
                        if(LeaderEngine.id(owner)!=0)continue;
                        recordApplied(saved,batch,name,assets.get(name).seed,owner,new FileInputStream(e.getValue()),media.get(name));
                        times.putLong(timeKey+master.modOwner(owner),System.currentTimeMillis());
                    }
                });
                if(pack.optJSONObject("workshopReceipt")!=null){
                    JSONObject items=pack.getJSONObject("workshopReceipt").getJSONObject("cards");
                    for(Iterator<String> it=items.keys();it.hasNext();)times.putLong(timeKey+master.modOwner(Long.parseLong(it.next())),System.currentTimeMillis());
                }
                times.apply();
                JSONObject journal=editJournal().read();for(String section:new String[]{"names","fields","homes","stages"}){JSONObject incoming=edits.optJSONObject(section);if(incoming==null)continue;JSONObject sectionData=journal.optJSONObject(section);if(sectionData==null){sectionData=new JSONObject();journal.put(section,sectionData);}for(Iterator<String> it=incoming.keys();it.hasNext();){String key=it.next();sectionData.put(key,incoming.get(key));}}
                editJournal().write(journal);JSONObject stages=edits.optJSONObject("stages");if(stages!=null)for(Iterator<String> it=stages.keys();it.hasNext();){String id=it.next();String file="stages/"+id+".png";if(zip.getEntry(file)!=null)java.nio.file.Files.write(stageImageFile(Integer.parseInt(id)).toPath(),zipBytes(zip,file,16*1024*1024));}
                if(fromInbox&&pack.optBoolean("workshop"))try{
                    WorkshopInstall.record(channelFiles(),pack);
                }catch(Exception e){
                    diagnostics.record("WARN","workshop","导入成功，记录模组版本失败",e);
                    runOnUiThread(()->Toast.makeText(this,"模组已导入，但无法保存版本，更新提醒可能不准确",Toast.LENGTH_LONG).show());
                }
                runOnUiThread(()->{master=updated;refreshAppliedOwners();busy=false;dirty=false;for(File f:staged.values())f.delete();staged.clear();stagedVoiceOwners.clear();changed.clear();updateControls();if(!fromInbox&&screen.equals("mods"))modPage();if(queued)return;new AlertDialog.Builder(this).setTitle("已导入并写入游戏").setMessage(summary+"\n已校验 "+written.size()+" 个文件，请重启游戏查看。").setPositiveButton("确定",null).show();});
            }catch(Exception|OutOfMemoryError failure){
                diagnostics.record("ERROR","config","游戏已写入，本地记录保存未完成",failure);
                runOnUiThread(()->{
                    master=updated;
                    busy=false;
                    dirty=false;
                    updateControls();
                    error(new IOException("游戏资源已写入并校验，但工坊的本地记录保存不完整。请保留备份，重新读取游戏后核对模组列表。",failure));
                });
            }
        }finally{if(payload!=null)payload.delete();for(File file:prepared.values())file.delete();for(File file:cachedFaces.values())file.delete();}
    }

    private void cacheManager(int clear){
        if(busy){Toast.makeText(this,"请等待当前操作完成",Toast.LENGTH_SHORT).show();return;}
        worker.execute(()->{
            long[] sizes=new WorkshopCache(getCacheDir()).manage(clear);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||!"settings".equals(screen))return;
                LinearLayout panel=stack();panel.setPadding(dp(22),dp(12),dp(22),0);
                panel.addView(text("可清理缩略图和超过 24 小时的临时文件。保留待导入包、草稿和备份。",15));
                AlertDialog dialog=new AlertDialog.Builder(this).setTitle("缓存管理").setView(panel).setPositiveButton("完成",null).create();
                String[] labels={"缩略图","下载残留","临时文件"};
                for(int i=0;i<labels.length;i++){
                    int group=i;
                    Button btn=new Button(this);
                    btn.setText("清理"+labels[i]+"  ·  "+android.text.format.Formatter.formatShortFileSize(this,sizes[i]));
                    btn.setEnabled(sizes[i]>0);
                    btn.setOnClickListener(v->{dialog.dismiss();cacheManager(group);});
                    panel.addView(btn);
                }
                if(clear>=0)panel.addView(text("已释放 "+android.text.format.Formatter.formatShortFileSize(this,sizes[3]),14));
                dialog.show();
            });
        });
    }
    private void exportDiagnostics(){
        if(busy)return;
        EditText description=new EditText(this);description.setHint("可填写症状、期望结果和重现步骤（选填）");description.setMinLines(3);
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);panel.addView(text("近 7 天的操作、错误与设备信息 · 最多 3 MB。脱敏后仅保存到本机。",15));panel.addView(description);
        new AlertDialog.Builder(this).setTitle("导出错误日志").setView(panel).setNegativeButton("取消",null).setPositiveButton("导出 ZIP",(d,w)->{
            diagnosticDescription=description.getText().toString();
            String stamp=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
            Intent save=new Intent(Intent.ACTION_CREATE_DOCUMENT);save.addCategory(Intent.CATEGORY_OPENABLE);save.setType("application/zip");save.putExtra(Intent.EXTRA_TITLE,"影之工坊-v"+BuildInfo.VERSION+"-"+stamp+"-"+diagnostics.session+".zip");
            try{startActivityForResult(save,DIAGNOSTICS);}catch(Exception e){error(e);}
        }).show();
    }
    private void writeDiagnostics(Uri doc,String description){
        if(busy)return;busy=true;
        worker.execute(()->{try{
            JSONObject state=new JSONObject().put("connected",master!=null).put("shizuku_connected",gameReader!=null&&gameReader.isBinderAlive()).put("draft_resources",staged.size()).put("screen",screen).put("dirty",dirty);
            OutputStream output=getContentResolver().openOutputStream(doc,"w");if(output==null)throw new IOException("无法打开日志保存位置");
            diagnostics.export(output,description,state);
            String saved=exportLabel(doc);
            runOnUiThread(()->{busy=false;new AlertDialog.Builder(this).setTitle("日志已导出").setMessage(saved).setPositiveButton("确定",null).show();});
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private void recoverMaster(){
        if(busy||master==null)return;
        if(dirty){error(new IOException("请先写入或还原未完成的草稿"));return;}
        new AlertDialog.Builder(this).setTitle("恢复更新后的文本、取景与主界面").setMessage("重新应用已保存的卡名、战场取景、主战者台词和主界面画面、点击语音与台词。保留游戏新增内容，请先关闭游戏。").setNegativeButton("取消",null).setPositiveButton("恢复",(d,w)->applyMasterRecovery()).show();
    }
    private void applyMasterRecovery(){
            if(busy||dirty||master==null){error(new IOException("请先处理未保存的草稿或等待当前操作完成"));return;}
        busy=true;worker.execute(()->{
            File payload=null;
            Map<String,File> changes=new LinkedHashMap<>();
            try(VoiceImport voices=new VoiceImport(getCacheDir())){
                CardBackups backups=cardBackups();
                Asset asset=assets.get(LeaderEngine.MASTER);
                byte[] bytes=readAsset(asset);
                MasterTable next=new MasterTable(bytes),original=new MasterTable(backups.contains(asset.hash)?backups.read(asset.hash):bytes);
                JSONObject journal=editJournal().read(),homes=journal.optJSONObject("homes");
                EditJournal.checkTokenRecovery(journal,next,original);
                AppliedResources applied=new AppliedResources(channelFiles());
                JSONObject index=applied.index();
                Set<Long> fixed=new LinkedHashSet<>(),failed=new LinkedHashSet<>();
                List<String> messages=new ArrayList<>();
                Map<String,String> expected=new LinkedHashMap<>();
                Map<String,Long> owners=new LinkedHashMap<>();
                Map<Long,Set<String>> backupOwners=new LinkedHashMap<>();
                VoiceImport.Input bank=name->{
                    Asset a=assets.get(name);
                    if(a==null)throw new IOException("请先下载点击语音："+name);
                    return backups.contains(a.hash)?backups.open(a.hash):assetInput(a);
                };
                if(homes!=null)for(Iterator<String> keys=homes.keys();keys.hasNext();){
                    String key=keys.next();long id=Long.parseLong(key);
                    Map<String,File> partial=new LinkedHashMap<>();
                    try{
                        long donor=homes.getLong(key);
                        if(!next.homeNames.containsKey(id)||!original.homeNames.containsKey(donor))
                            throw new IOException("当前版本找不到目标或来源，请重新选择替换来源");
                        HomeRecovery.Plan plan=inspectHome(id,donor,index,backups);
                        if(plan.pending()){
                            plan.rebuild(getCacheDir(),homeSource(),voices,bank,partial);
                            for(String name:partial.keySet()){
                                expected.put(name,plan.files.get(name).sha);
                                owners.put(name,-id);
                            }
                            changes.putAll(partial);
                            fixed.add(id);
                        }
                        backupOwners.computeIfAbsent(-id,k->new LinkedHashSet<>()).add(asset.hash);
                    }catch(Exception failure){
                        for(File f:partial.values())f.delete();
                        failed.add(id);
                        messages.add(id+" · "+failure.getMessage());
                        diagnostics.record("WARN","home-recover","主界面 "+id+" 保留原状",failure);
                    }
                }
                // Filter only the in-memory replay copy. Unresolved entries stay
                // in the journal and must not reapply their subtitles alone.
                for(long id:failed)homes.remove(Long.toString(id));
                EditJournal.replay(journal,next,original);
                byte[] interim=next.labelsEdited()||next.fieldsEdited()?next.encode():bytes;
                byte[] recovered=replayLeaders(interim,journal,false);
                boolean masterChanged=!Arrays.equals(bytes,recovered);
                boolean write=masterChanged||!changes.isEmpty();
                MasterTable updated=masterChanged?new MasterTable(recovered):master;
                if(write){
                    expected.put(asset.path,digest(bytes));
                    backups.capture(asset.hash,bytes);
                    Set<String> hashes=new LinkedHashSet<>();
                    hashes.add(asset.hash);
                    for(String name:changes.keySet()){
                        Asset a=assets.get(name);
                        backups.captureFrom(a.hash,assetInput(a),expected.get(name));
                        hashes.add(a.hash);
                        backupOwners.get(owners.get(name)).add(a.hash);
                    }
                    backups.record(backupOwners);
                    saveOriginals("游戏更新恢复备份",backups,hashes,null);
                    payload=File.createTempFile("master-recover-",".zip",getCacheDir());
                    try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(payload)))){
                        zip.setLevel(Deflater.BEST_SPEED);
                        for(Map.Entry<String,File> e:changes.entrySet()){
                            zip.putNextEntry(new ZipEntry(datPath(assets.get(e.getKey()).hash)));
                            java.nio.file.Files.copy(e.getValue().toPath(),zip);zip.closeEntry();
                        }
                        if(masterChanged)zipEntry(zip,datPath(asset.hash),recovered);
                    }
                    verifyBaselines(expected);
                    applyGameZip(Uri.fromFile(payload));
                    for(Map.Entry<String,File> e:changes.entrySet()){
                        String name=e.getKey();
                        recordApplied(applied,name,assets.get(name).seed,owners.get(name),new FileInputStream(e.getValue()));
                    }
                    invalidateTextures(hashes);
                }
                String notice=(write?(fixed.isEmpty()?"已恢复文本与取景。":"已恢复 "+fixed.size()+" 个主界面及相关修改。")+"重启游戏查看。":
                    failed.isEmpty()?"当前没有需要恢复的修改。":"未写入游戏。")+
                    (failed.isEmpty()?"":"\n以下主界面未恢复，已保留记录。\n"+String.join("\n",messages));
                diagnostics.record(failed.isEmpty()?"INFO":"WARN","recover",notice,null);
                runOnUiThread(()->{
                    master=updated;pendingHomes=failed;busy=false;releaseShelf();
                    if(screen.equals("mods"))modPage();else if(screen.equals("homes"))homesPage();
                    new AlertDialog.Builder(this).setTitle(failed.isEmpty()?"恢复完成":"部分记录需要核对")
                        .setMessage(notice).setPositiveButton("确定",null).show();
                });
            }catch(Exception|OutOfMemoryError e){
                Exception failure=e instanceof Exception?(Exception)e:new IOException("恢复主界面时内存不足，请关闭其他应用后重试",e);
                runOnUiThread(()->{busy=false;error(failure);});
            }finally{if(payload!=null)payload.delete();for(File f:changes.values())f.delete();}
        });
    }

    private static String errorAdvice(String message){
        if(message==null||message.trim().isEmpty())return "操作未完成，请导出错误日志以便排查。";
        String hint="";
        if(message.contains("ENOSPC")||message.contains("空间不足"))hint="请检查手机存储空间和备份位置的可用空间。";
        else if(message.contains("权限")||message.contains("授权")||message.contains("Permission denied"))hint="请检查目录访问权限和 Shizuku 连接状态。";
        else if(message.contains("语音包")||message.contains("对战语音")||message.contains("缺少资源"))hint="请确认对应资源和语音包已下载，再关闭游戏并重新读取目录。";
        else if(message.contains("索引")||message.contains("资源已变化")||message.contains("资源已发生变化"))hint="请到设置重新读取游戏，核对当前目录与区服。";
        return hint.isEmpty()||message.contains(hint)?message:message+"\n\n"+hint;
    }
    private void error(Exception e){
        String id=diagnostics==null?"":diagnostics.record("ERROR","operation",e.getMessage(),e);
        new AlertDialog.Builder(this).setTitle("操作未完成").setMessage(errorAdvice(e.getMessage())+"\n错误编号 "+id).setPositiveButton("确定",null).setNeutralButton("导出错误日志",(d,w)->exportDiagnostics()).show();
    }
}

