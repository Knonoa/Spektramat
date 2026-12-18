# 第三方 LUT 导入验证 · 2026-12-16

**同一组 18 份第三方原件，这版能读 16 份，另 2 份明确拒绝。** 样本来自 11 个公开仓库。桌面逐个验证、Android 逐个导入，以及 Android 把原件装进同一个测试 ZIP 再读取，三者一致。相比旧版多通过一份 1D、一个 Resolve 混合表和一个 `.3dl`；其余 13 份为普通 3D CUBE。含 3D 网格的表覆盖每轴 2、3、4、7、8、16、17、32、33、65 点。包含主动选取的失败样本，不能据此推算全网可用率。

## 在应用里怎么选

「工作台 → 胶片 → 导入 LUT / ZIP」支持单选、多选和直接打开 ZIP。批量默认只入库；需要改图时打开「同时应用当前 LUT」。Hald PNG 和有技术转换提示的条目需主动选入。详见[操作步骤、支持格式和大小限制](自定义型号与参考光谱.zh-CN.md#导入外部-lut)。

**格式支持不等于输入正确。** 下面的读表对照统一按未额外转换的 sRGB 数值执行，不代表这些表都适合普通照片。按下载说明在「LUT 输入 → 输出」里手选，文件名、目录或注释只能给线索。本次 DJI D-Log、Iridas EOTF 和 Alexa LogC 触发提示；两个未标记的 LUMIX V-Log 文件都没有。应用有 V-Log / V-Gamut 等输入，但没有 Alexa LogC 转换，不能把旧 Alexa 曲线当成 sRGB 创意表。SDR 转码也不会找回相机 RAW 信息。

## Android 验收

- **环境**：Android API 36 x86_64 模拟器。Lite 与 AI 两种构建分别运行，不是 ARM 真机性能或色准测试。
- **原件与 ZIP**：[check_android.py](../tools/third_party_lut/check_android.py) 校验主机和设备两端的 SHA-256，再运行 [CubeDraftTest](../core/src/androidTest/java/com/spektra/latent/engine/CubeDraftTest.kt)。在模拟器内打包 18 份原件，先检查 ZIP 不注册型号，再逐份直接打开，核对 16 份成功表的 ID 与 ZIP 候选相同、实际边长与清单相符、重复导入复用 ID。两条路径都拒绝同一份孤立 1D 域（`Shaper`）和 144³ 超大表（`TooLarge`），没有写入失败项。
- **成像**：16 份表逐一比较分屏与保存后同尺寸冲印，`Bitmap.sameAs` 均为真；另检查 17³ 快速预览表采样有限，并在 960 × 540 输入上核对冲印尺寸。这不表示缩图和全尺寸成片逐像素相同。
- **构造样本**：[ExternalLutTest](../core/src/androidTest/java/com/spektra/latent/engine/ExternalLutTest.kt) 另测 8/16 位 Hald、透明和损坏拒绝、通道次序、不同编码、视频预览表、同名处理、v1/v2 型号包及冷启动。Hald 不在上述下载样本内。[LutBatchTest](../core/src/androidTest/java/com/spektra/latent/data/LutBatchTest.kt) 覆盖多来源去重、超限、中央目录计数与 CRC、取消和中断清理。[弹层测试](../core/src/androidTest/java/com/spektra/latent/ui/darkroom/CubeReviewLifecycleTest.kt) 覆盖同一 URI 重选、关闭、搜索与选择隔离、单项 ZIP 不自动应用。
- **手机界面实操**：从系统 Downloads 选混合 ZIP，检查重复和残表明细、缩略图、横向分屏、竖向滚动、技术表提示、编码切换及回到「我的」。选择保存四项并应用 Honey，只有这一项作用于当前照片；本机已存在同名不同字节的表，新表显示为 `Honey (2)`。

## 文件与验收契约

[manifest.json](../tools/third_party_lut/manifest.json) 是唯一清单，UTF-8 JSON 数组。`source` 是仓库名，`url` 是含完整提交号和原始路径的下载 URL，`bytes`、`sha256` 针对未改字节的原件。只改本地文件名。本次对已下载的同一批文件按清单校验，共 93,685,358 字节。原件只放在已忽略的 `build/next/phase2/downloads/`，**不提交，不随应用或报告分发**。

在 Spektramat 根目录可按如下方式读取样本约定：

```python
from pathlib import Path
import json

samples = json.loads(Path("tools/third_party_lut/manifest.json").read_text(encoding="utf-8"))
downloads = Path("build/next/phase2/downloads")
cases = [(downloads / s["filename"], s["expected_grid"]) for s in samples]
```

- **只按 `expected_grid` 判断导入**：正整数 N 表示应得到边长 N；`0` 表示纯 1D，并非失败；`null`（Python `None`）表示应拒绝，不能注册型号、崩溃或超时。`reject` 与 `expected_grid is None` 等价。`reject_reason` 为稳定分类，`host_error` 仅用于比对本次主机诊断，不要求 Android 错误文本一致。
- `grid`、`size_1d` 是原始表的结构，不代表可导入。不要以 `*.cube` 枚举：会漏掉 `.3dl`，在区分大小写的平台还会漏掉 `.CUBE`。本组使用默认编码，成功原件按 [CustomStocks](../engine/src/main/java/com/spektra/latent/engine/CustomStocks.kt) 的 `lut:user:<sha256>` 去重；重复导入不能按新增计数。
- 参考 [read_import](../engine/src/main/cpp/lt_jni.cpp)、[parse_cube / stock_point](../engine/src/main/cpp/lut_stock.hpp)、[LutProfile](../engine/src/main/java/com/spektra/latent/engine/LutProfile.kt)。非默认编码以原件哈希和编码一起确定 ID，多种解释可并存。

## 16 个应接受的表

最后一列是 **桌面** `--cube` 与 Colour 的逐通道最大绝对差 × 255（未量化，不是 ΔE）。前两张文件头明确 sRGB → sRGB、红快，优先用它们检查照片与预览。没有注明输入空间的创意表只用于检查能否导入和映射是否一致。

| 本地文件名 | GitHub 来源 | 网格 / 曲线 | 用途与适用条件 | 最大差 |
|---|---|---:|---|---:|
| `mmode-teal-o-srgb.cube` | monoproxy/m-mode-luts | 33 | M-MODE Teal-O；橙暖色、青阴影，域写在 SIZE 之前 | 0.007599 |
| `mmode-mono-w-srgb.cube` | monoproxy/m-mode-luts | 33 | M-MODE Mono-W；棕暖分离色黑白，不要求 RGB 严格相等 | 0.005041 |
| `three-bourbon-64.cube` | mrdoob/three.js | 32 | RocketStock，Photoshop 暖色；名字中的 64 不是边长 | 0.005308 |
| `drei-chemical-168.CUBE` | pmndrs/drei-assets | 32 | RocketStock，Photoshop；大写扩展名，168 不是边长 | 0.004751 |
| `slay-04-film.cube` | slaycamera/luts | 33 | slay Film；带非 ASCII 注释，未明确输入空间 | 0.006781 |
| `three-green.cube` | mrdoob/three.js | 7 | 极端绿色映射；0.5 灰约得 (0.145, 0.855, 0.145) | 0.003822 |
| `leicalab-dusk.cube` | Rla102277/LeicaLab | 17 | Dusk，第三方 Leica Q3 Standard 风格；不能据此判断相机还原度 | 0.002327 |
| `lumix-jon-simo-vintage-vibes.cube` | fdkevin0/lumix_luts | 16 | Jon Simo「怀旧」，V-Log；无 TITLE，CRLF | 0.013809 |
| `lumix-guo-bin-seaside-portrait.cube` | fdkevin0/lumix_luts | 65 | 郭宾「海边人像」，V-Log；Resolve 导出，274,625 行，边长上限 | 0.002578 |
| `dji-x5-dlog-to-srgb.cube` | imnz730/LUTs | 33 | X5 DLOG → sRGB，头注释另提 Rec.1886；合法 `LUT_3D_INPUT_RANGE 0 1`，非官方仓库 | 0.004048 |
| `ocio-iridas-3d.cube` | AcademySoftwareFoundation/OpenColorIO | 2 | 边长下限；域 (0,1,0)–(2,2,1)，SDR 内 G 输出恒为 0，B 翻倍后裁切 | 0.008603 |
| `colour-correct.cube` | colour-science/colour | 4 | 无显式域，包含负值和大于 1 的值；检查插值后裁切 | 0.006963 |
| `colour-iridas-eotf.cube` | colour-science/colour | 8 | 域 (−0.1,−0.15,−0.2)–(1.5,2,3)，EOTF 技术表，非普通 sRGB 风格 | 0.004171 |
| `imageworks-alexa-logc-1d.cube` | imageworks/OpenColorIO-Configs | 1D 4,096 | 旧 Alexa LogC → Video 曲线，非 sRGB 照片输入 | 0.004484 |
| `colour-resolve-shaper.cube` | colour-science/colour | 10 + 3³ | 10 行前置曲线再接 27 行 3D 数据，不能跳过前段 | 0.010528 |
| `three-presetpro-cinematic.3dl` | mrdoob/three.js | 32 | 无头、蓝通道最快；10 位输入，12 位输出 | 0.003677 |

## 2 个应拒绝的原件

| 本地文件名 | GitHub 来源 | 真实结构 | 主机失败原因 |
|---|---|---|---|
| `colour-resolve-eotf.cube` | colour-science/colour | 8³，512 行，无 1D 数据 | 第 5 行孤立 `LUT_1D_INPUT_RANGE`；读完第 517 行确认没有曲线，见单行对照 |
| `oversize-agfa-apx-100-144.cube` | douglaskastle/LUT-Convert | Hald 转表，144³，2,985,984 行，80,621,692 字节 | **先**触发 16 MiB 文件限制，边长也超 65；不能用这一次拒绝单独证明网格限制 |

### 解析器差异：只有 3D 表，却写了 1D 范围

`colour-resolve-eotf.cube` 是 Colour 0.3.11 生成的 [Resolve 测试资源](https://github.com/colour-science/colour/blob/fd4f08c8e08baed1349a73abf05ec7eac24debd4/colour/io/luts/tests/resources/resolve_cube/eotf_sRGB_3D.cube#L1-L6)，并非同名的 Iridas 文件。第 4 行 `LUT_3D_SIZE 8`，第 5 行 `LUT_1D_INPUT_RANGE -1 3`，没有 `LUT_1D_SIZE`。原件未截断。Spektramat 报 `line 517: orphan 1D range`。本机 Colour 0.4.7 的 `read_LUT_ResolveCube` 则得到形状 `(8,8,8,3)`、域 `[0,1]³` 的 LUT3D：[读者分开记录 1D 和 3D 的域](https://github.com/colour-science/colour/blob/fd4f08c8e08baed1349a73abf05ec7eac24debd4/colour/io/luts/resolve_cube.py#L198-L246)，孤立 1D 范围没有应用于 3D。

对照仅在独占临时目录生成两份副本，保持其余字节不动，结束后移除。以下为 100% 主机输出：

| 仅改变第 5 行 | 输入 (0.5,0.5,0.5) | 输入 (0.8,0.3,0.15) |
|---|---|---|
| 删除该行，按默认域 | (1,1,1) | (1,0.063059,0) |
| 仅将关键字改成 `LUT_3D_INPUT_RANGE` | (0.299629,0.299629,0.299629) | (0.664932,0.141920,0.023639) |

两种解释都能解析，却明显改变颜色，不能从“别的读者能打开”推出应静默丢弃或改写这一行。保留拒绝基线；若要兼容，需先决定域的语义。不为该样本放宽解析器。

## 复现

在 Spektramat 根目录使用 Python 3.11+ 和 [verify_samples.py](../tools/third_party_lut/verify_samples.py)。默认只离线核对清单、原件字节数、SHA-256、表头和三元组行数，**不是**运行引擎。失败返回非零。`--downloads DIR` 可改原件目录。

```powershell
# 首次获取：只下载缺失项，按固定提交校验后创建；不覆盖已有文件
python -B tools/third_party_lut/verify_samples.py --fetch
# 重新构建本工作树的 C++ 校验器（Windows + MSVC），再运行离线验证
.\tools\color_match\run_verify_lut.ps1
.\tools\host\run_lut.ps1
python -B tools/third_party_lut/verify_samples.py --host
# 可选独立读表、四面体对照及上述单行诊断
python -B tools/third_party_lut/verify_samples.py --host --reference
```

- `--host` 默认使用已存在的 `build/color-match/verify_lut.exe`（[接口源码](../tools/color_match/verify_lut.cpp)）。经 `--cube` 传入小端 float32 中灰及非对称 RGB，接受时检查等长、有限、范围；拒绝时要求退出码 1、空标准输出、诊断与清单相符。主机桥只返回颜色，不回报边长；边长来自原件结构与独立读者，不替代 Android 注册值断言。
- `--reference` 本次环境为 Python 3.12.1、`colour-science==0.4.7`、`numpy==2.2.6`、`scipy==1.18.0`。每张成功表测试 RGB 八角、上述两点及 `default_rng(42)` 的 1,024 个点，共 1,034 点。CUBE 按是否有 `INPUT_RANGE` 选择 Colour 的 Resolve 或 Iridas 解析器，按顺序计算 1D 和 3D。`.3dl` 样本用 NumPy 读整数，按 4095 归一化并构造 Colour LUT3D。使用相同 float32 输入，3D 采用 float64 四面体插值，最终输出裁到 `[0,1]`。与主机 sRGB、100% 强度的浮点输出比对；本工具阈值为 0.25 个 8 位码值，本次最大 0.013809。此比较不评估照片审美或色彩空间是否选对。
- 本次从工作树重新编译。`lut_stock.hpp` SHA-256：`c7533e25d0e468006612ae0810c5584400103e07167392f684cf29ec69616327`；`verify_lut.exe` SHA-256：`966bdb48d9ba04bc62d49bd4ce13a3f9d037c56ec04e5673af9873915e8ce382`。编译环境不同可能产生不同的二进制。

### 复跑 Android（使用一次性模拟器）

先按上面命令获取原件。选择一台测试模拟器，并准备一张不透明 SDR sRGB PNG，建议长边 960、有完整明暗和颜色。脚本要求新输出目录，会在 `com.spektra.latent.test` 注册测试表，结束后移除本次传输的原件与输出，不会清空应用数据。请不要在常用设备或有重要测试数据的包上运行。`--out` 内会保留测试日志和三张带署名要求的示例输出。

```powershell
$serial = 'emulator-5582'  # 按 adb devices 替换
.\gradlew.bat :core:assembleDebugAndroidTest -PfilinWithoutRuntime=true
adb -s $serial install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
python -B -X utf8 tools/third_party_lut/check_android.py --serial $serial `
  --source path/to/photo.png --downloads build/next/phase2/downloads --out build/lut-android-proof
$tests = 'com.spektra.latent.engine.ExternalLutTest,com.spektra.latent.data.LutBatchTest,com.spektra.latent.ui.darkroom.CubeReviewLifecycleTest,com.spektra.latent.engine.LutStockRenderTest,com.spektra.latent.engine.CustomStockRenderTest,com.spektra.latent.engine.StockLabRenderTest'
adb -s $serial shell am instrument -w -r -e class $tests `
  com.spektra.latent.test/androidx.test.runner.AndroidJUnitRunner
# 重启测试进程验证上一步落盘的型号；不要清除数据
adb -s $serial shell am instrument -w -r -e expectRestore true `
  -e class 'com.spektra.latent.engine.ExternalLutTest,com.spektra.latent.engine.CustomStockRenderTest' `
  com.spektra.latent.test/androidx.test.runner.AndroidJUnitRunner
```

## 来源与版权注意

公开可下载不等于可以随产品分发。清单仅存取证信息；原件、改表、含 LUT 的型号包均不作为仓库或发布物的一部分。

- **Teal-O、Mono-W**：[M-MODE](https://m-mode.cam)，© 2026 Monoproxy Studio，[原作目录许可](https://github.com/monoproxy/m-mode-luts/blob/29f78a6661063e3167033cae2e7cd853058f8762/luts/original/LICENSE.txt)。**slay Film**：[slay](https://www.slaycamera.com)，见其[署名说明](https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/README.md)。均标注 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)，保留署名、链接和修改说明。不要把原作目录许可外推到别的目录。
- **Bourbon、Chemical**：不同仓库，头部均标 © 2017 RocketStock，[drei 的来源说明](https://github.com/pmndrs/drei-assets/blob/456060a26bbeb8fdf79326f224b6d99b8bcce736/README.md)。**Presetpro** 头部标 © 2018 Presetpro 与 Tim Martin。以上及 three 的 green 不凭代码仓库许可推定素材可再分发。
- **Dusk**：[LeicaLab 说明](https://github.com/Rla102277/LeicaLab/blob/a678d9652fa16ef9693ada24fb50c056c73a8618/README.md)将 Looks 纳入 [MIT](https://github.com/Rla102277/LeicaLab/blob/a678d9652fa16ef9693ada24fb50c056c73a8618/LICENSE)，© 2026 Randy Archambault，非 Leica 官方产品。
- **LUMIX**：[Jon Simo](https://github.com/fdkevin0/lumix_luts/blob/2aaf22eb8e4b328618fd5cbd5697e0fa254d497e/data/canonical/manifests/vintage-vibes.json)和[郭宾](https://github.com/fdkevin0/lumix_luts/blob/2aaf22eb8e4b328618fd5cbd5697e0fa254d497e/data/canonical/manifests/seaside-portrait.json)两份来源清单的原表哈希均相符；V-Log 标签来自预览图记录，不是从 CUBE 文件推测。[归档方未重新授权](https://github.com/fdkevin0/lumix_luts/blob/2aaf22eb8e4b328618fd5cbd5697e0fa254d497e/README.md)。
- [Colour](https://github.com/colour-science/colour/blob/fd4f08c8e08baed1349a73abf05ec7eac24debd4/LICENSE) 和 [OpenColorIO](https://github.com/AcademySoftwareFoundation/OpenColorIO/blob/056325d88424627381572baa039c297ec9411de3/LICENSE) 为 BSD 类项目许可，仍需区分测试素材的权属。DJI、旧 Imageworks 配置和 LUT-Convert 表未确认单独授权，仅用于本地验证。
