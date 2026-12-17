# Project status and technical handover

## 1. Executive summary

Mihon Upscale SE tried to make neural image upscaling useful while reading
low-resolution manhua/manhwa on a Redmi Pad SE (Snapdragon 680 / Adreno 610),
without ever making the reader wait. Results:

- The reader infrastructure works: original first, opt-in device profile,
  viewport-aware output size, error recovery, diagnostics, cache identity.
  It is in the last local release build (versionCode 63).
- Fast CPU sharpening ("Edge") was cheap (about 126 ms per page) but gave **no
  perceptible improvement** on 7 real pages.
- Neural upscaling **does** visibly improve the real test pages, but it is slow
  on this GPU. **ArtCNN C4F16 DS** gave the best quality/time balance among
  the models evaluated: about 5 s per 700×2000 segment, versus about 54 s for
  sudo UltraCompact and about 98 s for Real-ESRGAN.
- ArtCNN is integrated **in debug builds only**. In the real Webtoon reader no
  eligible segment was ready before display, and process memory grew
  (412→997 MiB). **No release enables it.** Continuous neural upscaling during
  fast reading is not validated and looked impractical under the tested
  conditions.

Development is suspended. See [AGENTS.md](AGENTS.md) before resuming.

## 2. Current release and Git state

| Item | Value |
|---|---|
| Base | upstream tag `v1.3.24` (`b69635f62bc06add90e9780654a50b6ad3597dc0`) |
| Branch | `mihon-upscale-se` (published as `main`) |
| Last functional commit | `984615c` — ArtCNN in SE debug builds (phase 1D.1) |
| Last local release build | versionCode **63**, `1.3.24-se-recovery`, package `app.mihon.upscale.se`, arm64-v8a, from commit `3a51022` (phase 1B). Built and signed locally (the release copy installed on the test tablet reports versionCode 60); **never published**. No APKs are in this repository. |
| Release builds contain | Phases 0A–1B and 1C (benchmark-only test changes). The later Edge and ArtCNN code is gated to debug builds. |

## 3. Implemented and verified (in release code)

Verified with JVM tests and on-device instrumentation tests on the Redmi Pad SE;
details are in the reports.

- **0A** Reproducible ARM64-only build. Bundled ncnn, **no QNN SDK required**
  (the native QNN backend compiles out). Separate package and signing key.
  [build-se.md](docs/build-se.md)
- **0B** Opt-in anonymous performance diagnostics with CSV export (no titles
  or URLs). [diagnostics-se.md](docs/diagnostics-se.md)
- **1A** Optional "Redmi Pad SE" profile (off by default). Real-ESRGAN
  animevideov3 2×, Vulkan FP32, tile 128. Viewport-aware output size, 80 %
  automatic threshold, 4/6/9 MP budget. Webtoon segments keep geometry.
  [profile-se.md](docs/profile-se.md)
- **1B** Failure recovery: typed outcomes, skip markers, at most one retry for
  transient errors, cache integrity checks, original always readable.
  [recovery-se.md](docs/recovery-se.md)

## 4. Experimental (debug builds only, `app.mihon.upscale.se.dev`)

- **ArtCNN C4F16 DS 2×** (model ID 20, MIT). It is in the model selector and
  is the SE profile model in debug builds. Output is byte-identical to the
  phase 1D reference. Cache revision `artcnn-w1-c1`, WebP90.
  [artcnn-integration-se.md](docs/artcnn-integration-se.md)
- **Edge CPU restoration** (`FastRestoration`). Removed from the selector in
  1D.1; `.dev` installs that had it selected keep it until changed.
  WebP95 cache and immediate swap for Edge only.
  [cache-presentation-se.md](docs/cache-presentation-se.md)
- Benchmark fixtures in `ReaderEnhancementCompletionTest` and the model
  conversion tools in `tools/ultralight/`.

## 5. Unfinished work (do not resume automatically)

- 2A deadline/scroll-aware preload, 3B hybrid fast + neural pipeline, 4B local
  chapter preparation: **not started**.
- Root cause of memory growth and jank in the real Webtoon reader with ArtCNN.
- Long (20–30 min) sustained session in the real reader, battery measurement,
  90 Hz validation.

## 6. Known bugs and limitations

- **Real Webtoon reader + ArtCNN (debug):**
  - Process PSS rose from 412 to 997 MiB in about 2 minutes of gestures, versus
    284–506 MiB with enhancement off.
  - Jank was 9.88 % vs 1.25 %, and p95 frame time 85 ms vs 34 ms.
  - Root cause is not isolated: candidates include bitmap retention and strip
    teardown. Treat this as a release blocker.
- **Neural results arrive after the page is shown.** In that session, 0 of 12
  eligible units were ready before first draw. The queue wait had a median
  of 31.7 s, and 5 stale `strip_revision_changed` jobs were recorded.
- A preload without a measured viewport uses a different cache identity and
  may not be reused when the real viewport arrives (documented in 1A).
- sudo UltraCompact with **tile 256** hit `VK_ERROR_DEVICE_LOST` after 165.8 s
  sustained. The cause is not isolated; tile 128 is the reference.
- Earlier zoom-during-swap test timeouts were not causally explained. The
  regressions pass with the profile on and off.
- The display ran at 60 Hz effective in all tests, even when 90 Hz was
  requested. Rotation was not tested in the full reader.
- Only one device and firmware was tested. Other devices are untested.

## 7. Build and installation

Build instructions are in [AGENTS.md](AGENTS.md#build) and
[docs/build-se.md](docs/build-se.md).

- Release builds need your own signing key: copy `keystore.properties.example`
  to `keystore.properties` (ignored by Git).
- The debug build installs side by side as `app.mihon.upscale.se.dev`.
- To use it: open the reader settings, then **Custom filter → Image
  enhancement → Redmi Pad SE → Automatic by resolution**.

## 8. Hardware capabilities and constraints (measured on the device)

| Item | Value |
|---|---|
| Device | Redmi Pad SE 11" `xun`, Android 15 `OS2.0.209.0.VMUMIXM` |
| Memory | `MemTotal` about 3.8 GB |
| Display | 1200×1920 panel, 1200 px reading width; 60 Hz effective |
| GPU / Vulkan | Adreno 610, Vulkan 1.1.128 |
| FP16 | packed yes, storage no, arithmetic no (all runs FP32) |
| Thermal | status `NONE` in every recorded session, up to about 5 min of continuous inference |
| Qualcomm HTP/QNN | not used on this target |

## 9. Model comparison (Redmi Pad SE, Vulkan FP32, tile 128, 2×)

**Measured on the device**, warm medians. Segment 5-03 is a real 700×2000
Webtoon segment upscaled to 1400×4000. Source:
[ultralight-neural-se.md](docs/ultralight-neural-se.md) and
[real-neural-validation-se.md](docs/real-neural-validation-se.md).

| Model | Params | Inference, 5-03 | Inference, 1.webp (728×1030) | Visual result* | License |
|---|---:|---:|---:|---|---|
| Real-ESRGAN animevideov3 | — | 97.8 s (1 run) | 54.7 s (1 run) | similar to sudo; more invented texture | BSD-3 |
| sudo UltraCompact | 304 716 | 53.6–54.7 s | 30.1 s | best cleanup of text artefacts | CC BY-NC-SA 4.0 |
| W2xEX Omni Mini V2 | 45 156 | 14.0 s | 7.9 s | slight | personal use only (not bundled) |
| ACNet F8B4 HDN | 2 748 | 3.07 s | 1.77 s | slight | MIT (not bundled) |
| ACNet F8B8 HDN | 5 116 | 5.02 s | 2.85 s | ≈ F8B4 | MIT (not bundled) |
| **ArtCNN C4F16 DS** | 12 340 | **5.05 s** (1D.1 integrated: 4.93 s) | 2.84 s | slight-useful to clear; keeps texture better than sudo | MIT |

\* Visual results are the AI's assessment of the three real test pages, made
on a computer display at the simulated 1200 px reading width. They were not
reviewed on the tablet screen or in a blind user test.

Reader end-to-end on the device, original shown → enhanced shown:

| Case | sudo | ArtCNN |
|---|---:|---:|
| 2.webp, paged | 36.8 s | 4.7–4.9 s |
| 5-03, Webtoon test fixture (240 px host) | 56.0 s | 6.7 s |

Earlier synthetic benchmark (1C, 600×900, native): Real-ESRGAN animevideov3
41.91 s, Waifu2x Fast 34.45 s, sudo 22.75 s.
[model-benchmark-se.md](docs/model-benchmark-se.md)

## 10. Performance and stability measurements

- **ArtCNN, isolated engine:** 5 min, 63 inferences, no failures, no
  `VK_ERROR_DEVICE_LOST`, no latency drift (5-03: 5.08 → 5.03 s), PSS
  332–381 MiB, thermal `NONE` (1D).
- **ArtCNN, real Webtoon reader:** about 130 s of automated gestures (5 s and
  3 s per gesture), see section 6. It is not a 20–30 min validation (1D.1).
- **Edge, synthetic pages:** 201 pages in 5 min, original→enhanced p50/p95
  283/318 ms, no failures, PSS 330–392 MiB (2B).
- **Coverage estimates (not measured):** ArtCNN at about 6.9 s per average
  segment could cover about 29 % / 43 % / 72 % / 100 % of segments read every
  2 / 3 / 5 / 10 s; sudo only 3–16 %. The real reader measurement (0/12 ready
  before display) shows that the existing on-demand preload does not reach
  these estimates.

## 11. Failed or abandoned approaches

- **Edge / native-resolution CPU sharpening** (3A, 3A.1, 2B, 2B.1). It was fast,
  but no perceptible difference at reading size on 7 real pages, and no
  regression. The limiting factor is source width (700–899 px shown at
  1200 px), which native-size sharpening cannot compensate.
- **Real-ESRGAN** for continuous reading: too expensive.
- **sudo UltraCompact**: useful restoration, too slow for reading (about 54 s
  per segment).
- **Omni Mini V2**: slower than ArtCNN with less benefit, and its license
  forbids redistribution.
- **ACNet**: fastest model but less visible benefit. B8 brought no gain over B4.
- **WebP lossless / PNG cache**: no visible gain over WebP95 for Edge;
  costlier.
- **FP16, tile 256, QNN/HTP**: not supported or unstable on this target.

## 12. Outstanding validation

- Explain or fix the real-reader memory growth and jank with ArtCNN.
- 20–30 min real-reader session with thermal and battery data.
- More real test pages (only 8 authorized private pages; only 3 used for
  neural evaluation), and a blind on-device visual review.
- 90 Hz, rotation and other devices.

## 13. Recommended starting point if development resumes

1. Build a debug APK and reproduce the real Webtoon session with diagnostics
   on: profile on vs off, same gestures. Find what retains memory before
   changing anything else.
2. Only then consider releasing ArtCNN as an opt-in, selective model
   (license-compatible, MIT).
3. Only after that, measure whether a deadline-aware preload (phase 2A) can
   raise the before-display coverage. Do not add a second scheduler.

## 14. Reports (Spanish, under `docs/`)

`build-se.md` (0A) · `diagnostics-se.md` (0B) · `profile-se.md` (1A) ·
`recovery-se.md` (1B) · `model-benchmark-se.md` (1C) · `fast-restoration-se.md`
(3A) · `perceptual-restoration-se.md` (3A.1) · `cache-presentation-se.md` (2B) ·
`real-manhua-validation-se.md` (2B.1) · `real-neural-validation-se.md` (1C.1) ·
`ultralight-neural-se.md` (1D) · `artcnn-integration-se.md` (1D.1). Each has a
sanitized CSV with the raw measurements. The private evidence archives
(real pages, comparison sheets, device traces) are **not** published.

## Commit hashes in the documentation

The reports and this file cite commit hashes from the private development
repository. That repository was a shallow clone, so the public history was
replayed without upstream ancestry: same files, authors, dates and messages,
but new hashes. The upstream base keeps its original upstream hash
(`b69635f62bc06add90e9780654a50b6ad3597dc0`, tag `v1.3.24` in
HaoweiLi97/mihon_img_upscale); here it is the root commit `bf068b5`.

| Development hash | Published hash | Commit |
|---|---|---|
| `b69635f` | `bf068b5` | Release Mihon Upscale 1.3.24 |
| `d4c2419` | `a400b84` | Set up reproducible ARM64 baseline for Mihon Upscale SE |
| `31be642` | `b705b28` | Add opt-in image enhancement diagnostics for Mihon Upscale SE |
| `c7328cd` | `9f23fef` | Add optional Redmi Pad SE profile and viewport-aware resolution |
| `3a51022` | `a384106` | Recover optional reader enhancement failures without blocking originals |
| `127619a` | `1b9e921` | Benchmark bundled enhancement models on Redmi Pad SE |
| `63138df` | `422e822` | Evaluate native-size CPU restoration in the SE debug reader |
| `c30c91b` | `8cd21fc` | Evaluate edge-aware CPU restoration on authorized manhua in SE debug |
| `8880123` | `ed8e963` | Keep Edge restoration intact in cache and show it without a cross-fade |
| `ea05331` | `04eac3f` | Validate Edge restoration on real manhua and keep release 63 |
| `34313e6` | `c4d3c4c` | Validate neural super-resolution on real manhua; keep release 63 |
| `5f73c66` | `f0577ea` | Evaluate ultralight neural upscalers on real manhua; keep release 63 |
| `984615c` | `d715baa` | Integrate ArtCNN C4F16 DS in SE debug builds; keep release 63 |
| `bd221c2` | `2c25232` | Prepare Mihon Upscale SE for public, unmaintained release |
