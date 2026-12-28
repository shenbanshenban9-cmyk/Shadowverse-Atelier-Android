package com.atelier.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Platform-independent recipes. Always resolve maps against this installation. */
final class FoilRecipe {
    static final String PREFIX="custom:", FOLDER="Card/Common/Foil/Textures/";
    private static final String TAG="AtelierFoil1:";
    private static final String[] GROUPS={"Back","Middle","Front"};
    private static final int WIDTH=424, HEIGHT=512, JSON_LIMIT=327680;
    private final String json;
    private final boolean legacy;
    private final JSONObject[] masks;
    private final byte[][] strokes;
    private final int width,height;
    private static boolean displacement(JSONObject layer){
        return layer.optString("tex").matches("(?:nt_)?tx_foil_distortion(?:_.*)?");
    }
    private final JSONArray layers;
    static boolean valid(String id){
        return id!=null&&id.length()<=96&&id.matches("(?:nt_)?tx_foil_[A-Za-z_0-9]+");
    }
    private static void check(boolean ok)throws IOException{
        if(!ok)throw new IOException("闪卡配方或参数无效");
    }
    private static float num(Object value,double min,double max)throws Exception{
        check(value instanceof Number);
        double n=((Number)value).doubleValue();check(n>=min&&n<=max);return (float)n;
    }
    private static int option(JSONObject o,String key,int min,int max)throws Exception{
        float value=num(o.get(key),min,max);check((int)value==value);return (int)value;
    }
    private static byte[] readMask(JSONObject mask)throws Exception{
        byte[] bits=null;
        int kind=option(mask,"kind",0,4);
        check(mask.length()==6+(mask.has("bits")?1:0)+(mask.has("invert")?1:0));
        if(mask.has("invert"))check(mask.get("invert") instanceof Boolean);
        if(kind==4){
            String data=mask.getString("bits");
            check(data.length()==((WIDTH*HEIGHT/8+2)/3)*4);
            bits=Base64.getDecoder().decode(data);
            check(bits.length==WIDTH*HEIGHT/8&&Base64.getEncoder().encodeToString(bits).equals(data));
        }else check(!mask.has("bits"));
        for(String key:new String[]{"x","y","feather"})num(mask.get(key),0,1);
        for(String key:new String[]{"w","h"})num(mask.get(key),.05,2);
        return bits;
    }
    private static String normalize(String mode)throws IOException{
        // Android JSONObject escapes slashes, especially common in brush data.
        check(mode.startsWith(PREFIX)&&mode.length()<=JSON_LIMIT*2+PREFIX.length());
        mode=mode.replace("\\/","/");
        check(mode.getBytes(StandardCharsets.UTF_8).length<=JSON_LIMIT+PREFIX.length());
        return mode;
    }
    static String transportMode(String mode)throws IOException{
        if(mode.startsWith(PREFIX))return normalize(mode);
        check(mode.matches("common(?::frost|:silk)?|[0-9]{7,12}"));
        return mode;
    }
    static byte[] compactJson(JSONObject object){
        String encoded=object.toString();
        if(JSONObject.quote("/").contains("\\/"))encoded=encoded.replace("\\/","/");
        return encoded.getBytes(StandardCharsets.UTF_8);
    }
    String mode(){return PREFIX+json;}
    FoilRecipe(String mode)throws Exception{this(mode,true);}
    static String editorState(String mode)throws Exception{return new FoilRecipe(mode,false).mode();}
    private FoilRecipe(String mode,boolean checkLayout)throws Exception{
        json=normalize(mode).substring(PREFIX.length());
        JSONObject r=new JSONObject(json);check(r.length()==3);
        legacy=option(r,"v",1,2)==1;
        layers=r.getJSONArray("layers");check(layers.length()>0&&layers.length()<=12);
        JSONArray list=legacy?new JSONArray().put(r.getJSONObject("mask")):r.getJSONArray("masks");
        check(list.length()>=1&&list.length()<=8);
        masks=new JSONObject[list.length()];
        strokes=new byte[masks.length][];
        boolean painted=false;
        for(int i=0;i<masks.length;i++){
            masks[i]=list.getJSONObject(i);
            strokes[i]=readMask(masks[i]);
            painted|=strokes[i]!=null;
        }
        width=painted?WIDTH:128;
        height=painted?HEIGHT:128;
        int warps=0;
        for(int i=0;i<layers.length();i++){
            JSONObject l=layers.getJSONObject(i);
            if(displacement(l)&&++warps>2)throw new IOException("游戏材质最多支持两层扰动");
            if(l.has("axis")){
                JSONArray axis=l.getJSONArray("axis"); check(axis.length()==2);
                num(axis.get(0),-1,1);num(axis.get(1),-1,1);
            }
            if(legacy){
                check(!l.has("maskSet")&&(!l.has("masked")||l.get("masked") instanceof Boolean));
            }else{
                Object set=l.get("maskSet");
                check(!l.has("masked")&&(set instanceof Integer||set instanceof Long));
                option(l,"maskSet",0,(1<<masks.length)-1);
            }
            check(l.length()==17+(l.has("axis")?1:0)+(!legacy||l.has("masked")?1:0)&&valid(l.getString("tex"))&&l.getString("tint").matches("#[0-9A-Fa-f]{6}"));
            check(l.get("flash") instanceof Boolean);
            option(l,"motion",1,4);option(l,"blend",1,3);
            for(String key:new String[]{"u","v","rotation","spiral"})num(l.get(key),-4,4);
            for(String key:new String[]{"angle","fixed"})num(l.get(key),-360,360);
            num(l.get("speed"),0,8);num(l.get("alpha"),0,1);
            check(num(l.get("min"),0,1)<=num(l.get("max"),0,1));
            JSONArray s=l.getJSONArray("scale"),o=l.getJSONArray("offset");
            check(s.length()==2&&o.length()==2);
            for(int a=0;a<2;a++){num(s.get(a),.05,12);num(o.get(a),-4,4);}
        }
        // A draft may need layers moved before it fits in the game material.
        if(checkLayout)layout();
    }
    // Colour layers 1/2 and 3/4 share a channel within each group.
    private final int[][] channels=new int[2][4];
    private final JSONObject[] paint=new JSONObject[12];
    private final List<JSONObject> warps=new ArrayList<>();
    private int maskSet(JSONObject l){
        if(!legacy)return l.optInt("maskSet");
        return (masks[0].optInt("kind")==0&&!masks[0].optBoolean("invert"))||!l.optBoolean("masked",true)?0:1;
    }
    private boolean place(List<JSONObject> order){
        Arrays.fill(paint,null);
        for(int[] rgba:channels)Arrays.fill(rgba,0);
        for(int i=0;i<warps.size();i++)channels[i][2]=maskSet(warps.get(i));
        int slot=0;
        int[] colorChannel={1,3,0};
        for(JSONObject l:order){
            if(slot%2==1&&maskSet(paint[slot-1])!=maskSet(l))slot++;
            if(slot==6&&warps.size()==2)slot=8;
            if(slot>=paint.length)return false;
            paint[slot]=l;
            channels[slot/2%2][colorChannel[slot/4]]=maskSet(l);
            slot++;
        }
        return true;
    }
    private void layout()throws Exception{
        List<JSONObject> colors=new ArrayList<>();
        for(int i=0;i<layers.length();i++){
            JSONObject layer=layers.getJSONObject(i);
            (displacement(layer)?warps:colors).add(layer);
        }
        if(place(colors))return;
        int first=0;
        for(int i=0;i<=colors.size();i++)if(i==colors.size()||colors.get(i).getInt("blend")==3){
            colors.subList(first,i).sort((u,v)->Integer.compare(maskSet(v),maskSet(u)));
            first=i+1;
        }
        if(!place(colors))throw new IOException("这组蒙版超出游戏通道上限，请将同一范围的图层相邻排列或减少一层");
    }
    static byte[] texture(HomeResources.Source src,String id)throws Exception{
        check(valid(id));String path=FOLDER+id;
        byte[] bytes=src.original(path);
        TextureBundle.crypt(bytes,src.key(),src.seed(path));
        return bytes;
    }
    static String installed(FoilPreview model)throws Exception{
        UnityTree.Value slot=model.slots.get("_MaskTex");if(slot==null)return null;
        UnityTree.Value ptr=slot.get("m_Texture");
        if(ptr.get("m_FileID").number()!=0||ptr.get("m_PathID").number()==0)return null;
        SerializedAssets file=model.files.get(model.materialFile);
        for(SerializedAssets.Entry e:file.objects)if(e.type==28&&e.id==ptr.get("m_PathID").number()){
            String name=file.tree(e).get("m_Name").text;
            if(name.startsWith(TAG)){
                String mode=PREFIX+name.substring(TAG.length());
                return new FoilRecipe(mode).mode();
            }
        }
        return null;
    }
    private static SerializedAssets embed(SerializedAssets dst,HomeResources.Source src,String id)throws Exception{
        return embedTexture(dst,new BundleArchive(texture(src,id)),"AtelierLayer_"+id);
    }
    static SerializedAssets embedTexture(SerializedAssets dst,BundleArchive bundle,String name)throws Exception{
        SerializedAssets result=null;
        for(String f:bundle.files.keySet())if((bundle.flags.get(f)&4)!=0){
            SerializedAssets file=new SerializedAssets(bundle.files.get(f));
            for(SerializedAssets.Entry e:file.objects)if(e.type==28){
                check(result==null);
                UnityTree.Value tree=file.tree(e),stream=tree.optional("m_StreamData");
                if(stream!=null&&stream.get("size").number()>0){
                    String path=stream.get("path").text;
                    byte[] bytes=bundle.files.get(path.substring(path.lastIndexOf('/')+1));
                    long off=stream.get("offset").number(),size=stream.get("size").number();
                    check(bytes!=null&&off>=0&&size>0&&off<=bytes.length-size);
                    tree.get("image data").bytes=Arrays.copyOfRange(bytes,(int)off,(int)(off+size));
                    stream.get("offset").number(0);stream.get("size").number(0);stream.get("path").text="";
                }
                check(tree.get("image data").bytes.length>0);
                tree.get("m_Name").text=name;
                result=new SerializedAssets(dst.appendTexture(file,e,UnityTree.write(tree)));
            }
        }
        if(result==null)throw new IOException("缺少闪卡贴图 "+name);
        return result;
    }
    private static void f(FoilPreview m,String key,float n)throws Exception{
        UnityTree.Value v=m.floats.get(key);
        if(v==null)throw new IOException("闪卡材质缺少参数 "+key);
        v.decimal(n);
    }
    // Unity linearizes serialized Color RGB before the foil shader doubles it.
    // Alpha and the distortion strengths are already scalars.
    static float materialRgb(int channel,float gain){
        float linear=channel*gain/510f;
        return linear<=0.0031308f?12.92f*linear:(float)(1.055*Math.pow(linear,1.0/2.4)-0.055);
    }
    static float shaderRgb(float value){
        return value<=0.04045f?value/12.92f:(float)Math.pow((value+0.055)/1.055,2.4);
    }
    private static void color(FoilPreview m,String key,int tint,float alpha,float gain)throws Exception{
        UnityTree.Value c=m.colors.get(key);if(c==null)return;
        c.get("r").decimal(materialRgb((tint>>16)&255,gain));
        c.get("g").decimal(materialRgb((tint>>8)&255,gain));
        c.get("b").decimal(materialRgb(tint&255,gain));
        c.get("a").decimal(alpha);
    }
    // Match the editor's clamped, integer separable filter. Bits start at
    // the top left, while Unity texture data starts on the bottom row.
    private static byte[] paintedMask(byte[] strokes,int radius){
        byte[] src=new byte[WIDTH*HEIGHT],out=new byte[src.length];
        for(int i=0;i<src.length;i++)if((strokes[i/8]&(128>>(i%8)))!=0)src[i]=(byte)255;
        for(int pass=0;pass<4 && radius>0;pass++){
            boolean horizontal=(pass&1)==0;
            int w=horizontal?WIDTH:HEIGHT, rows=horizontal?HEIGHT:WIDTH;
            int step=horizontal?1:WIDTH, stride=horizontal?WIDTH:1;
            for(int row=0;row<rows;row++){
                int start=row*stride,sum=(src[start]&255)*radius;
                for(int j=0;j<=radius;j++)sum+=src[start+j*step]&255;
                for(int i=0;i<w;i++){
                    out[start+i*step]=(byte)((sum+radius)/(2*radius+1));
                    sum+=(src[start+Math.min(w-1,i+radius+1)*step]&255)-(src[start+Math.max(0,i-radius)*step]&255);
                }
            }
            byte[] swap=src;src=out;out=swap;
        }
        return src;
    }
    private byte[] sample(int index)throws Exception{
        JSONObject mask=masks[index];
        int type=mask.getInt("kind");
        double x=mask.getDouble("x"),y=mask.getDouble("y"),w=mask.getDouble("w"),h=mask.getDouble("h"),soft=Math.max(.001,mask.getDouble("feather"));
        byte[] painted=type==4?paintedMask(strokes[index],Math.round((float)mask.getDouble("feather")*24)):null;
        boolean invert=mask.optBoolean("invert");
        byte[] pixels=new byte[width*height];int pos=0;
        for(int j=height-1;j>=0;j--)for(int i=0;i<width;i++){
            int a;
            if(painted!=null)a=painted[j*width+i]&255;
            else{
                double u=(i/(width-1.)-x)*2/w,v=(j/(height-1.)-y)*2/h;
                double d=type==3?Math.abs(v):Math.hypot(u,v),t=Math.max(0,Math.min(1,(1-d)/soft));
                double intensity=t*t*(3-2*t);
                a=(int)Math.round(255*(type==0?1:type==2?1-intensity:intensity));
            }
            pixels[pos++]=(byte)(invert?255-a:a);
        }
        return pixels;
    }
    byte[][] maskPixels()throws Exception{
        byte[][] result=new byte[2][width*height*4];
        int used=0;
        for(int t=0;t<2;t++)for(int c=0;c<4;c++){
            int set=channels[t][c];
            used|=set;
            if(set==0)for(int p=c;p<result[t].length;p+=4)result[t][p]=(byte)255;
        }
        // Merge after feathering and inversion. Hold just one sampled mask at a time.
        for(int i=0;i<masks.length;i++)if((used&(1<<i))!=0){
            byte[] values=sample(i);
            for(int t=0;t<2;t++)for(int c=0;c<4;c++)if((channels[t][c]&(1<<i))!=0){
                byte[] dest=result[t];
                for(int j=0,p=c;j<values.length;j++,p+=4)
                    if((values[j]&255)>(dest[p]&255))dest[p]=values[j];
            }
        }
        return result;
    }
    private void fillMask(UnityTree.Value tree,int index,byte[] pixels)throws Exception{
        tree.get("m_Name").text=index==0?TAG+json:"AtelierMaskSub";tree.get("m_Width").number(width);tree.get("m_Height").number(height);
        tree.get("m_MipCount").number(1);tree.get("m_TextureFormat").number(4);
        tree.get("image data").bytes=pixels;tree.get("m_CompleteImageSize").number(pixels.length);
        UnityTree.Value stream=tree.optional("m_StreamData");
        if(stream!=null){stream.get("offset").number(0);stream.get("size").number(0);stream.get("path").text="";}
    }
    byte[] apply(FoilPreview model,HomeResources.Source src)throws Exception{
        Map<String,Long> cache=new HashMap<>();
        SerializedAssets dst=model.files.get(model.materialFile);
        for(String key:model.floats.keySet())if(key.contains("Intensity"))f(model,key,0);
        for(String slot:model.slots.keySet())if(!slot.equals("_MainTex")&&!slot.equals("_MaskTex")){
            UnityTree.Value p=model.slots.get(slot).get("m_Texture");
            p.get("m_FileID").number(0);p.get("m_PathID").number(0);
        }
        UnityTree.Value keywordArray=model.material.get("m_ValidKeywords").array();
        List<UnityTree.Value> keywords=keywordArray.children;
        check(keywordArray.node.children.size()==2&&"string".equals(keywordArray.node.children.get(1).type));
        UnityTree.Value variant=new UnityTree.Value(keywordArray.node.children.get(1));
        variant.text=warps.size()==2?"USE_DISTORTION2":"USE_MIDDLE3_4";
        keywords.removeIf(k->"USE_DISTORTION2".equals(k.text)||"USE_MIDDLE3_4".equals(k.text));
        keywords.add(variant);
        for(int i=0;i<12+warps.size();i++){
            boolean warp=i>=12;
            String id=warp?"Distortion"+(i-11):GROUPS[i/4]+(i%4+1),p="_"+id;
            JSONObject l=warp?warps.get(i-12):paint[i];
            int motion=l==null?1:l.getInt("motion"),blend=l==null?1:l.getInt("blend"),flash=l!=null&&l.getBoolean("flash")?1:0;
            f(model,p+"_MoveType",motion); f(model,"_Flag"+id+"MoveType",motion-2);
            f(model,p+"_Flash",flash); f(model,"_Flag"+id+"Flash",flash);
            if(warp){
                float amount=(float)l.getDouble("alpha")*.08f;
                JSONArray axis=l.optJSONArray("axis");
                f(model,p+"IntensityU",amount*(axis==null?1:(float)axis.getDouble(0)));
                f(model,p+"IntensityV",amount*(axis==null?1:(float)axis.getDouble(1)));
            }else{
                f(model,p+"_RenderType",blend); f(model,"_Flag"+id+"RenderType",blend-2);
                f(model,p+"_ColorType",1); f(model,"_Flag"+id+"ColorType",-1);
                f(model,p+"_Distortion",0); f(model,"_Flag"+id+"Distortion",0);
                color(model,p+"ColorSub",0,0,0);
                if(l==null){color(model,p+"Color",0,0,0);continue;}
                float alpha=(float)l.getDouble("alpha");
                color(model,p+"Color",Integer.parseInt(l.getString("tint").substring(1),16),alpha,blend==3?1:alpha);
                f(model,p+"FixedRotate",(float)Math.toRadians(l.getDouble("fixed")));
            }
            String[] props={"ScrollU","ScrollV","ScrollAngle","Rotate","Spiral","FlashMin","FlashMax","FlashSpeed"};
            String[] keys={"u","v","angle","rotation","spiral","min","max","speed"};
            for(int n=0;n<props.length;n++)f(model,p+props[n],(float)l.getDouble(keys[n]));
            String tex=l.getString("tex");
            Long path=cache.get(tex);
            if(path==null){
                dst=embed(dst,src,tex);path=dst.objects.get(dst.objects.size()-1).id;cache.put(tex,path);
            }
            UnityTree.Value env=model.slots.get(p+"Tex");check(env!=null);
            env.get("m_Texture").get("m_PathID").number(path);
            for(int a=0;a<2;a++){
                String axis=a==0?"x":"y";
                env.get("m_Scale").get(axis).decimal((float)l.getJSONArray("scale").getDouble(a));
                env.get("m_Offset").get(axis).decimal((float)l.getJSONArray("offset").getDouble(a));
            }
        }
        UnityTree.Value maskPtr=model.slots.get("_MaskTex").get("m_Texture");
        check(maskPtr.get("m_FileID").number()==0);
        SerializedAssets.Entry primary=null;
        for(SerializedAssets.Entry e:dst.objects)if(e.type==28&&e.id==maskPtr.get("m_PathID").number())primary=e;
        check(primary!=null);
        UnityTree.Value sub=dst.tree(primary);
        byte[][] pixels=maskPixels();
        fillMask(sub,1,pixels[1]);
        dst=new SerializedAssets(dst.appendTexture(dst,primary,UnityTree.write(sub)));
        UnityTree.Value subPtr=model.slots.get("_MaskTexSub").get("m_Texture");
        subPtr.get("m_FileID").number(0);
        subPtr.get("m_PathID").number(dst.objects.get(dst.objects.size()-1).id);
        boolean saved=false,masked=false;
        for(SerializedAssets.Entry e:dst.objects){
            if(e.id==model.entry.id){dst.save(e,model.material);saved=true;}
            if(e.type==28&&e.id==maskPtr.get("m_PathID").number()){
                UnityTree.Value tree=dst.tree(e);fillMask(tree,0,pixels[0]);dst.save(e,tree);masked=true;
            }
        }
        check(masked&&saved);model.bundle.files.put(model.materialFile,dst.encode());
        byte[] result=model.encode();
        check((PREFIX+json).equals(installed(new FoilPreview(result))));
        return result;
    }
}

