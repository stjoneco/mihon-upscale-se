# Mihon Upscale SE

> [!IMPORTANT]
> **Project status: On standby / Unmaintained**
>
> Mihon Upscale SE is an experimental personal project created primarily using AI coding agents. It was developed specifically for the Xiaomi Redmi Pad SE (Snapdragon 680 / Adreno 610), with the goal of improving low-resolution manhua and manhwa while maintaining a responsive reading experience.
>
> Active development has been suspended indefinitely, and this project will most likely remain unmaintained. It is shared as-is in case someone with the same device or similar hardware finds the implementation or research useful.
>
> This is an unofficial fork, not an official Mihon project. Compatibility with other devices is not guaranteed.

An Android manga reader based on
[HaoweiLi97/mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale)
`v1.3.24`, itself a fork of [Mihon](https://github.com/mihonapp/mihon). It adds
image enhancement with ncnn/Vulkan. This fork adds device-specific tuning,
diagnostics and on-device measurements for one tablet.

No APKs are published. Build from source if you want to try it.

## Target hardware

Xiaomi Redmi Pad SE 11" (`xun`): Snapdragon 680, Adreno 610 (Vulkan 1.1.128,
no FP16 storage or arithmetic), ARM64, about 4 GB RAM, 1200×1920 display.
Tested only on Android 15 (HyperOS `OS2.0.209.0.VMUMIXM`). Builds are
`arm64-v8a` only.

## Differences from upstream

- Separate package `app.mihon.upscale.se` and its own signing key, so it
  installs side by side with upstream. Built without the Qualcomm QNN SDK.
- **Redmi Pad SE profile** (optional, off by default): Real-ESRGAN
  animevideov3 2×, Vulkan FP32, tile 128. The output size follows the
  measured reader viewport. Pages already wide enough stay original, and
  Webtoon segments keep their geometry.
- **Error recovery**: the original page always stays readable. Transient
  failures are retried once at most, and deliberate skips are remembered.
- **Performance diagnostics** (opt-in): anonymous per-page timing CSV
  (no titles or URLs) with memory and thermal samples.
- Upstream CI release/website workflows, funding links and issue templates
  were removed. The build workflow only runs when started manually.

## Experimental (debug builds only)

- **ArtCNN C4F16 DS 2×** (MIT): a 12 340-parameter luma network converted
  to ncnn. It is about 10× faster than sudo UltraCompact on this GPU, with
  most of its visible benefit on the test pages. Not enabled in release builds,
  because the real Webtoon reader showed memory growth and results that
  arrived only after the page was displayed.
- **Edge CPU sharpening**: fast, but no perceptible improvement on real pages.

## Measured results (Redmi Pad SE, Vulkan FP32, tile 128)

Inference time for one real 700×2000 Webtoon segment, upscaled 2× (warm
median, on the device):

| Model | Time | Notes |
|---|---:|---|
| Real-ESRGAN animevideov3 | 97.8 s | single run |
| sudo UltraCompact | 53.6–54.7 s | best text cleanup |
| W2xEX Omni Mini V2 | 14.0 s | personal-use license, not bundled |
| ACNet F8B4 HDN | 3.07 s | less visible benefit |
| ArtCNN C4F16 DS | 5.05 s | best balance observed; debug only |

Quality judgements come from an AI review of 3 private real pages on a
computer display, not from a blind user study. Continuous neural upscaling
while reading quickly was **not** achieved. See
[PROJECT_STATUS.md](PROJECT_STATUS.md) for all numbers, limitations and
known bugs.

## Build

Requirements: JDK 21, Android SDK platform `android-37.2`, build-tools 37.0.0,
NDK `28.2.13676358` and `29.0.14206865`, CMake 3.22.1. ncnn is bundled in
`third_party/`.

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug -Pdist=local     # installs as app.mihon.upscale.se.dev
```

A release build (`:app:assembleRelease`) needs your own signing key: copy
`keystore.properties.example` to `keystore.properties`. More details are in
[docs/build-se.md](docs/build-se.md) (Spanish) and [AGENTS.md](AGENTS.md).

## Installation and use

Install the APK with `adb install` or a file manager (Android 8.0+). To
enable enhancement, open the reader settings, then **Custom filter → Image
enhancement**. Optionally choose **Redmi Pad SE → Automatic by resolution**.
Turning **Image enhancement** off always returns to the original pages.

## Documentation

- [PROJECT_STATUS.md](PROJECT_STATUS.md): handover, measurements, known bugs.
- [CHANGELOG.md](CHANGELOG.md): fork milestones (above the inherited upstream log).
- [AGENTS.md](AGENTS.md): architecture and rules for future (human or AI) contributors.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): licenses of bundled code and model weights.
- `docs/*-se.md`: per-phase technical reports (Spanish) with sanitized CSV data.

## Credits

- [Mihon](https://github.com/mihonapp/mihon) and Tachiyomi contributors.
- [HaoweiLi97/mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale),
  the image-enhancement fork this project is based on.
- [ncnn](https://github.com/Tencent/ncnn) (Tencent).
- Model authors: Real-CUGAN (Bilibili AI Lab), Real-ESRGAN (Xintao Wang et
  al.), waifu2x (nagadomi) and the nihui ncnn ports. Also sudo UltraCompact,
  SPAN NomosUni (Philip Hofmann), ArtCNN (Artoriuz),
  [Anime4KCPP](https://github.com/TianZerL/Anime4KCPP) (TianZerL) and Anime4K
  (bloc97).

## License

Source code: [Apache License 2.0](LICENSE), unchanged from upstream:

```text
Copyright © 2015 Javier Tomás
Copyright © 2024 Mihon Open Source Project
```

Bundled model weights and native libraries keep their own licenses. Some are
**non-commercial** (sudo UltraCompact, CC BY-NC-SA 4.0); see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). This project hosts no manga
content and is not affiliated with Mihon or any content provider.
