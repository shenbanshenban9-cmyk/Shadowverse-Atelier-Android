#include <jni.h>
#include <cstdint>
#include <vector>
#include <algorithm>
#include "astc.h"
#include "backdrop.h"

extern "C" JNIEXPORT jboolean JNICALL Java_com_atelier_android_StageResources_projectFace(
        JNIEnv* env,jclass,jintArray input,jint w,jint h,jfloatArray matrix,jint size,jint face,
        jboolean compatible,jint firstRow,jint rows,jobject output){
    if(!input||!matrix||!output||w<1||h<1||int64_t(w)*h>16000000||
       env->GetArrayLength(input)!=w*h||env->GetArrayLength(matrix)!=9||
       (size!=1024&&size!=2048)||face<0||face>5||rows<4||rows>64||
       firstRow<0||firstRow>size-rows||((firstRow|rows)&3))return JNI_FALSE;
    const int channels=compatible?4:3;
    if(env->GetDirectBufferCapacity(output)!=size*rows*channels)return JNI_FALSE;
    auto* dst=static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
    if(!dst)return JNI_FALSE;
    float basis[9];env->GetFloatArrayRegion(matrix,0,9,basis);
    if(env->ExceptionCheck())return JNI_FALSE;
    for(float v:basis)if(!std::isfinite(v))return JNI_FALSE;
    // Borrow the input only for projection. No I/O, allocations or JNI calls while pinned.
    void* raw=env->GetPrimitiveArrayCritical(input,nullptr);
    if(!raw)return JNI_FALSE;
    const auto* source=static_cast<const uint32_t*>(raw);
    for(int y=firstRow;y<firstRow+rows;y++)for(int x=0;x<size;x++){
        if(compatible)backdrop::sample(source,w,h,basis,face,size,x,y,dst);
        else{
            uint8_t pixel[4];
            backdrop::sample(source,w,h,basis,face,size,x,y,pixel);
            dst[0]=pixel[0];dst[1]=pixel[1];dst[2]=pixel[2];
        }
        dst+=channels;
    }
    env->ReleasePrimitiveArrayCritical(input,raw,JNI_ABORT);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jintArray JNICALL Java_com_atelier_android_TextureBundle_decodeAstc(
        JNIEnv* env,jclass,jbyteArray encoded,jint w,jint h,jint block) {
    if(!encoded || w<1 || h<1 || int64_t(w)*h>16000000 || block<4 || block>12)return nullptr;
    size_t size=int64_t((w+block-1)/block)*((h+block-1)/block)*16;
    if(size>static_cast<size_t>(env->GetArrayLength(encoded)))return nullptr;
    try{
        std::vector<uint8_t> input(size);
        env->GetByteArrayRegion(encoded,0,size,reinterpret_cast<jbyte*>(input.data()));
        if(env->ExceptionCheck())return nullptr;
        std::vector<uint32_t> pixels(size_t(w)*h);
        if(!decode_astc(input.data(),w,h,block,block,pixels.data()))return nullptr;
        for(int y=0;y<h/2;y++)
            std::swap_ranges(pixels.begin()+y*w,pixels.begin()+(y+1)*w,pixels.begin()+(h-1-y)*w);
        jintArray result=env->NewIntArray(w*h);
        if(result)env->SetIntArrayRegion(result,0,w*h,reinterpret_cast<const jint*>(pixels.data()));
        return result;
    }catch(...){return nullptr;}
}
