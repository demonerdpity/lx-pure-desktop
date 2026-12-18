/* Bounded, no-OS-module QuickJS host for the original LX music script event protocol. */
#include "quickjs.h"
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef _WIN32
#include <windows.h>
#define LX_EXPORT __declspec(dllexport)
static uint64_t millisecond(void) { return (uint64_t)GetTickCount64(); }
#else
#include <time.h>
#define LX_EXPORT __attribute__((visibility("default")))
static uint64_t millisecond(void) {
    struct timespec n;
    if (clock_gettime(CLOCK_MONOTONIC,&n)) return 0;
    return (uint64_t)n.tv_sec*1000 + (uint64_t)n.tv_nsec/1000000;
}
#endif

enum { LX_Q_EVENTS=64, LX_Q_MAX_EVENT=4194304, LX_Q_MAX_UTIL=1048576 };
typedef int (*lxq_util)(int kind,const char *json,char *out,int cap);
typedef struct event { char action[32]; char *data; } event;
typedef struct lx_q {
    JSRuntime *rt;
    JSContext *ctx;
    lxq_util utilities;
    uint64_t deadline;
    char key[65];
    event list[LX_Q_EVENTS];
    int read, count;
} lx_q;

static int interrupted(JSContext *ctx,void *opaque) {
    (void)ctx;
    lx_q *q=(lx_q*)opaque;
    return millisecond()>=q->deadline;
}
static JSValue emit(JSContext *ctx,const char *action,const char *data,size_t size) {
    lx_q *q=(lx_q*)JS_GetContextOpaque(ctx);
    if (!q || !action || strlen(action)>31 || !data || size>LX_Q_MAX_EVENT || q->count>=LX_Q_EVENTS)
        return JS_ThrowRangeError(ctx,"source event exceeds its budget");
    event *e=&q->list[(q->read+q->count)%LX_Q_EVENTS];
    e->data=(char*)malloc(size+1);
    if(!e->data) return JS_ThrowOutOfMemory(ctx);
    memcpy(e->data,data,size);e->data[size]=0;
    memcpy(e->action,action,strlen(action)+1);q->count++;
    return JS_UNDEFINED;
}
static JSValue bridge(JSContext *ctx,JSValueConst self,int argc,JSValueConst *args) {
    (void)self;
    lx_q *q=(lx_q*)JS_GetContextOpaque(ctx);
    if(argc<3 || !q) return JS_UNDEFINED;
    const char *key=JS_ToCString(ctx,args[0]);
    if(!key) return JS_EXCEPTION;
    int allowed=strcmp(key,q->key)==0;
    JS_FreeCString(ctx,key);
    if(!allowed) return JS_UNDEFINED;
    const char *action=JS_ToCString(ctx,args[1]);
    size_t size=0;
    const char *data=JS_ToCStringLen(ctx,&size,args[2]);
    JSValue result=(action && data)?emit(ctx,action,data,size):JS_EXCEPTION;
    if(action)JS_FreeCString(ctx,action);
    if(data)JS_FreeCString(ctx,data);
    return result;
}
static JSValue timer(JSContext *ctx,JSValueConst self,int argc,JSValueConst *args,int magic) {
    (void)self;
    int64_t id=0, delay=0;
    if(argc<1 || JS_ToInt64(ctx,&id,args[0])<0 || id<0 || id>90000000000LL) return JS_ThrowRangeError(ctx,"invalid timer");
    if(!magic && (argc<2 || JS_ToInt64(ctx,&delay,args[1])<0 || delay<0 || delay>60000))
        return JS_ThrowRangeError(ctx,"timer exceeds the request budget");
    char code[64];
    int n=snprintf(code,sizeof(code),magic?"[%lld]":"[%lld,%lld]",(long long)id,(long long)delay);
    return n>0?emit(ctx,magic?"timer_clear":"timer_add",code,(size_t)n):JS_UNDEFINED;
}
static JSValue util(JSContext *ctx,JSValueConst self,int argc,JSValueConst *args,int magic) {
    (void)self;
    lx_q *q=(lx_q*)JS_GetContextOpaque(ctx);
    if(argc>5 || !q || !q->utilities) return JS_ThrowTypeError(ctx,"unsupported source utility");
    JSValue values=JS_NewArray(ctx);
    if(JS_IsException(values)) return values;
    for(int i=0;i<argc;i++) {
        if(!JS_IsString(args[i])) { JS_FreeValue(ctx,values); return JS_ThrowTypeError(ctx,"invalid utility input"); }
        if(JS_DefinePropertyValueUint32(ctx,values,(uint32_t)i,JS_DupValue(ctx,args[i]),JS_PROP_C_W_E)<0) {
            JS_FreeValue(ctx,values);return JS_EXCEPTION;
        }
    }
    JSValue json=JS_JSONStringify(ctx,values,JS_UNDEFINED,JS_UNDEFINED);
    JS_FreeValue(ctx,values);
    if(JS_IsException(json))return json;
    size_t size=0;const char *in=JS_ToCStringLen(ctx,&size,json);
    JS_FreeValue(ctx,json);
    if(!in) return JS_EXCEPTION;
    if(size>LX_Q_MAX_UTIL) { JS_FreeCString(ctx,in);return JS_ThrowRangeError(ctx,"utility input exceeds its budget"); }
    char *out=(char*)malloc(LX_Q_MAX_UTIL);
    if(!out) { JS_FreeCString(ctx,in);return JS_ThrowOutOfMemory(ctx); }
    int written=q->utilities(magic,in,out,LX_Q_MAX_UTIL);
    JS_FreeCString(ctx,in);
    JSValue result = (written>=0 && written<LX_Q_MAX_UTIL)?JS_NewStringLen(ctx,out,(size_t)written):
        JS_ThrowRangeError(ctx,"utility output exceeds its budget");
    free(out);
    return result;
}
static int eval(lx_q *q,const char *text,const char *name) {
    JSValue v=JS_Eval(q->ctx,text,strlen(text),name,JS_EVAL_TYPE_GLOBAL);
    int failed=JS_IsException(v);
    JS_FreeValue(q->ctx,v);
    return failed ? -1 : 0;
}
static void clear_exception(JSContext *ctx) {
    JSValue ex=JS_GetException(ctx);
    JS_FreeValue(ctx,ex);
}
LX_EXPORT void lxq_close(lx_q *q) {
    if(!q)return;
    for(int i=0;i<LX_Q_EVENTS;i++) free(q->list[i].data);
    if(q->ctx)JS_FreeContext(q->ctx);
    if(q->rt)JS_FreeRuntime(q->rt);
    free(q);
}
LX_EXPORT lx_q* lxq_open(const char *preload,const char *meta,const char *script,const char *key,lxq_util helpers) {
    if(!preload||strlen(preload)>262144||!meta||strlen(meta)>32768||!script||strlen(script)>4194304||
        !key||strlen(key)>64||strlen(key)<16) return NULL;
    lx_q *q=(lx_q*)calloc(1,sizeof(*q));
    if(!q)return NULL;
    q->utilities=helpers;
    memcpy(q->key,key,strlen(key)+1);
    q->deadline=millisecond()+10000;
    q->rt=JS_NewRuntime();
    if(!q->rt) { lxq_close(q);return NULL; }
    JS_SetMemoryLimit(q->rt,64*1024*1024);
    JS_SetMaxStackSize(q->rt,2*1024*1024);
    JS_SetInterruptHandler(q->rt,interrupted,q);
    // No filesystem, workers or network modules are loaded. All I/O must go through the explicit bridge.
    q->ctx=JS_NewContext(q->rt);
    if(!q->ctx) { lxq_close(q);return NULL; }
    JSContext *ctx=q->ctx;
    JS_SetContextOpaque(ctx,q);
    JSValue global=JS_GetGlobalObject(ctx);
    JS_SetPropertyStr(ctx,global,"__lx_native_call__",JS_NewCFunction(ctx,bridge,"lx event",3));
    JS_SetPropertyStr(ctx,global,"__lx_native_call__set_timeout",JS_NewCFunctionMagic(ctx,timer,"set timeout",2,JS_CFUNC_generic_magic,0));
    JS_SetPropertyStr(ctx,global,"__lx_native_call__clear_timeout",JS_NewCFunctionMagic(ctx,timer,"clear timeout",1,JS_CFUNC_generic_magic,1));
    const char *names[]={
        "__lx_native_call__utils_str2b64","__lx_native_call__utils_b642buf","__lx_native_call__utils_str2md5",
        "__lx_native_call__utils_aes_encrypt","__lx_native_call__utils_rsa_encrypt",
        "__lx_native_call__utils_zlib_inflate","__lx_native_call__utils_zlib_deflate","btoa","atob"
    };
    for(int i=0;i<9;i++) JS_SetPropertyStr(ctx,global,names[i],JS_NewCFunctionMagic(ctx,util,names[i],4,JS_CFUNC_generic_magic,i));
    if(eval(q,preload,"original-lx-preload.js")<0) { JS_FreeValue(ctx,global);clear_exception(ctx);lxq_close(q);return NULL; }

    JSValue setup=JS_GetPropertyStr(ctx,global,"lx_setup");
    JSValue data=JS_ParseJSON(ctx,meta,strlen(meta),"source-metadata");
    if(JS_IsException(data) || !JS_IsFunction(ctx,setup)) {
        JS_FreeValue(ctx,data);JS_FreeValue(ctx,setup);JS_FreeValue(ctx,global);clear_exception(ctx);lxq_close(q);return NULL;
    }
    JSValue argv[8];
    argv[0]=JS_NewString(ctx,key);
    for(int i=0;i<6;i++)argv[i+1]=JS_GetPropertyUint32(ctx,data,(uint32_t)i);
    argv[7]=JS_NewString(ctx,script);
    JSValue result=JS_Call(ctx,setup,global,8,argv);
    for(int i=0;i<8;i++)JS_FreeValue(ctx,argv[i]);
    int failed=JS_IsException(result);
    JS_FreeValue(ctx,result);JS_FreeValue(ctx,data);JS_FreeValue(ctx,setup);JS_FreeValue(ctx,global);
    if(failed || eval(q,script,"authorized-source.js")<0) {clear_exception(ctx);lxq_close(q);return NULL;}
    return q;
}
LX_EXPORT int lxq_call(lx_q *q,const char *action,const char *data) {
    if(!q || !action || strlen(action)>32 || !data || strlen(data)>LX_Q_MAX_EVENT) return -1;
    q->deadline=millisecond()+5000;
    JSContext *ctx=q->ctx;
    JSValue g=JS_GetGlobalObject(ctx);
    JSValue fn=JS_GetPropertyStr(ctx,g,"__lx_native__");
    JSValue a[3]={JS_NewString(ctx,q->key),JS_NewString(ctx,action),JS_NewString(ctx,data)};
    JSValue r=JS_Call(ctx,fn,g,3,a);
    int code=JS_IsException(r)?-1:0;
    for(int i=0;i<3;i++)JS_FreeValue(ctx,a[i]);
    JS_FreeValue(ctx,r);JS_FreeValue(ctx,fn);JS_FreeValue(ctx,g);
    if(code<0)clear_exception(ctx);
    return code;
}
LX_EXPORT int lxq_pump(lx_q *q) {
    if(!q)return -1;
    q->deadline=millisecond()+3000;
    JSContext *ctx=NULL;
    for (int i=0;i<512;i++) {
        int result=JS_ExecutePendingJob(q->rt,&ctx);
        if(result<0) { if(ctx)clear_exception(ctx);return -1; }
        if(result==0)return 0;
    }
    return 1;
}
LX_EXPORT const char *lxq_event_action(lx_q *q) { return q && q->count>0 ? q->list[q->read].action : NULL; }
LX_EXPORT const char *lxq_event_data(lx_q *q) { return q && q->count>0 ? q->list[q->read].data : NULL; }
LX_EXPORT void lxq_pop(lx_q *q) {
    if(!q||q->count==0)return;
    free(q->list[q->read].data);q->list[q->read].data=NULL;
    q->read=(q->read+1)%LX_Q_EVENTS;q->count--;
}
