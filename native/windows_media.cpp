/* Win32-owned System Media Transport Controls. No keyboard hook, foreground activation,
   external queries, playback dependency, system setting edits or content-path disclosure. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <objbase.h>
#include <shobjidl.h>
#include <dwmapi.h>
#include <systemmediatransportcontrolsinterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>

using namespace winrt;
using namespace Windows::Media;
#define LX_MEDIA extern "C" __declspec(dllexport)
using lx_media_action=void(__cdecl *)(int,std::int64_t);

enum class action {play=1,pause=2,prev=3,next=4,seek=5};
struct dispatch {
    std::mutex guard;
    lx_media_action sink=nullptr;
    void send(action item,std::int64_t value=0) {
        std::lock_guard hold(guard);
        if(sink)sink(static_cast<int>(item),value);
    }
    void invalidate() {
        std::lock_guard hold(guard);
        sink=nullptr;
    }
};

struct media_session {
    HWND owner;
    SystemMediaTransportControls controls{nullptr};
    std::shared_ptr<dispatch> receiver;
    event_token buttons{}, seek{};
    bool buttons_set=false, seek_set=false;

    explicit media_session(HWND hwnd,lx_media_action callback):
        owner(hwnd),receiver(std::make_shared<dispatch>()) {receiver->sink=callback;}

    ~media_session() noexcept {
        receiver->invalidate();
        try { if(controls && buttons_set)controls.ButtonPressed(buttons); } catch(...) {}
        try { if(controls && seek_set)controls.PlaybackPositionChangeRequested(seek); } catch(...) {}
        try {
            if(controls) {
                controls.PlaybackStatus(MediaPlaybackStatus::Closed);
                controls.DisplayUpdater().ClearAll();
                controls.IsEnabled(false);
            }
        } catch(...) {}
    }

    void open() {
        auto interop=get_activation_factory<SystemMediaTransportControls,ISystemMediaTransportControlsInterop>();
        check_hresult(interop->GetForWindow(owner,guid_of<SystemMediaTransportControls>(),put_abi(controls)));
        const auto safe=receiver;
        buttons=controls.ButtonPressed([safe](auto const&,auto const& args) {
            switch(args.Button()) {
                case SystemMediaTransportControlsButton::Play: safe->send(action::play);break;
                case SystemMediaTransportControlsButton::Pause: safe->send(action::pause);break;
                case SystemMediaTransportControlsButton::Previous: safe->send(action::prev);break;
                case SystemMediaTransportControlsButton::Next: safe->send(action::next);break;
                default: break;
            }
        });
        buttons_set=true;
        seek=controls.PlaybackPositionChangeRequested([safe](auto const&,auto const& args) {
            const auto ms=std::chrono::duration_cast<std::chrono::milliseconds>(args.RequestedPlaybackPosition()).count();
            if(ms>=0 && ms<=86400000)safe->send(action::seek,ms);
        });
        seek_set=true;
        controls.IsEnabled(false);
    }
};

static MediaPlaybackStatus status(int value) {
    switch(value) {
        case 1:return MediaPlaybackStatus::Paused;
        case 2:return MediaPlaybackStatus::Playing;
        case 3:return MediaPlaybackStatus::Changing;
        default:return MediaPlaybackStatus::Closed;
    }
}

LX_MEDIA int lx_media_open(HWND owner,lx_media_action receiver,media_session** out) noexcept {
    if(!owner || !receiver || !out || !IsWindow(owner))return E_INVALIDARG;
    *out=nullptr;
    bool apartment=false;
    try {
        init_apartment(apartment_type::multi_threaded);
        apartment=true;
        auto session=std::make_unique<media_session>(owner,receiver);
        session->open();
        *out=session.release();
        return S_OK;
    } catch(...) {
        int result=to_hresult().value;
        if(apartment)uninit_apartment();
        return result;
    }
}

LX_MEDIA int lx_media_update(media_session* session,int playing,int previous,int next,int metadata,
    const wchar_t* title,const wchar_t* artist) noexcept {
    if(!session || !title || !artist || playing<0 || playing>3)return E_INVALIDARG;
    try {
        const bool enabled=playing!=0;
        const auto& controls=session->controls;
        controls.IsEnabled(enabled);
        controls.IsPlayEnabled(enabled);
        controls.IsPauseEnabled(enabled);
        controls.IsPreviousEnabled(enabled && previous!=0);
        controls.IsNextEnabled(enabled && next!=0);
        if(metadata || !enabled) {
            const auto updater=controls.DisplayUpdater();
            if(enabled) {
                updater.Type(MediaPlaybackType::Music);
                const auto properties=updater.MusicProperties();
                properties.Title(title);
                properties.Artist(artist);
            } else updater.ClearAll();
            updater.Update();
        }
        controls.PlaybackStatus(status(playing));
        return S_OK;
    } catch(...) {return to_hresult().value;}
}

LX_MEDIA int lx_media_timeline(media_session* session,std::int64_t position,std::int64_t duration) noexcept {
    if(!session || position<0 || duration<=0 || position>duration || duration>86400000)return E_INVALIDARG;
    try {
        SystemMediaTransportControlsTimelineProperties timeline;
        timeline.StartTime(std::chrono::milliseconds(0));
        timeline.MinSeekTime(std::chrono::milliseconds(0));
        timeline.Position(std::chrono::milliseconds(position));
        timeline.EndTime(std::chrono::milliseconds(duration));
        timeline.MaxSeekTime(std::chrono::milliseconds(duration));
        session->controls.UpdateTimelineProperties(timeline);
        return S_OK;
    } catch(...) {return to_hresult().value;}
}

/* A smoke check not reachable through UI. It reads only this process's own registered
   session and does not inspect or control any other application's media. */
LX_MEDIA int lx_media_verify(media_session* session,int playing,const wchar_t* title) noexcept {
    if(!session || !title)return E_INVALIDARG;
    try {
        const auto& controls=session->controls;
        if(controls.IsEnabled()!=(playing!=0) || controls.PlaybackStatus()!=status(playing))return E_FAIL;
        if(playing!=0 && controls.DisplayUpdater().MusicProperties().Title()!=hstring(title))return E_FAIL;
        return S_OK;
    } catch(...) {return to_hresult().value;}
}

LX_MEDIA void lx_media_close(media_session* session) noexcept {
    if(!session)return;
    delete session;
    uninit_apartment();
}

/* Window chrome and native file/folder dialogs. Errors are reported as return values;
   unsupported DWM attributes on older Windows versions are ignored. */
LX_MEDIA int lx_set_window_chrome(void* hwndPtr,int darkMode,int roundCorners) noexcept {
    if(!hwndPtr)return -1;
    const HWND hwnd=static_cast<HWND>(hwndPtr);
    if(!IsWindow(hwnd))return -1;
    const BOOL dark=darkMode!=0;
    DwmSetWindowAttribute(hwnd,20,&dark,sizeof(dark));
    const int corner=roundCorners?2:1;
    DwmSetWindowAttribute(hwnd,33,&corner,sizeof(corner));
    const DWORD border=darkMode!=0?0x00362824u:0x00ECE2DCu;
    DwmSetWindowAttribute(hwnd,34,&border,sizeof(border));
    return 0;
}

namespace {
template<class T> struct com_ref {
    T* p=nullptr;
    ~com_ref() {if(p)p->Release();}
    T** out() {return &p;}
    T* operator->() const {return p;}
    explicit operator bool() const {return p!=nullptr;}
};
struct task_wstr {
    wchar_t* p=nullptr;
    ~task_wstr() {if(p)CoTaskMemFree(p);}
    wchar_t** out() {return &p;}
};
struct sta_scope {
    bool active=false;
    bool ok=true;
    sta_scope() {
        const HRESULT hr=CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED|COINIT_DISABLE_OLE1DDE);
        if(SUCCEEDED(hr))active=true;
        else if(hr!=RPC_E_CHANGED_MODE)ok=false;
    }
    ~sta_scope() {if(active)CoUninitialize();}
};
bool write_output(const std::wstring& text,wchar_t* outBuf,int outCap) {
    if(!outBuf || outCap<=0)return false;
    if(text.size()+1>static_cast<size_t>(outCap))return false;
    std::memcpy(outBuf,text.c_str(),(text.size()+1)*sizeof(wchar_t));
    return true;
}
template<class Dialog> bool prepare_dialog(Dialog* dialog,const wchar_t* title,
    const wchar_t* filterName,const wchar_t* filterSpec,FILEOPENDIALOGOPTIONS flags) {
    FILEOPENDIALOGOPTIONS options{};
    if(FAILED(dialog->GetOptions(&options)))return false;
    if(FAILED(dialog->SetOptions(options|flags)))return false;
    if(title && title[0] && FAILED(dialog->SetTitle(title)))return false;
    if(filterName && filterSpec && filterName[0] && filterSpec[0]) {
        COMDLG_FILTERSPEC spec{filterName,filterSpec};
        if(FAILED(dialog->SetFileTypes(1,&spec)))return false;
    }
    return true;
}
int show_cancellable(IFileDialog* dialog,HWND owner) {
    const HRESULT hr=dialog->Show(owner);
    if(SUCCEEDED(hr))return 1;
    if(hr==HRESULT_FROM_WIN32(ERROR_CANCELLED))return 0;
    return -1;
}
int shell_item_path(IShellItem* item,std::wstring& out) {
    if(!item)return -1;
    task_wstr path;
    if(FAILED(item->GetDisplayName(SIGDN_FILESYSPATH,path.out())) || !path.p)return -1;
    out=path.p;
    return 0;
}
}

LX_MEDIA int lx_dialog_open_files(void* ownerHwnd,const wchar_t* title,const wchar_t* filterName,
    const wchar_t* filterSpec,int multiSelect,wchar_t* outBuf,int outCap) noexcept {
    if(!outBuf || outCap<=0)return -1;
    sta_scope com;
    if(!com.ok)return -1;
    com_ref<IFileOpenDialog> dialog;
    if(FAILED(CoCreateInstance(CLSID_FileOpenDialog,nullptr,CLSCTX_INPROC_SERVER,
        IID_PPV_ARGS(dialog.out()))) || !dialog)return -1;
    FILEOPENDIALOGOPTIONS flags=FOS_FORCEFILESYSTEM|FOS_FILEMUSTEXIST;
    if(multiSelect)flags|=FOS_ALLOWMULTISELECT;
    if(!prepare_dialog(dialog.p,title,filterName,filterSpec,flags))return -1;
    const int shown=show_cancellable(dialog.p,static_cast<HWND>(ownerHwnd));
    if(shown<=0)return shown;
    com_ref<IShellItemArray> results;
    if(FAILED(dialog->GetResults(results.out())) || !results)return -1;
    DWORD count=0;
    if(FAILED(results->GetCount(&count)) || count==0)return -1;
    std::wstring joined;
    for(DWORD i=0;i<count;i++) {
        com_ref<IShellItem> item;
        if(FAILED(results->GetItemAt(i,item.out())) || !item)return -1;
        std::wstring path;
        if(shell_item_path(item.p,path)!=0)return -1;
        if(i)joined+=L'\n';
        joined+=path;
    }
    if(!write_output(joined,outBuf,outCap))return -1;
    return static_cast<int>(count);
}

LX_MEDIA int lx_dialog_pick_folder(void* ownerHwnd,const wchar_t* title,
    wchar_t* outBuf,int outCap) noexcept {
    if(!outBuf || outCap<=0)return -1;
    sta_scope com;
    if(!com.ok)return -1;
    com_ref<IFileOpenDialog> dialog;
    if(FAILED(CoCreateInstance(CLSID_FileOpenDialog,nullptr,CLSCTX_INPROC_SERVER,
        IID_PPV_ARGS(dialog.out()))) || !dialog)return -1;
    if(!prepare_dialog(dialog.p,title,nullptr,nullptr,FOS_PICKFOLDERS|FOS_FORCEFILESYSTEM|FOS_PATHMUSTEXIST))return -1;
    const int shown=show_cancellable(dialog.p,static_cast<HWND>(ownerHwnd));
    if(shown<=0)return shown;
    com_ref<IShellItem> result;
    if(FAILED(dialog->GetResult(result.out())) || !result)return -1;
    std::wstring path;
    if(shell_item_path(result.p,path)!=0)return -1;
    return write_output(path,outBuf,outCap)?1:-1;
}

LX_MEDIA int lx_dialog_save_file(void* ownerHwnd,const wchar_t* title,const wchar_t* defaultName,
    const wchar_t* filterName,const wchar_t* filterSpec,wchar_t* outBuf,int outCap) noexcept {
    if(!outBuf || outCap<=0)return -1;
    sta_scope com;
    if(!com.ok)return -1;
    com_ref<IFileSaveDialog> dialog;
    if(FAILED(CoCreateInstance(CLSID_FileSaveDialog,nullptr,CLSCTX_INPROC_SERVER,
        IID_PPV_ARGS(dialog.out()))) || !dialog)return -1;
    if(!prepare_dialog(dialog.p,title,filterName,filterSpec,FOS_FORCEFILESYSTEM|FOS_OVERWRITEPROMPT))return -1;
    if(defaultName && defaultName[0] && FAILED(dialog->SetFileName(defaultName)))return -1;
    const int shown=show_cancellable(dialog.p,static_cast<HWND>(ownerHwnd));
    if(shown<=0)return shown;
    com_ref<IShellItem> result;
    if(FAILED(dialog->GetResult(result.out())) || !result)return -1;
    std::wstring path;
    if(shell_item_path(result.p,path)!=0)return -1;
    return write_output(path,outBuf,outCap)?1:-1;
}

extern "C" __declspec(dllexport) int lx_trim_working_set() {
    return SetProcessWorkingSetSize(GetCurrentProcess(), (SIZE_T)-1, (SIZE_T)-1) ? 1 : 0;
}
