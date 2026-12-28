package com.atelier.android;
import java.io.*;
import java.util.*;

/** Type-tree based stage rebuild. No offsets, hashes or Unity object IDs are baked into the app. */
final class StageResources {
    private static native boolean projectFace(int[] argb,int width,int height,float[] basis,int size,int face,
            boolean compatible,int firstRow,int rows,java.nio.ByteBuffer output);
    static void generateFaces(int[] pixels,int width,int height,float[] basis,int size,boolean compatible,File target)throws IOException{
        if(size!=1024&&size!=2048)throw new IOException("背景分辨率无效");
        // Whole rows of 4x4 ETC1 blocks preserve the full face's encoding and byte order.
        final int rows=64;
        java.nio.ByteBuffer input=java.nio.ByteBuffer.allocateDirect(size*rows*(compatible?4:3));
        java.nio.ByteBuffer output=compatible?input:java.nio.ByteBuffer.allocateDirect(android.opengl.ETC1.getEncodedDataSize(size,rows));
        try(FileOutputStream out=new FileOutputStream(target)){
            java.nio.channels.FileChannel channel=out.getChannel();
            for(int face=0;face<6;face++){
                for(int y=0;y<size;y+=rows){
                    input.clear();
                    if(!projectFace(pixels,width,height,basis,size,face,compatible,y,rows,input))
                        throw new IOException("天空盒投影失败");
                    if(!compatible){
                        output.clear();
                        android.opengl.ETC1.encodeImage(input,size,rows,3,size*3,output);
                        output.rewind();
                    }
                    while(output.hasRemaining())if(channel.write(output)<=0)throw new IOException("天空盒写入失败");
                }
            }
        }
    }
    static final class Ref{final String file;final long id;Ref(String f,long i){file=f;id=i;}}
    private final DiskBundle disk;
    private final Map<String,DiskBundle.Part> parts=new LinkedHashMap<>();
    final Map<String,SerializedAssets> files=new LinkedHashMap<>();
    private SerializedAssets.Entry cubemap;
    private File faces;
    private int pixelOffset,pixelBytes;
    StageResources(DiskBundle source)throws IOException{
        disk=source;
        for(DiskBundle.Part part:disk.parts)if((part.flags&4)!=0){
            parts.put(part.name,part);
            files.put(part.name,disk.metadata(part));
        }
    }
    private SerializedAssets.Entry find(Ref ref)throws IOException{SerializedAssets f=files.get(ref.file);if(f!=null)for(SerializedAssets.Entry e:f.objects)if(e.id==ref.id)return e;throw new IOException("资源引用不存在："+ref.file+"/"+ref.id);}
    private Ref resolve(String file,UnityTree.Value pointer)throws IOException{
        int index=(int)pointer.get("m_FileID").number();String name=file;
        if(index!=0){List<String> external=files.get(file).externals;if(index<1||index>external.size())throw new IOException("资源外部引用越界");name=external.get(index-1);name=name.substring(name.lastIndexOf('/')+1);}
        return new Ref(name,pointer.get("m_PathID").number());
    }
    private UnityTree.Value tree(Ref ref)throws IOException{
        SerializedAssets.Entry e=find(ref);
        byte[] raw=e.changed!=null?e.changed:disk.object(parts.get(ref.file),e);
        return UnityTree.read(e.schema,raw,files.get(ref.file).referenceTypes);
    }
    // A previously edited skybox can already contain 96 MiB of pixels. Keep only its fields.
    private UnityTree.Value cubeFields(Ref ref)throws IOException{
        SerializedAssets.Entry e=find(ref);
        SerializedAssets assets=files.get(ref.file);
        long position=parts.get(ref.file).offset+e.start;
        byte[] prefix=new byte[Math.min(1024*1024,e.length)];
        disk.data.seek(position);
        disk.data.readFully(prefix);
        int offset=UnityTree.imageLengthOffset(e.schema,prefix,assets.referenceTypes);
        int bytes=java.nio.ByteBuffer.wrap(prefix).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(offset);
        if(bytes<0||bytes>e.length-offset-4||(bytes&3)!=0||e.length-bytes>prefix.length)
            throw new IOException("天空盒数据长度无效");
        byte[] fields=Arrays.copyOf(prefix,e.length-bytes);
        Arrays.fill(fields,offset,offset+4,(byte)0);
        disk.data.seek(position+offset+4+bytes);
        disk.data.readFully(fields,offset+4,fields.length-offset-4);
        return UnityTree.read(e.schema,fields,assets.referenceTypes);
    }
    private void save(Ref ref,UnityTree.Value value)throws IOException{files.get(ref.file).save(find(ref),value);}
    private List<Ref> all(int type){List<Ref> r=new ArrayList<>();for(Map.Entry<String,SerializedAssets> f:files.entrySet())for(SerializedAssets.Entry e:f.getValue().objects)if(e.type==type)r.add(new Ref(f.getKey(),e.id));return r;}
    private int external(String from,String to)throws IOException{if(from.equals(to))return 0;List<String> refs=files.get(from).externals;for(int i=0;i<refs.size();i++)if(refs.get(i).endsWith("/"+to)||refs.get(i).equals(to))return i+1;throw new IOException("资源缺少依赖引用："+to);}
    private void pointer(UnityTree.Value p,int file,long id)throws IOException{p.get("m_FileID").number(file);p.get("m_PathID").number(id);}
    static Ref skyShader(DiskBundle shader)throws IOException{
        Ref result=null;
        String name="Skybox/Cubemap";
        byte[] needle=name.getBytes(java.nio.charset.StandardCharsets.UTF_8),scratch=new byte[64*1024];
        for(DiskBundle.Part p:shader.parts)if((p.flags&4)!=0){
            SerializedAssets file=shader.metadata(p);
            for(SerializedAssets.Entry e:file.objects){
                if(e.type!=48||!shader.contains(p,e,needle,scratch))continue;
                UnityTree.Value value=UnityTree.read(e.schema,shader.object(p,e),file.referenceTypes);
                if(!name.equals(value.get("m_ParsedForm").get("m_Name").text))continue;
                if(result!=null)throw new IOException("天空盒着色器不唯一");
                result=new Ref(p.name,e.id);
            }
        }
        if(result==null)throw new IOException("此游戏版本缺少天空盒着色器");return result;
    }
    float[] cameraBasis(int stage)throws IOException{
        if(stage==101)return new float[]{1,0,0,0,0,-1,0,1,0};
        Ref current=null;
        for(Ref r:all(4)){UnityTree.Value v=tree(r);Ref go=resolve(r.file,v.get("m_GameObject"));if(tree(go).get("m_Name").text.equals("BattleFieldCamera")){current=r;break;}}
        if(current==null)throw new IOException("没有找到对局相机");float[] result={1,0,0,0,1,0,0,0,1};Set<String> visited=new HashSet<>();
        while(current.id!=0){if(!visited.add(current.file+current.id))throw new IOException("相机父节点循环");UnityTree.Value t=tree(current),q=t.get("m_LocalRotation");float x=q.get("x").decimal(),y=q.get("y").decimal(),z=q.get("z").decimal(),w=q.get("w").decimal();
            float[] m={1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w),2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w),2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)},out=new float[9];
            for(int i=0;i<3;i++)for(int j=0;j<3;j++)for(int k=0;k<3;k++)out[i*3+j]+=m[i*3+k]*result[k*3+j];result=out;current=resolve(current.file,t.get("m_Father"));
        }
        return result;
    }
    void rebuildTo(Ref shader,File pixels,int size,boolean compatible,int stage,float exposure,boolean neutral,OutputStream output)throws IOException{
        if(size!=1024&&size!=2048)throw new IOException("背景分辨率无效");
        int face=compatible?size*size*4:size*size/2;
        pixelBytes=face*6;
        if(pixels.length()!=pixelBytes)throw new IOException("天空盒六面数据长度无效");
        faces=pixels;
        List<Ref> settings=all(104),cubes=all(89);if(settings.size()!=1||cubes.isEmpty())throw new IOException("场地缺少天空盒容器");
        Ref rs=settings.get(0),cube=cubes.get(0),material=null;UnityTree.Value render=tree(rs),sky=render.get("m_SkyboxMaterial");
        if(sky.get("m_PathID").number()!=0){Ref existing=resolve(rs.file,sky);if(files.containsKey(existing.file)&&find(existing).type==21)material=existing;}
        if(material==null)for(Ref r:all(21))if(r.file.equals(cube.file)){material=r;break;}
        if(material==null)throw new IOException("没有可用的天空盒材质");
        pointer(sky,external(rs.file,material.file),material.id);save(rs,render);
        UnityTree.Value texture=cubeFields(cube);texture.get("m_Name").text="CraftStageBackdrop";texture.get("m_Width").number(size);texture.get("m_Height").number(size);texture.get("m_TextureFormat").number(compatible?4:34);texture.get("m_MipCount").number(1);texture.get("m_ImageCount").number(6);texture.get("m_CompleteImageSize").number(face);texture.get("m_ColorSpace").number(1);
        UnityTree.Value readable=texture.optional("m_IsReadable");if(readable!=null)readable.number(0);
        UnityTree.Value stream=texture.get("m_StreamData");stream.get("offset").number(0);stream.get("size").number(0);stream.get("path").text="";
        UnityTree.Value sampling=texture.get("m_TextureSettings");for(String key:new String[]{"m_FilterMode","m_Aniso","m_WrapMode","m_WrapU","m_WrapV","m_WrapW"}){UnityTree.Value v=sampling.optional(key);if(v!=null)v.number(1);}UnityTree.Value bias=sampling.optional("m_MipBias");if(bias!=null)bias.decimal(0);save(cube,texture);
        cubemap=find(cube);
        int offset=UnityTree.imageLengthOffset(cubemap.schema,cubemap.changed,files.get(cube.file).referenceTypes);
        java.nio.ByteBuffer.wrap(cubemap.changed).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(offset,pixelBytes);
        pixelOffset=offset+4;
        UnityTree.Value mat=tree(material);pointer(mat.get("m_Shader"),external(material.file,shader.file),shader.id);UnityTree.Value props=mat.get("m_SavedProperties");
        UnityTree.Value env=single(props.get("m_TexEnvs"),"_Tex").get("second");pointer(env.get("m_Texture"),external(material.file,cube.file),cube.id);env.get("m_Scale").get("x").decimal(1);env.get("m_Scale").get("y").decimal(1);
        UnityTree.Value floats=props.get("m_Floats").array();floats.children.clear();pair(floats,"_Exposure").get("second").decimal(1);pair(floats,"_Rotation").get("second").decimal(0);
        UnityTree.Value tint=single(props.get("m_Colors"),"_Tint").get("second");for(String c:new String[]{"r","g","b"})tint.get(c).decimal(.5f);tint.get("a").decimal(1);
        for(String key:new String[]{"m_ShaderKeywords","m_ValidKeywords","m_InvalidKeywords","disabledShaderPasses","m_DisabledShaderPasses","stringTagMap"}){UnityTree.Value v=mat.optional(key);if(v!=null){if(v.node.type.equals("string"))v.text="";else{v.array().children.clear();v.array().bytes=null;}}}
        UnityTree.Value queue=mat.optional("m_CustomRenderQueue");if(queue!=null)queue.number(-1);UnityTree.Value instancing=mat.optional("m_EnableInstancingVariants");if(instancing!=null)instancing.number(0);save(material,mat);
        for(int type:new int[]{23,137,199,96,120,218,222})for(Ref ref:all(type)){UnityTree.Value v=tree(ref);UnityTree.Value enabled=v.optional("m_Enabled");if(enabled!=null){enabled.number(0);save(ref,v);}}
        if(neutral||stage==4||stage==5||stage==101||stage==108)neutralize(exposure);
        writeTo(output);
    }

    private static void copy(DataInput in,long length,OutputStream out,byte[] buffer)throws IOException{
        while(length>0){
            int n=(int)Math.min(buffer.length,length);
            in.readFully(buffer,0,n);
            out.write(buffer,0,n);
            length-=n;
        }
    }

    // Only headers, modified fields and one copy buffer live on the heap.
    void writeTo(OutputStream out)throws IOException{
        Map<String,SerializedAssets.Layout> layouts=new HashMap<>();
        Map<String,Integer> flags=new HashMap<>(),sizes=new LinkedHashMap<>();
        for(DiskBundle.Part part:disk.parts){
            flags.put(part.name,part.flags);
            SerializedAssets file=files.get(part.name);
            if(file==null)sizes.put(part.name,(int)part.size);
            else{
                SerializedAssets.Layout layout=file.new Layout(cubemap,pixelBytes);
                layouts.put(part.name,layout);
                sizes.put(part.name,layout.size);
            }
        }
        BundleArchive.writeHeader(out,disk.prefix,disk.headerEnd,sizes,flags);
        byte[] buffer=new byte[64*1024],padding=new byte[8];
        for(DiskBundle.Part part:disk.parts){
            SerializedAssets.Layout layout=layouts.get(part.name);
            if(layout==null){
                disk.data.seek(part.offset);
                copy(disk.data,part.size,out,buffer);
                continue;
            }
            byte[] header=new byte[files.get(part.name).dataOffset];
            layout.header(header);
            out.write(header);
            int position=0;
            for(SerializedAssets.Entry e:layout.ordered){
                int aligned=BundleArchive.align(position,8);
                if(aligned!=position)out.write(padding,0,aligned-position);
                if(e==cubemap){
                    out.write(e.changed,0,pixelOffset);
                    try(DataInputStream in=new DataInputStream(new FileInputStream(faces))){
                        copy(in,pixelBytes,out,buffer);
                        if(in.read()!=-1)throw new IOException("天空盒六面数据长度变化");
                    }
                    out.write(e.changed,pixelOffset,e.changed.length-pixelOffset);
                }else if(e.changed!=null)out.write(e.changed);
                else{
                    disk.data.seek(part.offset+e.start);
                    copy(disk.data,e.length,out,buffer);
                }
                position=aligned+layout.lengthOf(e);
            }
        }
    }
    private static UnityTree.Value pair(UnityTree.Value array,String name)throws IOException{UnityTree.Value pair=UnityTree.empty(array.node.children.get(1));pair.get("first").text=name;array.children.add(pair);return pair;}
    private static UnityTree.Value single(UnityTree.Value field,String name)throws IOException{UnityTree.Value array=field.array();array.children.clear();array.bytes=null;return pair(array,name);}
    private void neutralize(float exposure)throws IOException{
        Set<String> disable=new HashSet<>(Arrays.asList("LiftGammaGain","WhiteBalance","ColorLookup","SplitToning","ShadowsMidtonesHighlights","ChannelMixer","ChromaticAberration"));
        for(Ref ref:all(114)){
            UnityTree.Value v=tree(ref),script=v.optional("m_Script");if(script==null||script.get("m_PathID").number()==0)continue;Ref sr=resolve(ref.file,script);if(!files.containsKey(sr.file))continue;String name=tree(sr).get("m_Name").text;
            if(disable.contains(name))set(v,"active",0,false);
            else if(name.equals("Bloom")){UnityTree.Value threshold=v.optional("threshold");if(threshold!=null){set(threshold,"m_OverrideState",1,false);set(threshold,"m_Value",Math.max(1.15f,threshold.get("m_Value").decimal()),true);}}
            else if(name.equals("Tonemapping"))parameter(v,"mode",0,false);
            else if(name.equals("ColorAdjustments")){set(v,"active",1,false);set(v,"m_Enabled",1,false);parameter(v,"postExposure",exposure,true);parameter(v,"contrast",0,true);parameter(v,"saturation",0,true);UnityTree.Value filter=v.optional("colorFilter");if(filter!=null)set(filter,"m_OverrideState",0,false);}
            else if(name.equals("Vignette"))parameter(v,"intensity",0,true);
            else if(name.equals("BattleExposureController")){set(v,"_activeExposureValue",exposure,true);set(v,"_deactiveExposureValue",0,true);}
            else continue;save(ref,v);
        }
    }
    private static void set(UnityTree.Value v,String key,float n,boolean decimal)throws IOException{UnityTree.Value field=v.optional(key);if(field!=null){if(decimal)field.decimal(n);else field.number((long)n);}}
    private static void parameter(UnityTree.Value v,String key,float n,boolean decimal)throws IOException{UnityTree.Value field=v.optional(key);if(field!=null){set(field,"m_OverrideState",1,false);set(field,"m_Value",n,decimal);}}
}
