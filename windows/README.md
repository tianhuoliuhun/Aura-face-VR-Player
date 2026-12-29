# Aura Lens for Windows (Qt 6 / QML MVP)

桌面端无边框深色玻璃播放器原型，**与 Android Gradle 工程完全解耦**（不修改 `settings.gradle.kts`，不影响现有 Android CI）。

## 已包含能力
- **无边框沉浸窗口**：可拖拽顶栏、置顶/最小化/最大化/关闭、播放静置 2.2s 自动隐藏控件。
- **桌面原生交互**：拖入视频 / `.torrent` / 字幕、鼠标拖拽旋转 VR 视角、滚轮缩放 FOV（2D 模式下调音量）、快捷键 `Space` / `←` / `→` / `R` / `S` / `F` / `Ctrl+V`。
- **右侧 4-Tab 控制台抽屉**：投影（`2D/VR180/VR360/EAC/Fisheye` + `MONO/SBS/TAB`）、字幕（`TinyASR` + `tinylid`）、画质修复（`Off` / `BasicVSRMobile` / `PC Lada`）、传输（`http/magnet:/ed2k://`）。
- **最近播放历史**：`QSettings` 持久化。

## 本地构建步骤
1. 安装 **Qt 6.5+**（含 `Qt Quick`、`Qt Quick Controls 2`、`Qt Multimedia`，MSVC 2022 64-bit）：
   - 推荐 Qt Online Installer 或 `pip install aqtinstall`。
2. 配置并编译：
   ```powershell
   cd windows
   cmake -B build -G Ninja -DCMAKE_PREFIX_PATH="C:/Qt/6.8.2/msvc2022_64"
   cmake --build build --config Release
   ```
3. （可选）接入 **`libmpv`**（8K / HDR / AV1 / SMB / 直播）：
   - 准备 `mpv-dev` 头文件与 `mpv.lib` / `libmpv-2.dll`，加参数 `-DWITH_LIBMPV=ON` 重新配置即可。

## 后续核心复用路线
- **语音字幕**：将 `TinyASR` 编译为 `x86_64-pc-windows-msvc` 静态库，直接 C API 链接，复用 `tinyasr-models-v1` 的 38 个 `.tzf.gz` 与 `tinylid.bin.gz`。
- **画质修复**：链接 NCNN Vulkan（`basicvsr_mobile_v1_ncnn.zip`）或通过本地进程/HTTP 调用桌面 GPU `Lada (BasicVSR++)`。
