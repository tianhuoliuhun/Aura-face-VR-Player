# 第三方组件声明 / Third-Party Notices

> 本文档列出 Aura Lens 灵境（Aura Lens VR Player，下称"本项目"）分发时包含的第三方组件、许可与义务。
> 应用内同一份内容见「设置 → 关于与开源许可」；根目录 `NOTICE` 是 Apache-2.0 要求的简短署名文件。
>
> 本项目自身以 **Apache License 2.0** 发布，见根目录 `LICENSE`。

**文档更新时间**：2026-12-29
**对应版本**：v3.1.2+

---

## 一、LGPL 义务说明（重要）

本项目包含三个以 **LGPL-2.1-or-later** 许可分发的原生库：

| 组件 | 用途 | 上游 |
|---|---|---|
| **libmpv**（mpv-android 封装） | WMV / ASF / RM / RMVB 等容器的兜底解码内核 | https://github.com/mpv-player/mpv |
| **FFmpeg**（libavcodec / libavformat / libavutil） | 容器解析、软解、无重编码转封装 | https://ffmpeg.org |
| **ijkplayer** | 第三方解码内核选项 | https://github.com/bilibili/ijkplayer |

**它们不是 GPL**：libmpv 与 FFmpeg 均为未启用 `--enable-gpl` 的 LGPL 构建
（已核对：`libmpv.so` 内含 "GNU Lesser General Public" 声明；FFmpeg 侧无 `libx264.so` 依赖、
无 `x264_encoder_*` / `ff_libx264_encoder` 符号，`.so` 中出现的 "x264" 仅是 H.264 码流解析 x264 SEI 的文本）。
因此本项目可以继续以 Apache-2.0 发布自有代码，但需履行 LGPL 的三项义务：

1. **随附许可文本**：LGPL-2.1 全文在应用内「开源许可」页展示，并在
   https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html 提供。
2. **提供源码获取方式**：上述三个上游仓库地址即为源码位置；本项目**未修改**这些库的源码，
   使用的是其公开预编译产物（`third_party/ffmpeg-libs/`、`app/libs/ijkplayer-k0.8.9-release.aar`、
   `io.github.marlboro-advance:mpv-android:1.0.0`）。若需重新构建，按各上游的构建说明即可。
   另：`libmpv.so` 等 mpv 运行库的预编译产物同时以 zip 形式放在本仓库 **`mpv-libs/`** 目录
   （v2.6.22 起从 GitHub Release 迁入），作为 APK 漏装 so 时的下载兜底，内容与上游一致。
3. **允许用户替换库**：这些库以**独立的动态库文件（`.so`）**形式链接，未做静态链接或代码内联；
   用户可自行重新打包 APK 替换 `libmpv.so` / `libavcodec.so` 等文件。

> 说明：`io.github.marlboro-advance:mpv-android` 的 POM 声明 MIT，但该声明仅覆盖其 Java 封装层；
> **libmpv 本体按其上游以 LGPL 分发**，本文档按更严格的那一侧处理。

---

## 一（附）、GPL / 强传染许可组件声明（v3.0.0 起新增，重要）

| 组件 | 许可 | 上游源码 | 说明 |
|---|---|---|---|
| **TinyASR**（`jniLibs/arm64-v8a/libtinyasr_jni.so`） | **GPL-3.0-or-later** | https://github.com/dkaraush/tinyasr | v3.0.0 起随包分发的独立动态库（零第三方依赖），用于离线多语种语音转字幕；对应的 `.tzf.gz` 模型包按需下载，不随 APK 分发。 |
| **YOLO11n-seg 640**（按需下载模型权重） | **AGPL-3.0**（Ultralytics 系） | https://github.com/ultralytics/ultralytics | **不随 APK 内置**，仅用户主动点击下载时拉取至应用私有目录，用于低码率色块区域检测。 |

> ⚠️ `TinyASR` 为 **GPL-3.0-or-later** 许可：本项目的自有源码与构建脚本均公开于 GitHub，
> `libtinyasr_jni.so` 以独立 `.so` 动态链接方式随包分发；若用于闭源或商业再分发，请务必自行评估 GPL-3.0 合规要求（或替换为非 GPL ASR 后端）。

---

## 二、组件清单

### 2.1 解码与渲染内核

| 组件 | 版本 / 来源 | 许可 | 用途 |
|---|---|---|---|
| libmpv | mpv-android 1.0.0 | LGPL-2.1-or-later | MPV 内核（WMV/ASF/RM/RMVB） |
| FFmpeg | third_party/ffmpeg-libs（arm64-v8a） | LGPL-2.1-or-later | 解析 / 软解 / 转封装 |
| ijkplayer | k0.8.9（debugly 构建） | LGPL-2.1 | IJK 内核 |
| GPUPixel | third_party/gpupixel（源码内嵌） | Apache-2.0 | GPUPixel 美颜引擎 |

### 2.2 原生推理

| 组件 | 许可 | 说明 |
|---|---|---|
| llama.cpp / libmtmd | MIT | 端侧 LLM 推理（`jniLibs/arm64-v8a/libllama.so` 等） |
| TinyASR（`libtinyasr_jni.so`） | **GPL-3.0-or-later** | 离线多语种 INT4 ASR 引擎（v3.0.0 起随包内置） |
| libtorrent4j + libtorrent-rasterbar + OpenSSL | **MIT** / **BSD-3-Clause** / **Apache-2.0** | 纯端侧 `magnet:` / `.torrent` 边下边播（v3.1.0 起引入，`libtorrent4j.so`） |
| jed2k（`:jed2k` 模块，https://github.com/a-pavlov/jed2k） | **Apache-2.0** | 纯 Java 异步 NIO `ed2k://` 端侧边下边播（零 native 库） |
| NCNN（Tencent） | **BSD-3-Clause** | 端侧 Vulkan FP16 推理（人声分离 MDX-Net 与色块画质修复） |
| sherpa-onnx | Apache-2.0 | ASR / VAD / 说话人相关 |
| ONNX Runtime | MIT | 性别分类 / 源分离等 ONNX 模型推理 |

### 2.3 Android / Java 依赖（共 181 项）

完整清单见 `app/src/main/assets/licenses.json`（由 `scripts/gen_licenses.py` 从 Gradle 依赖树生成），
并在应用内「开源许可」页逐条展示。许可分布如下：

| 许可 | 条目数 |
|---|---:|
| Apache License 2.0（含三种写法） | 155 |
| Android SDK License | 13 |
| MIT | 3 |
| LGPL-2.1 / LGPL-2.1-or-later | 3 |
| Common Public License 1.0 | 1 |
| Bouncy Castle Licence | 1 |
| GPL-2.0 with Class-Path Exception（`checker-compat-qual`，仅编译期注解） | 1 |
| 字体与自研资源登记项 | 4 |

其中需要留意的 copyleft 项：

- `jlayer`（LGPL-2.1）、`jcifs-ng`（LGPL）、`jna`（LGPL-2.1-or-later / Apache-2.0 双许可）
  —— 均为 Java 库，以动态加载方式使用，不修改其源码；用户可用同名 jar 替换。
- `checker-compat-qual` 是**编译期注解库**，不进入运行时产物，且带 Class-Path Exception。

### 2.4 模型

| 模型 | 随包分发 | 许可 | 商用条款 |
|---|---|---|---|
| Dolphin ASR（`assets/dolphin/model.int8.onnx`，约 103 MB） | 是 | **Apache-2.0** | ✅ 允许商用；需保留版权与许可声明（核实于 2026-10-18） |
| Index-Translate Omni 2B（GGUF，bilibili / IndexTeam） | 否，用户端下载 | **Apache-2.0** | ✅ 允许商用；无额外登记要求（核实于 2026-11-06） |
| MediaPipe Face Landmarker（`face_landmarker.task`） | 是 | Apache-2.0 | 允许商用 |
| Silero VAD（`silero_vad.onnx`） | 是 | MIT | 允许商用 |

> 核实过程与来源见 `docs/MODEL_LICENSES.md`。
> ⚠️ v2.8.0 起端侧模型由 MiniCPM-V 4.7 1B 换成 Index-Translate 系列，v2.8.1 起为 Omni 2B（同为 Apache-2.0）。
> 若将来切换到该系列其它规模（9B / 35B-A3B）或语音类模型，需重新核实仓库内容（见 `docs/MODEL_LICENSES.md`）。

### 2.5 字体

> v2.6.4：已移除 MiSans（省约 20 MB），仅保留 OPPO Sans。

| 字体 | 文件 | 授权要点 |
|---|---|---|
| OPPO Sans | `res/font/oppo_sans_4_0.ttf` | OPPO「免费商用」授权：条件同上 |

> 两家授权均以厂商官方发布的条款为准；如后续替换为其它字体，请同步更新本表。

### 2.6 LUT 预设（42 个 `.cube`）

| 编号 | 数量 | 来源 | 许可 |
|---|---:|---|---|
| 01–12 | 12 | **来源未登记**（见 `docs/LUT_SOURCES.md` 的待补清单） | 待确认 |
| 19–24 | 6 | `t0saki/lumix-original-looks` | MIT |
| 25–30 | 6 | `scernst13/HaldCLUT-Cube-Files` | CC0-1.0 |
| 31–42 | 12 | `t0saki/lumix-original-looks` | MIT |
| 43–48 | 6 | 本项目自研生成 | 随本项目 Apache-2.0 |

全部 42 个文件仅做**格式规范化**（重写 TITLE、统一换行、统一小数位），数值未做改动。
逐条台账见 `docs/LUT_SOURCES.md`。

---

## 三、商标声明

本项目使用的产品名与商标——包括但不限于 **Pico**、**Quest**、**OpenAI**、
**Bilibili（B 站）**、**MiSans**、**OPPO Sans**、**Dolby / DTS**（如涉及）——均为其各自所有者的商标或注册商标，
本项目仅在**描述兼容性 / 文件格式**的意义上使用，**不代表任何形式的隶属、合作、赞助或背书**。

应用名称中的 "Aura" 为本项目自有命名，不主张与任何同名第三方产品存在关联。

---

## 四、第三方服务与内容声明

完整版见 **`docs/CONTENT_AND_SERVICE_DISCLAIMER.md`**，要点：

### 4.1 播放内容

本应用是**纯播放工具**，不提供、不内置、不分发任何音视频内容；播放的内容（本地文件 / 网络地址 /
SMB / DLNA 推送）均由用户自行提供，**用户须确保拥有合法权利并自行承担相应责任**。
字幕转写、翻译、AI 弹幕、截图与录制等衍生内容同样由用户负责。

### 4.2 Bing 翻译

「字幕在线翻译」的 Bing 引擎调用的是 **Bing 网页版翻译端点**（`cn.bing.com/ttranslatev3`），
**不是 Microsoft 官方 API**。本项目与 Microsoft Corporation **无关联、未获授权与背书**；
"Bing / Microsoft" 为其各自所有者的商标，仅用于描述所调用服务。

⚠️ 该端点面向浏览器交互设计，第三方程序的自动化调用**可能不符合 Microsoft 服务条款**，
且其可用性随时可能变化。**商业分发或大规模使用建议改用有明确授权的官方接口**
（如 Azure AI Translator）。启用该引擎时字幕文本会发送至该第三方端点，请勿翻译敏感内容。

### 4.3 Google 翻译

「字幕在线翻译」的 Google 引擎调用的是 **Chrome 词典扩展所用的网页端点**
（`clients5.google.com/translate_a/t?client=dict-chrome-ex`），**不是 Google Cloud Translation 官方 API**
（官方接口需 API Key 与计费账户；未携带身份直接请求会返回 `403 Method doesn't allow unregistered callers`）。
本项目与 Google LLC **无关联、未获授权与背书**；"Google / Google Translate" 为其商标，
仅用于描述所调用服务。

⚠️ 该端点面向浏览器扩展交互设计，第三方程序的自动化调用**可能不符合 Google 服务条款**，
且其可用性随时可能变化（在 `200` / `429` / `403` 之间切换）。**商业分发或大规模使用建议改用
有明确授权的官方接口或其它合规引擎**（内置的 DeepL 官方 API、自配 Key 的接口、本地离线模型）。
启用该引擎时字幕文本会发送至该第三方端点，请勿翻译敏感内容。

### 4.4 Pollinations 翻译

「字幕在线翻译」的 Pollinations 引擎调用其**公开的免密钥文本网关**
（`text.pollinations.ai`，短请求模式，即把提示词放在 URL 路径中：`GET /<prompt>`），
**无需注册与 API Key**。该服务由**第三方独立运营**，本项目与其
**无关联、未获授权与背书**；"Pollinations" 为其名称，仅用于描述所调用服务。

⚠️ 可用性、频率限制与输出内容均由服务方决定、可能随时变化。免费层**按频率限流**，
命中 `429` 后本应用进入 **60 秒冷却**并在界面提示剩余恢复时间，冷却期内不再发起请求。
应用**不使用**其 OpenAI 兼容端点（`POST /openai`）：免费层仅开放 `openai-fast` 一个模型，
大模型模式实测需 8–9 秒，不适合逐条实时字幕。
启用该引擎时字幕文本会发送至该服务，请勿翻译敏感内容；重要内容建议改用自配 Key 的接口
（DeepL 官方 API / OpenAI 兼容）或本地离线模型。

### 4.5 Reverso 翻译

「字幕在线翻译」的 Reverso 引擎调用 **reverso.net 的网页翻译端点**
（`POST api.reverso.net/translate/v1/translation`，其后端为 **Lingvanex** 引擎），
**无需注册与 API Key**。本项目与 **Reverso Technologies 无关联、未获授权与背书**；
"Reverso" 为其名称，仅用于描述所调用服务。

⚠️ 该端点面向**网页端**设计，第三方程序自动化调用**可能不符合其服务条款**；
可达性、限流策略与输出内容均由服务方单方决定、可能随时变化。端点前置 **Cloudflare**，
机房 / 代理 IP 会被托管挑战拦成 `403`（返回 HTML 而非 JSON）—— 本应用对 `403`/`429`
一律判为限流并进入 **60 秒冷却**，在界面提示剩余恢复时间。启用该引擎时字幕文本会发送至
该端点，请勿翻译敏感内容；重要内容建议改用自配 Key 的接口（DeepL 官方 API / OpenAI 兼容）
或本地离线模型。

### 4.6 OpenRouter 翻译（`:free` 模型池）

「字幕在线翻译」的 OpenRouter 引擎调用 **OpenRouter 官方 OpenAI 兼容接口**
（`POST openrouter.ai/api/v1/chat/completions`）。OpenRouter 是**模型聚合网关**：
同一套协议可访问数百个模型，其中带 **`:free` 后缀**的一批按 **0 计费**（`pricing.prompt == "0"`），
免费额度由**各家上游 provider** 提供，平台本身不向用户收费。

筛选规则（应用内硬编码，可审计）：只使用 `id` 以 `:free` 结尾、`architecture.input_modalities`
含 `text`、`pricing.prompt` 为 0 的模型；候选池**在运行时**从公开的 `GET /api/v1/models`
列表发现（缓存 10 分钟），另有少量精选模型作首轮优先。某个模型被限流 / 下线时，
应用只给**该模型**单独冷却（429 → 60 秒；404 或无可用 provider → 30 分钟）并自动换用池内下一个。

⚠️ **需要用户自备 API Key**（在 openrouter.ai 免费注册获取）—— 免费模型同样需要鉴权，
本应用**不内置任何 Key**，也不代用户申请。本项目与 **OpenRouter 无关联、未获授权与背书**；
"OpenRouter" 为其名称，仅用于描述所调用服务。免费模型的**可用性、速率限制与定价**
由 OpenRouter 及上游 provider 单方决定、可能随时变化。启用该引擎时字幕文本会发送至
OpenRouter 及其上游 provider，请勿翻译敏感内容。

### 4.7 Index-Translate 翻译（B 站免费 API）

「字幕在线翻译」的 Index-Translate 引擎调用 **B 站 Index-Translate 模型家族的官方免费 API**
（`POST index-translate.bilibili.com/v1/chat/completions`，OpenAI 兼容协议，模型
`Index-Translate-35B-A3B`）。模型本体（**Apache-2.0** 开源，基于 Qwen3.5）由 **哔哩哔哩（B 站）
Index 团队**训练并托管，**无需注册与 API Key**（Key 字段任意填写即可）。本项目与
**哔哩哔哩 / Index-Translate 团队无关联、未获授权与背书**；"Index-Translate" 为其名称，
仅用于描述所调用服务。

⚠️ 该免费 API 为**预览性质**（模型 35B-A3B 为 preview），无服务等级承诺（SLA）；
可用性、速率限制与输出内容均由服务方单方决定、可能随时变化。本应用将其定位为
免密兜底通道并保留通用重试。启用该引擎时字幕文本会发送至该服务，请勿翻译敏感内容；
重要内容建议改用自配 Key 的接口（DeepL 官方 API / OpenAI 兼容）或本地离线模型。

### 4.8 用户自配置的 AI 服务

应用可连接用户自行配置的 OpenAI 兼容接口（含第三方聚合网关）。
这些请求由用户发起、使用用户自己的凭据，须遵守对应服务商的服务条款与隐私政策；
本项目不代用户上传数据，也不对第三方服务的内容与可用性作出承诺。

---

## 五、更正与联系

若您是权利人，认为本项目的某处使用不当或遗漏了署名，请通过仓库 issue 联系维护者，
我们会在核实后尽快更正或移除相关资源。

- 仓库：https://github.com/tianhuoliuhun/Aura-face-VR-Player
- 相关文档：`NOTICE`、`docs/MODEL_LICENSES.md`、`docs/LUT_SOURCES.md`、`docs/PRIVACY_AND_LICENSES.md`
