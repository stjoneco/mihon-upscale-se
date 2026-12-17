# Mihon Upscale SE — instructions for coding agents

## Status: on standby — read this first

Development is **suspended indefinitely**. The repository is published as-is.
**Do not resume unfinished phases automatically** (for example 2A adaptive
preload, 3B hybrid pipeline or chapter preparation, all from
`TAREAS_AGENTE.md`). Only work on what a human explicitly asks for, one
task at a time. Start by reading [`PROJECT_STATUS.md`](PROJECT_STATUS.md),
then the phase report relevant to the request.

`TAREAS_AGENTE.md` (Spanish) is the original phase plan, kept for history.
Its ordering and assumptions predate the measurements; where it conflicts
with `PROJECT_STATUS.md` or the reports in `docs/`, the measurements win.

## Purpose and target

Unofficial fork of [HaoweiLi97/mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale)
(itself a fork of Mihon) tuned for one device: **Xiaomi Redmi Pad SE 11"
(`xun`)**. Hardware: Snapdragon 680 (SM6225), Adreno 610, 4× Cortex-A73-class
plus 4× Cortex-A53-class, ARM64/NEON, about 4 GB RAM, eMMC 5.1, 1200×1920 panel
up to 90 Hz. Tested on Android 15 (`OS2.0.209.0.VMUMIXM`). Vulkan 1.1.128:
FP16 packed yes; **FP16 storage and arithmetic not advertised**.

Goal: improve low-resolution colour manhua and manhwa without ever making
the reader wait. Clean sources should normally stay original.

- Base: tag `v1.3.24` = `b69635f62bc06add90e9780654a50b6ad3597dc0`.
- Package: `app.mihon.upscale.se` (debug: `app.mihon.upscale.se.dev`).
- Last local release build: versionCode 63, `1.3.24-se-recovery`. It was
  never published as a GitHub release.

## Build

See [`docs/build-se.md`](docs/build-se.md) (Spanish) for full details.

- JDK 21 (Gradle needs ≥21; code targets JVM 17), Gradle wrapper 9.8.1, AGP 9.4.1.
- Android SDK: platform `android-37.2`, build-tools 37.0.0, NDK `28.2.13676358`
  (app JNI) and `29.0.14206865` (catalogue), CMake 3.22.1.
- ncnn 20260113 prebuilt is in `third_party/` (no download needed). The QNN SDK
  is **not** required: the native QNN backend compiles out when `QNN_SDK_DIR`
  is empty. The `qnn-runtime` AAR is still resolved by Gradle.
- Only `arm64-v8a` is built.

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug -Pdist=local            # app.mihon.upscale.se.dev
./gradlew :app:assembleRelease -Pdist=local          # needs keystore.properties (see example)
./gradlew :app:testDebugUnitTest --tests '*SeResolutionPolicyTest' \
  --tests '*EnhancementRecoveryTest' --tests '*EnhancementDiagnosticsTest' \
  --tests '*QnnPrecisionPolicyTest' -Pdist=local
./gradlew :app:assembleDebugAndroidTest -Pdist=local
```

Instrumentation tests run on the tablet through
`adb shell am instrument -w -e class <Class>#<method> app.mihon.upscale.se.dev.test/androidx.test.runner.AndroidJUnitRunner`.
Several benchmark tests only run with extra `-e` arguments (see below).

## Architecture (image enhancement path)

| Area | File | Role |
|---|---|---|
| Decode + dispatch | `app/.../data/coil/TachiyomiImageDecoder.kt` | Decodes at source resolution, reads valid cache, applies the SE resolution decision, runs the selected model (or the Edge CPU path), hands the bitmap to the cache writer. Owns skip/failure classification. |
| Model registry + JNI | `app/.../util/waifu2x/Waifu2x.kt` | Model IDs (`MODEL_*`, `w2xExModelFor`), init per family, precision/backend resolution, asset extraction (`extractModelsToCache`), on-demand downloads. |
| Native | `app/src/main/cpp/waifu2x.cpp`, `waifu2x_jni.cpp`, `waifu2x_fused_*.comp` | ncnn Vulkan, tiling (block size), BGR [0,1] normalisation, fused pre/post shaders, alpha handled outside the graph, abort flag. |
| Queue / preload | `app/.../util/waifu2x/ImageEnhancer.kt` | Single worker, priorities, cancellation and retries. **Do not add another scheduler.** |
| Cache | `app/.../util/waifu2x/ImageEnhancementCache.kt` | `getConfigHash` (identity), WebP writer, atomic `.tmp`→rename, integrity check, skip markers, `CacheEvent.Saved`. |
| SE profile | `app/.../util/waifu2x/SeResolutionPolicy.kt` | `SeProfile` (model, FP32, tile 128, MP budget), `SeViewport`, output-size decision (80 % automatic threshold). |
| Recovery | `EnhancementRecovery*`, see `docs/recovery-se.md` | Typed outcomes, one bounded retry for transient errors, original always kept. |
| Diagnostics | `app/.../util/waifu2x/EnhancementDiagnostics.kt` | Opt-in anonymous event CSV (no titles/URLs), PSS + thermal samples. |
| Viewer | `ui/reader/viewer/ReaderPageImageView.kt`, `pager/PagerPageHolder.kt`, `webtoon/WebtoonPageHolder.kt` | Original first, cache observer, swap (280 ms cross-fade for neural, immediate for Edge), Webtoon segments from `ImageUtil.splitTallImageForReader` (≤2000 px, `webtoon_seg_N` variants). |
| Edge (CPU) | `app/.../util/image/FastRestoration.kt` | Debug-only experiment; no perceptible benefit (see status). |
| Settings UI | `presentation/reader/settings/ColorFilterPage.kt` | Enhancement toggle, Redmi Pad SE profile chips, model selector. |

Model IDs are stable integers persisted in preferences: never renumber.
ArtCNN is `MODEL_ARTCNN = 20` and is available in **debug builds only**:
assets in `app/src/debug/assets`, gated by `BuildConfig.DEBUG`. In debug,
`SeProfile.MODEL` is ArtCNN; in release it stays Real-ESRGAN animevideov3.

## Invariants (keep these)

- Original first: no I/O, inference, encoding or blocking waits on the main
  thread; never mutate the view hierarchy from `onDraw`.
- One inference at a time; bounded queues; no duplicate page/config jobs;
  keep generation/variant/revision guards and bitmap ownership rules
  (`enqueueSaveToCache` owns the bitmap once called).
- The cache key must include every output-affecting setting and a weights or
  recipe revision. Bump the revision (for example `ARTCNN_REVISION`) when
  output changes. Only atomic completed writes count as hits. Never delete
  originals.
- FP32 is the reference. Never force FP16 storage/arithmetic, CPU affinity,
  or tile 256 (sudo with tile 256 hit `VK_ERROR_DEVICE_LOST`).
- Never resize a whole long strip to the viewport height; keep segment geometry,
  Webtoon anchor and zoom.
- Feature flags stay default-off until proven on the device.

## Model integration / conversion

- ncnn models go through `initW2xEx`. Add a `w2xExModel(stem, scale, family)`
  entry plus a stable ID, a display name (`EnhancementDiagnostics.modelName`),
  a cache revision and the selector entry.
- The graph must accept and return 3-channel BGR in [0,1]. Luma-only networks
  (ACNet/ArtCNN) embed YUV conversion and bicubic chroma inside the graph:
  see `tools/ultralight/anime4kcpp_ncnn.py`. Verify exports against
  `tools/ultralight/anime4kcpp_reference.py` on the device output
  (ArtCNN: max |Δ| = 1/255).
- Verify each weight file's license and SHA-256 **before** bundling. Never bundle
  W2xEX models (Omni Mini V2 etc.: personal use only). sudo UltraCompact and
  AnimeJaNai are CC BY-NC-SA 4.0. See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Known bottlenecks (measured)

- Neural throughput: ArtCNN about 5 s, sudo about 54 s per 700×2000 segment
  (Vulkan FP32, tile 128). WebP90 cache encoding adds 0.8–1.3 s per unit.
- Real Webtoon reader with ArtCNN: 0/12 eligible units ready before display,
  queue median 31.7 s, process PSS rising 412→997 MiB, jank 9.9 % vs 1.25 %
  without enhancement. Root cause not isolated. **Fix or explain this
  before any release that enables ArtCNN.**
- Paged neural swap keeps a 280 ms cross-fade; viewer decode is about 100 ms.

## Testing and measurement rules

- Physical-device numbers come from the Redmi Pad SE only; label estimates,
  computer-screen visual reviews and hypotheses as such. Report p50/p95, cold
  and warm separately, and never claim device validation that was not run.
- Reusable fixtures: `ReaderEnhancementCompletionTest` (`validateRealNeural`
  `-e neuralModel N -e neuralInputs …`, `benchmarkBundledModel -e model N
  -e sample real`, `benchmarkFastReader`, `validateRealPages`),
  `ReaderProcessedSwapTest` (zoom/swap regressions, profile on and off),
  `FastRestorationTest`. Real inputs are copied with `run-as` into the
  `.dev` cache, never into the repo or APK.

## Security, privacy and licensing

- Never commit or publish: signing keys, `keystore.properties`,
  `local.properties`, APKs, device serials, logcat/diagnostic exports, private
  evidence archives, real manga/manhwa/manhua pages or derived comparisons,
  reading history, titles or source URLs. `.gitignore` covers the usual cases.
- Commits so far use the neutral identity `OpenCode <opencode@localhost>`.
- Keep upstream Apache 2.0 notices; do not relicense. Respect non-commercial
  model licenses.
- Use a distinct package and signing key for side-by-side experiments; do not
  replace the existing release key.

## Workflow (if work resumes)

1. Read this file, `PROJECT_STATUS.md`, `git status` and only the relevant
   files. Resolve symbols with `git grep`; do not invent APIs.
2. One task per independently revertible commit. Don't touch unrelated UI,
   sync, translations, dependencies or schemas.
3. Build with the Gradle wrapper and run the relevant tests. Report commands,
   pass/fail and anything not executed. Final responses list files, commands,
   results, limitations, the commit hash and the `git revert` rollback.
