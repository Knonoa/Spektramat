# Spektramat

**Your photographs. Your darkroom. Now with Xiaofei.**

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)
[![Releases](https://img.shields.io/badge/Android-Downloads-green.svg)](https://github.com/Knonoa/Spektramat/releases)

[中文](README.md) · English · **[Download for Android](https://github.com/Knonoa/Spektramat/releases)** · [Watch the introduction](docs/media/v0.1.0/spektramat-v010-landscape.mp4)

**[Download the 0.1.0-preview.6-dev APK](https://github.com/Knonoa/Spektramat/raw/refs/heads/main/dist/Xiaofei-20261217/Spektramat-Xiaofei-AI-arm64-debug.apk)** · ARM64 debug build with Xiaofei and Newsroom · [Installation notes, limitations and test results](dist/Xiaofei-20261217/README.zh-CN.md) (Chinese).

[![Spektramat: a spectral film darkroom for Android](docs/media/v0.1.0/cover-landscape.jpg)](docs/media/v0.1.0/spektramat-v010-landscape.mp4)

Start with an original. Adjust exposure and color, choose a film, then work with paper and filtration under the enlarger. Spektramat brings that process to your phone: **25 films, 27 LUT looks, 9 papers, reusable recipes and a complete photo engine.** Photo processing runs locally on your device.

It builds on the spectral film model from [spektrafilm](https://github.com/andreavolpato/spektrafilm), with the native reference implementation and film/paper assets from [SpektraLab](https://github.com/JamesQiu2005/SpektraLab). Simplified Chinese, Traditional Chinese and English are supported. The app follows the system language by default, falls back to English for other languages, and offers a manual language setting.

## Meet Xiaofei. Let your darkroom listen.

![Xiaofei: conversations, model selection and the print queue](docs/media/v0.1.0/features-xiaofei.jpg)

**Connect the workflow from finding a photograph to printing a batch.** Xiaofei is the app's floating pixel maid and a tool-using agent connected to the darkroom through MCP. Open the full conversation page from the sidebar or tap her floating character for a compact chat. Markdown, conversation history, model selection and reasoning effort are built in.

> “Apply Portra 400 to the selected photographs in this project, add the date back, then print the batch.”
>
> Example request. Execution depends on available tools, provider capabilities and required confirmations.

| What you want to do | How Xiaofei can help |
| --- | --- |
| Find your work | Query projects, photographs and edit records; open a specific photograph |
| Build a look | Read adjustments, choose film and paper, change exposure, borders and date settings, save or apply a recipe |
| Deliver a batch | Apply a recipe to specified photos, submit prints and check queue progress |
| Keep creating | Use light-table, capture, tethering and settings tools; system permissions, hardware connections and sensitive actions still need the appropriate confirmation |

**Close the chat. The task can continue.** Ubuntu 24.04 user space, PRoot, Node.js and DeepSeek Harness run on the phone, with persistent conversations and task state. Switch pages or dismiss the chat and return to its progress. `…` means working, `?` requests an answer and `!` indicates an unread completion. Android force-stop and manufacturer power management can interrupt execution; background operation is not unlimited.

**Your choice of provider.** Configure OpenAI, Claude, OpenCode Go, Alibaba Cloud Bailian, Zhipu, Volcengine Ark or a custom provider using a Base URL, API key, default model and reasoning effort. First launch unpacks the local runtime and needs at least 1 GiB of free space. Disable Xiaofei independently in Settings, or choose Agent as the startup page.

**Photo processing stays on the device; model requests may use the network.** The app has no developer-operated backend. Conversations and tool results may be sent to your configured model provider; image transmission depends on the feature and authorization. Clearing local chats does not delete data already received by that provider. The current built-in assistant should not be assumed to have full-original image vision; consult the tool documentation for its limits.

### Open the darkroom to external agents

Enable MCP independently **without running Xiaofei**; enabling Xiaofei enables MCP automatically. External agents connect to an authenticated local endpoint for photographs, projects, recipes, printing and light-table tools. USB debugging can forward it with `adb forward`. Developers can load declarative extensions or standalone Android plugins that expose both controls and MCP tools.

Bundled style-matching, edit-loop and exposure-advice skills have been adapted to the app's tools with upstream MIT notices retained. They do not add unsupported dust removal, AI masks or Lightroom functionality.

[Assistant setup, MCP connection and plugin development](docs/agent-mcp.zh-CN.md) · [Local runtime and background limits](docs/filin-ubuntu.zh-CN.md) (Chinese)

## Adjust the original, then choose your film

![Darkroom: source adjustments, film selection and enlarger printing](docs/media/features-darkroom.jpg)

Four main sections take the original toward your finished photograph:

| Adjustments | Film | Creative | Film Edge |
| --- | --- | --- | --- |
| Source exposure, white balance, curves with their histogram, HSL and color grading | Film and LUT stocks; expand Texture and Enlarger here for grain, halation, paper and printing | Soft focus, flare, glow and up to five transformed multiple-exposure layers | Borders, perforations, gates, frame numbers, light leaks and date-back intensity |

LUT looks are stocks in the form of a colour lookup table, listed after the films and marked `lut` in the corner of their card. They are baked from this project's own rendering data, with an intensity blend and a grain layer of their own, and cover stocks the spectral engine has no data for (Superia, Royal Gold, FP-100C, Astia, FP4, Delta 3200 and others) plus a few general looks. See the [LUT look notes](docs/LUT外观实现-2026-11-30.zh-CN.md) (Chinese).

**Make your own stocks.** On the workbench, tap **Fit**. Choose **LUT / ZIP** for external looks, choose **From photos** for 1–12 finished images, or **Fit pairs** for 1–6 aligned originals and graded versions. With Portra Endura paper, Portra 400, Ektar 100 and Gold 200 each have an optional on-device neural draft or neural start with physical refinement. Both options are off by default. Edit curves, compare, save variants, back up `.spekfilm` or export CSV and 3D LUTs. RGB-based estimates are not spectral measurements. See the [guide and limitations](docs/自定义型号与参考光谱.zh-CN.md) (Chinese).

**Match colors from reference photos.** On the workbench, tap **Match** (under **Looks** on narrow screens), choose 1–12 photos and drag the divider to compare with the adjusted original. Matching preserves luminance and suggests a strength for each image. Auto skin protection uses local face samples. The optional AI mode requires a [CanonCGT build](tools/color_match/ONNX.zh-CN.md); the default build excludes the models. [Android design](docs/参考图追色端侧设计.zh-CN.md) · [Desktop tool](tools/color_match/README.zh-CN.md) (both in Chinese).

- **Reuse a project style.** Tap **Save project style** in Match to keep color features, not the photos. In a project select multiple photos and tap **Batch match**. Preview up to 24 individual fits and exclude any before applying. Rejects are skipped and overwriting edits is opt-in.
- **Preview downloaded LUTs.** In **Film → LUT / ZIP**, select multiple files or open a ZIP directly. Compare thumbnails and drag the split preview. Supports `.cube` (1D, 3D, or a shaper followed by 3D), some `.3dl` files and Hald PNGs. Batches go to **Mine** without changing your photo unless you opt to apply the current look. Prefer sRGB-to-sRGB for photos. For technical LUTs, set the input and output to match the author’s instructions. [Formats and limits](docs/自定义型号与参考光谱.zh-CN.md#导入外部-lut) · [18-file test](docs/第三方LUT兼容性验证.zh-CN.md) (Chinese).
- **Add film texture to a LUT.** Select an imported, built-in or matched LUT, then tap **Film → Texture**. Try Fine, Classic or Cinema, or adjust grain, halation and print softness individually. Use **Hold for LUT only** below the photo to compare. In a project, **Sync LUT texture only** keeps each photo’s LUT and strength. [Controls and examples](docs/LUT胶片质感.zh-CN.md) (Chinese).
- **Adjust while viewing the print.** Adjust defaults to **Source edits**. Switch to **Print preview** to see the current film or LUT while tuning exposure and color. The choice persists without changing your recipe or undo history. In the default comparison mode, hold the photo to see the untouched original.
- **Keep a look you love.** Save recipes, select multiple photos and apply or print in batches. Undo/redo, automatic saving, a histogram and original-image comparison support careful adjustments.
- **Take the print with you.** Render the full-resolution original to gallery-friendly JPEG by default, or choose 16-bit lossless PNG with a matching output-space ICC profile or a 32-bit floating-point linear DNG print that retains highlight and shadow range. The date back can be enabled independently of film edges.

## Make room for the photograph

Adjust in portrait, or turn the phone to place the photograph beside its controls. A bounded viewport keeps the image in place: pinch from **1× to 8×**, double-tap to zoom or reset, and pan while enlarged. Use “适合画框” (Fit) to reset or “查看大图” (Large View) to expand it.

![Spektramat: landscape workbench, project library and camera viewfinder](docs/media/features-workspace.jpg)

**Organization and capture belong in the same darkroom.**

- **Project library:** create a named project with notes and import directly into it. The edit button beside its title works for older projects too. Select photos to move them, apply recipes or print a batch.
- **Switch projects on the workbench:** opening a photo from a project limits the filmstrip and swipe navigation to that project. Tap the name on the left of the strip (a folder in compact landscape) to switch or choose All projects. Each project and the combined view remember their own last photo. Empty projects never show unrelated photos.
- **Project default:** set a film or LUT on creation or tap the import stock on the project page. Only future imports use it. Existing and moved photos and camera settings are unchanged. Missing or archived stocks fall back to the app default.
- **Cull and filter:** open **Review** on a project, swipe or use the arrows, and double-tap or use the loupe for details. Compare pins a photo while you browse others. Flags and stars update immediately without removing photos mid-review. Rejected photos are not deleted. The 4★+ filter excludes rejects. Tap Edit to process the current photo, or Rate on the workbench to mark one photo.
- **Versions vs. recipes:** Versions saves the complete edit for one photo without duplicating the original. Compare edits and use **View 1:1** on either side without switching. Print a version independently or apply it. Switching preserves any unsaved edit as another version. Use Film → Recipes to reuse a style across photos.
- **Select and move:** tap Select in a project or hold a photo. Select all affects only the current filter. Use the bottom bar to rate, proof, sync, apply recipes or print. Moving between projects, the light table and deletion are under More.
- **Batch proof:** tap **Proof** after selecting photos. Toggle the group between originals and current edits, or tap a photo to compare it with the reference. Use **Preview sync** to check affected photos before syncing. Closing either preview leaves edits and undo history intact. Use **1:1 Proof** to check grain and borders.
- **Sync edits:** tap Sync on the workbench and choose targets, or select a reference and targets in a project and tap Sync. Tap a thumbnail to change the reference. Film, finishing and tone are on by default. Optional smart matching meters originals and previews coverage for exposure and white balance, retaining the target value when evidence is weak. Crop, format, frame number, manual date and exposure layers stay local. Rejects and unchanged looks are skipped. Overwriting edits is opt-in. Only the latest sync or batch match across all projects can be undone, even after restart. Undo skips moved, removed or subsequently edited photos.
- **Batch printing:** use the project’s Render button for the filtered grid or select individual photos. Rejects are excluded unless enabled. Choose size and format, or generate a contact sheet. Tap progress to open the queue, expand a batch or share its saved prints.
- **Phone camera:** GPU film preview, JPEG/RAW capture, automatic background printing and composition guides; lens and manual controls follow device capabilities, as do 1080p / 720p / 480p video options.
- **Sony USB monitor:** USB live view, shooting parameters, remote shutter and original-file transfer bring the camera into a mobile workflow.
- **Light table:** arrange photographs individually or as a whole roll, preserve selection order, temporarily unify format and borders, switch positive/negative views and freely set photographs per row. Perforated 135 and unperforated 120 are distinct; existing edits are preserved.
- **Online updates:** “检查更新” (Check for Updates), directly below Settings in the sidebar, reads GitHub Releases, shows release notes and download progress, and opens Android's installer. New versions trigger an in-app reminder, including subsequent preview releases. Downloads are checked for SHA-256, package identity and signing certificate.

## From spectrum to photograph

![Spectral photo engine: source corrections, film exposure and development, spectral printing, scanning and finishing](docs/media/algorithm-pipeline.svg)

The complete photo engine models film and paper using **81 wavelength samples**. Source corrections lead into film exposure and development, then spectral printing, scanning and finishing. Slide film or direct scanning can bypass the paper stage; enabled grain, halation and other effects participate in photo processing.

**GPU LUTs for quick editing; the complete engine for final photographs.** With LUT film texture enabled, print preview uses the native photo engine even while dragging (720 pixels on the long edge, up to 960 after release). This keeps grain and halation visible. The following fast preview path applies otherwise.

Film and paper swatches use 128-pixel samples and cached 33³ LUTs. Print preview uses up to 720 pixels on the long edge while dragging and up to 1280 after release. A **Screen proof** follows automatically, or tap **Preview · Tap to proof** at the lower left for an immediate request. It runs the full algorithm, including grain and halation, on a proxy of up to 960 pixels on the long edge. A 65³ cube can warm up afterwards for future edits. [RAW scene comparison](tools/host/photo_scene.md) (Chinese).

**Finished photographs are not automatically metered again.** The workbench, thumbnails and final prints retain the source exposure baseline, so white-studio, high-key and low-key scenes are not automatically pulled toward middle grey. Use **Adjustments → Exposure** to change brightness; print exposure compensation is also disabled so manual EV remains visible in the output. Fixed grey-card calibration for film and paper remains enabled, and each stock's tone and highlight response still affect the result.

Live view and video use LUTs baked from the complete per-pixel film, print and scan conversion. Live view includes dynamic metering and updates the LUT in the background when a recipe changes. These LUTs cannot represent spatial or stochastic effects such as halation, grain and diffusion; film edges and dates also belong to the finished photo. Captured JPEG/RAW originals retain their original content, and imported photographs are processed by the complete engine.

**Inspect grain and sharpness with 1:1 Proof.** Tap the button at the lower left to inspect the current area. Pan the image or use the navigator, hold for the original, or drag the split line. The app renders the whole original, then displays the visible tiles without saving a photo. If memory is too low, it tells you rather than upscaling a proxy. [Proofing and color checks](docs/原尺寸校样与色彩验证.zh-CN.md) (Chinese).

**Proxy preview, original export.** Regular editing uses reduced previews and stores edit parameters separately. Export reopens the full-resolution original and renders it directly into float32 pixels, without upscaling a proxy or passing through F16 display buffers. Smaller export sizes are produced after full-resolution rendering. Original file bytes remain intact; decoded highlights and shadows are preserved before the film response. See the [precision and exposure notes](docs/照片曝光保留与高调修复-2026-11-13.zh-CN.md) (Chinese).

The **Source edits** view bypasses creative effects, film, paper, grain, borders and dates for viewing only. Switching the preview never disables these effects in the exported photograph. Reduced previews and full-size output can differ with sampling scale; random textures are not guaranteed to match Python pixel for pixel. Pinned upstream revisions, asset hashes and completed deterministic/distribution checks are documented in the [algorithm validation record](docs/算法对齐验证-2026-11-12.zh-CN.md), [GPU viewfinder notes](docs/相机GPU实时预览-2026-11-12.zh-CN.md) and [video LUT notes](docs/视频LUT实现与验证-2026-11-12.zh-CN.md) (Chinese).

**Two white-point modes.** Original retains the material's paper or film white. Full extension maps the material reference white to the output white point, independently of the photograph's brightest pixel. Floating-point processing retains negative and above-white values; screen display and JPEG/PNG encoding have their own range limits. Existing custom white targets remain intact until a new mode is selected.

See the [workbench preview implementation record](docs/工作台快速预览实施记录-2026-11-16.zh-CN.md) (Chinese) for proxy caching, LUT approximation limits and export storage behavior.

## Make your first print

Requires **Android 8.0+ and OpenGL ES 3.0**. Current builds include `arm64-v8a` and `x86_64`, without 32-bit ARM.

1. Download and install **`Spektramat-v0.1.0-preview.6.apk`** from the [Release Assets](https://github.com/Knonoa/Spektramat/releases). Existing preview users can use Check for Updates in the sidebar and install in place without uninstalling.
2. Open “冲印室” (Darkroom) and import from the gallery, files or another app. JPEG, 8/16-bit PNG, WebP, supported TIFF and RAW are accepted. Native HEIC/HEIF and AVIF decoding supports standard SDR, 10/12-bit SDR, PQ, HLG and supported gain maps. HDR JPEGs with Adobe XMP or ISO 21496-1 gain maps and 16-bit PQ/HLG PNG are also supported. The workbench uses a small floating-point proxy; printing reads the full-size original, preserving floating-point highlights and shadows on import. JPEG output is 8-bit SDR and PNG is 16-bit; choose DNG to retain floating-point output. See the [HDR test report](docs/hdr-support.zh-CN.md) for verified formats and limitations.
3. Work through **调节 → 胶片 → 创意（可选）→ 片边** (Adjustments → Film → Creative (optional) → Film Edge), then tap “冲印” (Print) to select a size and JPEG (default), PNG or DNG format.

Tap “实况” (Motion) on the workbench to play the embedded video of compatible Android Motion Photos. Import keeps the original file intact, and printing uses the still cover. For iPhone Live Photos, the received HEIC/JPEG still can be printed; pairing a separate MOV and exporting motion are not supported yet.

On Android 10 and newer, MediaStore saves prints under `Pictures/Spektramat`. JPEG and PNG are gallery-friendly; DNG needs a compatible viewer. Android 8/9 uses private `files/prints` storage with export through sharing. Camera, microphone and photo permissions are requested as features need them.

<details>
<summary>Release identity and compatibility</summary>

The current **preview.6** retains the previous preview package and signing key: application ID `com.spektra.latent.dev`, version `0.1.0-preview.6-dev`, version code `7`. It updates in place, keeping photos, recipes, settings and conversations. The stable package `com.spektra.latent` is a separate installation with independent data; this release asset is intended for existing preview users.

Photo precision, exposure, proxies, GPU rendering and the background queue were tested on Android emulators. A OnePlus 7 Pro saved the JPEG original first and completed a print with its screen off after unrestricted background battery use was enabled. Hardware RAW capture, video encoding and Sony USB tethering still need more physical-device testing. Full processing takes time and memory. Some advanced upstream parameters, custom color spaces and illuminants have no UI controls yet. Processing stays in float32. DNG stores linear floating-point samples without an F16 display buffer; JPEG and PNG convert to their file ranges and bit depths only during final encoding. Formats without a precision-preserving decoder produce an explicit error.

On Android 10 and newer, the Sony monitor can copy extra originals to `Download/Spektramat` and save monitor recordings to `Movies/Spektramat`. On Android 8/9, monitor recordings use app-specific storage; copying originals to the public Downloads folder is unavailable.

Please report your device, Android version, reproduction steps and screenshots in [Issues](https://github.com/Knonoa/Spektramat/issues). Include a shareable sample and recipe for image-processing problems when possible.

</details>

JPEG uses 8-bit sRGB; PNG uses lossless 16-bit encoding with an ICC profile matching the output color space and encoding. DNG contains the finished film-processed image as 32-bit linear floats, preserving negative and above-white samples. It does not recreate camera sensor RAW, and viewers may apply their own exposure or tone mapping. Auto and TIFF are no longer output options; TIFF input remains supported.

## How originals and projects are kept

Imports **copy** originals into the app's private library. Edits are stored separately and never overwrite source photographs. Import from the project page or use **+** on the workbench to add photos to that project. Gallery displays the destination; tap **×** next to it to clear it. Only unassigned imports use the automatic `yyyy-MM-dd` project for the local date. Manual projects with the same name and renamed date projects are never selected by name. Switching projects does not redirect an import in progress.

The **×** at the bottom right of the photo asks for confirmation and removes only its workbench entry. Reopen the photo in Projects or restore the whole project from the workbench switcher.

The camera first saves the untouched original in the system album `DCIM/Spektramat Originals` and in the private library. It then queues the JPEG print in the background and saves it separately to `Pictures/Spektramat`. Export adjusts CPU usage to the device, temperature and power state without changing output quality. In Settings, choose Workbench, Camera or Agent as the launch page; Agent requires Xiaofei to be enabled.

Tap the ⋯ on a project card or long-press it to choose “从 App 中删除” (Remove from app: persistently hide it and keep internal originals; no restore UI yet), or “从硬盘中删除” (Delete from disk: a second confirmation removes that project's internal originals, thumbnails and edits, retaining failed items for retry). Both actions ask for confirmation and permanently clear saved project styles when removal succeeds. Both preserve import sources, exported prints and other projects' photographs in the same date directory. **Uninstalling clears the private library and settings.** See [project and date-directory behavior](docs/项目删除与日期目录-2026-11-13.zh-CN.md) for paths and legacy-project compatibility (Chinese).

## Watch the latest introduction

| Format | Poster | 30-second film |
| --- | --- | --- |
| Landscape 16:9 | [View](docs/media/v0.1.0/cover-landscape.jpg) | [Play / download MP4](docs/media/v0.1.0/spektramat-v010-landscape.mp4) |
| Portrait 9:16 | [View](docs/media/v0.1.0/cover-portrait.jpg) | [Play / download MP4](docs/media/v0.1.0/spektramat-v010-portrait.mp4) |

![Xiaofei: 2D and realistic full-body promotional designs](docs/media/v0.1.0/xiaofei-design.jpg)

Promotional compositing assets include a [transparent 2D illustration](docs/media/v0.1.0/xiaofei-2d-fullbody.png) and a [realistic cosplay-style portrait](docs/media/v0.1.0/xiaofei-realistic-fullbody.png). The app keeps its pixel mascot. The realistic image is not a rigged 3D model. The film combines MAGI-2 atmosphere, authentic UI and code animation; example commands and roll diagrams are labeled. See [prompts, provenance and production notes](docs/media/v0.1.0/production.md). The [earlier introduction](docs/media/spektramat-intro.mp4) remains archived.

## Build from source

Use **JDK 17, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1**. Open the repository in Android Studio, or configure the SDK and run:

```powershell
git clone https://github.com/Knonoa/Spektramat.git
cd Spektramat
.\gradlew.bat :app:assembleDebug
```

For the complete app, first generate the Ubuntu/DSH runtime following the [runtime guide](docs/filin-ubuntu.zh-CN.md). For a photography-only build, use `:app:assembleDebug -PfilinWithoutRuntime=true`. On macOS / Linux use `./gradlew`. Debug output: `app/build/outputs/apk/debug/app-debug.apk`. Engine assets are included and need no rebaking. See the [release build and signing guide](docs/release-build.zh-CN.md). See the [development notes](docs/开发.md) and [reference parity tests](tools/parity/README.md) for the Kotlin/Compose app, C++20 engine and validation entry points.

## Open-source license and acknowledgements

Code is released under **[GNU GPL v3](LICENSE)**. Third-party data and components retain their own licenses. Spektramat's spectral workflow builds on the work of these projects and authors:

| Source | Contribution and license |
| --- | --- |
| **Andrea Volpato / [spektrafilm](https://github.com/andreavolpato/spektrafilm)** | Film process model and measured profiles. Profiles, derived LUTs and related encoded assets use **CC BY-SA 4.0**; see the [attribution notice](engine/src/main/assets/licenses/spektrafilm/NOTICE.txt), [license](engine/src/main/assets/licenses/spektrafilm/CC-BY-SA-4.0.txt) and [provenance/change record](engine/src/main/assets/licenses/spektrafilm/CHANGELOG.txt). |
| **[SpektraLab](https://github.com/JamesQiu2005/SpektraLab)** | Native reference implementation and product film/paper assets, with its [GPL v3 license](engine/src/main/assets/licenses/SpektraLab/GPL-3.0.txt) retained. Additional monochrome profiles are credited to **Hanze Qiu**. |
| **[LibRaw](https://www.libraw.org/), [libgphoto2](https://github.com/gphoto/libgphoto2), stb** | RAW decoding (LGPL / CDDL), Sony PTP protocol reference and image utilities. |
| **[Little CMS 2.17](https://github.com/mm2/Little-CMS), [LibTIFF 4.7.0](https://libtiff.gitlab.io/libtiff/)** | Native ICC floating-point colour conversion and TIFF 8/16-bit integer or 32-bit float samples. Floating-point DNG export bypasses F16 and 8-bit display buffers; JPEG/PNG convert only during final encoding. |
| **[libultrahdr](https://github.com/google/libultrahdr), [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo)** | Read JPEG gain-map metadata and decode both the base and gain-map JPEGs. See [dependency versions, provenance and licenses](engine/src/main/cpp/third_party/hdr/VENDORED.md). |
| **libheif, libde265, libavif, libaom** | Native HEIC/HEIF and AVIF decoding. The first two are separate LGPL-3.0-or-later shared libraries; the others retain BSD and AOM patent notices. See [pinned sources, build instructions and licenses](engine/src/main/cpp/third_party/heif/VENDORED.md). |
| **Markwon 4.6.2 / commonmark-java** | Markdown, tables and strikethrough rendering for Xiaofei; Apache-2.0 / BSD-2-Clause. Notices: `licenses/Markdown`. |
| **dsh-Go / DeepSeek Harness** | Android PRoot runtime build reference from dsh-Go (upstream AGPL-3.0); the local DeepSeek Harness agent engine is MIT. Ubuntu, PRoot and Node.js retain their component licenses and runtime notices; see [runtime provenance](docs/filin-ubuntu.zh-CN.md). |
| **lightroom-style / lightroom-mcp** | Three adapted editing skills using Spektramat tools, with [MIT notices and pinned source attribution](core/src/main/assets/skills/) retained. |
| **TeX Gyre Heros, DejaVu Sans Mono** | Film-edge fonts under the GUST Font License and DejaVu font license respectively. |

Full notices are in [licenses](engine/src/main/assets/licenses/), [fonts](engine/src/main/assets/fonts/), the [stb license](engine/src/main/cpp/third_party/STB_LICENSE), and the [Little CMS / LibTIFF licenses](engine/src/main/assets/licenses/). Redistribution must preserve copyright and data attribution, and provide source as required by applicable licenses.

New media combines authentic app captures, LibTV / Seedream 5.5 character images, MAGI-2 atmosphere and archival app-engine renders of an AI-generated source photograph. Sources and demonstration limits are documented in the [latest media record](docs/media/v0.1.0/production.md). Earlier posters and test photographs are documented in the [original production record](docs/media/intro-production.md) and [poster record](docs/media/cover-generation.md).
