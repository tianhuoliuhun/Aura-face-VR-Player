# 功能详解 / Features

> 📖 本文是 [README](../README.md) 的拆分文档之一。返回主文档请点上面的链接。


各功能的完整说明。总览与快速上手见 README。

---

## 🥽 VR 播放能力 / VR Playback
- 多投影模式：标准平面 / 鱼眼 / 360° 球面 / 180° 穹幕，一键切换；普通 **2D 平面视频**（MP4 / MKV 等）开箱即播，同样走完整链路（美颜 / LUT / 字幕与 ASR / 画质增强）
  - Projection modes: Standard / Fisheye / 360° Sphere / 180° Dome; plain **2D videos** (MP4 / MKV etc.) play out of the box with the full pipeline (beauty / LUT / subtitles & ASR / enhancement)
- 3D 立体支持：Side-by-Side（左右）与 Top-and-Bottom（上下）3D 视频
  - 3D stereo: Side-by-Side and Top-and-Bottom formats
- 体感操控：陀螺仪视角跟随，支持手动偏移、重置视角中心
  - Gyro control: head-tracking view, manual offset, recenter
- 陀螺仪朝向模式：**手持横屏** / **VR 眼镜平放**两种轴向映射；另提供「反转陀螺仪转向」开关适配个别机型（v125）
  - Gyro orientation: handheld landscape / VR-box modes, plus a direction-inversion toggle (v125)
- 8K 硬解实验（默认关闭，设置内按需开启）：SPS level 适配、强制硬解选择器、分辨率头欺骗、缩小输出缓冲、补充解码参数注入、硬解失败自动切软解
  - Experimental 8K decoding (off by default): SPS level patch, forced hardware selector, resolution spoofing, downscaled output, codec param injection, auto software fallback
- **系统编解码能力检测**（设置 → 实验性功能，v2.6.12）：点「开始检测」才扫描，列出每个编解码器的硬/软标记、**实测最大分辨率与对应帧率**、标称上限、码率范围、profile、secure/adaptive/tunneled、最大实例数；并给出 EXO / IJK / MPV 三内核的容器支持对照，可一键复制纯文本报告
  - **System codec capability probe** (Settings → Experimental, v2.6.12): scans only on tap; per-codec hard/soft tag, **measured max resolution and frame rate for that tier**, nominal limit, bitrate, profile, secure/adaptive/tunneled, max instances, plus an EXO / IJK / MPV container-support matrix and one-tap plain-text report
- 触控交互：单指拖曳查看、双指缩放、捏合旋转，UI 误操作 2 秒自动隐藏
  - Touch: drag to look around, pinch to zoom, UI auto-hides after 2s idle
- 曲面沉浸：圆柱面曲率可调，双中心变形（Warp Dual Center）优化
  - Immersive: adjustable cylinder curvature, dual-center warp distortion
- **Telegram `TinyASR` INT4 离线语音字幕（v3.0.0 正式主推）**：内置 `libtinyasr_jni.so`（strip 后仅 **`889.5 KB`**，零第三方依赖，`GPL-3.0-or-later`）；**38 个 `.tzf.gz` 语言包 100% 覆盖 75 种语言**（已全量镜像至 `tinyasr-models-v1` Release），支持 `64 KB` 缓冲解压、`Range` 断点续传、取消、实时 `MB/s`、**点击即时热切换**与大核绑定（`beam = 1` + `0.25s` 尾静音填充）；旧 `Sherpa-ONNX` 模型与选项已在 UI 暂下线并在启动时自动清理手机端旧残留权重（`sherpa_models/`、`vosk_models/`、`lada_v4_fast.ncnn.*`）。
  - **Telegram `TinyASR` INT4 offline ASR (v3.0.0 primary engine)**: **`889.5 KB`** stripped `libtinyasr_jni.so` (zero 3rd-party deps, `GPL-3.0-or-later`), **38 packs covering all 75 languages** mirrored on `tinyasr-models-v1` with `64 KB` buffered gunzip, `Range` resume, cancel, live `MB/s`, **instant hot-switch**, and big-core pinning; legacy `Sherpa-ONNX` UI is shelved and legacy device caches are auto-cleaned on startup.
- **端侧 NCNN Vulkan 色块画质修复（v3.0.1 默认管线，位于美颜栏）**：针对低码率视频压缩色块与块效应的优化，实时柔化边缘锯齿（已移除旧「修复强度」滑块与旧 GLSL 去块强度）；可选按需下载新一代 **`YOLO11n-seg 640`** 检测（`SM8750 / Adreno 830` 实测 `18.49 ms / 54.1 fps`）+ **`LiteRestoreNetV2 256`** 单帧修复（`2.71 MiB` zip，实测 `21.15 ms / 47.3 fps`），托管于 `mosaic-detect-ncnn-v1`；老的动漫 `censor_v1_n` 与 `lada_v4_fast 320` 已下线。
  - **On-device NCNN Vulkan deblocking restoration (v3.0.1 default, in Beauty panel)**: optimization for compression macroblocking artifacts in low-bitrate video (legacy restoration level slider & GLSL `uMosaicSoften` removed), with optional on-demand **`YOLO11n-seg 640`** (`18.49 ms / 54.1 fps` on `SM8750 / Adreno 830`) + **`LiteRestoreNetV2 256`** (`2.71 MiB` zip, `21.15 ms / 47.3 fps`) downloaded from `mosaic-detect-ncnn-v1`; legacy anime/`320` models retired.
- **纯端侧 `ed2k://` 边下边播与增长中本地文件续读（v3.2.0）**：内置纯 Java 异步 NIO `:jed2k` 子模块（`Apache-2.0`，零 `.so`）实现 `ed2k://` 链接解析、外部跳转与 `Intent.createChooser`、`s=` 直链播放与 `127.0.0.1` HTTP Range 边下边播（受 `-PplayStore=true` 控制）；同时新增 `GrowingFileDataSource` 支持对外部下载器正在写入的 `.part/.downloading` 等本地视频自动续读。
  - **Pure-Java `ed2k://` streaming & growing local file tail-reading (v3.2.0)**: vendored `:jed2k` (`Apache-2.0`, zero native libs) for `ed2k://` parsing, deep-link handoff, `s=` direct playback, and local Range streaming (gated by `-PplayStore=true`), plus `GrowingFileDataSource` for continuous playback of actively downloading local files.
- **3 帧双向色块修复与 TinyASR 单一 VAD + 自动语言路由（v3.2.1）**：升级 `BasicVSRMobile 256`（NCNN FP16，`2.38 MB`，`Apache-2.0`，10 通道 `[prev, curr, next, mask]`）替换旧版单帧 `v1_b24`；TinyASR 接入 `StreamingSegmentRecognizer` 彻底消除双重 Silero VAD，并新增 `tinylid` 自动语言路由（按需下载 `3.70 MiB` + 5 国语言开关）。
  - **3-frame bidirectional deblocking & single-VAD TinyASR + auto language routing (v3.2.1)**: upgraded restorer to `BasicVSRMobile 256` (NCNN FP16, `2.38 MB`, `Apache-2.0`, 10ch `[prev, curr, next, mask]`), bypassed outer `sherpa-onnx` Silero VAD for TinyASR, and added `tinylid` auto language routing (`3.70 MiB` on-demand + 5-locale toggle).
- **纯端侧磁力链接（`magnet:`）边下边播（v3.1.0，受 `-PplayStore=true` 开关控制）**：在现有 URL 播放弹窗直接粘贴 `magnet:?xt=...` 即可起播；基于 `libtorrent4j 2.1.0-39`（`arm64-v8a`）与本地 `127.0.0.1` HTTP/1.1 `Range (206)` 代理，支持 **多文件选择弹窗与播放中秒切选集、内嵌 `.srt/.ass/.ssa/.vtt` 字幕自动挂载、播放中实时速率/进度/节点胶囊、智能 Seek 清理旧 Deadline 防抢带宽、公共 Tracker 兜底加速、磁盘可用空间检测与退出自动清理缓存**。
  - **On-device `magnet:` streaming (v3.1.0, gated by `-PplayStore=true`)**: paste `magnet:?xt=...` directly in the URL play dialog; powered by `libtorrent4j 2.1.0-39` (`arm64-v8a`) and a local `127.0.0.1` HTTP/1.1 `Range (206)` proxy with **multi-file picker & in-player hot-switch, auto-subtitle mounting, live speed/progress/peers pill, smart seek deadline clearing, fallback public trackers, free-space guard, and auto-clean cache on exit**.
- **竖屏设置弹窗双 Tab 布局（v3.0.1）**：竖屏下由双列改为单列全宽 + 顶部双 Tab（**常规与字幕** / **美颜与调色**），收紧边距并各自保留独立滚动位置；横屏保持双列不变。
  - **Portrait tabbed settings dialog (v3.0.1)**: switches portrait mode to a full-width single column with a 2-tab switcher (**General** / **Beauty & Color**), tighter padding, and independent scroll states; landscape keeps dual columns.
- **【实验功能 · 暂已注释下线】裸眼 VR180 双目 → 单目主观视角 + 3D 视差（v2.8.21–v2.8.22）**：`v2.8.21` 引入零 8K 拷贝 `OES` 管线（AD-Census + PatchMatch + 2-Ring 联合双边 + 主导眼合成），`v2.8.22` 补齐零重影合成、5-tap 保直线低通场、稳态 3-tap 轮询提速约 35%～40%、3D LUT 兼容、`roll + yaw` 复合陀螺仪驱动、`parallaxGain`（`0.5x–3.5x`）滑块与视差热力图调试开关；**当前 UI 与运行时入口已暂注释下线**，待后续重做再启用。
  - **[Experimental · Temporarily Shelved] VR180 Stereo-to-Mono Center View + 3D Parallax (v2.8.21–v2.8.22)**: introduced the zero-8K-copy OES AD-Census + PatchMatch pipeline in `v2.8.21` and overhauled it in `v2.8.22` (zero-ghosting dominant-eye synthesis, 5-tap straight-line low-pass field, staggered 3-tap ME sweep, 3D LUT, `roll + yaw` gyro, `parallaxGain` slider, heatmap debug); **UI and runtime hooks are currently commented out** pending future rework.
- **Cardboard 40×40 光学网格与双目畸变精准化（v2.8.20）**：分屏 VR 开启反畸变时以标准 `40×40` 双目光学网格替代 4 顶点 Quad 扭曲，按物理纵横比计算校准后的 Brown-Conrady 参数（Box / Cardboard v2 / v1），结合瞳距 `vrIpdOffsetRatio` 对称偏移光轴中心，附带轻量径向色差补偿、抗锯齿越界黑边裁切与光学暗角，统一覆盖 2D / 180° / 360° / EAC / Dome / 鱼眼 / SBS / TAB 全模式。
  - **Cardboard 40×40 optical distortion mesh (v2.8.20)**: calibrated Brown-Conrady distortion in aspect-corrected space with IPD-linked optical centers, radial CA compensation, anti-aliased border clipping, and vignette across all projection modes.
- **陀螺仪自由上下 + 水平线归中修复（v2.8.20）**：统一按实际屏幕旋转映射设备轴（兼容 `targetSdk 37` 多向旋转），将 Android 世界坐标 `(East, North, Up)` 转换至 OpenGL `(Right, Up, Back)`；重定位同时归中偏航（Yaw）与仰俯（Pitch，支持躺姿/仰视自由归中），并锁定 `Roll = 0` 保证地平线始终严格水平。
  - **Gyro pitch+horizon recenter fix (v2.8.20)**: display-rotation-aware remapping (`targetSdk 37`), Android-to-GL world conversion, and yaw+pitch recentering with zero roll tilt.
- **GitHub 应用内检测更新与 Google Play 合规开关（v2.8.20）**：设置「关于」内置 `GitHubUpdateChecker` 版本检查弹窗（可直跳最新 Release APK 下载）；支持通过 `-PplayStore=true` 构建参数一键屏蔽 GitHub 应用内更新与网页直链嗅探入口。
  - **GitHub update checker & Play compliance switch (v2.8.20)**: in-app update check dialog in Settings → About, plus `-PplayStore=true` build flag to disable self-update and web-sniffer entry points.
- **容器与格式兼容（v2.1.241 起，v2.1.242 全量补齐，v2.1.243 修正归属）**：WMV / ASF、RM / RMVB、ISO 镜像等「非常规」片源
  - **全量白名单**（按实测各内核真实能力分类，单一入口 `MediaFormats.kt`）：
    - 双内核通用：`mp4 / m4v / mov / 3gp / 3g2 / f4v / mkv / webm / flv / ts / m2ts / mts /
      mpg / mpeg / m1v / m2v / vob / dat / ogv / wtv`
    - **仅 EXO 可开**（IJK 的 FFmpeg 是裁剪版，无 avi/ogg 解复用器，送到 IJK 必然失败）：
      `avi / divx / ogv / ogg`
    - **仅 MPV 可开**（v2.1.243 更正 —— 原先 v2.1.242 标为「必须走 IJK」，但实测 **IJK 三条
      解码路径对 WMV/RM 全部无解**，详见下方）：`wmv / asf / wmvhd`、
      `rm / rmvb / ra / ram / rmhd`、`iso`
  - ⚠️ **v2.1.243 关键更正（IJK 解不了 WMV/RM 的实证）**：早期版本认为 WMV 交给 IJK 即可，
    但对 `libijkplayer.so` 做符号表 + 编译横幅侦察后确认 **IJK 物理上无法解 WMV/VC-1/RM**：
    (a) 软解器被 `--disable-decoders --enable-decoder=...` 白名单裁掉，**没有 wmv2/wmav2/vc1**；
    (b) `--disable-hwaccels` 在编译期关掉了所有硬解器；
    (c) IJK 自研的 MediaCodec 通道符号虽全，但 **codec→MIME 映射表只 12 项，没有 `video/x-ms-wmv`**，
    且该表编译进 so 无法运行时扩展。因此 **WMV / RM 必须交给 MPV 内核**（FFmpeg 全量构建）
  - **内核自动路由**：打开上述「仅 MPV 可开」的片源时，即使当前选的是 EXO / IJK / 系统解码，
    也会**本次自动改用 MPV 内核**播放，并弹出提示 —— 用户设置不会被改写
    （下次播普通 MP4 仍走原内核）。反向保护：`avi/ogv/ogg` 等多内核可开的格式**永不**被路由到 IJK
  - **MPV 内核已内置**（v2.1.243 起）：MPV 的 native 库直接打进 APK，**无需下载**即可使用；
    设置 → 解码内核里可正常看到 MPV 选项。IJK 播放失败时也会**自动降级到 MPV**（若该格式属仅 MPV 可开）
  - **MPV 兼容渲染**（v2.1.244 起）：WMV/ASF/RM/RMVB 这类老格式在现代 Android 上通常**没有硬件解码器**，
    而默认的视频输出通路（`mediacodec_embed`）**只接受硬件帧**、不支持软解 —— 会表现为"播放失败"。
    因此打开这些格式时，MPV 会**自动采用兼容渲染**（`vo=gpu`，软解硬解都能出画）；
    其它格式仍走零拷贝直出（性能最优）。此过程全自动，无需设置
  - **播完/出错的准确区分**（v2.1.245 起）：MPV 的"播放结束"事件**正常播完和出错都会发**，
    必须靠事件自带的 `reason` 字段区分（`eof` = 播完 / `error` = 出错 / `stop`、`quit` = 主动停止）。
    v2.1.244 曾用 `eof-reached` 属性判断，实测该属性在事件回调时刻恒为 false，
    导致**正常播完被误判成"非正常结束"→ 触发回退**（表现为"能正常播放、但一播完就跳回 EXO"）
  - **打不开的文件不再静默黑屏**（v2.1.245 起）：MPV 打不开文件时**不会发出任何"已加载"通知**，
    原先表现为**一直黑屏、无任何提示**。现在会在 15 秒后判定为失败并给出提示、自动回退到其它内核
  - **选择器补全**：点顶部「+」会先问「相册」还是「任意文件」。相册入口按 `video/*` 过滤，
    **列不出 WMV / ISO**，此时请选「任意文件」
  - **ISO 能力边界**：只支持**未加密的数据镜像**（UDF / ISO9660）。DVD-Video（`VIDEO_TS`）
    与蓝光（`BDMV`）**不支持直接播放** —— 应用会读镜像头部自动判定并给出明确提示
    （而不是黑屏或播到花絮），请先用工具提取其中的 VOB / M2TS
  - **SMB 上的 WMV 无解**：WMV 需要 MPV 内核，而 MPV 内核不支持 `smb://` 协议，
    因此 SMB 共享里的 WMV 会提前提示「请先下载到本地」
  - **Format compatibility (v2.1.241; full list v2.1.242; routing corrected in v2.1.243)**: every
    container the app can open is declared once in `MediaFormats.kt`, split by **measured** kernel
    capability — dual-engine common formats, **EXO-only** containers (`avi/divx/ogv/ogg`; the
    trimmed FFmpeg inside IJK has no AVI/Ogg demuxer), and **MPV-only** containers
    (`wmv/asf`, `rm/rmvb`, `iso`) which are **auto-routed** to the MPV kernel for that playback
    without rewriting the user's decoder setting. v2.1.243 corrects an earlier assumption: IJK
    **cannot** decode WMV/RM at all (its software decoders, hardware accelerators and the 12-entry
    codec→MIME map of its MediaCodec path all lack WMV/VC-1), so MPV — now **bundled inside the
    APK**, no download needed — is the only kernel that can. The "+" button asks whether to pick
    from the **gallery** (filtered to `video/*`, so WMV/ISO will not show) or **any file**. ISO
    support covers **unencrypted data images** (UDF / ISO9660) only; DVD-Video and Blu-ray
    structures are detected from the image header and rejected with a clear message instead of
    going black.

## ⚡ 画质增强 / Video Enhancement（v2.0.206 起）
- **MEMC 运动补偿插帧**：在相邻两帧之间生成中间帧，让运动更顺滑
  - 目标帧率 **48 / 60 / 72 / 90 / 120** 可选
  - 运动估计（3 步菱形搜索 + ±1 精修）+ 双向运动补偿 + 遮挡检测（遮挡处退化为线性混合，宁可糊也不撕裂）
  - **场景切换自动跳过插帧**（1×1 帧差检测），避免两个场景叠加的鬼影；相位由**时间**驱动，渲染循环与源帧率不同步时也不抖动
  - **Motion-compensated frame interpolation**: target 48 / 60 / 72 / 90 / 120 fps; block-matching ME + bidirectional MC with occlusion handling; automatic scene-cut skip via a 1×1 frame-diff read-back; time-driven phase so it never jitters when the render loop is out of sync with the source frame rate
- **FSR 超分**：EASU（边缘自适应上采样）+ RCAS（对比度自适应锐化）
  - **默认规则**：源 >1440p 不启用；=1080p → 1440p；其余 → 1080p（另加保护：目标不高于源时不启用，避免降画质）
  - **自定义规则**：720p / 1080p / 1440p / 2160p / 3840p / 4320p 六档，**完全接管**默认规则
  - 档位语义为「目标高度」，宽度按**源宽高比**推导 → 非 16:9 片源不会变形；目标超出 GPU 纹理上限时自动降级为不超分（防静默黑屏）
  - **FSR upscaling**: EASU + RCAS. The default rule disables upscaling above 1440p, maps 1080p → 1440p and everything else → 1080p (plus a guard that refuses targets not higher than the source); a custom rule **fully overrides** it with 720p / 1080p / 1440p / 2160p / 3840p / 4320p. Tiers define a target *height* and the width derives from the source aspect ratio, so non-16:9 footage is never stretched; targets beyond `GL_MAX_TEXTURE_SIZE` degrade to a no-op rather than going silently black
- 管线顺序 **MEMC → 超分**（时间域在前、空间域在后：ME 成本 ∝ 像素数 × 半径²，先超分再估运动会贵 16 倍，且会去匹配超分生成的假细节）
  - Pipeline order is **MEMC then upscaling** — temporal before spatial (motion estimation costs scale with pixel count × radius², so upscaling first would be ~16× more expensive and would match against detail that was synthesised rather than captured)
- ⚠️ 两者**仅在视频播放时生效**；图片 / 全景浏览模式下开关打开也不参与
  - Both only apply during **video playback**; the toggles stay inert in image / panoramic browsing
- 📖 **完整规则口径、实现细节、性能与已知限制见 [`docs/VIDEO_ENHANCE_MEMC_FSR.md`](VIDEO_ENHANCE_MEMC_FSR.md)**
  - Full rule semantics, implementation notes, performance and limitations: [`docs/VIDEO_ENHANCE_MEMC_FSR.md`](VIDEO_ENHANCE_MEMC_FSR.md)

## ✨ 实时 AI 美颜 / Real-time AI Beauty（GLES 着色器）
- 通用美颜：磨皮（双边滤波）、美白、亮度/对比度微调——2D/3D 模式均生效
  - General beauty: skin smoothing (bilateral filter), whitening, brightness/contrast — works in 2D/3D
- 2D 人像精修（MediaPipe **478 点**面部关键点）：瘦脸、大眼、去黑眼圈、鼻梁塑形、嘴型调整、牙齿美白、口红、腮红、眉毛
  - 2D portrait retouch (MediaPipe **478** face landmarks): face slimming, big eyes, dark-circle removal, nose shaping, mouth adjust, teeth whitening, lipstick, blush, eyebrows
- 美颜预设：自然 / 淡妆 / 浓妆 / 自定义（**已持久化**，切语言也不会失配），支持对比原图（一键关美颜）
  - Presets: Natural / Light / Heavy / Custom (persisted); one-tap before/after compare
- **跟踪一致性修复（v2.0.156）**：人脸坐标会先由「采样窗口」换算回**整幅画面**再驱动妆容与变形（此前直接混用两套坐标 —— 脸一偏离画面中心，口红/腮红/大眼/瘦脸就会整体跑偏）；分屏 VR 下也持续跟踪；**只在开启依赖人脸的效果时才做检测**（只用磨皮或美白不再白付开销），采样缓冲与数组均已复用
  - Landmark coordinates are now mapped from the sampling window back to full-frame space before driving cosmetics and warping (the two spaces used to be mixed, which made cosmetics drift as soon as the face left the centre); tracking also runs in split-screen VR, sampling only happens when a face-dependent effect is enabled, and the sampling buffers/arrays are reused
- **双引擎可切换（v2.0.160 起）**：默认「GLSL 内置」纯着色器管线，低功耗、零额外库体积；另有「GPUPixel」可选引擎（预编译 AAR，含 Mars-Face 人脸关键点，端上 GPU 后处理），2D 覆盖整个视频画面、VR / 全景覆盖整个物理屏幕，并可独立开关「VR 下是否启用」
  - **Dual switchable engines (since v2.0.160)**: default "Built-in GLSL" pure-shader pipeline — low power, zero extra libs; plus an optional "GPUPixel" engine (prebuilt AAR with Mars-Face landmarks, on-device GPU post-processing). Its coverage spans the whole video frame in 2D and the entire physical screen in VR / panoramic, with an independent "enable in VR" toggle

## 🎨 3D LUT 电影调色 / LUT Color Grading
> ✅ **v1.0.117 起已生效**（修复 `.cube` 关键字解析后链路打通）
> Working since v1.0.117 — earlier versions parsed `LUT_3D_SIZE` incorrectly and failed silently.
- 36 款内置 LUT，按用途分为两组平铺展示（纯文字网格，一眼看全）
  - **人像美颜**（24 款）：暖调人像、明亮日光、通透清新、纯色胶片、柔杏肤、淡雅胶片、柯达波特拉 400/160/800、柯达爱泰 100VS、柯达丽彩 400、柯达克罗姆 64、琉璃通透、鎏金暖肤、苍翠清透、澄明明亮、轻纱柔雾、骑楼活力、千禧暖金、放映柔光、夜灯暖光、银盐高级灰、林荫清爽、暮潮冷调
  - **风格滤镜**（12 款）：经典青橙、电影暗调、柔和胶片、日系清新、暖阳日落、冷蓝夜色、复古胶片、赛博朋克、黑白电影、强烈青橙、柔和青绿、高对比
  - 36 bundled LUTs in two tiled groups — Portrait beauty (24): Warm Portrait, Bright Daylight, Clear & Open, Pure Hue Film, Soft Almond Skin, Subtle Film, Kodak Portra 400/160/800, Ektachrome 100VS, Elite Color 400, Kodachrome 64, Glaze, Gilt, Viride, Clear, Voile, Arcade, Tinsel, Splice, Sodium, Argent, Canopy, Dusk Tide; Style filters (12): Classic Teal-Orange, Cinematic Dark, Soft Film, JP Fresh, Warm Sunset, Cool Blue Night, Retro Film, Cyberpunk, B&W, Strong Teal-Orange, Soft Teal-Green, High Contrast
- 手机自选 LUT：可导入任意 `.cube` 文件（系统会弹出文件选择器）
  - Import any custom `.cube` file from your phone
- 强度调节：0–100% 混合强度滑杆，实时预览
  - Intensity slider (0–100%) with live preview
- 全部 LUT 由项目自研脚本（numpy）程序化生成，无第三方版权
  - All LUTs are self-generated via numpy scripts (no third-party copyright)

## 🗣️ 字幕与语音转写 / Subtitles & ASR
- **主推离线语音识别：`TinyASR`（INT4 极速多语种 · v3.0.0 默认唯一 UI 引擎）**
  - 内置 `libtinyasr_jni.so`（`arm64-v8a` strip 后仅 **`889.5 KB`**，零第三方依赖，`GPL-3.0-or-later`）
  - **38 个 `.tzf.gz` 语言包 100% 覆盖 75 种语言**，全部镜像至 GitHub Release `tinyasr-models-v1`，按需下载到应用私有目录（**无需任何存储权限**）
  - 支持 **`64 KB` 缓冲解压、`Range` 断点续传、取消、实时 `MB/s`、点击即时热切换**与大核绑定（`beam = 1` + `0.25s` 尾静音填充）
  - 旧 `Sherpa-ONNX`（Dolphin / Whisper / SenseVoice / Parakeet / FireRedASR 等）UI 入口已暂下线；启动时通过 `TinyAsrModels.cleanupLegacyModels(context)` **自动清理手机端旧模型残留权重**（`sherpa_models/`、`vosk_models/`、`lada_v4_fast.ncnn.*`）
  - Primary offline ASR (**v3.0.0**): **`TinyASR`** (`889.5 KB` stripped `libtinyasr_jni.so`, zero 3rd-party deps, `GPL-3.0-or-later`), **38 `.tzf.gz` packs covering all 75 languages** mirrored on `tinyasr-models-v1` with `64 KB` buffered gunzip, `Range` resume, cancel, live `MB/s`, instant hot-switch, and big-core pinning. Legacy `Sherpa-ONNX` UI options are temporarily shelved and old device caches are auto-cleaned on startup.
- **实时 AI 字幕**：边播边生成，不写临时文件
  - 独立解码音频（AudioTee）+ **Silero VAD** 分段 + 按优先级全局生成
  - 优先补当前播放点（**含前 5 秒回补**）及其后内容，再回头补齐其余；跳转后可即时命中已生成部分
  - 推理线程数可调（1–10，推荐 4–6）；字幕悬浮窗支持一键「重新生成」
  - Realtime subtitles generated while playing — independent audio decode + Silero VAD, priority-based global generation
- **字幕导出**：一键导出 SRT（直接由内存字幕缓存生成）；启用翻译时文件名**带语言后缀**（如 `影片_20260920-110000_zh.srt`，双语再加 `_bi`），**内容同步使用已有译文**（仅译文＝译文；双语＝原文+译文），同一部片子的多语言字幕互不覆盖；尚未翻译的条目按原文写入，并在提示里告知条数
  - One-tap SRT export from the in-memory subtitle cache; when translation is on the filename carries a **language suffix** (e.g. `movie_20260920-110000_zh.srt`, plus `_bi` for bilingual) and the **content uses the cached translations** (target-only = translation; bilingual = source + translation); entries not translated yet fall back to the source text and the toast tells you how many
- **去除标点**（v2.0.154，默认开启，可关）：**屏幕显示与导出的 SRT 都不带标点**。只作用于「显示/导出」层，内部原文保留标点 → **字幕断句与翻译质量不受影响**；英文句点只去句尾，`3.14`、`U.S.`、`192.168.1.1` 里的点保留
  - Optional toggle (on by default) — both on-screen subtitles and exported SRT omit punctuation. Applied only at the render/export layer, so the source text keeps its punctuation and **segmentation / translation quality are unaffected**; English dots are removed only at sentence end (`3.14`, `U.S.`, `192.168.1.1` stay intact)
- 整片转写：后台生成带时间轴的 SRT 字幕（静音断句 + 标点断句 + 14 字智能换行）
  - Full-video transcription to timed SRT (silence/punctuation segmentation, 14-char line wrap)
- 转写策略：离线模型按**语音段整段识别**（Silero VAD 断句：静音 0.5s 或单段满 8s）
  - Segment-level offline inference (Silero VAD: 0.5s silence or 8s max per segment)
- 长句自动切分：单条超过 20 字或 5 秒时按标点拆成多条，按字数比例分配时间
  - Results >20 chars or >5s are split by punctuation with proportional timing
- 翻译：**预读翻译**（提前翻译播放点前方 60 秒内的字幕）+ 磁盘缓存（换视频/重启后仍命中）
  - Translation: ahead-of-playback prefetch + on-disk cache
- **模型下载**：进度显示、**断点续传（Range）**、**5 次重试**、读超时 90 秒自动重连；
  无「按文件」源的模型（如泰语）走 **tar.bz2 整包下载 + 流式解压**（只保留所需文件后删包）
  - Downloads: progress, resume, 5 retries, 90s read-timeout reconnect; tar.bz2 whole-package fallback with streaming extract
- 字幕样式：字体/字号/位置/描边自定义；默认采用**零体积系统无衬线字体（`FontFamily.SansSerif`）**，并支持**思源黑体（8MB）/ 思源宋体（11MB）/ 霞鹜文楷（25MB）**按需断点下载；**字号为无级连续调节**
  - Subtitle styles: font/size/position/outline customizable (stepless size slider); zero-size system `SansSerif` default plus on-demand Noto Sans/Serif SC & LXGW WenKai downloads
- 📄 **字幕格式支持（v2.1.248 扩展）/ Subtitle formats**
  - **外挂文件**：SRT / VTT / **ASS / SSA** —— 自动按内容嗅探格式，无需手动指定
    （此前 `.ass` / `.ssa` 会被静默忽略：解析出 0 条且不提示）
  - External files: SRT / VTT / **ASS / SSA**, auto-detected by content (previously `.ass` / `.ssa`
    were silently ignored — 0 cues parsed with no feedback)
  - **内挂字幕轨**：容器内封装的字幕（如 **MKV 里的 ASS/SRT**）可直接在「轨道选择」里切换
    （v2.1.248 起支持内嵌 ASS —— Media3 自带解析器但默认未登记该 MIME）
  - Embedded tracks: switchable in the track picker, including **ASS inside MKV** (v2.1.248)
  - **编码自动探测**：BOM / UTF-8 / GBK / GB18030 / Big5 依次尝试，修掉中文老字幕乱码
    （此前一律按 UTF-8 硬解，GBK 字幕会整片变成 `锟斤拷` 且不报错）
  - Charset auto-detection (BOM / UTF-8 / GBK / GB18030 / Big5) fixes garbled legacy Chinese
    subtitles that were previously force-decoded as UTF-8
  - 解析不出内容时会**明确提示**，不再静默无反应
- ✅ **AI 弹幕（v2.2.0 取帧 / v2.3.0 独立分组与颜色 / v2.3.1 视觉识别与引擎 / v2.4.0 上屏 / v2.4.1 台词素材 / v2.4.2 面板统一与预设人格 / v2.4.4 换默认端点与「测试连接」/ v2.4.5 失败原因如实显示 / v2.4.6 行距自适应与随机颜色 / v2.4.7 时间戳正态抖动与外部导入）/ AI Danmaku**
  - **当前状态**：**全链路已打通并上屏** —— 设置项 → **素材（截图 / AI 字幕台词）** → 视觉识别 → 弹幕引擎 → **画面渲染**
  - Fully working end-to-end: settings → **material (frame / AI subtitle lines)** → vision → engine → **on-screen rendering**
  - **设置面板与字幕面板统一**（v2.4.2）：六个区块均为**可折叠**标题（主题色图标 + 标题 +
    折叠时右侧显示当前值摘要 + 展开动画），展开状态**跨会话记忆**；输入框与滑块套用字幕面板同款深色配色
  - Panel unified with subtitles (v2.4.2): six **collapsible** sections (accent icon + title +
    collapsed-state value summary + animation) whose expansion state **persists across sessions**;
    text fields and slider use the same dark styling as the subtitle panel
  - **预设人格**（v2.4.2）：一行 chip 选「默认 / 搞笑 / 影迷 / 情绪 / 安静」，点选即填入提示词，
    **不锁定** —— 手改后自动高亮为「自定义」。文案**全部原创**，不含第三方角色名称或口癖
  - Persona presets (v2.4.2): a chip row (Default / Comedy / Cinephile / Emotional / Calm) fills the
    prompt **without locking it**; editing switches the highlight to "Custom". All texts are original
  - **接口地址校验**（v2.4.2）：填错（空 / 缺协议前缀 / 协议写错如 `hhttps://` / 缺主机名）
    会在发请求前**明确报出原因**，不再被归为笼统的「意外错误」而每 5 秒静默重试
  - Endpoint validation (v2.4.2): a malformed Base URL (empty / missing scheme / wrong protocol like
    `hhttps://` / missing host) now reports a **precise reason** before any request is sent
  - **「测试连接」按钮 + 默认端点更换**（v2.4.4）：点一下即发一个最小请求，走与正式弹幕请求
    **完全相同**的代码路径，把 **密钥无效 / 模型名不被识别 / 流被重置 / 域名解析失败 / 超时 / 限流**
    等**逐类**显示在面板上，每类都配**可操作的修复建议**。默认端点换为 **AMD Radeon 开发者平台**
    （`developer.amd.com.cn/radeon/api/v1`），默认模型 **`MiMo-V2.6-Flash`** ——
    ⚠️ 该平台模型 id **大小写敏感**，小写 `mimo-v2.6-flash` 会得到 HTTP 404
  - "Test connection" button + new default endpoint (v2.4.4): one tap sends a minimal request through
    **the exact same code path** as real danmaku requests and reports **invalid key / model not found /
    stream reset / DNS failure / timeout / rate limit** individually, each with an actionable fix.
    Default endpoint is now the **AMD Radeon developer platform** (`developer.amd.com.cn/radeon/api/v1`)
    with default model **`MiMo-V2.6-Flash`** — note its ids are **case-sensitive**; the lowercase form
    returns HTTP 404
  - **素材来源**（v2.4.1）：三选一 —— **画面+台词**（默认）/ **仅画面** / **仅台词**。
    「台词」取自**当前播放位置附近**的 AI 字幕（前 15 秒 / 后 5 秒，超长时优先保留更近的台词），
    让模型能对台词本身做出反应（弹幕的灵魂），而不只是对画面构图泛泛而谈  - Source material (v2.4.1): frame+lines (default) / frame only / lines only. "Lines" come from AI
    subtitles near the current position (15s before / 5s after, nearest lines kept when long)
  - **仅台词模式**（v2.4.1）：**完全不请求截图** —— 省掉 JPEG 编码与 base64（耗时大头），
    更快更省流量，且不占用 GL 线程；代价是看不到画面
  - Lines-only mode (v2.4.1): **no screenshot at all** — skips JPEG encode / base64, faster, lighter,
    and never touches the GL thread; the trade-off is it cannot see the picture
  - **弹幕上屏**（v2.4.0）：弹幕在**画面上方约 30% 区域**分轨道从右往左飘；
    **分屏 VR 下左右眼各画一份**（各自的宽度坐标系，避免位置算错）
  - On-screen rendering (v2.4.0): danmaku scroll right-to-left across the **top ~30%** on
    multiple tracks; **one copy per eye** in split-screen VR
  - **绘制方式**（v2.4.0）：一次测量 + 多次 `drawText` 的 Canvas 绘制（与字幕层同款），
    并对每条文本做 layout 缓存 —— 几十条同屏也不会退化成几十个 composable
  - Drawing (v2.4.0): single measure + multiple `drawText` Canvas pass with a per-text layout
    cache, so dozens of on-screen items never turn into dozens of composables
  - **暂停 / 跳转联动**（v2.4.0）：**暂停时弹幕冻结**（平移出生时间，位置公式自然连续）；
    **seek 后清空弹幕**（复用「位置突跳 > 2 秒」判据，进度条 / 章节 / 双击重置统一生效）
  - Pause / seek (v2.4.0): **pause freezes** danmaku (born-time shift keeps positions
    continuous); **seek clears** them (reusing the "position jump > 2s" test)
  - **帧驱动**：沿 VSync（`withFrameNanos`）推进，与刷新率天然同步；**关闭时零开销**
  - Frame-driven on VSync (`withFrameNanos`); **zero cost when disabled**
  - **独立分组**（v2.3.0）：弹幕设置是**独立的顶级折叠分组**，不再混在「字幕功能设置」里
    —— 两者是两条独立链路（字幕来自文件/ASR，弹幕来自视觉模型实时生成）
  - Own top-level group (v2.3.0), no longer nested inside subtitles
  - **全局颜色**（v2.3.0）：文字颜色、描边、背景底三项**统一作用于所有弹幕**，
    且与字幕颜色**互相独立**
  - Global color (v2.3.0): text color, stroke and background apply to **all** danmaku,
    independent from subtitle colors
  - **颜色模式三选一**（v2.4.6）：**单一颜色**（默认，与 v2.3.0 一致）/ **完全随机** /
    **80% 白 + 其余随机**。随机是**逐条独立**掷定、且**在入队时定死**并固定在条目上
    —— 若改成渲染时现掷，颜色会以帧率级频率闪烁。80% 那档最接近真实弹幕站观感：
    **大部分白、少量彩色**（彩色分支不会再出现白色，否则实际白占比会偏到约 83%）。
    随机色板单独定义 **6 色**并**刻意排除黑色** —— 弹幕默认无底框且描边为黑边，
    黑字在暗场景几乎不可读（字幕面板的 8 色含黑是因其底框可衬，两者不可混用）。
    面板上以 chip 行呈现，选随机后色块网格**置灰但保留显示**（切回单一色不丢上次选择）
  - Three color modes (v2.4.6): single color (default) / fully random / 80% white + random.
    Rolled **per danmaku** and fixed at enqueue time (rolling at render time would flicker at
    frame rate). The 80% mode matches real danmaku sites; its colored branch never yields white
    again, so the actual white share does not drift to ~83%. The random palette has **6 colors**
    and **deliberately excludes black** (danmaku has no backing box and uses a black stroke);
    the subtitle panel's 8-color set including black must not be reused here. Shown as a chip row,
    with the swatch grid dimmed but still visible under random modes
  - **行距自适应**（v2.4.6）：轨道高度 = **`max(字号 × 1.9, 弹幕区高度 ÷ 轨道数)`**。
    以**字号**为基准，轨道数只决定能排几行、不再反过来压缩行距；「区域均分」作兜底 ——
    轨道很多时若只按字号算，总高会超出弹幕区、底部几轨被裁掉（表现为「后半数弹幕不显示」）
  - Adaptive line spacing (v2.4.6): track height = `max(font size × 1.9, area height ÷ track count)`.
    Font size drives it; track count only limits how many rows fit. The area-average term is a
    floor so that many tracks do not overflow the danmaku area and clip the bottom rows
  - **时间戳正态抖动**（v2.4.7）：同批弹幕此前**出生时间完全相同**，观感是「一坨同时冒出来」。
    现在每条以该批基准时刻为**均值**做**正态（高斯）抖动**，自然错开 —— 抖动值用
    **Box-Muller 变换**生成（纯实现，零依赖），并做 **±2.5σ 截断**（默认 σ = 400ms、
    上限 1000ms）防止偶发极值把弹幕甩到很远处。**「按顺序」的保证**：把整批抖动值
    **排序后按原下标取用** —— 正态分布可交换，排序不改变边缘分布，但让抖动序列
    **单调不减**，于是「AI 返回第 1 条」永远不晚于「第 2 条」，顺序与模型输出严格一致。
    强度面板可调（0 = 关闭，退回旧行为）
  - Normal-distributed timestamps (v2.4.7): a batch's danmaku used to share one birth instant and
    appeared as a single clump. Each now gets a **Gaussian jitter** around that batch's base instant.
    Samples come from a **Box-Muller transform** (own code, no dependency) with **±2.5σ clipping**
    (default σ = 400ms, cap 1000ms). **Ordering** is preserved by **sorting the jitters and consuming
    them by original index** — a normal distribution is exchangeable, so sorting leaves the marginal
    distribution unchanged while making the jitter sequence **monotonically non-decreasing**;
    danmaku #1 therefore never appears later than #2, matching the model's output order exactly.
    Strength is an adjustable slider (0 = off)
  - **外部弹幕导入**（v2.4.7）：新增「内容来源」区块 —— **AI 生成 / 本地导入** 二选一手动切换
    （与「素材来源」是**两个正交维度**，导入档下「素材来源」整块隐藏，因为根本不请求模型）
  - External danmaku import (v2.4.7): a new "Content source" section switches between
    **AI generated / local import** by hand. It is **orthogonal** to "Source material"; in import
    mode the source-material block is hidden entirely since no model is called
  - 支持两种格式：**B 站 XML**（`<d p="出现时间,模式,字号,颜色,发送时间戳,弹幕池,用户hash,行id">`
    ，用 Android 内置 `XmlPullParser` 解析，**零新增依赖**）与 **JSON 数组**
    （**手写解析器**，不引 Gson/Moshi，守住 minSdk 24 零依赖；顶层对象按**括号配平**切分
    而非 `split("},")`，因为弹幕文本本身可能含 `}` 和 `,`）
  - Two formats are supported: **Bilibili XML** (parsed with Android's built-in `XmlPullParser`,
    **zero new dependencies**) and a **JSON array** (**hand-written parser**, no Gson/Moshi to keep
    minSdk 24 dependency-free; top-level objects split by **brace balancing** rather than
    `split("},")`, since danmaku text may itself contain `}` and `,`)
  - **逐条容错**：单条数据坏掉只跳过它自己并计入 skipped，绝不整份失败。
    **⚠️ 只接受滚动类弹幕（模式 1/2/3）** —— 底部/顶部/逆向的定位逻辑不同，混进滚动轨道会乱飘，
    宁可丢弃。**颜色坑已修**：B 站颜色是 **24 位 RGB888** 而非 ARGB，直接 `Color(值)`
    会被当成 ARGB 让 alpha = 0（白弹幕直接隐形），现已显式屏蔽 alpha 位
  - Per-item fault tolerance: one bad record skips only itself and counts into `skipped`, never
    failing the whole file. **⚠️ Only scrolling danmaku (modes 1/2/3) are accepted** — bottom/top/
    reverse use different positioning and would drift; dropping them is preferable to drawing them
    wrong. **Color pitfall fixed**: Bilibili colors are **24-bit RGB888**, not ARGB; passing the
    value to `Color()` made `alpha = 0` and turned white danmaku invisible, so alpha bits are masked
  - **播放调度**：导入内容**只驻留内存不存 prefs**（文件可达数 MB，塞进 prefs 会让每次读写变慢），
    prefs 只存 URI 与文件名，并用 `takePersistableUriPermission` 保证重启后仍可读。
    播放时按**下标游标** O(1) 推进（单次上限 10 条，超出的不丢、下拍继续补放）；
    **seek 必须重置游标**（二分定位），否则向前跳会瞬间补投几千条、向后跳则弹幕永久不再出现
  - Playback scheduling: imported content **stays in memory and is never written to prefs** (files
    can be several MB and would slow every prefs operation); prefs keep only the URI and name, with
    `takePersistableUriPermission` keeping it readable across restarts. An **index cursor** advances
    in O(1) (max 10 per tick, remainder deferred rather than dropped); **seek resets the cursor**
    (binary search), otherwise a forward jump dumps thousands at once and a backward jump makes
    danmaku never appear again
  - **视觉模型**：默认接入 **AMD Radeon 开发者平台**（`developer.amd.com.cn/radeon/api/v1`，
    聚合网关，OpenAI 兼容协议）的 **`MiMo-V2.6-Flash`**（⚠️ 模型 id **大小写敏感**，
    小写会 404）（v2.4.4 更换），支持图片输入；端点与模型名均可改，
    也可换成任意 OpenAI 兼容的视觉模型  - Vision model defaults to the **AMD Radeon developer platform**
    (`developer.amd.com.cn/radeon/api/v1`, an aggregation gateway) with **`MiMo-V2.6-Flash`**
    (⚠️ case-sensitive: lowercase returns 404) since v2.4.4; endpoint and model name are editable
  - **识别链路**（v2.3.1）：按间隔定时取一帧 → 缩放为 JPEG 后 base64 上传 → 解析返回文本
    ；图片**先缩放再编码**（1024 宽 JPEG 通常 60–150 KB，而原图 base64 可达数 MB）
  - Vision pipeline (v2.3.1): periodic frame capture → downscale to JPEG → base64 upload → parse.
    Frames are **downscaled before encoding** (1024px JPEG is typically 60–150 KB)
  - **弹幕引擎**（v2.3.1，纯逻辑 + 17 条单元测试）：相似度去重（编辑距离归一化）、
    轨道避让（同批分散 + 不追尾）、队列上限、暂停恢复
  - Engine (v2.3.1, pure logic + 17 unit tests): similarity dedup, track avoidance,
    queue cap, pause/resume
  - **运行状态卡片**（v2.3.1）：设置面板内实时显示链路状态（未配置 / 等待中 / 已生成 N 条 /
    出错原因）
  - Status card (v2.3.1) surfaces pipeline state (unconfigured / waiting / N generated / error)
  - **可调项**：识别间隔、每批条数、滚动速度、轨道数、不透明度、字号、弹幕人格提示词
  - Tunable: interval, batch size, scroll speed, tracks, opacity, font size, persona prompt
  - **取帧机制**：独立 FBO + `glBlitFramebuffer` 真缩放 + 行序翻转；
    VR 分屏下**只取左眼**（送整屏会让模型看到两张一样的图）
  - Capture uses a dedicated FBO with true downscaling and row-order flip;
    **left-eye-only** in split-screen VR
  - **性能与容错**：取帧按需触发（未请求时零开销）、低频节流、独立 FBO 不干扰美颜管线；
    视觉请求失败/超时一律**静默降级**，绝不影响播放；帧用完立即回收
  - Performance & resilience: capture is on-demand (zero cost when idle), throttled, and
    uses a separate FBO; vision failures degrade silently and never affect playback
  - **隐私**：开启后画面会压缩后上传至你所配置的服务，请自行确认其隐私政策
  - Privacy: frames are compressed and uploaded to the endpoint you configure
  - When nothing parses, an explicit toast is shown instead of failing silently

#### 🌍 多语言识别支持矩阵 / ASR Language Matrix

| 引擎 / Engine | 覆盖范围 / Coverage | 分发方式 / Distribution | 下载源 / Source |
|---|---|---|---|
| **`TinyASR` INT4（v3.0.0 主推）** | **38 个 `.tzf.gz` 语言包，100% 覆盖 75 种语言**（含中/日/韩/粤/英/西/意/葡/法/德/俄/乌/越/泰/印地/阿拉伯/土耳其/波斯等） | 按语言包按需下载，支持断点续传、取消与即时热切换 | GitHub Release `tinyasr-models-v1` |
| 旧版 `Sherpa-ONNX`（已暂下线） | Dolphin / FastConformer / Zipformer 等 | UI 入口已在 `v2.8.26` 暂下线；旧设备缓存会在启动时自动清理 | — |

## 🌐 字幕在线翻译 / Online Translation
- **15 种引擎**：必应翻译（免费，**非官方端点**） / **Google 免密**（**非官方端点**） / **MyMemory**（免费） / **LibreTranslate**（免费，可自建） / **Pollinations**（免密，短请求约 1 秒） / **Reverso**（免密，实测 1266 字符长文一次过、0.8~1.7 秒） / **OpenRouter**（官方 API，`:free` 免费模型池自动轮换，需自备免费 Key） / **DeepL**（官方 API） / **本地 AI**（离线） / DeepSeek / 通义千问 / 智谱 GLM / MiniMax / OpenAI GPT / 自定义（OpenAI 兼容）
  - 15 engines: Bing (free, unofficial endpoint) / Google keyless (unofficial endpoint) / MyMemory (free) / LibreTranslate (free, self-hostable) / Pollinations (keyless, ~1 s per short request) / Reverso (keyless, 1266-char passages in one shot, 0.8–1.7 s) / OpenRouter (official API, rotating `:free` model pool, own free key) / DeepL (official API) / on-device AI (offline) / DeepSeek / Qwen / Zhipu GLM / MiniMax / OpenAI GPT / Custom
- 显示模式：**双语（原文+译文）** 与 **仅译文** 一键切换，选择**已持久化**
  - Display modes: bilingual / translation-only, both persisted
- MyMemory：匿名额度 **5000 字符/天**，程序内置**串行限速 + 错误文案识别 + 配额冷却 10 分钟 + 超长句跳过**，避免触发其限流
  - MyMemory: built-in pacing, error-text detection and 10-min cooldown to respect its quota limits
- LibreTranslate：标准 `/translate` 协议，设置面板可填 Base URL 指向**私有实例**
  - LibreTranslate follows the standard protocol; Base URL configurable for a private instance
- **Google 免密端点**（clients5，**非 Google 官方 API**）：`GET https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=…&q=…`，**无需 API Key、无需登录**；返回格式随 `sl` 变化（`sl=auto` → `[["译文","en"]]`，显式指定源语言 → `["译文"]`），解析统一取「每项里的第一个字符串」，两种都兼容；Base URL 可改为镜像
  - **Google keyless endpoint** (clients5, **not an official Google API**): no API key or sign-in required; the response shape depends on `sl` (`sl=auto` → `[["text","en"]]`, explicit `sl` → `["text"]`), so the parser takes the first string of each item; Base URL is configurable for mirrors
- 必应翻译参考 [plainheart/bing-translate-api](https://github.com/plainheart/bing-translate-api)（MIT，自研 Kotlin HTTP 实现，未直接引入 npm 包）
  - Bing translation inspired by [plainheart/bing-translate-api](https://github.com/plainheart/bing-translate-api) (MIT; self-written Kotlin HTTP, npm package NOT bundled)
- **引擎 / 目标语言 / API Key / Base URL / 模型名 / 显示模式全部持久化**（重启不丢）
  - Engine, target language, API key, base URL, model and display mode are all persisted
- **本地翻译词库（缓存）**：内存 + 磁盘双层，**按目标语言分文件**（`translation/cache_<语言>.tsv`，启动只加载当前语言），单语言上限 **32MB（约 20 万条）**，跨视频、跨重启都命中，因此同一句话只翻一次
- **缓存失效策略**：条目带「最近使用时间 + 命中次数」→ 压缩时按 **LRU** 淘汰（低频且久未用优先，替代原先的随机淘汰）+ **TTL 180 天**过期；文件头带**版本号**，译文口径变更时可整份作废（旧文件改名 `.stale` 留档）
- 缓存键做**三层归一化**（v2.4.8 扩展）：**① 空白折叠**（多余空格/换行差异视为同一句）+ **② 全角半角统一**（`"ＡＢＣ１２３"` = `"ABC123"`、`"你好！"` = `"你好!"`）+ **③ 标点形式统一**（弯引号 `‘’“”` → 直引号、各类破折号 → 半角连字符、省略号 `…` 展开为三点）。**刻意不去除标点** —— `12:30`/`1230`、`3.14`/`314`、`真的？`/`真的` 语义不同，合并会返回错误译文；中文顿号 `、`、句号 `。`、书名号 `《》` 也刻意不收录（独立语义标点）。判据：**只合并「同一字符的两种写法」，绝不合并「两个不同字符」**
  - 设置里可看**缓存统计**（各语言条目数/体积、命中率、会话用量）并**按语言清空**
- 本地翻译词库（缓存）：内存 + 磁盘双层，**按目标语言分文件**（`translation/cache_<语言>.tsv`，启动只加载当前语言），单语言上限 **32MB（约 20 万条）**，跨视频、跨重启都命中，因此同一句话只翻一次
  - 缓存键是三层归一化（v2.4.8）：whitespace folding + full/half-width unification + punctuation form unification. Punctuation is **never removed** (`12:30` ≠ `1230`), and Chinese `、`/`。`/`《》` are deliberately excluded. Rule: merge "two spellings of the same character", never "two different characters"
  - Settings shows **cache stats** (per-language entries/size, hit rate, session usage) with per-language clearing
  - Local translation memory: in-memory + on-disk, **one file per target language** (`translation/cache_<lang>.tsv`; only the current language is loaded at startup), 32MB / ~200k entries per language, survives restarts
  - Invalidation: each entry stores last-used time + hit count → **LRU eviction** (least-used & least-recent first, replacing the old random drop) + **180-day TTL**; the file header carries a **version tag** so a change in translation convention can invalidate the cache wholesale (renamed `.stale`, kept for reference)
  - Cache keys are whitespace-normalized; Settings shows **cache stats** (per-language entries/size, hit rate, session usage) with per-language clearing

## 📁 局域网与远程播放 / LAN & Remote Playback
- SMB 协议（jcifs-ng）：浏览局域网共享、直连播放 NAS/PC 视频
  - SMB (jcifs-ng) browsing & direct playback from NAS/PC
- **远程视频 seek 优化**：HTTP 分支包 `CacheDataSource` + `SimpleCache`（512MB LRU），
  即使对方不支持 Range 也能边下边播、正常拖动；moov 在尾部的 MP4 也能先读 moov
  - Remote seek: HTTP path wrapped with a 512MB LRU cache, enabling seek even without Range support
- **远程视频也能生成实时字幕/转写**：`AudioTee` 对 `http(s)://` 走框架 MediaExtractor、对 `smb://` 用 jcifs 随机访问封装 `MediaDataSource`
  - Realtime subtitles work for http and SMB sources too

---

## 📺 投屏接收（DLNA / UPnP-AV）/ Cast Receiver（v2.4.58 起）
- **设置里一个开关，本机即成为可投屏设备**：开启后本机在局域网内以标准 **DLNA 渲染器
  （`urn:schemas-upnp-org:device:MediaRenderer:1`）** 身份出现，手机视频 App
  （腾讯视频 / 爱奇艺 / 优酷 / B 站等）的「投屏」列表中能直接看到它
  - One toggle makes this device a standard DLNA renderer visible in phone cast lists
- **手机上点投屏后，播放全部复用现有能力**：手机端通过 `SetAVTransportURI` 把视频**地址**
  推过来，本应用**自己去拉流播放** —— 因此投影模式、字幕（含实时 ASR 与翻译）、AI 弹幕、
  美颜、画质增强、VR 渲染**全部自动继承**；四套解码内核（EXO / IJK / MPV / 系统）
  也照常按容器自动路由
  - The phone pushes a media **URL**; playback reuses the whole existing pipeline
- **手机端可遥控**：`Play / Pause / Stop / Seek` 作用于当前播放器；进度经 `GetPositionInfo`
  回读（手机端能显示进度条）；音量 / 静音经 `RenderingControl` 桥接到系统媒体音量
  - DMC remote control (play / pause / stop / seek), progress read-back and volume bridging
- **实现**：`com.example.vr.cast` 包 —— jUPnP 3.0.4 的**注解式三服务**
  （`AVTransport:1` / `ConnectionManager:1` / `RenderingControl:1`）+ **前台服务**
  （`foregroundServiceType=mediaPlayback`，常驻通知保活）+ **`MulticastLock`**
  （不申请就收不到 SSDP 组播，表现为「手机搜不到设备」）
  - Implemented in `com.example.vr.cast` with jUPnP 3.0.4 annotation services,
    a foreground service and a MulticastLock
- ⚠️ **只支持「URL 推送式」投屏**：**不支持手机屏幕镜像** —— Miracast 的接收端（WFD Sink）
  需要系统签名权限 `CONFIGURE_WIFI_DISPLAY`，AirPlay 接收端则有 GPLv3 与 DRM 双重限制，
  均不适合第三方应用集成。选型调研见 `docs/CAST_RECEIVER_SURVEY_2026-10-13.md`
  - URL-push casting only; screen mirroring (Miracast/AirPlay sink) is not feasible
    for third-party apps — see the survey doc for the full comparison
- ⚠️ **模拟器收不到 SSDP 组播**：设备发现类功能请用**真机**验证
  （MuMu 等模拟器的网络桥接通常不转发组播报文）
  - Emulators cannot receive SSDP multicast — verify discovery on a real device

---

## 📡 直播流 / Live Streams（v2.7.0 起）

### 支持的流
- **HLS**（`.m3u8`，主清单 + 分片清单）、**DASH**（`.mpd`）、**RTMP**、**RTSP / RTP / UDP**
- 自动路由：HLS/DASH 清单只有 EXO 有原生支持 → **直播流强制走 EXO**，即使用户在设置里选的是 MPV / IJK。
  判据两条：打开前的 URL 启发式（`MediaFormats.isLikelyLiveStream`），以及播放器自证是直播后的运行时兜底重建。

### 直播态（LIVE）行为
| 项 | 行为 | 为什么 |
|---|---|---|
| 时间区 | `● LIVE`；缓冲超过 5 秒显示 `● LIVE · 缓冲中` | 直播没有总时长，`duration` 常是「滑动窗口时长」而非 0 |
| 进度条 | 只能看不能拖 | 任意 seek 会触发重连 / 重缓冲，且直播位置一直在动 |
| 快进 / 快退（手柄与悬浮球） | 只弹「直播中不可快进 / 快退」 | 快进等于追实时边缘、快退会被 clamp 回来 |
| 断点续播 | 不读也不写 | 断点表里的位置对直播是失效位置 |
| 字幕 cue | 只保留最近 10 分钟 / 500 条 | 无限流挂一下午能攒几万条，而消费窗口只有 ±15s |
| 位置跳变 | >30 秒视为重连 → 清字幕与译文后重新产出 | 直播正常波动是秒级，>30s 必然是换了一段内容 |

### 直播延迟（设置 → 字幕 → 字幕样式）
- 滑块 **0~60 秒**，非直播时置灰。
- 语义：让播放位置**主动落后实时边缘 N 秒**（EXO 的 `MediaItem.LiveConfiguration.targetOffsetMs`），
  用这 N 秒给字幕识别与翻译留出生成时间。
- 修改会重新贴近新位置（直播约 1~2 秒重载一次），属预期行为。
- 与「字幕延迟」区分：字幕延迟只挪**显示**、画面不动；直播延迟是真的让画面晚 N 秒。

### 字幕与翻译
- 流内嵌 **CC / TTML** 字幕轨（HLS 的 `CLOSED-CAPTIONS`）会被**自动选中**（只尝试一次，用户已手动选轨则不插手）。
- 直播翻译切「尾随模式」：不预读（没有未来内容）、不落盘（内容不复现）；**迟到的译文照常上屏**（不丢弃 —— 直播回看不了，宁可晚看到也不要永远缺这一句）。
- ⚠️ **已知限制**：实时 ASR（`AudioTee` + MediaExtractor）只能解本地 / 单文件源，
  **HLS 多分片直播取不到音频**，因此直播下的实时 ASR 字幕暂不可用；当前直播字幕实际可用的是内嵌 CC 这一路。
- 只看 AI 弹幕、不看字幕时，打开「**后台执行 AI 字幕**」即可（识别照跑，台词喂弹幕，画面无字幕）。

### 已知边界
- 受 DRM 保护的流无法解析 → 不会有字幕。
- 直播不可回看，识别 / 翻译翻错无法重放纠正：宁可短句，不追求长句连贯。

## 💬 AI 弹幕 / AI Danmaku（v2.4.0 起）

- **只从屏幕右侧飞入**（v2.6.1 / v2.6.2）：弹幕位置完全由「出生时刻」推导
  （`x = 屏宽 − 已播秒数 × 速度`）。时间戳带抖动时，出生时刻若**早于当前时刻**，
  按原公式弹幕一出生就已经在屏幕内部（凭空从画面中间冒出来）。现在三层保证：
  ① 抖动**只向未来**（取绝对值后重排，上限 2.5 秒）；
  ② 位置公式把「已播秒数」夹到 ≥ 0；
  ③ `enqueue` 支持 `floorMs` 硬下限 —— 调用方的「内容基准时刻」可能因对齐时间轴而早于渲染时钟，
  引擎保证 `bornMs ≥ floorMs`，从源头免疫（导入弹幕的显式时间戳不受影响）
  - Always enters from the right edge (v2.6.1/v2.6.2): jitter is positive-only (absolute value,
    re-sorted, capped at 2.5s), elapsed time is clamped to ≥ 0, and `enqueue` accepts a `floorMs`
    hard floor so a content-baseline timestamp in the past can never place an item mid-screen
- **滚动速度按屏宽归一化**（v2.6.1）：设置里的速度是 px/s，穿屏时间 = 屏宽 ÷ 速度 ——
  同一档在 1080p 屏约 4.9 秒、在 2K/平板要 11 秒以上。现在以 1080px 为基准等比缩放，
  各分辨率与分屏单眼的「穿屏时间」基本一致（此前引擎的速度字段从未被渲染层同步，
  拖动滑条其实无效，也已一并修掉）。设置面板因此可以直接显示「穿屏 ≈ X.X 秒」
  - Scroll speed is normalized against a 1080px reference width (v2.6.1), so time-to-cross stays
    consistent across resolutions and per-eye split-screen widths; the engine's speed field is now
    actually synced from settings (it previously stayed at the default, making the slider a no-op)
- **时间戳正态抖动**（v2.4.7 起，σ 可调、0 = 关闭）：同一批弹幕以基准时刻为均值做高斯抖动，
  截断在 ±2.5σ（另有绝对上限），抖动值**升序后按原下标取用** —— AI 返回顺序严格单调，
  表现为「错落出现」而不是「一坨同时冒出」。v2.6.2 起改为**半正态**（只向后延、最大 2.5 秒），
  并在引擎里暴露 `lastBatchDelaysMs`（最近一批的实际延迟序列）供调试与单测断言
  - Normal-distributed timestamps: Gaussian jitter around the batch instant, clipped at ±2.5σ,
    sorted then consumed by original index so the AI output order stays monotonic. Since v2.6.2 it is
    a half-normal (delays only, capped at 2.5s) and the engine exposes `lastBatchDelaysMs` for
    observability
- **轨道（行）分配**（v2.4.41 / v2.6.1 / v2.6.2）：优先用空轨道；没有空轨道时选「与上一条间距最大」的那条，
  间距需 ≥ 速度 × **0.45 秒**（v2.6.2 由 0.35 加大，下限 64px）；**本批把空轨道用尽后允许回头复用
  本批已占轨道**（只要间距真的够）—— 否则一批 6 条而屏上只有 4 行时，最后 2 条会被整批丢弃。
  同轨道避让用的是**入队时估算的文本宽度**（`estimateTextWidthPx`：CJK 1.0em / ASCII 0.55em × 1.08 安全系数），
  不再依赖「渲染层是否已经画过这条」—— 此前新条目 `widthPx = 0` 会让尾巴间距被高估，导致同轨道重叠
  - Track allocation prefers empty rows, then the largest gap (≥ speed × 0.45s, floor 64px); a batch
    may reuse its own tracks once empty rows run out. Gap checks use a conservative width estimate
    made at enqueue time (CJK 1.0em / ASCII 0.55em × 1.08) instead of waiting for the renderer to
    measure the item, which previously let two items overlap on the same row
- **弹幕区高度上限 60% 屏高**（v2.6.2）：自动行数 = `floor(屏高 × 0.60 / (字号 × 1.9))`。
  旧值 45% 在横屏（1440px 高、18sp）只算出 **6 行**，而用户设的 8 行只是上限、永远够不到；
  0.60 让 8 行能真正排下，同时仍保留「弹幕不遮满画面」的防护
  - The danmaku area is capped at 60% of the screen height (v2.6.2); the old 45% cap yielded only
    six rows on landscape screens, so a configured 8 rows was never reachable
  - Track allocation prefers empty rows, then the largest gap (≥ speed × 0.35s); a batch may reuse
    its own tracks once empty rows run out, so candidates are not dropped just because the batch is
    wider than the number of rows
- **分屏 VR**：左右眼各一份、各自可用宽度 = 整屏 ÷ 2；暂停即冻结（只平移 `bornMs`）、seek 即清空
  - Per-eye rendering in split-screen VR; pause freezes (birth times are shifted) and seek clears
- **三种颜色模式**：单一颜色 / 完全随机 / 80% 白 + 其余随机；逐条在**入队时**掷定，
  随机色板**排除黑色**（弹幕无底框，黑字在暗场景不可读）
  - Three color modes rolled once per item at enqueue time; the random palette excludes black

---

## 🧊 界面材质（玻璃 UI）/ Glass UI（v2.6.0 起）

- **三档可切换**（Android 12+）：**纯色 / 液态玻璃 / 磨砂玻璃**，设置里一行 chip 直接选，选择自动记忆
  - Three switchable styles (Solid / Liquid / Frosted) on Android 12+, remembered across sessions
- **液态档是「真半透明」**：不采样任何位图，把极淡中性色（18%）叠在视频图层之上；
  Compose 的半透明内容会与下方 `SurfaceView` 图层**在窗口合成阶段混合**，
  因此透出的是**全分辨率**画面（不是降采样图的放大），并保留顶部受光与棱边高光
  - Liquid is truly translucent: a light 18% tint composited over the video layer through window
    composition, so the **full-resolution** frame shows through with a top highlight and rim light
- **磨砂档 = 降采样帧 + 高斯模糊 + 颗粒**：采样画面到 **96px** 宽（GL 线程 30ms 一次）、
  叠 **32dp** 高斯模糊（`RenderEffect`；球 18dp）+ 12% 白 + 128×128 平铺颗粒噪点，
  背后内容被真正漫射掉
  - Frosted samples a 96px-wide frame (every 30ms on the GL thread), applies a 32dp blur plus
    12% white and a tiled 128×128 grain overlay
- **两档共用一套 Canvas 体感层**（`GlassBody`，v2.6.0）：顶部双层受光（贴顶窄高光带 + 宽柔光）、
  内侧厚度（多层等 alpha 递增宽度描边近似 inset-shadow，厚度按短边纯比例）、棱边高光、斜向光泽；
  **零 RenderEffect、零离屏层** → 被 ROM 屏蔽实时模糊的设备上一样有效
  - Both styles share one canvas-based body layer (top lighting, inner thickness, rim light and
    sheen) with zero RenderEffect, so it works even where the ROM blocks real-time blur
- **悬浮球与面板同源**：`glassBall` 就是 `glassPanel` + `CircleShape`，材质天然一致；
  圆形走 `drawCircle` 原生路径（多层 Path 描边会在球面三角化成多边形棱面）；
  液态球的底色单独加深到 **88%** —— 54dp 的球若只有 18%，画面里的高对比色块会整块穿过球体
  - Floating balls reuse the panel implementation (`glassBall` = `glassPanel` + `CircleShape`);
    circles draw with native `drawCircle` to avoid polygon faceting; the Liquid ball uses a
    deeper 88% tint so a high-contrast patch of the scene cannot shine through a 54dp disc
- **悬浮球防堆叠与横竖屏自适应（v2.8.19–v2.8.22）**：覆盖倍速 / 快进 / 快退 / 时间标记 / 时钟 / **播放时长** / 电量 / 播放 / 性能 / **音量控制** / **美颜开关**共 11 个悬浮球槽位；最小间距收紧至 `1.04× 球径`，横屏与竖屏各自记忆独立比例坐标并采用左右边缘紧致默认排布，拖动松手或旋转屏幕时通过加密步长碰撞检测自动避让，确保任何悬浮球互不堆叠
  - Anti-overlap & orientation-aware floating balls (v2.8.19–v2.8.22): covers 11 slots including Watch-Time, Volume, and Beauty toggle balls, tightened to `1.04×` diameter spacing with separate landscape/portrait persistence and edge columns
- ⚠️ **模糊半径有实测上限**：`RenderEffect.createBlurEffect` 半径过大会**静默不绘制**
  （v2.1.221 实测 40dp 就「完全没模糊」），面板 32dp / 球 18dp 是验证过的区间
  - Blur radius has a real ceiling — too large and the effect is silently skipped
- ⚠️ **「高斯模糊」档已在 v2.6.0 移除**：与磨砂档观感差异过小；老设置里存的高斯档会自动回落纯色
  - The Gaussian style was removed in v2.6.0 for being too close to Frosted

---

## ⏩ 进度条拖动 / Seeking
- **拖动只在松手时定位一次**（v2.1.247）：拖动过程中仅更新预览缩略图与时间文字，
  松手才发出一次 seek —— 避免逐帧 seek 堆积导致 AVI 等格式卡死
  - Seek is issued only once on release, keeping dragging smooth for AVI & similar
- **AVI / AV1 定位更快**：EXO 显式使用关键帧级定位（`CLOSEST_SYNC`），
  兼顾速度与精度，长 GOP 的 AV1 尤为明显
  - Explicit keyframe-level seek for fast positioning on long-GOP AV1
- **容器不支持定位时自动修复**：检测到 seek 无效（位置回 0）后，
  不重新编码地重封装为标准 MP4（重建索引），修复后即可正常拖动
  - Auto container remux (no re-encode) when a file cannot seek
- **AVI 内嵌 AV1 的明确提示**：系统解码器无法识别该编码时提示切换到 MPV 内核，
  而不是静默无响应
  - Clear hint to switch to the MPV engine when an AVI's codec is unrecognised

---
