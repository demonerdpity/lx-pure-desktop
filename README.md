# 轻雪桌面 · LX Pure Desk

面向 Windows x64 的独立轻雪音乐客户端。借鉴新版轻雪的深色、清蓝色和简洁交互，按电脑重新设计：左侧音乐库与歌单、中间可搜索的歌曲表格、底部播放条。不使用 Electron、WebView 或旧洛雪桌面项目代码，不自带音源。

## 安装

1. Windows 11 x64 上若未安装运行时，先安装微软官方 [.NET 10 Desktop Runtime x64](https://dotnet.microsoft.com/download/dotnet/10.0)。选择 **Desktop Runtime**，不是 ASP.NET Core Runtime 或 SDK。
2. 用 **lx-pure-desk-0.1.0-windows-x64-setup.exe** 安装。安装到当前用户目录，不需要管理员权限。此构建没有 Authenticode 签名，请核对发行页的 SHA-256；不需要关闭系统防护。
3. 打开「轻雪桌面」。用「导入音频」播放自己的文件，或用「添加链接」添加有权使用的 HTTPS 音频。双击播放，右键可收藏、加入歌单、绑定自己的音频或调整歌曲顺序。

## 洛雪同步

「设置 → 同步」填 HTTPS 地址和连接码，点一次「连接并同步」，远端歌单和收藏直接进入音乐库。前台和托盘均可收发改动；断线期间的新增、增删、改名和排序先记录，重连补传。不会发全量覆盖，不会上传音频文件、音源脚本或本地路径。遇到有歧义的离线删除、改名、排序冲突时保留服务器版本，可在「设置」跳过冲突。本机播放记录和偏好不跟随同步。

与 [官方洛雪同步服务 v2.1.2](https://github.com/lyswhut/lx-music-sync-server/tree/d47aca4284a7c4d9ef755df1f44fb0b0a5b2af36) 联测。同步信任系统 TLS；连接码仅在配对使用，设备凭证由 Windows DPAPI 加密。

## 音源、快捷键和游戏时使用

- 在「设置 → 音源与播放」导入你有权使用的 LX JavaScript 脚本或手机版导出的音源 JSON 包，单独批准每个脚本及音频链接可访问的公网 HTTPS 域名。批量导入的新源默认停用，授权后再启用。可启用、停用、调整优先级，脚本由 Windows DPAPI 加密保存。
- 先尝试本地文件或绑定的音频，其次按优先级尝试支持原平台的音源；首选能播就不会访问别的源。失败时可按音质回退并切换其它音源；跨平台搜索要求你导入的授权脚本实现 musicSearch，并通过歌名、歌手及双方都有长度时的时长核对。
- 可分别设置全局上一首、播放／暂停和下一首，例如 Ctrl+Alt+J。默认留空，避免抢占普通游戏键；注册组合键发生冲突会提示，不替换成功注册的原设置。最小化到托盘可继续播放和同步；隐藏界面即停止进度条计时，不抢游戏焦点。
- 没有键盘低层钩子、游戏注入、叠加层、浏览器内核、预装音源或后台音源轮询。Windows 真实空闲、播放和托盘时的内存、CPU、解码和全局热键效果要在 Windows 运行时测量，Linux 云端交叉编译不会测得这些数据。

## 兼容范围

首版实现播放、收藏、歌单、最近播放、音乐库搜索、自备音频、音量与进度、顺序／单曲／列表／随机播放、双向歌单同步、常用 LX 接口的沙盒脚本和自动回退。并非完整复刻手机版：未包含内置发现内容、歌词、批量离线下载或所有旧脚本的兼容性。脚本没有 Node、任意本机文件或浏览器环境，也不会绕过登录／DRM。直接 HTTPS 音频先写有上限的磁盘临时文件，大文件启动可能慢；解码依赖 Windows 系统媒体能力。

## 构建与联测

需要 [.NET SDK 10.0.405](https://dotnet.microsoft.com/download/dotnet/10.0) 或同一支持线修订版。可在 Windows 或 Linux 构建；Linux 使用官方 EnableWindowsTargeting。

    dotnet run --project tests/LxDesk.Tests/LxDesk.Tests.csproj -c Release
    dotnet publish src/LxDesk.Windows/LxDesk.Windows.csproj -c Release -r win-x64 --self-contained false

真实双端验证：单独检出官方 v2.1.2 后按其文档构建，在本目录运行 tools/run-sync-fixture.sh 加官方服务 checkout 的绝对路径。测试只监听 localhost、只用临时假数据，不能指向真实部署。构建 NSIS 安装器见 installer/lx-pure-desk.nsi。卸载只删除安装文件，不删除用户数据或音频。参见[许可及署名](docs/third-party.md)。
