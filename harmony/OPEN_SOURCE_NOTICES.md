# Aura Lens（HarmonyOS）开源声明 / Open-Source Notices

本项目 **Aura Lens 灵境** 自身源码基于 **Apache License 2.0** 发布。

- **项目仓库**：https://github.com/tianhuoliuhun/Aura-face-VR-Player
- **许可协议**：Apache License 2.0（详见根目录 [`LICENSE`](../LICENSE)）
- **应用包名**：`com.liuhun.vrfacegoodplayer`

## 随包分发 / 按需下载的第三方组件

| 组件 | 用途 | 许可协议 | 版权 / 上游源码 |
|---|---|---|---|
| **TinyASR**（`libtinyasr_napi.so` + 内置 `zh`/`ja`/`tinylid`） | 离线多语种语音转字幕（端侧推理） | **GPL-3.0-or-later** | Copyright (c) dkaraush / TelegramMessenger TinyASR contributors<br>https://github.com/dkaraush/tinyasr |
| **Silero VAD**（内置 `silero_vad.onnx`） | 语音活动检测（端侧离线） | **MIT License** | Copyright (c) Silero Team<br>https://github.com/snakers4/silero-vad |
| **FFmpeg 9.0**（预编译动态库 `.so.63/.61/.10/.7`，无 GPL 组件） | 冷门容器与编码软解兜底（MKV/AVI/FLV/ASF/AC3/EAC3/DTS/WMA） | **LGPL-2.1-or-later** | FFmpeg contributors / HarmonyOS 预编译构建：`https://github.com/Sirius-Ji/ffmpeg-for-HarmonyOS` (`v1.0.2`) |

### GPL-3.0-or-later 合规说明（TinyASR）
- `TinyASR` 以独立原生静态/N-API 桥接库（`libtinyasr_napi.so`）参与本地离线语音识别；本项目自有源码与构建脚本均已在 GitHub 公开。
- 安装包内置默认中文（`zh`）、日语（`ja`）与自动语种（`tinylid`）及 `silero_vad` 模型权重，其余语种 `.tzf.gz` 由用户按需下载至设备本地私有目录。
- 如您基于本项目进行闭源或商业再分发，请务必自行评估 **GPL-3.0-or-later** 合规要求（或替换为非 GPL 语音识别后端）。

## 第三方商标与服务声明
- **HarmonyOS / ArkUI / OpenHarmony** 相关 API 为华为 / 开放原子开源基金会商标。
- **Bilibili（B站）、Bing、MyMemory、OpenAI** 等名称与商标均归其各自所有者所有，仅用于描述可选在线翻译兼容性，不代表隶属、授权或背书。
- 完整的全平台第三方组件清单见根目录 [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) 与 [`NOTICE`](../NOTICE)。
