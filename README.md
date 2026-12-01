# Spektramat

**你的照片，你的暗房。现在，也能让小菲帮你完成。**

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)
[![Releases](https://img.shields.io/badge/Android-Downloads-green.svg)](https://github.com/Knonoa/Spektramat/releases)

中文 · [English](README.en.md) · **[下载 Android 版](https://github.com/Knonoa/Spektramat/releases)** · [观看介绍](docs/media/v0.1.0/spektramat-v010-landscape.mp4)

[![Spektramat：把光谱胶片冲印带到 Android](docs/media/v0.1.0/cover-landscape.jpg)](docs/media/v0.1.0/spektramat-v010-landscape.mp4)

从一张原片出发，调好曝光与颜色，挑选胶片，在放大机下决定相纸与滤色，最后冲印成片。Spektramat 把这一套流程装进手机：**25 款胶片、27 个 LUT 外观、9 款相纸、可保存的配方，以及完整照片引擎。** 照片处理在设备本地完成。

它基于 [spektrafilm](https://github.com/andreavolpato/spektrafilm) 的光谱胶片模型，结合 [SpektraLab](https://github.com/JamesQiu2005/SpektraLab) 的原生参考实现和胶片、相纸资产。支持简体中文、繁体中文和英文，默认跟随系统语言，也可在设置中手动切换；其他系统语言默认使用英文。

## 认识小菲，让暗房听懂你

![小菲：对话、模型选择与后台冲印](docs/media/v0.1.0/features-xiaofei.jpg)

**从“找到照片”到“批量冲印”，用一句话串起整个工作流。** 小菲是住在 App 里的像素女仆，也是通过 MCP 工具操作暗房的智能体。可以在侧边栏进入完整对话页，也可以点悬浮小菲打开轻量对话窗；支持 Markdown、历史会话、切换模型与思考程度。

> “把这个项目里选中的照片套用 Portra 400，加上日期后背，再批量冲印。”
>
> 示例指令，实际执行以可用工具、服务商能力和必要的用户确认为准。

| 你想做的事 | 小菲可以怎样帮忙 |
| --- | --- |
| 整理照片 | 查询项目、照片与编辑记录，打开指定照片 |
| 完成一套效果 | 读取调节参数，选择胶片与相纸，调整曝光、片边和日期，保存或套用配方 |
| 批量交付 | 对指定照片应用配方、提交冲印并查看队列进度 |
| 继续创作 | 调用观片、拍摄、联机与设置工具；系统授权、硬件连接与敏感操作仍按提示确认 |

**退出对话，她仍能继续。** 小菲由手机本地的 Ubuntu 24.04 用户态、PRoot、Node.js 和 DeepSeek Harness 驱动，会话与任务状态持久保存。切换页面或关闭对话窗后，可以回来查看进度；`…` 表示工作中，`?` 表示等待回答，`!` 表示有尚未查看的完成消息。Android 强行停止 App 或厂商电源限制可能中断运行，不承诺无限后台存活。

**模型由你选择。** 支持 OpenAI、Claude、OpenCode Go、阿里云百炼、智谱、火山引擎与自定义服务商，配置 Base URL、API Key、默认模型和思考程度。首次开启需要解包本地环境，请预留至少 1 GiB 可用空间。可在设置中独立关闭小菲；也可将“智能体”设为默认进入页。

**照片在本机处理，模型服务按需联网。** App 不设开发者后台。使用智能体时，对话和工具结果可能发送给你配置的模型服务商；图像传输取决于具体功能和授权。本机清空对话不会删除服务商已收到的数据。当前内置助手不能因此被当作拥有完整原片视觉的自动审片系统，具体能力见工具文档。

### 让外部智能体也能操作这间暗房

MCP 可独立开启，**不必同时运行小菲**；开启小菲会自动开启 MCP。外部智能体使用本机鉴权入口调用照片、项目、配方、冲印、观片等工具，USB 调试连接可通过 `adb forward` 转发。开发者可以加载声明式扩展或独立 Android 插件，让新增功能同时拥有界面与 MCP 工具。

预装的风格匹配、逐步修图与曝光建议技能已改写为 App 的工具流程，保留上游 MIT 许可；它们不会给 App 增加尚不存在的去尘、AI 蒙版或 Lightroom 功能。

[小菲使用说明、外部 MCP 连接与插件开发](docs/agent-mcp.zh-CN.md) · [本地运行环境与后台边界](docs/filin-ubuntu.zh-CN.md)

## 调好原片，再决定胶片

![冲印室：原图调节、胶片选择与放大机印相](docs/media/features-darkroom.jpg)

四个主分区，把原片变成自己的成片：

| 调节 | 胶片 | 创意 | 片边 |
| --- | --- | --- | --- |
| 原片曝光、白平衡、曲线与对应直方图、HSL、色彩分级 | 胶片与 LUT 型号；质感和放大机在此展开，控制颗粒、光晕、相纸与印相 | 柔焦、炫光、辉光，以及最多 5 张照片的多重曝光与位置变换 | 片边、齿孔、片门、帧号、漏光、日期后背与强度调节 |

LUT 外观是颜色查找表形式的型号，排在胶片之后，卡片右下角标注 `lut`：由本项目的渲染数据烘成，带强度混合与独立的颗粒层，补上光谱引擎没有数据的胶片（Superia、Royal Gold、FP-100C、Astia、FP4、Delta 3200 等）和若干通用影调。见 [LUT 外观实现](docs/LUT外观实现-2026-11-30.zh-CN.md)。

- **先看清校正。**「调节」页直接展示原片上的调整，切换到后续工序再查看胶片与印相结果。
- **把喜欢的效果留下。** 保存配方，多选照片后批量套用、批量冲印；撤销、重做、自动保存、直方图和原图对比帮助你反复推敲。
- **把成片带走。** 默认从全尺寸原片渲染为便于相册查看的 JPEG；也可选择保留输出色域、带 ICC 的 16 位无损 PNG，或保留高光与阴影范围的 32 位浮点线性 DNG 成片。日期后背也可独立于片边启用。

## 给照片留出空间

竖屏随手调整，横屏把照片和参数并排展开。照片始终留在独立画框里：双指缩放 **1–8 倍**，双击放大或还原，放大后拖动查看细节；「适合画框」复位，「查看大图」展开画面。

![Spektramat：横屏工作台、项目片库与相机取景](docs/media/features-workspace.jpg)

**从整理到拍摄，也在这间暗房里。**

- **项目片库**：双列卡片与叠放缩略图，按日期归档导入照片，支持多选、配方和批量冲印。
- **手机相机**：GPU 胶片实时取景、JPEG/RAW 拍摄、后台自动冲印与构图线；按设备能力提供镜头和手动控制，以及 1080p / 720p / 480p 视频选项。
- **Sony USB 监视器**：USB 取景、参数读取、遥控快门与原片接收，把相机带入移动工作流。
- **观片台**：在灯箱上整理单张或整卷，按所选顺序排布照片，临时统一画幅与片边，切换正片／负片并自由设置每行数量；135 与无齿孔的 120 分别呈现，不覆盖已有编辑。
- **在线更新**：侧边栏「设置」下方的「检查更新」读取 GitHub Release，展示更新说明、下载进度并调用系统安装。发现新版本时给出提醒，预览版可接收后续预览更新；下载会校验 SHA-256、应用包名与签名。

## 从光谱到成片

![光谱照片引擎：原片校正、胶片曝光与显影、光谱印相、扫描与整饰](docs/media/algorithm-pipeline.svg)

完整照片引擎以 **81 个波长采样**模拟胶片与相纸过程：原片校正后，计算胶片曝光与显影，再经过光谱印相、扫描和整饰。反转片或直接扫描可以绕过相纸步骤；启用的颗粒、光晕等效果参与照片处理。

**快速调节用 GPU LUT，最终照片用完整引擎。** 工作台共享最长边 1280 的线性浮点源代理；胶片／相纸候选图缩至 128，使用完整引擎烘焙并缓存的 33³ LUT；主画面调节复用 GPU 颜色转换，停手后可升级 65³ LUT，并在空闲时生成含空间效果的完整校样。导出重新读取原片，执行完整胶片—印相—扫描算法。

**已拍好的照片不再自动测光。** 工作台、缩略图和最终冲印保留原片的曝光基准，避免白棚、高调或暗调画面被自动拉向中灰。需要改变明暗时，使用「调节 → 曝光」；印相曝光补偿也会关闭，让手动 EV 直接影响成片。胶片与相纸的固定灰卡标定仍保留，胶片自身的色调和高光响应仍会改变观感。

**代理预览，原片导出。** 工作台只显示低分辨率预览，编辑参数单独保存；导出重新读取全尺寸原片，通过完整引擎直接生成 float32 成片，不放大预览图、不以 F16 缓冲作为导出来源。选择较小尺寸时，在原片渲染完成后缩小。原片按字节保留，不再自动裁掉解码高光和阴影，详见 [精度与曝光说明](docs/照片曝光保留与高调修复-2026-11-13.zh-CN.md)。

手机实时取景和视频使用从完整逐像素胶片、印相、扫描转换烘焙的 LUT；取景配合动态测光，配方变化时在后台更新。它们不能表达光晕、颗粒、扩散等空间或随机效果，片边与日期也以照片成片为准。拍摄保存的 JPEG/RAW 原片保持原始内容，入库后由完整引擎处理。

「调节」页是原片校正预览，不叠加胶片、相纸、颗粒、片边或日期。预览与全尺寸成片可能因采样尺度出现差异，随机纹理也不保证与 Python 逐像素相同。固定上游版本、资产哈希和已执行的确定性／随机分布验证，见 [算法验证记录](docs/算法对齐验证-2026-11-12.zh-CN.md)、[GPU 取景说明](docs/相机GPU实时预览-2026-11-12.zh-CN.md) 与 [视频 LUT 说明](docs/视频LUT实现与验证-2026-11-12.zh-CN.md)。

**白位有两挡。** 原始白位保留材料本来的纸白／片白；完整扩展按材料参考白映射到输出白点，不依据画面最亮像素自动拉伸。浮点处理保留负值和超过白点的值；屏幕与 JPEG／PNG 编码有各自的显示范围。旧配方的自定义白位会保留，直到手动选择新挡位。

代理缓存、LUT 近似范围及导出保存边界，见 [工作台快速预览实施记录](docs/工作台快速预览实施记录-2026-11-16.zh-CN.md)。

## 开始你的第一张冲印

需要 **Android 8.0+、OpenGL ES 3.0**；当前包含 `arm64-v8a` 与 `x86_64`，不包含 32 位 ARM。

1. 在 [Release 的 Assets](https://github.com/Knonoa/Spektramat/releases) 下载并安装 **`Spektramat-v0.1.0-preview.6.apk`**。已有预览版可在侧边栏「检查更新」直接覆盖安装，无需卸载。
2. 进入「冲印室」，从相册、文件或其他应用导入照片。支持 JPEG、8/16 位 PNG、WebP、兼容的 TIFF 与 RAW；HEIC／HEIF 和 AVIF 通过原生解码支持普通 SDR、10/12 位 SDR、PQ、HLG 及受支持的增益图。支持带 Adobe XMP 或 ISO 21496-1 增益图的 HDR JPEG 和 16 位 PQ／HLG PNG。工作台使用低分辨率浮点代理，冲印回读原文件，不在导入时裁切浮点高光与阴影。JPEG 导出为 8 位 SDR、PNG 为 16 位；需要保留冲印后的浮点范围可选 DNG。支持范围、已验证格式及限制见 [HDR 测试记录](docs/hdr-support.zh-CN.md)。
3. 依次调整 **调节 → 胶片 → 创意（可选）→ 片边**，点「冲印」选择尺寸和 JPEG（默认）、PNG 或 DNG 格式。

工作台可点「实况」播放兼容 Android Motion Photo 的内嵌视频。导入保留原文件，冲印处理静态封面。iPhone Live Photo 可以冲印收到的 HEIC／JPEG 封面，暂不支持配对独立 MOV 或导出实况。

Android 10 及以上通过 MediaStore 保存到 `Pictures/Spektramat`，JPEG／PNG 可供相册查看，DNG 需要兼容查看器；Android 8/9 保存到应用私有 `files/prints`，可通过分享导出。相机、麦克风和照片权限按功能申请。

<details>
<summary>发布版身份与兼容性</summary>

当前发布 **preview.6** 沿用之前预览版的包名与签名：应用 ID `com.spektra.latent.dev`，应用内版本 `0.1.0-preview.6-dev`，版本代码 `7`，支持保留照片、配方、设置及对话覆盖更新。正式包 `com.spektra.latent` 是另一独立安装，数据不会自动互通；本次发布的 APK 面向原预览版更新。

Android 模拟器已覆盖照片精度、曝光、代理、GPU 及后台队列。OnePlus 7 Pro 已验证 JPEG 原片先入库，并在允许完全后台行为后息屏完成冲印；硬件 RAW 拍摄、视频编码和 Sony USB 联机仍需更多真机验证。完整处理需要计算时间和内存；部分上游高级参数、自定义色彩空间与光源尚无界面入口。处理保持 float32；DNG 直接保存线性浮点样本，不经 F16 显示缓冲；JPEG／PNG 只在最终编码时转换为各自的文件范围和位深。没有可靠保精度解码器的输入格式会明确报错。

Sony 监视器在 Android 10 及以上可将额外原片复制到 `Download/Spektramat`，监看录像保存到 `Movies/Spektramat`。Android 8/9 的监看录像保存在应用专属目录，暂不支持将原片另存到公共下载目录。

遇到问题请在 [Issues](https://github.com/Knonoa/Spektramat/issues) 附上设备型号、Android 版本、复现步骤与截图；图像问题可附可公开的样片和配方。

</details>

JPEG 使用 8 位 sRGB；PNG 使用 16 位无损编码，嵌入匹配输出色域和编码的 ICC。DNG 是完成胶片处理后的 32 位浮点线性成片，保留负值和超过白点的数据，不会还原为相机传感器 RAW；查看软件可能另加曝光或色调映射。格式选项不包含自动或 TIFF，输入 TIFF 仍受支持。

## 原片与项目，如何保存

导入会**复制**原片到应用私有片库，编辑记录单独保存，不覆盖来源照片。默认按本地日期复用 `yyyy-MM-dd` 项目；指定已有项目时保留该目标。画框右下角的 **×** 需确认后才会移出工作台，原片和项目均保留。相机拍照后，未经滤镜处理的原片先写入系统相册 `DCIM/Spektramat Originals`，并存入片库；随后后台冲印，JPEG 成片另存到 `Pictures/Spektramat`。导出根据设备配置、温度和省电状态调整并发，不改变成片质量。「设置 → 默认进入页」可选工作台、相机或智能体；选择智能体需要先开启小菲。

长按项目可选择「从 App 中删除」（持久隐藏，保留内部原片，目前没有恢复界面），或「从硬盘中删除」（二次确认后删除该项目内部原片、缩略图与编辑记录，失败项保留以便重试）。两者均保留导入来源、已导出的成片，以及同一日期目录中其他项目的照片。**卸载会清除私有片库和设置。** 路径与旧项目兼容说明见 [项目与日期目录](docs/项目删除与日期目录-2026-11-13.zh-CN.md)。

## 观看最新介绍

| 画幅 | 海报 | 30 秒宣传片 |
| --- | --- | --- |
| 横版 16:9 | [查看](docs/media/v0.1.0/cover-landscape.jpg) | [播放 / 下载 MP4](docs/media/v0.1.0/spektramat-v010-landscape.mp4) |
| 竖版 9:16 | [查看](docs/media/v0.1.0/cover-portrait.jpg) | [播放 / 下载 MP4](docs/media/v0.1.0/spektramat-v010-portrait.mp4) |

![小菲 2D 与写实全身造型](docs/media/v0.1.0/xiaofei-design.jpg)

宣传角色提供 [2D 透明立绘](docs/media/v0.1.0/xiaofei-2d-fullbody.png) 与 [真人 Cosplay 风格透明图](docs/media/v0.1.0/xiaofei-realistic-fullbody.png)，用于视频合成；App 内仍使用像素小菲。写实图不是可绑定的三维模型。影片结合 MAGI-2 氛围片段、真实 App 截图与代码动画；示例指令及整卷示意均有标注，详见[提示词、来源与制作记录](docs/media/v0.1.0/production.md)。[旧版介绍](docs/media/spektramat-intro.mp4)保留作存档。

## 从源码构建

使用 **JDK 17、Android SDK 35、NDK 27.2.12479018、CMake 3.22.1**，在 Android Studio 打开仓库，或配置 SDK 后运行：

```powershell
git clone https://github.com/Knonoa/Spektramat.git
cd Spektramat
.\gradlew.bat :app:assembleDebug
```

完整构建需要先按[小菲运行环境说明](docs/filin-ubuntu.zh-CN.md)生成 Ubuntu/DSH 运行环境。仅构建摄影功能时使用 `:app:assembleDebug -PfilinWithoutRuntime=true`。macOS / Linux 使用 `./gradlew`；调试包输出 `app/build/outputs/apk/debug/app-debug.apk`。引擎资产已包含，无需重新烘焙。正式包与签名配置见[发布构建说明](docs/release-build.zh-CN.md)。Kotlin/Compose 应用、C++20 引擎与测试入口见 [开发说明](docs/开发.md) 和 [参考一致性测试](tools/parity/README.md)。

## 开源许可与致谢

代码使用 **[GNU GPL v3](LICENSE)**；第三方数据与组件保留各自许可。Spektramat 的光谱工作流建立在以下项目与作者的工作之上：

| 来源 | 贡献与许可 |
| --- | --- |
| **Andrea Volpato / [spektrafilm](https://github.com/andreavolpato/spektrafilm)** | 胶片过程模型与测量配置。配置、派生 LUT 和相关编码资产采用 **CC BY-SA 4.0**，见 [署名说明](engine/src/main/assets/licenses/spektrafilm/NOTICE.txt)、[许可全文](engine/src/main/assets/licenses/spektrafilm/CC-BY-SA-4.0.txt) 与 [来源及变更记录](engine/src/main/assets/licenses/spektrafilm/CHANGELOG.txt)。 |
| **[SpektraLab](https://github.com/JamesQiu2005/SpektraLab)** | 原生参考实现和产品胶片／相纸资产，保留 [GPL v3](engine/src/main/assets/licenses/SpektraLab/GPL-3.0.txt)。额外黑白配置署名 **Hanze Qiu**。 |
| **[LibRaw](https://www.libraw.org/)、[libgphoto2](https://github.com/gphoto/libgphoto2)、stb** | RAW 解码（LGPL / CDDL）、Sony PTP 协议参考和图像处理工具。 |
| **[Little CMS 2.17](https://github.com/mm2/Little-CMS)、[LibTIFF 4.7.0](https://libtiff.gitlab.io/libtiff/)** | 原生 ICC 浮点色彩转换，以及 TIFF 8/16 位整数和 32 位浮点样本读取。DNG 浮点导出不会经过 F16 或 8 位显示缓冲；JPEG／PNG 在最终编码时转换。 |
| **[libultrahdr](https://github.com/google/libultrahdr)、[libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo)** | 读取 JPEG 增益图及元数据，并解码主图与增益图。版本、来源和许可见[依赖记录](engine/src/main/cpp/third_party/hdr/VENDORED.md)。 |
| **libheif、libde265、libavif、libaom** | HEIC／HEIF 与 AVIF 原生解码。前两者为 LGPL-3.0-or-later 独立共享库，后两者保留 BSD 与 AOM 专利声明；固定版本源码、构建方式和许可见[依赖记录](engine/src/main/cpp/third_party/heif/VENDORED.md)。 |
| **Markwon 4.6.2 / commonmark-java** | 小菲的 Markdown、表格与删除线显示；Apache-2.0 / BSD-2-Clause，声明见 `licenses/Markdown`。 |
| **dsh-Go / DeepSeek Harness** | 参考 dsh-Go 的 Android PRoot 运行环境构建（上游 AGPL-3.0）；本地智能体引擎 DeepSeek Harness 为 MIT。Ubuntu、PRoot 与 Node.js 保留其各自组件许可及运行镜像内的声明，见[运行环境来源](docs/filin-ubuntu.zh-CN.md)。 |
| **lightroom-style / lightroom-mcp** | 改写为 Spektramat 工具流程的三项内置修图技能，保留 [MIT 许可与固定来源](core/src/main/assets/skills/)。 |
| **TeX Gyre Heros、DejaVu Sans Mono** | 片边字体，分别使用 GUST Font License 与 DejaVu 字体许可。 |

完整声明见 [licenses](engine/src/main/assets/licenses/)、[fonts](engine/src/main/assets/fonts/)、[stb 许可](engine/src/main/cpp/third_party/STB_LICENSE) 和 [Little CMS / LibTIFF 许可](engine/src/main/assets/licenses/)。再分发时请保留版权与数据署名，并按适用许可证提供源码。

本页的新媒体使用真实 App 截图、LibTV / Seedream 5.5 角色图、MAGI-2 氛围片段，以及既有 AI 原片经 App 引擎生成的成片；样片、角色、示意和实测边界均见[最新媒体记录](docs/media/v0.1.0/production.md)。早期海报与测试样片来源见[原制作记录](docs/media/intro-production.md)和[海报记录](docs/media/cover-generation.md)。
