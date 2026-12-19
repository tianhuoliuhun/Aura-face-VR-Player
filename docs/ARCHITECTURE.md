# 技术架构与目录结构 / Architecture

> 📖 本文是 [README](../README.md) 的拆分文档之一。返回主文档请点上面的链接。


分层架构、关键组件职责表、仓库目录布局。

---

## 🏗️ 技术架构 / Architecture

```
┌─────────────────────────────────────────────────────┐
│  UI 层（Jetpack Compose + Material3）               │
│  VRPlayerScreen（播放器主界面/设置面板/快捷面板）     │
│  ＋ AsrBatchSection / PlayerControlBar /            │
│    BeautySettingsSections（v120–v121 按功能拆出）    │
├─────────────────────────────────────────────────────┤
│  渲染层（GLSurfaceView + 自定义 GLES 着色器管线）     │
│  VRGLRenderer：投影变形/立体映射/美颜/LUT/字幕叠加     │
├─────────────────────────────────────────────────────┤
│  播放内核（Media3 ExoPlayer + Transformer）          │
│  硬解 8K、变速播放、音轨/字幕轨选择、缓存数据源        │
├─────────────────────────────────────────────────────┤
│  智能模块 / Intelligence                             │
│  MediaPipe Face Landmarker（人脸关键点 468 点）      │
│  SenseVoice + 多语言 transducer + Silero VAD        │
│  15 引擎字幕翻译                                      │
│  Room 持久化（设置记忆/字幕缓存）                     │
└─────────────────────────────────────────────────────┘
```

## 关键组件 / Key Components

| 模块 | 技术 | 说明 |
|---|---|---|
| `VRGLRenderer.kt` | OpenGL ES 2.0/3.0 Shader | 核心渲染：投影、变形、美颜、LUT、合成，并统一调度 Cardboard 光学网格与 VR180 单目视差通道 |
| `CardboardOpticalPass.kt` | GLES 2.0 + 纯数学 | Cardboard `40×40` 双目光学畸变网格（Brown-Conrady 校准、瞳距光心、色差补偿与暗角） |
| `GLFrameBufferPool.kt` | GLES 2.0 | 离屏 FBO 与纹理复用池（按 key/尺寸缓存，消除反复创建抖动） |
| `StereoMonoParallaxConfig.kt` / `StereoMonoParallaxShaders.kt` / `VRGLStereoMonoParallax.kt` | ESSL 100 | **【实验】**VR180 SBS 单目主观视角 + 3D 视差（AD-Census + PatchMatch + 2-Ring 联合双边滤波，零 8K 拷贝直采 OES） |
| `VRSensorManager.kt` | SensorManager | 陀螺仪姿态追踪：Android→GL 世界坐标转换、Yaw+Pitch 自由归中与水平线锁定、Roll 驱动单目视差 |
| `GitHubUpdateChecker.kt` | HTTP / JSON | 设置「关于」GitHub Releases 更新检测（受 `-PplayStore=true` 合规开关控制） |
| `VRPlayerScreen.kt` | Compose | 播放器主界面 + 设置面板（v120/v121 已按功能拆分） |
| `AsrBatchSection.kt` | Compose | 后台转写区块（设置面板与字幕快捷面板复用，v121 拆出） |
| `PlayerControlBar.kt` | Compose | 播放控制栏三组按钮 + 宽窄屏自适应布局（v121 拆出） |
| `BeautySettingsSections.kt` | Compose | 美颜/模式提示/对比原图/预设等设置区块（v120–v121 拆出） |
| `VRPlayerComponents.kt` | Compose | 通用组件：`TooltipIconButton` / `BeautySliderItem` / `ExperimentalSwitchRow` |
| `MediaPipeFaceManager.kt` | MediaPipe Tasks | 468 点人脸关键点检测（arm64 真机） |
| `SherpaAsrManager.kt` | sherpa-onnx | 识别器管理：**Dolphin（按需下载）/ SenseVoice / FastConformer / Parakeet** 多候选装配；含断点续传 / 整包解压 / 尺寸校验 / 单模型冷却 |
| `AsrExtModels.kt` | 自研 | **多语言扩展模型注册表**（语言 → 文件名清单 / 下载源 / 校验体积）；支持**多语言共用一个模型** |
| `RealtimeSubtitleEngine.kt` | 自研 | 实时字幕引擎：独立音频解码 + Silero VAD + 优先级调度 + seek 处理 |
| `SubtitleCache.kt` | 自研 | 字幕稀疏时间索引（TreeMap + 二分查找，O(log n)） |
| `SubtitleExporter.kt` | 自研 | SRT 导出（由内存字幕缓存生成） |
| `SubtitleTranslator.kt` | 自研多引擎 | 字幕翻译（**15 种引擎**可切换，含 MyMemory 限速与配额冷却、Google 免密端点、OpenRouter `:free` 池轮换、限流冷却兜底） |
| `LutUtils.kt` | 自研 | .cube 解析 + 三线性重采样 + 512×512 网格打包 |
| `SchemeRoutingDataSource.kt` | 自研 | 按 scheme 分流数据源（`smb://` → jcifs，其余 → HTTP + 缓存） |

---

## 📂 目录结构 / Directory Layout

```
Aura-face-VR-Player/
├── app/
│   ├── build.gradle.kts            # 构建配置（版本/签名/依赖）
│   ├── libs/
│   │   └── sherpa-onnx-1.13.6.aar  # sherpa-onnx ASR 引擎
│   └── src/main/
│       ├── java/com/example/vr/   # Kotlin 源码
│       ├── assets/
│       │   ├── luts/              # 36 款内置 3D LUT（.cube，v117 起生效；人像美颜 24 + 风格滤镜 12）
│       │   ├── gpupixel/          # GPUPixel 引擎资源（⚠️ 不可删！7 张 lookup png + 2 个 .mars_model）
│       │   ├── face_landmarker.task  # MediaPipe 人脸模型
│       │   ├── silero_vad.onnx    # Silero VAD 语音活动检测（629KB）
│       │   │                      # 注：ASR 模型（Dolphin ~100MB）v2.6.11 起**不再随包**，首次使用按需下载
│       │   └── licenses.json      # 开源许可清单（自动生成）
│       ├── cpp/                   # 华为 VR Glass 的 OpenXR 原生会话层
│       └── res/                   # 资源与字符串（内置特殊字体已移除，改为按需下载）
├── third_party/gpupixel/          # GPUPixel（git submodule，源码级集成；其 src/res 亦为 assets/gpupixel 的来源）
├── docs/                          # 专题文档（见下方「文档索引」）
├── gradle/libs.versions.toml      # 依赖版本目录
├── scripts/fetch_asr_model.py     # 可选：把 ASR 模型预置回 assets（默认不内置，运行时按需下载）
├── scripts/gen_licenses.py        # 许可清单生成脚本
├── LICENSE                        # Apache License 2.0
├── RELEASE_SIGNING.md             # 签名与发布流程
├── FIREBASE_ANALYTICS.md          # 统计接入说明
└── README.md
```

> 多语言扩展模型**不在仓库内**，由 App 运行时按需下载到设备私有目录。
> The multi-language ASR extension models are **not** in the repository — the app downloads them into its private directory at runtime.
