# Aura Lens（HarmonyOS）开源声明 / Open-Source Notices

本项目 **Aura Lens 灵境** 自身源码基于 **Apache License 2.0** 发布。

- **项目仓库**：https://github.com/tianhuoliuhun/Aura-face-VR-Player
- **许可协议**：Apache License 2.0（详见根目录 [`LICENSE`](../LICENSE)）
- **应用包名**：`com.liuhun.vrfacegoodplayer`

## 随包分发 / 按需下载的第三方组件

| 组件 | 用途 | 许可协议 | 版权 / 上游源码 |
|---|---|---|---|
| **TinyASR**（`libtinyasr_napi.so` + 按需分发 `zh`/`ja`/`ko`/`yue`/`en-es-it-pt`/`en-ru-uk`/`fr-de`/`vi`/`tinylid`） | 离线多语种语音转字幕（端侧推理） | **GPL-3.0-or-later** | Copyright (c) dkaraush / TelegramMessenger TinyASR contributors<br>https://github.com/dkaraush/tinyasr |
| **Silero VAD**（按需分发 `silero_vad.onnx`） | 语音活动检测（端侧离线） | **MIT License** | Copyright (c) Silero Team<br>https://github.com/snakers4/silero-vad |
| **llama.cpp**（`libllama.so` / `libggml*.so` / `libllm_napi.so`） | 本地大语言模型推理（端侧离线翻译） | **MIT License** | Copyright (c) ggml-org / llama.cpp contributors<br>https://github.com/ggml-org/llama.cpp |
| **Index-Translate Omni 2B**（`Index-Translate-omni-2B.Q4_K_M.gguf`，按需分发） | 本地字幕翻译模型 | **Apache License 2.0** | Copyright (c) IndexTeam / Bilibili<br>https://huggingface.co/IndexTeam/Index-Translate-omni-2B-GGUF |

### GPL-3.0-or-later 合规说明（TinyASR）
- `TinyASR` 以独立原生静态/N-API 桥接库（`libtinyasr_napi.so`）参与本地离线语音识别；本项目自有源码与构建脚本均已在 GitHub 公开。
- 全部语音模型权重（含中文 `zh`、日语 `ja`、其他语种 `.tzf.gz`、自动语种 `tinylid` 及 `silero_vad.onnx`）均打包在华为应用市场动态共享包 `models_ext` 中，按需分发后解压至设备本地私有目录，不随入口 HAP 首装下发。
- 如您基于本项目进行闭源或商业再分发，请务必自行评估 **GPL-3.0-or-later** 合规要求（或替换为非 GPL 语音识别后端）。

## 第三方商标与服务声明
- **HarmonyOS / ArkUI / OpenHarmony** 相关 API 为华为 / 开放原子开源基金会商标。
- **Index-Translate / Bilibili（B站）** 名称与商标归其各自所有者所有，仅用于说明本地翻译模型来源与许可信息，不代表隶属、授权或背书。
- 完整的全平台第三方组件清单见根目录 [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) 与 [`NOTICE`](../NOTICE)。
