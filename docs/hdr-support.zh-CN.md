# HDR 与高位深照片支持及复测记录

日期：2026-12-01。本次修改纳入 preview.5 预览版；以下结果来自本地修改和 Android 12 / API 31
x86_64 模拟器，不是小米、vivo、OPPO 真机性能测试。

## 本次修改

HEIC/HEIF 使用 libheif + libde265，AVIF 使用 libavif + libaom，本地原生解码，
不再只允许系统解码器处理 8bit SDR。这条路径可以运行于应用的最低 API 26，
当前实际测试环境为 API 31。两个 Android ABI 均编译通过，ARM64 开启 NEON。

直接读取编码器输出的原始整数平面，按位深及全范围／有限范围解释 YUV，转换到
线性 float32，保留负 RGB 和高于 1 的 RGB。PQ 以 203 nit 为参考白，HLG 使用
1000 nit 参考显示器及相应 OOTF；这些是传递函数的固定基准，不是重新自动曝光。
色域变换使用色彩管理库得到的矩阵，再对有符号浮点 RGB 运算。

支持读取 HEIC 中 Apple 辅助增益图，以及以 tmap/dimg 表达的 ISO 增益图。
Apple 增益曲线独立于 ISO 算法，HDR headroom 从 XMP 或 Exif Apple MakerNote
读取；缺少必要元数据时报告失败，不猜测为 SDR。AVIF 的 ISO 增益图也重建为浮点。
PNG 新增 cICP 识别，避免把 PQ/HLG 的 16bit 像素当作普通 sRGB。

导入尺寸探测只读取头部，避免重复完整解码。HEIF/AVIF 代理生成逐行转换并在线性
光下累积缩小，减少额外的原尺寸 float 缓冲。工作台仍共享 1280／低内存设备 960
长边的 float32 源代理；缓存身份升级，旧解码结果不会继续命中。
导出继续从原文件解码，使用完整胶片管线，未改成使用代理导出。

## 支持范围

| 输入类型 | 当前结果 |
| --- | --- |
| JPEG Ultra HDR：Adobe XMP / ISO 21496-1 | 现有浮点重建路径；合成样本及五张真实手机照片通过 |
| HEIC/HEIF：8bit SDR、10/12bit SDR、PQ、HLG | 原生解码；灰阶、相邻码值、旋转、预览和导出通过 |
| Apple HEIC 辅助 HDR 增益图 | XMP headroom、Exif MakerNote headroom 合成测试通过；尚缺真实 iPhone HDR HEIC 对照 |
| HEIC ISO tmap 增益图 | 使用基图色域的合成样本通过 |
| AVIF：8bit SDR、10/12bit SDR、PQ、HLG、ISO 增益图 | 原生解码；浮点精度及导出通过 |
| 16bit HDR PNG：cICP PQ / HLG | 高光及相邻 16bit 码值通过 |
| RAW 10/14/16bit、PNG 8/16bit、浮点 TIFF | 原有处理路径回归通过 |

这不代表任意 HDR 容器和厂商私有变体都已验证。当前明确限制：

- ISO HEIC 增益图如要求在另一个色域应用，当前明确拒绝；不悄悄只读取 SDR 基图。
- HEIF 主图直接为 tmap 派生项目、ICtCp/恒定亮度 YUV 等未实现布局仍可能明确报错。
- Apple 私有 JPEG 增益图、JPEG XL、OpenEXR、Dolby Vision 元数据等不属于本次已验证支持范围。
- HDR 显示输出不在本次修改范围；普通屏幕预览仍是显示用 SDR，底层代理保留浮点数据。

## 测试结果

最终回归 XML：43 tests、0 failures、0 errors、0 skipped。
对应类别为 HdrFormats、PhoneFormats、PrinterOriginal、BitDepthMatrix、PrintEncoding、
PrinterExposure、PhotoProxyStore、PhotoProxyGpu、PhotoInput、AdjustmentPhoto。

检查内容包含：

- 10/12bit HEIC、AVIF，以及 16bit PQ/HLG PNG 的解析、相邻码值区分与浮点高光；
- 对 PQ 图降低 6 EV 后不同高光仍可见，调整不修改输入浮点样本；
- BT.2020 红色进入线性 sRGB 后约为 `(1.6605, -0.1246, -0.0182)`，正负值保留；
- 全范围／有限范围 YUV 转换出的负值和超白值均与独立公式一致；
- Apple XMP / Apple Exif / ISO HEIC / ISO AVIF 增益图分别按对应公式还原；
- 先请求 1 像素代理，再执行真实 Printer 的 JPEG/PNG/DNG 原尺寸导出，验证不使用代理；
- MediaStore 中导出照片已发布；浮点 DNG 回读和完整原图渲染逐样本比较，原文件 SHA-256 不变；
- 8bit PNG/JPEG、10/14/16bit RAW、16bit PNG 的实际调整及三种导出格式回归。

真实手机文件另执行一次集成测试，全部五张通过；样张留在 Git 忽略的 build 目录，
没有将摄影作品加入仓库。每张检查原尺寸解码、256 长边代理、三种实际导出
（选择 512 长边交付）与原文件 SHA-256。

| 文件 | 原尺寸 | 线性通道最高值 | JPEG / PNG / DNG |
| --- | --- | --- | --- |
| 小米 17 Ultra HDR | 4096×3072 | 5.019962 | 通过 |
| OPPO Find X6 Pro | 3072×4096 | 4.469729 | 通过 |
| vivo X200 Pro HDR 1 | 4096×3072 | 1.704397 | 通过 |
| vivo X200 Pro HDR 2 | 3072×4096 | 2.599446 | 通过 |
| vivo X200 Pro HDR 3 | 4080×3072 | 2.561376 | 通过 |

真实样张来源、EXIF、结构检查与许可边界沿用
`build/xiaomi17-diagnosis/cross-brand/cross-brand-hdr.zh-CN.md` 的记录。
合成样本可用 `tools/host/make_bit_depth_fixtures.py`、
`tools/host/make_hdr_fixtures.py`、`tools/host/make_heif_hdr_fixtures.py` 重建。

日志：`build/hdr-support/final-regression.log`、
`build/hdr-support/camera-samples-direct.log`，Android XML 位于
`core/build/outputs/androidTest-results/connected/debug/`。
可选真实样张测试为 `PhoneHdrSamplesTest`，先安装 core 测试 APK，使用 adb 将
样张放到 `/data/local/tmp/spektra-hdr-samples`，再通过 `run-as com.spektra.latent.test`
复制到测试应用 `files/hdr-samples`，直接运行 instrumentation。Gradle 的测试清理会
卸载此测试应用，因此不要把清理后样本缺失导致的跳过当作通过。

## 输出精度边界

浮点处理精度不等于最终交付文件的编码位深。JPEG 为 8bit SDR，PNG 为 16bit
无符号输出，编码最后一步有各自的量化和表示范围。DNG 为 float32 线性 RGB
成像结果，可以保存负值及超白；它不是相机传感器原始马赛克 RAW，也不是
重新封装成带增益图的 Ultra HDR 文件。本次没有改变这些交付格式的定义。

调试 APK：`app/build/outputs/apk/debug/app-debug.apk`，包含 ARM64 和 x86_64。
以兼容旧预览版的包名与签名发布为 `Spektramat-v0.1.0-preview.5.apk`；发布说明见
[preview.5](releases/v0.1.0-preview.5.md)。
