# Third-party notices

> **Note:** This repository's current main branch is licensed under the GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`). Third-party upstream notices and historical pinned artifact licenses below remain unchanged for their respective versions.

## Shizuku API

The optional Bilibili restart feature uses `dev.rikka.shizuku:api` and
`dev.rikka.shizuku:provider` version `13.1.5` from
[RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API).
Copyright (c) 2021 RikkaW. Licensed under the MIT License; the complete text is
provided in `third_party/Shizuku-API-LICENSE.txt`.

## GTCRN speech enhancement

The optional audio rescue speech model is GTCRN, trained on DNS3, from
[Xiaobin-Rong/gtcrn](https://github.com/Xiaobin-Rong/gtcrn), pinned to commit
`502ebfab64da7c4a9af78dcb9c6ceef1ebb01c73`, file
`stream/onnx_models/gtcrn_simple.onnx` (SHA-256
`b4718df6228e7bdf1a8a435cf98f838636eb2fd331acabf86ba87c5192ebcb87`).
Copyright (c) 2024 Rong Xiaobin. MIT license; see
`third_party/GTCRN-LICENSE.txt`. The streaming spectral contract is adapted with
a shared complex speech mask applied to the original stereo spectra, causal
rate conversion and transactional rollback of each track's state.
The model weights are not included in the APK. They are downloaded or imported
explicitly by the user and checked against the pinned size and SHA-256.
ONNX Runtime Android 1.32.0 is provided by Microsoft under the MIT license;
the versioned upstream texts are preserved as
`third_party/ONNXRuntime-LICENSE.txt` and
`third_party/ONNXRuntime-ThirdPartyNotices.txt` from
https://github.com/microsoft/onnxruntime/tree/v1.32.0.
Only the Java bridge is packaged in the APK. The native ARM runtime is extracted
from the user-downloaded original 1.32.0 Android AAR, after archive and individual
library verification. License notices continue to apply to these optional files.

## Material Design Icons

The enhancement, appearance and compatibility section icons, and the entry-row
icons in the compatibility section, use Google's
[Material Design Icons](https://github.com/google/material-design-icons), pinned
to commit `0cbb08816df07faaae3dca060d4ebb10b66c214f`:

- `src/image/auto_fix_high/materialicons/24px.svg`
- `src/image/palette/materialicons/24px.svg`
- `src/action/extension/materialicons/24px.svg`
- `src/action/build/materialicons/24px.svg`
- `src/action/cached/materialicons/24px.svg`
- `src/image/auto_awesome/materialicons/24px.svg`
- `src/image/flash_on/materialicons/24px.svg`
- `src/hardware/smart_toy/materialicons/24px.svg`

The SVG paths were converted to Android VectorDrawable resources with their
original 24-by-24 geometry. Non-drawing SVG bounds were omitted, and the fill is
white so the existing theme tint can be applied. No icon font or runtime library
is included. Licensed under the Apache License, Version 2.0; the complete upstream
license is provided in `third_party/MaterialDesignIcons-LICENSE.txt`.

## AndroidLiquidGlass

The experimental Liquid skin contains an Android View/Drawable adaptation of the
rounded-rectangle refraction shader from
[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass), based on
upstream commit `65ab177e90e5c1d8c62e70cf7755841982da65f6`.

Copyright 2025 Kyant

Licensed under the Apache License, Version 2.0. The complete license text is
provided in `third_party/AndroidLiquidGlass-LICENSE.txt`.

The adapted implementation has been changed to use Android Views and Drawables,
an Activity-scoped static Monet backdrop source, bounded bitmap storage, explicit
API-level backends, and the module's own lifecycle and recovery protocol. It does
not include the upstream Compose Multiplatform component or rendering framework.

## AndroidLiquidGlassView

The Liquid skin also adapts the safe rounded-rectangle gradient and linear-sRGB
color treatment from
[QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView),
version `1.0.5`.

Shader portions: Copyright (c) 2025 QmDeve

Repository license: Copyright ©️ 2025 Donny Yale

Licensed under the MIT License. The complete license text is provided in
`third_party/AndroidLiquidGlassView-LICENSE.txt`.

The module keeps its existing Activity-scoped static underlay, bounded bitmap,
Drawable integration, API 31 blur fallback, API 27 translucent fallback, and
renderer recovery protocol. It does not include the upstream View component or
its per-frame View-tree recording implementation.

## Markwon

The module uses
[Markwon](https://github.com/noties/Markwon), version `4.6.2`, to parse GitHub
Release Markdown and render it as Android-native `Spanned` text. Only the core
artifact is included; HTML, image loading, WebView, syntax highlighting and
other optional extensions are not included.

Copyright 2019 Dimitry Ivanov

Licensed under the Apache License, Version 2.0.

## Meguviz libraries

The module uses [Meguviz BOM](https://github.com/Meguvizarchic/MeguvizBom)
version `1.2.0` to align these runtime libraries.

- [MeguvizRef](https://github.com/jichuo1/MeguvizRef) for reflective member lookup.
- [MeguvizHook](https://github.com/jichuo1/MeguvizHook) for the libxposed 102
  backend and the DEX-to-reflection bridge.
- [DexMeguviz](https://github.com/Meguvizarchic/DexMeguviz) for bounded host DEX
  queries in the background adaptation stage.
- [MeguvizUI](https://github.com/jichuo1/MeguvizUI) for native settings views,
  frame-based prewarming and the MeguvizAndroid window bridge.
- [MeguvizAndroid](https://github.com/jichuo1/MeguvizAndroid) for Android runtime
  and window helpers.
- [MeguvizDrawable](https://github.com/jichuo1/MeguvizDrawable) for diagnostic
  status indicators.

Copyright © jichuo1

Licensed under the Apache License, Version 2.0. See each upstream repository for
its complete license text and notices.

## Meguviz Media and Memory

Frame interpolation uses MeguvizMedia 1.2.3 (GNU General Public License v3), published with
MeguvizRIFE and the MeguvizCompute ncnn backend in one Android native library.
The module packages that library for each supported ARM ABI. Its distribution
source identities and license texts are delivered with the optional `.bilp` plugin
and upstream MeguvizMedia release archive rather than stored under this app module's
`src/main/assets/licenses/` directory.
The optional Qualcomm motion estimator and its JNI bridge are built for both
ARM ABIs from the same release's published source archive.
The RIFE v4.22 Lite weights (`flownet.param` / `flownet.bin`, total `9,788,693` bytes)
are packaged as `MODEL_ASSET` entries inside the official `.bilp` interpolation plugin,
pinned to `nihui/rife-ncnn-vulkan` commit `ad851b02847f180dc63b0c04dc1ac381196f7736`
(`models/rife-v4.22-lite/`), and retain their separate upstream provenance and license.
[MeguvizMedia](https://github.com/Meguvizarchic/MeguvizMedia)

Frame preparation, GTCRN model loading and large chapter-preview image downloads
use MeguvizMemory 1.2.2 for budgeted native buffers and scoped borrowing.
MeguvizMemory is distributed under the Apache License, Version 2.0.
[MeguvizMemory](https://github.com/Meguvizarchic/MeguvizMemory)

## Lumen Coacervation Engine

The module uses
[Lumen Coacervation Engine](https://github.com/jichuo1/LumenCoacervationEngine),
version `1.6.2` (`lumen-engine`, `lumen-motion`), for the visual materials and
motion of host and module surfaces.

Copyright 2026 jichuo1

Licensed under the Apache License, Version 2.0. `lumen-engine` also contains
portions adapted from AndroidLiquidGlass (Apache License, Version 2.0),
AndroidLiquidGlassView (MIT License) and the Android Open Source Project (Apache
License, Version 2.0). Its AAR carries the complete records at
`assets/lumen/licenses/`.

## Android 边界拉伸采样坐标

- 来源：Android Open Source Project 的 `EdgeEffect.java` 与 `StretchEffect.cpp`。
- 用途：保持系统回弹动画，补偿前景玻璃中背景图片的采样位置。
- 版权：Copyright 2010, 2021 The Android Open Source Project。
- 许可证：Apache License 2.0（项目已有对应许可证全文）。
- 原始工程：https://android.googlesource.com/platform/frameworks/base/

## dafeiyu-cleaner

The "Hide AI comments and replies" setting scores a comment's author nickname, level
and text. Its rule patterns and weights are ported from the offline detector of
[liyupi/dafeiyu-cleaner](https://github.com/liyupi/dafeiyu-cleaner)
(`dafeiyu-cleaner/src/detector.js`, upstream commit
`32866038316f81d77557f20a213b8c3723bf9ce0`).

Copyright (c) 2026 大肥鱼消除计划 contributors

Licensed under the MIT License; the complete text is provided in
`third_party/dafeiyu-cleaner-LICENSE.txt`.

The port is rewritten in Kotlin and changed: avatar analysis, signature, verification
and page-level repeat rules are not included; a few generic phrases are weakened, rules
tied to one video are dropped, signals that cannot be read are never scored, and the
rules are matched on the module's normalized text. No upstream code, assets or fonts
are included.

## Built-in video super-resolution shaders

The built-in pure-GLES3 video enhancement pipeline transpiles and adapts the following
upstream shader algorithms to GLES 3.00 es (`mediump` FP16). Complete verbatim license
texts are provided both under `third_party/` and bundled inside the APK under
`Bilibili_Innocent_Lab/app/src/main/assets/licenses/visual-sr/`:

- **CuNNy (`CuNNy-fast-DS`)**: Copyright (c) 2024 funnyplanter
  ([funnyplanter/CuNNy](https://github.com/funnyplanter/CuNNy)). Licensed under the
  GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`). Full license
  texts: `third_party/CuNNy-LGPL-3.0.txt` and `third_party/GPL-3.0.txt` (bundled in
  `assets/licenses/visual-sr/CuNNy-LGPL-3.0.txt` and `assets/licenses/visual-sr/GPL-3.0.txt`).
  Adapted by transpiling weights and passes to GLES 3.00 es (`mediump` FP16).
- **ArtCNN (`ArtCNN-C4F16-DS`)**: Copyright (c) 2024 João Chrisóstomo
  ([Artoriuz/ArtCNN](https://github.com/Artoriuz/ArtCNN)). Licensed under the MIT License.
  Full text: `third_party/ArtCNN-MIT.txt` (bundled in `assets/licenses/visual-sr/ArtCNN-MIT.txt`).
  Adapted by splitting 16-channel layers into two 2-MRT GLES 3.00 es passes.
- **Anime4K (`Restore CNN S` + `Clamp_Highlights`)**: Copyright (c) 2019 bloc97
  ([bloc97/Anime4K](https://github.com/bloc97/Anime4K)). Licensed under the MIT License.
  Full text: `third_party/Anime4K-MIT.txt` (bundled in `assets/licenses/visual-sr/Anime4K-MIT.txt`).
  Adapted to GLES 3.00 es (`mediump` FP16) with fused highlight clamping.
- **MWSR (MoonlightWeb Super Resolution)**: Copyright (c) 2026 Bruno Martin
  `<brunoocto@gmail.com>` ([linckosz/moonlight-web](https://github.com/linckosz/moonlight-web),
  `mwsr/` directory — licensed under MIT separately from the parent repository's GPL-3.0).
  Full text: `third_party/MWSR-MIT.txt` (bundled in `assets/licenses/visual-sr/MWSR-MIT.txt`).
  Adapted with soft-tuned live-action gain/clamp coefficients and `highp` gradient
  normalization for mobile GLES 3.0 GPUs.

## Auto super-resolution scene classifier weights & test fixtures

- **Optional plugin classifier weights**: `Bilibili_Innocent_Lab/plugins/visual-sr-cls/src/main/models/auto_cls_weights.bin`
  (`BIL2`, `mv3s_full_224_int8`, `985,733` bytes, SHA-256
  `d5c1c62993f49834858c5bde0d2c7df5f7e41a6eb964095d70d77c8331917df8`; extracted out of
  the main APK and distributed inside the optional official `com.bilab.plugin.visual.sr_cls`
  `.bilp` plugin).
  - **Provenance disclosure gap**: This repository's commit history (`ac49078c`) records
    the architecture label (`INT8 MobileNetV3-Small`) without recording upstream
    pretraining weight lineage (e.g., whether initialized from torchvision / ImageNet
    pretrained weights), training dataset sources/rights, or an explicit standalone
    weight license. The model author must supply verifiable provenance, dataset
    compliance documentation, and weight licensing terms before public redistribution.
- **Unit-test fixture disclosure**: `Bilibili_Innocent_Lab/plugins/visual-sr-cls/src/test/resources/visual_sr/golden_vectors_mini.json`
  contains three 224×224 RGB frame extracts labeled with Bilibili video IDs
  (`bili_BV1cVezz2ESG_f05`, `bili_BV1DCo1Y8EMw_f04`, `bili_BV1yfWVzXEKx_f04`).
  These third-party video frames should be evaluated for redistribution rights and
  replaced with synthetic or permissively licensed (e.g., CC0) fixtures prior to
  public release.

## Auto HDR color and transfer standards

The built-in Auto HDR inverse tone-mapping pipeline (`VisualHdrGlPass`) is an original
implementation written directly against published public broadcast and display standards:
ITU-R BT.709, ITU-R BT.2020, ITU-R BT.2408, ITU-R BT.2100 (HLG), SMPTE ST 2084 (PQ),
SMPTE ST 2086, and CTA-861.3 static metadata. No third-party shader source code,
look-up tables, or additional license texts are incorporated.
