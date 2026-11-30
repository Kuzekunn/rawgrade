# RawGrade

*[Leer en español](README.es.md)*

Real-time colour grading of RAW photos on Android.

- Opens DNG (including DNG 1.7 / JPEG XL-compressed files from recent phones) and other LibRaw-supported formats such as Sony ARW.
- GPU (GLES) grading with live preview: exposure, contrast, highlights, shadows, temperature, tint, saturation and vibrance, plus a histogram.
- Pinch-to-zoom and two-finger pan, double-tap 3×/fit, press-and-hold for before/after.
- Tap a slider's value to type an exact number.
- Named presets.

Stack: Kotlin + Jetpack Compose, LibRaw 0.22.3 (vendored, with a small JPEG XL tile decoder in `decoders/dng.cpp`) via the NDK, libjxl v0.11.1 (static).

## Download

Grab the APK from [Releases](https://github.com/Kuzekunn/rawgrade/releases). Android 10+ (arm64). You'll need to allow installing from unknown sources.

## Building

Requirements: Android SDK with NDK `27.2.12479018` and CMake `3.22.1`, JDK 17, Ninja (bundled with the SDK CMake), git.

```sh
# 1. Build static libjxl for the host and Android ABIs (clones libjxl on first run)
ANDROID_SDK_ROOT=/path/to/Android/Sdk third_party/build_jxl.sh

# 2. Build the app
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. Supported ABIs: `arm64-v8a`, `x86_64`. Release builds are signed with the standard Android debug key; use your own signing config for distribution.

`app/src/main/cpp/hosttest/` contains a small desktop harness that runs the decode/grade code on RAW files passed on the command line.

## Licence

RawGrade is MIT-licensed (see [LICENSE](LICENSE)). LibRaw is used under the LGPL 2.1 / CDDL 1.0 (see `app/src/main/cpp/libraw/`). libjxl is BSD-3-Clause.
