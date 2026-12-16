# 轻雪桌面 Kotlin 试验分支

Windows x64 可行性切片：从轻雪 Android 1.1.19 **复用**播放器、歌词、迷你播放器、队列、主题、队列导航及数据模型，宽窗口只把封面／歌词和控制区切成左右两列。在 760 px 和竖窗仍使用原排布。当前并非完整版，不是正式 Release；在线音源还未接入；Windows 实测见分支 CI。歌单使用已验证的洛雪协议，Windows 快捷键采用 RegisterHotKey，不监听普通键盘。

本地音频桥基于 MIT-0 / Unlicense 的 miniaudio，精确源码版本见 native/vendor/SOURCE.txt，未随 Git 重复嵌入头文件。Windows 用 Visual C++ x64；JVM 封装用 Apache-2.0 选择下的 JNA。所有 CI 媒体、歌词、设备及网络地址都是测试数据。Linux 解码测试及 Windows GitHub Actions 的 null sink 不代表真实声卡、游戏前台或用户 Windows 性能。

- 在有 JDK 17、Gradle 8.9 的隔离 Windows 上：运行 tools/build-native-windows.ps1，然后 gradle packageExe。
- 本地 Linux 用 python3 tools/fetch-native-audio.py 下载并校验依赖，再执行 cc -std=c11 -O2 -fPIC -fvisibility=hidden -shared native/lxaudio.c -o build/native/liblxaudio.so -lm -ldl -pthread。
- 实际桌面入口烟测：gradle run "--args=--audio-smoke build/native/24-bit-fixture.flac"；截图：gradle run "--args=--render-preview build/windows-frames"。
- 试验无声 FLAC 可用 ffmpeg -f lavfi -i anullsrc=r=96000:cl=stereo -t 8 -c:a flac -sample_fmt s32 -metadata_header_padding -1 生成。仅在测试时使用，应用不携带音频。
