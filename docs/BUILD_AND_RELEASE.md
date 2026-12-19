# 构建与发布 / Build & Release

> 📖 本文是 [README](../README.md) 的拆分文档之一。返回主文档请点上面的链接。


环境要求、内置 ASR 模型拉取、构建命令、签名与分发纪律。

---

## 🔧 构建 / Build

## 环境要求 / Requirements
- JDK 17+（本机实测 JDK 21）
- Android SDK（compileSdk 37, minSdk 26, targetSdk 37）
- Gradle 9.6.1

> ⚠️ **本仓库不包含 Gradle Wrapper**（没有 `gradlew` / `gradlew.bat`）。
> 请用本机安装的 Gradle 直接调用，并设置 `JAVA_HOME`：
>
> ```powershell
> $env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.8-hotspot"   # 按本机路径调整
> & "C:\Users\<你>\.gradle\dist\gradle-9.6.1\bin\gradle.bat" -p . assembleRelease
> ```
>
> This repo has **no Gradle Wrapper** — invoke your local Gradle installation instead of `gradlew`.

## 第一步（可选）：把 ASR 模型预置进 APK / Optional: pre-bundle the ASR model

**默认不需要这一步。** v2.6.11 起，ASR 模型（Dolphin，约 100MB）**不再随包分发** ——
安装后首次使用语音识别时由 App 按需下载（ModelScope 按文件、支持断点续传），
因此 **clone 下来直接编译即可得到完整可用的 APK**（体积小约 100MB）。

只有在需要「离线安装、装完即用 ASR」的场景（如内网分发、无网环境部署）时，
才把模型预置回 `app/src/main/assets/dolphin/`：

```powershell
python scripts/fetch_asr_model.py          # 缺失才下载，支持断点续传
python scripts/fetch_asr_model.py --check  # 只检查是否就绪
```

> 预置后 APK 会增大约 100MB。镜像源为 `hf-mirror.com`；
> 不可达时脚本会提示手动下载地址（HuggingFace 官方仓库）。
> 预置的模型优先级高于下载版：只要 assets 完好就一直用它，不走网络。
>
> Mirror: `hf-mirror.com`; the script prints a manual download URL when unreachable.
> All ASR models and custom subtitle fonts are downloaded on demand at runtime into `filesDir` (not bundled in the APK).

## 构建命令 / Commands

```powershell
# Debug 包（开发测试）
gradle.bat assembleDebug

# Release 包（正式分发，必须！见 RELEASE_SIGNING.md）
# 主线仅发 standard，产物：app\build\outputs\apk\standard\release\Aura-Lens-v<版本>-standard.apk（单 APK，arm64-v8a）
gradle.bat :app:assembleStandardRelease -x lintVitalStandardRelease

# Google Play 合规构建（关闭应用内 GitHub 更新检查与网页直链嗅探入口）
gradle.bat :app:bundleStandardRelease -PplayStore=true -x lintVitalStandardRelease

# 依赖许可证清单导出
gradle.bat :app:dumpDependencies
python scripts/gen_licenses.py
```

> ⚠️ **正式分发只允许 Release 包**：Release 使用项目私有签名（`my-upload-key.jks`），
> Debug 包使用公开的 Android debug key（密码 `android`），外发 Debug 包可被任何人重签伪造更新。
>
> ⚠️ **Only release APKs for distribution**: debug keys use the publicly known password `android`.

---

## 🤖 GitHub Actions 云端自动构建与发布 / CI Auto-Release

已配置 [`.github/workflows/release-apk.yml`](../.github/workflows/release-apk.yml)，在以下情况自动触发：
- `push` 到 `main` 分支，或推送 `v*` 标签（如 `v2.8.21`）
- GitHub Actions 页面手动触发 `workflow_dispatch`（可选勾选 `play_store=true` 顺带产出 Google Play 合规 AAB）

流水线会自动完成：拉取子模块 → 安装 JDK 21 + Android SDK 37.0（NDK `30.0.16248370` / CMake `4.1.2`）+ Gradle `9.6.1` → 单条命令执行 `:app:testStandardDebugUnitTest :app:assembleStandardRelease` → 自动从 [`docs/CHANGELOG.md`](CHANGELOG.md) 提取对应版本更新说明 → 上传 Workflow Artifact 并创建/更新对应版本的 **GitHub Release**。

### 正式签名 Secrets 配置（推荐）
在 GitHub 仓库 `Settings → Secrets and variables → Actions` 添加以下 3 个 Repository Secrets 后，云端包将使用你的正式上传密钥签名（未配置时会自动生成临时密钥保证构建不中断）：
- `KEYSTORE_BASE64`：`my-upload-key.jks` 的 Base64 编码（PowerShell：`[Convert]::ToBase64String([IO.File]::ReadAllBytes("my-upload-key.jks")) | Set-Clipboard`）
- `STORE_PASSWORD`：Keystore 密码
- `KEY_PASSWORD`：Key 密码（`upload` alias）

---
