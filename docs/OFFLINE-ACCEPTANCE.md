# Offline V6.3 device acceptance

Use the actual final SCST model; do not substitute legacy TorchScript. Export the FP32 ONNX five-graph bundle, then run the shared `deployment/export_android_bundle.py` with the matching PyTorch reference and one or more real images. The helper checks source identity and matching bilingual captions, emits lossless RGB fixtures and float32 tensor references, tokenizer cases and a hash manifest.

## Mac build / host fixture tests

```bash
export JAVA_HOME="$HOME/.local/share/bicap-android-tools/jdk17/Contents/Home"
export ANDROID_HOME="$HOME/.local/share/bicap-android-tools/sdk"
export GRADLE_USER_HOME="$HOME/.local/share/bicap-android-tools/gradle"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
export BICAP_TEST_BUNDLE="$HOME/GitHub-Workspace/repositories/Image-Caption-EN-VN/deployment/models/onnx_scst_v63_android"
bash gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
```

The real-fixture JVM test is skipped only when `BICAP_TEST_BUNDLE` is not set. It checks package hashes, tokenizer and input tensor. For an additional real five-graph native integration test using desktop ONNX Runtime JNI (not the Android device):

```bash
BICAP_TEST_NATIVE_HOST=1 bash gradlew testDebugUnitTest
```

This optional test checks numerical vision parity and both final captions through the same Kotlin host decoder. It does not certify Android native execution. The desktop dependency is test-only.

## Physical device

Enable USB debugging on your own device and connect it. Install the debug build, open the app once to create its model directory, and then copy the trusted package:

```bash
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell mkdir -p /sdcard/Android/data/com.example.android_image_caption/files/bicap-v63
adb push "$BICAP_TEST_BUNDLE/." /sdcard/Android/data/com.example.android_image_caption/files/bicap-v63/
bash gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.android_image_caption.caption.offline.OfflineDeviceParityTest
```

In the app, tap **Verify offline model**; after successful verification, select **Offline only**. Verification is deliberately per process and checks the real Android raster, vision output tolerance, exact EN/VI text and samples memory and latency. A conservative available-RAM guard can reject devices; a passing smoke test is not a peak-memory benchmark. Only use packages produced by the trusted local exporter; hashes detect inconsistency, not provenance.

Before production: held-out image parity and metrics, token/step parity, repeated inference, thermal/peak RSS, camera/TTS and cancellation, actual ARM64 device performance, and quantized FP16/int8 evaluation. The FP32 profile is large and not claimed mobile-optimized.
