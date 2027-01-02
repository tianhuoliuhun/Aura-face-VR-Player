# Aura Lens（鸿蒙版）隐私政策

**生效日期**：2027-01-02  
**包名**：`com.liuhun.vrfacegoodplayer`  
**应用名称**：Aura Lens  
**适用平台**：HarmonyOS NEXT

---

## 1. 概述

Aura Lens 是一款**纯本地离线**媒体播放工具（支持 2D / VR360 / VR180 / EAC / 鱼眼视频播放、外挂字幕、离线语音识别与离线字幕翻译）。本应用**不提供、存储或托管任何视听内容**，**不要求注册账号**，**不申请网络权限**，也**不内置任何广告或第三方统计 SDK**。

## 2. 权限使用说明

| 权限 | 用途 | 是否必需 |
|---|---|---|
| `ohos.permission.GYROSCOPE` | 在 VR360 / VR180 模式下提供可选的陀螺仪视角联动（可在「控制台 → 投影」随时关闭） | 否（可选） |

- **无网络权限**：本应用未声明 `ohos.permission.INTERNET`，不具备访问互联网的能力。
- **模型按需分发**：语音模型包（`models_ext`）与本地翻译模型（`llm_ext`）通过华为应用市场（AppGallery）原生按需分发（HSP 动态共享包）获取，由系统应用市场服务完成下载与安装，本应用不接入任何第三方下载服务器。
- **本地文件访问**：选择本地视频与外挂字幕（`.srt / .vtt / .ass / .ssa`）均通过 HarmonyOS 系统安全选择器（`PhotoViewPicker` / `DocumentViewPicker`）完成，本应用**不申请**全局存储或相册读写权限。

## 3. 信息收集与本地存储

- **我们不收集**：姓名、手机号、位置信息、通讯录、设备唯一识别码（IMEI/OAID）、浏览历史或使用行为分析数据，也不会向任何服务器上传视频、音频或字幕文本。
- **仅存储在您设备本地的数据**（通过 HarmonyOS `Preferences` 保存）：
  - 字幕样式偏好（字号、颜色、背景透明度、位置、粗体、隐藏标点）；
  - 最近播放进度（用于断点续播记忆，播放完成后自动清零）；
  - 隐私协议同意状态（`privacyAccepted`）。
- **一键清除**：您可随时在应用内 **「控制台 → 传输 → 清除缓存记录」** 中一键清除历史记录与翻译缓存。

## 4. 本地处理与第三方服务

- **完全离线**：本应用不包含在线翻译服务或联网上传功能，字幕识别与翻译均在设备本地完成。
- **离线语音识别（可选）**：开启 AI 字幕时，音频解码与语音识别均在**设备本地**通过 `TinyASR` 完成，音频数据不会离开设备。所有语音模型（`zh` / `ja` / `ko` / `yue` / `en-es-it-pt` / `en-ru-uk` / `fr-de` / `vi`、`silero_vad`、`tinylid`）打包在动态共享包 `models_ext` 中，首次使用时通过华为应用市场按需获取并解压至应用私有目录。
- **离线字幕翻译（本地模型）**：字幕翻译由设备本地的 `llama.cpp` 推理引擎运行 **Index-Translate Omni 2B（Q4_K_M）** 翻译模型完成，模型权重打包在动态共享包 `llm_ext` 中，首次使用时通过华为应用市场按需获取并解压至应用私有目录，字幕文本不会发送至任何服务器。

## 5. 开源组件许可说明

- **Aura Lens**：Apache License 2.0（源码：https://github.com/tianhuoliuhun/Aura-face-VR-Player）
- **TinyASR**（`libtinyasr_napi.so`）：**GPL-3.0-or-later**（源码：https://github.com/dkaraush/tinyasr）
- **Silero VAD**（`silero_vad.onnx`，应用市场按需分发）：**MIT License**（源码：https://github.com/snakers4/silero-vad）
- **llama.cpp**（本地推理）：**MIT License**（源码：https://github.com/ggml-org/llama.cpp）
- **Index-Translate Omni 2B**（本地翻译模型）：**Apache License 2.0**（来源：https://huggingface.co/IndexTeam/Index-Translate-omni-2B-GGUF）
- 完整声明见仓库 [`harmony/OPEN_SOURCE_NOTICES.md`](../harmony/OPEN_SOURCE_NOTICES.md) 与 [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md)。

## 6. 未成年人保护

本应用不向未成年人收集任何个人信息。如您为未成年人，请在监护人指导下使用本应用。

## 7. 联系我们

如对本隐私政策有任何疑问或建议，请通过项目仓库提交 Issue 联系开发者：  
https://github.com/tianhuoliuhun/Aura-face-VR-Player/issues
