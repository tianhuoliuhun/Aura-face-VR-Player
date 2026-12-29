# Repository Guidelines (AGENTS.md)

## Release Bump Requirements

Whenever bumping a version (`vX.Y.Z`) and creating a release tag, follow the mandatory checklist in [`docs/BUILD_AND_RELEASE.md`](docs/BUILD_AND_RELEASE.md#-%E6%AF%8F%E6%AC%A1%E5%8D%87%E7%89%88%E6%9C%AC%E5%BF%85%E6%9F%A5%E6%B8%85%E5%8D%95--release-bump-checklist):

1. **Version & Changelog**: Bump `versionCode` / `versionName` in `app/build.gradle.kts`, add bilingual notes at top of `docs/CHANGELOG.md`, sync `README.md` badge & artifact name, sync `docs/BUILD_AND_RELEASE.md` example tag.
2. **R8 / ProGuard**: For any new native `.so` / SWIG / reflection / JNI-callback dependency, add `-keep` (and `-dontwarn` if needed) in `app/proguard-rules.pro`.
3. **Licenses & Privacy**: Keep `THIRD_PARTY_NOTICES.md`, `NOTICE`, `docs/PRIVACY_AND_LICENSES.md`, and `docs/MODEL_LICENSES.md` accurate — explicitly disclose any GPL/AGPL components and any network/P2P IP exposure.
4. **Manifest Safety**: Ensure no temporary/test `Activity` with `android:exported="true"` ships in `AndroidManifest.xml`; check `-PplayStore=true` (`BuildConfig.ENABLE_*`) gating where applicable.
5. **5-Locale i18n & Wording**: All user-facing strings must be localized across `values/`, `values-en/`, `values-ja/`, `values-ko/`, `values-zh-rTW/` (no hardcoded UI Chinese); clean up stale or sensitive legacy labels.
6. **Docs & CI Discipline**: Keep `docs/FEATURES.md` and `docs/ARCHITECTURE.md` in sync; tag doc-only commits with `[skip ci]`.
