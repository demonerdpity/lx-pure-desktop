# 轻雪桌面 Kotlin 试验分支

Windows x64 可行性切片：从轻雪 Android 1.1.19 **复用**播放器、歌词、迷你播放器、队列、主题、队列导航及数据模型，宽窗口只把封面／歌词和控制区切成左右两列。在 760 px 和竖窗仍使用原排布。当前不是正式 Release；Windows 实测、安装器大小和内存样本见本分支 CI。歌单使用已验证的洛雪协议，Windows 快捷键采用 RegisterHotKey，不监听普通键盘。

本地音频桥基于 MIT-0 / Unlicense 的 miniaudio，精确源码版本见 native/vendor/SOURCE.txt，未随 Git 重复嵌入头文件。Windows 用 Visual C++ x64；JVM 封装用 Apache-2.0 选择下的 JNA。所有 CI 媒体、歌词、设备及网络地址都是测试数据。Linux 解码测试及 Windows GitHub Actions 的 null sink 不代表真实声卡、游戏前台或用户 Windows 性能。

- 在有 JDK 17、Gradle 8.9 的隔离 Windows 上：运行 tools/build-native-windows.ps1，然后 gradle packageExe。
- 本地 Linux 用 python3 tools/fetch-native-audio.py 下载并校验依赖，再执行 cc -std=c11 -O2 -fPIC -fvisibility=hidden -shared native/lxaudio.c -o build/native/liblxaudio.so -lm -ldl -pthread。
- 实际桌面入口烟测：gradle run "--args=--audio-smoke build/native/24-bit-fixture.flac"；截图：gradle run "--args=--render-preview build/windows-frames"。
- 试验无声 FLAC 可用 ffmpeg -f lavfi -i anullsrc=r=96000:cl=stereo -t 8 -c:a flac -sample_fmt s32 -metadata_header_padding -1 生成。仅在测试时使用，应用不携带音频。

### 自定义音源和音乐库（试验分支）

- 「设置 → 自定义音源」可导入手机导出的 JSON 音源包、单个 .js 文件、粘贴脚本或你明确输入的 HTTPS 链接，并兼容手机的选中音源包导出；示例使用的 .js 由 CI 临时生成，不会预装任何第三方音源。脚本及配置只保存在本机的加密资料区。
- 每次导入需指定你有权使用的 HTTPS 域名。独立 QuickJS-NG 运行时没有操作系统、文件、进程或直接网络接口，网络由限时、限量的代理处理；不访问局域网、IP 字面量或其他未授权域名，也不自动跟随跳转。分支上的合成源测试无需外部音乐服务或账号。使用 Windows 的 Unicode 音频路径。
- 已同步歌单中的曲目可直接播放；同等音质依序尝试已启用的音源，遇到请求或解码失败即试下一个，再按手机的音质等级降级。跨平台只尝试当前已经同步的同曲候选，匹配沿用手机的标题、歌手、版本和时长校验。支持经过验证分段响应的 HTTPS 音源优先边下边播；其他源仍先暂存并校验，避免截断的音频被当成成功。搜索覆盖本地和已同步库，支持按平台筛选、聚合去重；未接入手机的全网曲库搜索／发现及外部歌单分享链接。
- 音乐库复用手机四个集合卡片、曲目行和操作菜单；宽窗一排，小窗口及高 DPI 维持手机的两列。封面仅在用户明确授权的 HTTPS 域名下加载，有内存和尺寸上限。支持本地收藏、最近播放、恢复进度（启动不自动响）、通过授权音源离线保存后断网播放。本机文件、下载及配置不会写入同步服务。
- 「设置 → 同步」兼容官方洛雪同步 v2.1.2；本机私有音频不会上传，远程歌曲的稳定 ID、未知字段和服务端现有修改会尽量保留。不会使用全量写入替代增量。此前的 Avalonia 仓库主分支和安卓项目不受影响。

### 0.3.4 验证

Windows CI 按用户安装器打包；官方洛雪同步服务只在 CI 环回地址启动，使用合成资料。托盘占用按完整进程树采样，包含合成 QuickJS 音源与 24-bit FLAC 实际解码，不代表真实游戏、声卡或第三方音乐服务。公开 CI 产物不是正式 Release，没有使用正式签名。

- 本地音乐可选择一个文件夹扫描 WAV、FLAC、MP3；不扫描整个设备、不递归跟随链接。FLAC 支持读取内嵌歌名、歌手和专辑。
- [LRCLIB 在线歌词](https://lrclib.net/docs)可单独启用，默认关闭，仅查询正在在线播放的曲名、歌手、专辑和时长。仅接受匹配曲目的带时间戳歌词，不把手机原歌词平台或在线翻译宣称为已移植。本地及离线播放不请求该服务。

- 切歌会取消旧曲的下载请求、删除临时文件，不会排队等待旧音源超时。按需分段播放的缓存有严格上限，不自动跟随重定向；分段播放中断时也能在同一曲目的时间位置切换备用源。播放器资料损坏或无法解密时不会用空资料覆盖原文件。
