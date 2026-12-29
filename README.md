# BiCap Android (`bicap-android`)

[![Android CI](https://github.com/DoDucDat642004/bicap-android/actions/workflows/android.yml/badge.svg)](https://github.com/DoDucDat642004/bicap-android/actions/workflows/android.yml)

Native Kotlin Camera2 and Text-to-Speech Android client for **SwinV2-BiCap V6.3**, supporting online FastAPI v1 inference (`RemoteCaptionEngine`) and offline on-device 5-graph ONNX Runtime CPU inference (`OfflineCaptionEngine`).

```text
Camera2 / MainActivity
  └── CaptionRepository (Online default | Offline only)
        ├── RemoteCaptionEngine  ──► POST /caption (API v1, cancellable OkHttp)
        └── OfflineCaptionEngine ──► SHA-256 + fixture-verified local V6.3 ONNX bundle
              └── BicubicRgb (384x384) -> vision -> {en,vi}_prefill -> BeamDecoder/{en,vi}_step -> SentencePieceDecoder
```

## Key Capabilities

- **Explicit Routing**: Defaults to **Online** mode; switching to **Offline only** never transmits images over the network.
- **Per-Process Native Integrity Gate**: Before offline inference is enabled, the app verifies `sha256.json`, `tokenizer_contract.json` (including UTF-8 byte-fallback decode cases), Pillow-compatible `384×384` bicubic RGB preprocessing, ONNX Runtime `extended` optimization vision parity, exact bilingual captions, and available device RAM.
- **Clean Separation**: Model weights (`~1.05 GiB` FP32 baseline) live in app-scoped external storage (`bicap-v63/`) rather than APK assets or Git. Legacy prototype files are archived under `legacy/`.

## Build & Host Verification

Requires **JDK 17**, **Android SDK 35**, and **Build Tools 35.0.0**. Configure `CAPTION_API_URL` in gitignored `local.properties` (see `local.properties.example`) or environment variables (`http://10.0.2.2:8000/caption` for the Android emulator; release builds enforce HTTPS).

```bash
bash gradlew testDebugUnitTest assembleDebug
```

With a real exported bundle pointed to by `BICAP_TEST_BUNDLE` and `BICAP_TEST_NATIVE_HOST=1`, all `11/11` behavioral host JUnit tests pass (including `0.0` raster max error, `0.0` vision max error, and exact EN/VI captions through desktop ONNX Runtime JNI).

## Offline Bundle Preparation & Device Acceptance

Generate the Android bundle from a verified V6.3 checkpoint using `deployment/export_android_bundle.py` in [bicap-image-captioning](https://github.com/DoDucDat642004/bicap-image-captioning), then follow [docs/OFFLINE-ACCEPTANCE.md](docs/OFFLINE-ACCEPTANCE.md) to push the package via `adb` and run `OfflineDeviceParityTest` on a physical ARM64 Android device.
