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

## 第一步（无需执行）：运行时按需下载模型 / On-demand model downloads

**默认不需要预置任何 ASR 或色块画质修复模型。** `v3.0.0` 起，所有语音与色块画质修复模型均托管于 GitHub Releases，首次使用时由 App 按需下载到设备私有目录 `filesDir`（支持 `Range` 断点续传、取消与启动自动清理旧模型缓存）：
- **`TinyASR` INT4（38 个 `.tzf.gz` 包，覆盖 75 种语言）**：`tinyasr-models-v1`
- **`YOLO11n-seg 640` 检测 + `LiteRestoreNetV2 256` 单帧修复**：`mosaic-detect-ncnn-v1`

因此 **clone 下来直接编译即可得到完整可用的 Release APK**（`v3.0.0` 实测 `60.44 MiB` / `63,377,510` 字节）。

> 仅在需要为旧版 `Sherpa-ONNX` 离线内网包预置 Dolphin 时，才需调用 `scripts/fetch_asr_model.py`：
>
> ```powershell
> python scripts/fetch_asr_model.py          # 缺失才下载，支持断点续传
> python scripts/fetch_asr_model.py --check  # 只检查是否就绪
> ```
>
> All `TinyASR` packs, deblocking restoration models, and custom subtitle fonts are downloaded on demand at runtime into `filesDir` (not bundled in the APK).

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
- `push` 到 `main` 分支，或推送 `v*` 标签（如 `v3.2.2`）
- GitHub Actions 页面手动触发 `workflow_dispatch`（可选勾选 `play_store=true` 顺带产出 Google Play 合规 AAB）

流水线会自动完成：拉取子模块 → 安装 JDK 21 + Android SDK 37.0（NDK `30.0.16248370` / CMake `4.1.2`）+ Gradle `9.6.1` → 单条命令执行 `:app:testStandardDebugUnitTest :app:assembleStandardRelease` → 自动从 [`docs/CHANGELOG.md`](CHANGELOG.md) 提取对应版本更新说明 → 上传 Workflow Artifact 并创建/更新对应版本的 **GitHub Release**。

### 正式签名 Secrets 配置（推荐）
在 GitHub 仓库 `Settings → Secrets and variables → Actions` 添加以下 3 个 Repository Secrets 后，云端包将使用你的正式上传密钥签名（未配置时会自动生成临时密钥保证构建不中断）：
- `KEYSTORE_BASE64`：`my-upload-key.jks` 的 Base64 编码（PowerShell：`[Convert]::ToBase64String([IO.File]::ReadAllBytes("my-upload-key.jks")) | Set-Clipboard`）
- `STORE_PASSWORD`：Keystore 密码
- `KEY_PASSWORD`：Key 密码（`upload` alias）
- `GOOGLE_SERVICES_JSON_BASE64`（可选，启用 Firebase Analytics）：`app/google-services.json` 的 Base64 编码（PowerShell：`[Convert]::ToBase64String([IO.File]::ReadAllBytes("app\google-services.json")) | Set-Clipboard`）

---

## ✅ 每次升版本必查清单 / Release Bump Checklist

每次升版（`vX.Y.Z`）打 tag 发布前，**必须逐项核对**：

1. **版本号与变更日志**
   - `app/build.gradle.kts` 递增 `versionCode` 与 `versionName`
   - `docs/CHANGELOG.md` 顶部新增对应版本中英双语更新说明（CI 自动从中提取 Release Notes）
   - `README.md` 同步下载徽章与产物名示例
   - `docs/BUILD_AND_RELEASE.md` 同步示例 tag
2. **原生库 / R8 混淆保护**
   - 若本版新增了任何包含 native `.so`、SWIG、反射或 C++ 回调的依赖，**必须在 `app/proguard-rules.pro` 补齐 `-keep` 与必要的 `-dontwarn`**（避免 Debug 正常但 Release 崩溃，参考 `v3.1.2` 的 `org.libtorrent4j.**`）
3. **开源许可与合规披露**
   - 若新增或替换了第三方库 / 模型，同步更新 `THIRD_PARTY_NOTICES.md`、`NOTICE`、`docs/PRIVACY_AND_LICENSES.md`、`docs/MODEL_LICENSES.md`
   - 特别检查 **GPL / AGPL** 传染性许可组件与 **P2P / 网络外发 / 公网 IP 暴露**等隐私披露是否如实写明
4. **Manifest 与安全检查**
   - 确保 `app/src/main/AndroidManifest.xml` 无临时测试/调试 `Activity`（尤其是 `android:exported="true"`）
   - 外部链接/入口功能需核对是否受 `-PplayStore=true`（`BuildConfig.ENABLE_*`）合规开关约束
5. **5 国语言与措辞检查**
   - 新增或修改的用户可见文案必须同步 `values/`、`values-en/`、`values-ja/`、`values-ko/`、`values-zh-rTW/`，避免硬编码中文
   - 检查是否存在过时、误导或敏感旧标签残留
6. **文档与提交纪律**
   - 功能变化同步更新 `docs/FEATURES.md`、`docs/ARCHITECTURE.md`
   - 纯文档提交带 `[skip ci]`，避免重复触发无意义的 APK 构建
   - 正式发版推送 `main` 与对应 `vX.Y.Z` tag，并在完成后确认 GitHub Release 绿灯

---
