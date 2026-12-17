/* Win32-owned System Media Transport Controls. No keyboard hook, foreground activation,
   external queries, playback dependency, system setting edits or content-path disclosure. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <systemmediatransportcontrolsinterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <chrono>
#include <cstdint>
#include <memory>
#include <mutex>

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
