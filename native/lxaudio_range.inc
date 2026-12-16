// Read-only media VFS. Desktop-owned code authorizes and supplies bytes; the native bridge has no sockets.
typedef int (*lx_read_at)(void*,uint64_t,void*,int);
typedef struct { ma_vfs_callbacks cb; ma_default_vfs disk; lx_read_at read; void* opaque; uint64_t length; } lx_r_vfs;
typedef struct { int streaming; ma_vfs_file disk; uint64_t cursor; } lx_r_file;
static const char* lx_range_path(int format) {
    switch(format) {
        case 1: return "lx-authorized-range.flac";
        case 2: return "lx-authorized-range.mp3";
        case 3: return "lx-authorized-range.wav";
        default: return NULL;
    }
}
static int lx_is_range_path(const char* path) {
    return strcmp(path,lx_range_path(1))==0 || strcmp(path,lx_range_path(2))==0 || strcmp(path,lx_range_path(3))==0;
}
static ma_result lx_range_open(ma_vfs* fs,const char* path,ma_uint32 mode,ma_vfs_file* dst) {
    lx_r_vfs* v=(lx_r_vfs*)fs;
    lx_r_file* f=(lx_r_file*)calloc(1,sizeof(*f));
    if(!f)return MA_OUT_OF_MEMORY;
    if(v->read && lx_is_range_path(path)) f->streaming=1;
    else {
        ma_result r=ma_vfs_open((ma_vfs*)&v->disk,path,mode,&f->disk);
        if(r!=MA_SUCCESS){free(f);return r;}
    }
    *dst=(ma_vfs_file)f;return MA_SUCCESS;
}
static ma_result lx_range_openw(ma_vfs* fs,const wchar_t* path,ma_uint32 mode,ma_vfs_file* dst) {
    lx_r_vfs* v=(lx_r_vfs*)fs;
    lx_r_file* f=(lx_r_file*)calloc(1,sizeof(*f));
    if(!f)return MA_OUT_OF_MEMORY;
    ma_result r=ma_vfs_open_w((ma_vfs*)&v->disk,path,mode,&f->disk);
    if(r!=MA_SUCCESS){free(f);return r;}
    *dst=(ma_vfs_file)f;return MA_SUCCESS;
}
static ma_result lx_range_close(ma_vfs* fs,ma_vfs_file file) {
    lx_r_vfs* v=(lx_r_vfs*)fs;lx_r_file* f=(lx_r_file*)file;
    ma_result r=f->streaming?MA_SUCCESS:ma_vfs_close((ma_vfs*)&v->disk,f->disk);
    free(f);return r;
}
static ma_result lx_range_read(ma_vfs* fs,ma_vfs_file file,void* out,size_t wanted,size_t* actual) {
    lx_r_vfs* v=(lx_r_vfs*)fs;lx_r_file* f=(lx_r_file*)file;
    if(!f->streaming)return ma_vfs_read((ma_vfs*)&v->disk,f->disk,out,wanted,actual);
    size_t ignored=0;
    if(!actual)actual=&ignored;
    *actual=0;
    if(f->cursor>=v->length)return MA_AT_END;
    size_t goal=wanted;
    if(goal>v->length-f->cursor)goal=(size_t)(v->length-f->cursor);
    while(*actual<goal) {
        int ask=(int)(goal-*actual>262144 ? 262144:goal-*actual);
        int n=v->read(v->opaque,f->cursor,((char*)out)+*actual,ask);
        if(n<=0 || n>ask)return MA_IO_ERROR;
        f->cursor+=(uint64_t)n;*actual+=(size_t)n;
    }
    return *actual?MA_SUCCESS:MA_AT_END;
}
static ma_result lx_range_seek(ma_vfs* fs,ma_vfs_file file,ma_int64 off,ma_seek_origin from) {
    lx_r_vfs* v=(lx_r_vfs*)fs;lx_r_file* f=(lx_r_file*)file;
    if(!f->streaming)return ma_vfs_seek((ma_vfs*)&v->disk,f->disk,off,from);
    uint64_t base=from==ma_seek_origin_current?f->cursor:(from==ma_seek_origin_end?v->length:0);
    if(off<0) {
        uint64_t distance=(uint64_t)(-(off+1))+1;
        if(distance>base)return MA_BAD_SEEK;
        f->cursor=base-distance;
    } else {
        if(base>v->length || (uint64_t)off>v->length-base)return MA_BAD_SEEK;
        f->cursor=base+(uint64_t)off;
    }
    return MA_SUCCESS;
}
static ma_result lx_range_tell(ma_vfs* fs,ma_vfs_file file,ma_int64* cursor) {
    lx_r_vfs* v=(lx_r_vfs*)fs;lx_r_file* f=(lx_r_file*)file;
    if(!f->streaming)return ma_vfs_tell((ma_vfs*)&v->disk,f->disk,cursor);
    *cursor=(ma_int64)f->cursor;
    return MA_SUCCESS;
}
static ma_result lx_range_info(ma_vfs* fs,ma_vfs_file file,ma_file_info* info) {
    lx_r_vfs* v=(lx_r_vfs*)fs;lx_r_file* f=(lx_r_file*)file;
    if(!f->streaming)return ma_vfs_info((ma_vfs*)&v->disk,f->disk,info);
    info->sizeInBytes=v->length;
    return MA_SUCCESS;
}
static ma_result lx_range_vfs_init(lx_r_vfs* v) {
    v->cb.onOpen=lx_range_open;v->cb.onOpenW=lx_range_openw;v->cb.onClose=lx_range_close;
    v->cb.onRead=lx_range_read;v->cb.onSeek=lx_range_seek;v->cb.onTell=lx_range_tell;v->cb.onInfo=lx_range_info;
    return ma_default_vfs_init(&v->disk,NULL);
}
