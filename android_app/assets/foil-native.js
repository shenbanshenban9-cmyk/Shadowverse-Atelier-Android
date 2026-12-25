// Executes the GLES program supplied by the installed client. No foil effect is synthesized here.
async function foilNativeGL(canvas, face, material) {
 const gl=canvas.getContext('webgl2',{alpha:false,antialias:false});if(!gl)throw Error('需要 WebGL 2');
 const cleanup=[];let frame,stopped=false;
 function stop(){stopped=true;cancelAnimationFrame(frame);for(const fn of cleanup.splice(0))fn()}
 try{
  let source=material.program.replace(/^#version[^\n]*$/gm,'').replace(/#define HLSLCC_ENABLE_UNIFORM_BUFFERS 1/g,'#define HLSLCC_ENABLE_UNIFORM_BUFFERS 0').replace(/#define UNITY_SUPPORTS_UNIFORM_LOCATION 1/g,'#define UNITY_SUPPORTS_UNIFORM_LOCATION 0');
  const limit=gl.getParameter(gl.MAX_TEXTURE_IMAGE_UNITS);
  // On 16-unit devices keep both independent RGBA masks by packing them
  // into two slices of one array. All layer and displacement math stays native.
  if((source.match(/\bsampler2D\b/g)||[]).length>limit&&source.includes('_MaskTexSub')){
   source=source.replace(/^.*uniform\s+\w+\s+sampler2D\s+_MaskTex;[ \t]*$/gm,'uniform mediump sampler2DArray atelierMasks;')
    .replace(/^.*uniform\s+\w+\s+sampler2D\s+_MaskTexSub;[ \t]*$/gm,'')
    .replace(/texture\(_MaskTex(Sub)?,\s*([\w.]+)\)/g,(_,sub,coord)=>'texture(atelierMasks,vec3('+coord+','+(sub?'1.0':'0.0')+'))');
  }
  function channels(map){
   if(!map||typeof map==='string')return null;
   const {width,height,rgba}=map,raw=atob(rgba.replace(/-/g,'+').replace(/_/g,'/'));
   if(width*height*4!==raw.length||width<=0||height<=0)throw Error('蒙版通道数据不完整');
   const bytes=new Uint8Array(raw.length);
   for(let k=0;k<bytes.length;k++)bytes[k]=raw.charCodeAt(k);
   return {width,height,bytes};
  }
  function compile(type,stage){const s=gl.createShader(type);cleanup.push(()=>gl.deleteShader(s));gl.shaderSource(s,'#version 300 es\n#define '+stage+'\n'+source);gl.compileShader(s);if(!gl.getShaderParameter(s,gl.COMPILE_STATUS))throw Error(gl.getShaderInfoLog(s));return s}
  const program=gl.createProgram();cleanup.push(()=>gl.deleteProgram(program));gl.attachShader(program,compile(gl.VERTEX_SHADER,'VERTEX'));gl.attachShader(program,compile(gl.FRAGMENT_SHADER,'FRAGMENT'));gl.linkProgram(program);if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error(gl.getProgramInfoLog(program));gl.useProgram(program);
  const vao=gl.createVertexArray();
  gl.bindVertexArray(vao);cleanup.push(()=>gl.deleteVertexArray(vao));
  const vertices=new Float32Array([-1,-1,0,1, 1,-1,0,1, -1,1,0,1, 1,1,0,1]);
  function attribute(name,values,size){const at=gl.getAttribLocation(program,name);if(at<0)return;const buffer=gl.createBuffer();cleanup.push(()=>gl.deleteBuffer(buffer));gl.bindBuffer(gl.ARRAY_BUFFER,buffer);gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(values),gl.STATIC_DRAW);gl.enableVertexAttribArray(at);gl.vertexAttribPointer(at,size,gl.FLOAT,false,0,0)}
  attribute('in_POSITION0',vertices,4);attribute('in_TEXCOORD0',[0,0,1,0,0,1,1,1],2);attribute('in_COLOR0',Array(16).fill(1),4);attribute('in_NORMAL0',[0,0,-1,0,0,-1,0,0,-1,0,0,-1],3);attribute('in_TANGENT0',[1,0,0,1,1,0,0,1,1,0,0,1,1,0,0,1],4);
  const identity=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],values={...material.values};
  for(const name of ['unity_ObjectToWorld','unity_WorldToObject','unity_MatrixV','unity_MatrixVP','unity_MatrixInvV','unity_MatrixP']){values[name]=identity;values['hlslcc_mtx4x4'+name]=identity}
  values.unity_OrthoParams=[0,0,0,1];values._WorldSpaceCameraPos=[0,0,-1];values.unity_WorldTransformParams=[1,1,1,1];
  const uniform=[];let unit=0;
  for(let i=0;i<gl.getProgramParameter(program,gl.ACTIVE_UNIFORMS);i++){
   const info=gl.getActiveUniform(program,i),name=info.name.replace(/\[0\]$/,''),location=gl.getUniformLocation(program,info.name);uniform.push({info,name,location});
   if(info.type!==gl.SAMPLER_2D&&info.type!==gl.SAMPLER_2D_ARRAY)continue;
   if(unit>=limit)throw Error('材质贴图超过设备纹理单元上限');
   const array=info.type===gl.SAMPLER_2D_ARRAY;
   const target=array?gl.TEXTURE_2D_ARRAY:gl.TEXTURE_2D;
   const tex=gl.createTexture();cleanup.push(()=>gl.deleteTexture(tex));
   gl.activeTexture(gl.TEXTURE0+unit);gl.bindTexture(target,tex);
   gl.texParameteri(target,gl.TEXTURE_MIN_FILTER,gl.LINEAR);gl.texParameteri(target,gl.TEXTURE_MAG_FILTER,gl.LINEAR);
   const wrap=name==='_MainTex'||array||name.startsWith('_MaskTex')?gl.CLAMP_TO_EDGE:gl.REPEAT;
   gl.texParameteri(target,gl.TEXTURE_WRAP_S,wrap);gl.texParameteri(target,gl.TEXTURE_WRAP_T,wrap);
   gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL,false);
   if(array){
    const masks=['_MaskTex','_MaskTexSub'].map(k=>channels(material.textures[k]));
    const w=Math.max(1,...masks.map(m=>m?.width||0)),h=Math.max(1,...masks.map(m=>m?.height||0));
    gl.texStorage3D(target,1,gl.RGBA8,w,h,2);
    masks.forEach((m,i)=>{
     if(!m)return;
     let pixels=m.bytes;
     if(w!==m.width||h!==m.height){
      pixels=new Uint8Array(w*h*4);
      for(let y=0;y<h;y++)for(let x=0;x<w;x++){
       const p=4*(Math.floor(y*m.height/h)*m.width+Math.floor(x*m.width/w));
       pixels.set(m.bytes.subarray(p,p+4),4*(y*w+x));
      }
     }
     gl.texSubImage3D(target,0,0,0,i,w,h,1,gl.RGBA,gl.UNSIGNED_BYTE,pixels);
    });
   }else{
    const map=material.textures[name],raw=channels(map);
    if(raw)gl.texImage2D(target,0,gl.RGBA,raw.width,raw.height,0,gl.RGBA,gl.UNSIGNED_BYTE,raw.bytes);
    else{
     let image=name==='_MainTex'?face:null;
     if(!image&&map){
      if(globalThis.createImageBitmap&&map.startsWith('data:image/')){
       try{
        const b=atob(map.slice(map.indexOf(',')+1)),a=new Uint8Array(b.length);
        for(let n=0;n<b.length;n++)a[n]=b.charCodeAt(n);
        image=await createImageBitmap(new Blob([a],{type:'image/png'}),{premultiplyAlpha:'none',colorSpaceConversion:'none',imageOrientation:'flipY'});
       }catch(_){}
      }
      if(!image)image=await loadPicture(map);
     }
     if(stopped)return stop;
     gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL,true);
     if(image){
      gl.texImage2D(target,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,image);
      if(image!==face)image.close?.();
     }
     else gl.texImage2D(target,0,gl.RGBA,1,1,0,gl.RGBA,gl.UNSIGNED_BYTE,new Uint8Array([0,0,0,255]));
    }
   }
   gl.uniform1i(location,unit++);
  }
  function set(u,value){if(!value)return;const l=u.location,t=u.info.type;if(t===gl.FLOAT)gl.uniform1fv(l,value);else if(t===gl.FLOAT_VEC2)gl.uniform2fv(l,value);else if(t===gl.FLOAT_VEC3)gl.uniform3fv(l,value.slice(0,3*u.info.size));else if(t===gl.FLOAT_VEC4)gl.uniform4fv(l,value);else if(t===gl.FLOAT_MAT4)gl.uniformMatrix4fv(l,false,value);else if(t===gl.INT||t===gl.BOOL)gl.uniform1iv(l,value.map(Math.trunc));}
  for(const u of uniform)set(u,values[u.name]);
  gl.disable(gl.DEPTH_TEST);gl.disable(gl.CULL_FACE);gl.disable(gl.BLEND);gl.viewport(0,0,canvas.width,canvas.height);
  const start=performance.now();function render(now){if(stopped)return;const t=(now-start)/1000;for(const u of uniform){if(u.name==='_Time')set(u,[t/20,t,t*2,t*3]);else if(u.name==='_SinTime')set(u,[Math.sin(t/8),Math.sin(t/4),Math.sin(t/2),Math.sin(t)]);else if(u.name==='_CosTime')set(u,[Math.cos(t/8),Math.cos(t/4),Math.cos(t/2),Math.cos(t)]);}gl.clearColor(0,0,0,1);gl.clear(gl.COLOR_BUFFER_BIT);gl.drawArrays(gl.TRIANGLE_STRIP,0,4);frame=requestAnimationFrame(render)}render(start);
  const error=gl.getError();if(error!==gl.NO_ERROR)throw Error('WebGL 绘制失败（'+error+'）');
  return stop;
 }catch(e){stop();throw e}
}
