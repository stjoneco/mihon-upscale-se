# Third-party notices and redistribution restrictions

Mihon Upscale SE is distributed under the [Apache License 2.0](LICENSE),
inherited unchanged from [Mihon](https://github.com/mihonapp/mihon) and the
upstream fork [HaoweiLi97/mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale).
The Apache License covers the source code only. Bundled native libraries and
neural-network weights keep their own licenses, listed below. **Some of them
are non-commercial.** Anyone redistributing this repository or an APK built
from it must comply with every license, not only Apache 2.0.

## Native libraries in the source tree

| Component | Location | License |
|---|---|---|
| ncnn 20260113 prebuilt Android Vulkan SDK (Tencent) | `third_party/ncnn-20260113-android-vulkan/` | BSD 3-Clause, plus third-party terms listed in its [`LICENSE.txt`](third_party/ncnn-20260113-android-vulkan/LICENSE.txt). The static archives also contain glslang (Khronos; BSD 3-Clause/Apache 2.0/MIT mix, see the [glslang license](https://github.com/KhronosGroup/glslang/blob/main/LICENSE.txt)). The `LICENSE.txt` was added by this fork from the ncnn `20260113` tag because the prebuilt package lacked one. |
| LiteRT C headers 2.2.0 (Google) | `third_party/litert-c-2.2.0/` | Apache 2.0 (`LICENSE` in that directory). |

Binary dependencies resolved by Gradle at build time (not stored in Git)
keep their own licenses. Notably, `com.qualcomm.qti:qnn-runtime:2.49.0`
is inherited from upstream and its `libQnn*.so` libraries end up in every
built APK even though this fork compiles without the QNN SDK. It is
distributed by Qualcomm under Qualcomm's terms; check them before
redistributing an APK.

## Neural-network weights bundled in `app/src/main/assets`

All inherited unchanged from upstream (39 `.bin` + 39 `.param` files).

| Model | Directory | License / attribution |
|---|---|---|
| Real-CUGAN SE, Pro, Nose | `realcugan-models/`, `realcugan-pro-models/`, `waifu2x-models-nose/` | Bilibili AI Lab Real-CUGAN; ncnn conversion from nihui/realcugan-ncnn-vulkan (MIT) |
| Real-ESRGAN animevideov3, anime x4, general v3 | `realesrgan-models/` | Xintao Wang et al., Real-ESRGAN (BSD 3-Clause) |
| Waifu2x CUNet / UpConv7 | `waifu2x-models/`, `waifu2x-models-upconv7/` | nagadomi waifu2x; ncnn conversion from nihui/waifu2x-ncnn-vulkan (MIT) |
| **sudo UltraCompact 2×** | `sudo-ultracompact/` | **CC BY-NC-SA 4.0 — non-commercial only** (see its `ATTRIBUTION.txt`) |
| SPAN NomosUni multijpg-ldl 2× | `span-nomosuni/` | CC BY 4.0, Philip Hofmann (see its `ATTRIBUTION.txt`) |
| Anime4K GLSL shaders | `anime4k/` | bloc97, MIT (headers in each file; two files are Unlicense) |

Because sudo UltraCompact is CC BY-NC-SA 4.0, **APKs built from this
repository with the default assets must not be distributed commercially.**

## Weights added by this fork (debug builds only)

| Model | Location | License |
|---|---|---|
| ArtCNN C4F16 DS 2× | `app/src/debug/assets/artcnn/w1-c1/ArtCNN_C4F16_DS/` | MIT. The weights are by João Chrisóstomo ([Artoriuz/ArtCNN](https://github.com/Artoriuz/ArtCNN)), taken from the copy embedded in [Anime4KCPP v3.2.0](https://github.com/TianZerL/Anime4KCPP/tree/v3.2.0) (`core/include/AC/Core/Model/Param/ArtCNN.p`, MIT, TianZerL). Both license texts sit next to the weights. Converted without altering the weights by `tools/ultralight/anime4kcpp_ncnn.py`. |

The Anime4KCPP source is **not** included; only its MIT-licensed weight
values were converted. The Anime4KCPP video module is GPLv3 and was not used.

## Models downloaded on demand (not in this repository)

The inherited model selector can download these at run time. They are not
redistributed here:

| Model | Source | License |
|---|---|---|
| W2xEX Omni Mini V2, Universal Fast, Photo Small | Hugging Face `randomblock1/W2xEX-ESRGAN` (Waifu2x-Extension-GUI models) | Waifu2x-Extension-GUI license: **personal use only**; no redistribution permission. Do not bundle. |
| AnimeJaNai v2 UltraCompact | `Justin62628/animejanai-ncnn-vulkan` | CC BY-NC-SA 4.0 (non-commercial) |

## Tooling

`tools/ultralight/*.py` were written for this fork (Apache 2.0, like the rest
of the source). They read Anime4KCPP's MIT weight files, which must be
obtained separately.

## Content

This repository contains no manga, manhwa or manhua pages. The real pages
used during testing were private local files and were never committed.
