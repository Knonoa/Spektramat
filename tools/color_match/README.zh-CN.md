# 参考图追色 · 本机窗口

给一张待修照片和 1–12 张喜欢的成片，得到这张照片的追色预览、可复用的参考风格和 3D LUT。两边不需要同一构图，也不用先选胶片。**想把同一种风格用到下一张照片，读 `style.json`；想原样重放这次的颜色映射，用 `match.cube`。**

这里介绍 Windows 桌面实验工具。它在本机运行 CanonCGT，不启动网络服务，不上传照片。Android 工作台保留[轻量与 AI 两种端侧路径](../../docs/参考图追色端侧设计.zh-CN.md)。[可选 AI 构建](ONNX.zh-CN.md)运行转换后的同一预训练模型；默认包不含权重。两端的风格文件不通用。

## 先试一张

1. 环境和模型就绪后，双击 [tools/color_match/start.cmd](start.cmd)。也可在 **Spektramat 仓库根目录**的 PowerShell 运行 `.\tools\color_match\start.cmd`。启动器用 `PATH` 中的 `python` 打开 [desk.py](desk.py)；使用虚拟环境时，先激活它再从终端启动。
2. 点「试用样张」自动开始，或点「选择待修照片」→「选择参考图」→「开始追色」。没有样张也能用自己的照片。输入请用不透明、单帧的 **8 位 SDR sRGB JPEG / PNG**，原图不超过 6400 万像素，原图和缩略图短边均至少 16 像素。
3. 拖动分界线看左侧原图和右侧追色，按住空格看整张原图。先用默认的「保留原片明暗」和 **60%** 强度检查肤色、中性灰和高光，再调强度。改强度或明暗开关不必重跑网络。
4. 点「导出照片与 LUT」，选一个已有的父目录。窗口会新建 `Spektramat-日期-时间-微秒` 子目录，不覆盖原片。默认勾选「另存原尺寸 PNG」；只要预览和 LUT 时可取消。点「上次导出」可打开结果目录。

## 依赖、模型和样张

- 本机环境：64 位 Python 3.12，带 Tkinter；NumPy、Pillow（含 ImageTk 和 ImageCms）、PyTorch 和与之匹配的 torchvision。可用 CPU；自动模式在 CUDA 可用时优先用 GPU。准备验证集 RAW 才需要 `rawpy`。
- 桌面窗口还需要本机校验器和项目的 `engine/src/main/assets/engine/engine.bin`。已有 `verify_lut.exe` 时不必编译；没有时用带 x64 C++ 工具链的 Visual Studio Build Tools 运行 [run_verify_lut.ps1](run_verify_lut.ps1)编译[校验器](verify_lut.cpp)。窗口先查找 `build/color-match/verify_lut.exe`，再查找下表中的副本。若只有自行编译的版本，将下文命令的 `--engine` 改为脚本打印的路径。
- `dist/` 是本机资源目录，不随 Git 源码提供。只使用可信的模型源码和校验器；`--repo` 指向包含 `models/`、`utils/`、`pretrained/` 的目录，不是权重文件或照片目录。

以下命令均从仓库根目录运行。已有环境可跳过安装；这里列出本机的 Python 包版本，不要求安装 CUDA。

```powershell
python -m pip install numpy==2.2.6 Pillow==12.3.0 torch==2.6.0 torchvision==0.21.0
python -c "import tkinter, numpy, torch, torchvision; from PIL import ImageCms, ImageTk"
# 缺少本机校验器时才编译
.\tools\color_match\run_verify_lut.ps1
```

| 用途 | 相对仓库根目录的路径 |
| --- | --- |
| 模型源码 `--repo` | `dist/ColorMatch/CanonCGT` |
| SSL 权重 | `dist/ColorMatch/CanonCGT/pretrained/SSL_updated_251111.pth` |
| 校验器 `--engine` | `dist/ColorMatch/verify_lut.exe` |
| 可选样张：待修照片 | `dist/ColorMatch/examples/fresh/xiaomi-mi8-dng.png` |
| 可选样张：三张参考图 | `dist/ColorMatch/examples/validation/` 下的 `blue-xiaomi-redminote7-dng.png`、`blue-apple-iphone12pro-dng.png`、`blue-apple-iphonexs-dng.png` |

### CanonCGT 来源与权重指纹

[Jinwon-Ko/CanonCGT](https://github.com/Jinwon-Ko/CanonCGT) 的[固定版本说明](https://github.com/Jinwon-Ko/CanonCGT/blob/229a7d3ec24af19ea5d97bb136f0317762bb9261/README.md#license)将源码和预训练权重列为 [Apache-2.0](https://github.com/Jinwon-Ko/CanonCGT/blob/229a7d3ec24af19ea5d97bb136f0317762bb9261/LICENSE)。论文：[CanonCGT: Reference-Based Color Grading via Canonical Pivot Representation](https://arxiv.org/abs/2606.01638)。分发上游文件时保留其许可和归属说明。

- 按 [match.py](match.py) 的 `REVISION` 取源码：`229a7d3ec24af19ea5d97bb136f0317762bb9261`。加载前会校验五个上游 Python 文件的摘要，忽略 CRLF/LF 的差别。
- 从上游[权重 ZIP](https://drive.google.com/file/d/1SqzCXjdJ95TAhDYY9Z4TaQPuoqlEyfkT/view) 取 `SSL_updated_251111.pth`，不要用 E2E 或其他同名模型代替。下面是**解压后 `.pth` 文件**的 SHA-256，不是 ZIP 的摘要：

```text
5630c6dd5ceefa0d36d69ad298a5b87f1260dd02620a60af84cb4e259b4ad362
```

```powershell
Get-FileHash dist/ColorMatch/CanonCGT/pretrained/SSL_updated_251111.pth -Algorithm SHA256
```

指纹不符时检查版本、文件名和解压层级，不要跳过检查。SSL 权重已含骨干网络参数，推理时无需另外下载 ImageNet 权重。

## 选参考与调效果

- **单张**适合试一种明确的色调。若整张参考图几乎都是晚霞、草地或霓虹灯，场景本身也可能被当作调色。
- **多张**宜选相同调色、不同内容的成片。工具按解码后的代理图像素去重，每张一票；对 64 维风格向量求均值再归一化，对三个明暗区的代表色分别取均值。`min_cosine` 是参考向量两两余弦相似度的最小值，单张为 `null`；出现负值时建议拆开试，向量严重抵消时拒绝合并。
- **读取风格**代替重新选择参考图。`style.json` 保存格式版本 `spektramat/canoncgt-ssl/style-v1`、权重指纹、向量、三区线性 sRGB 代表色、有效张数和 `min_cosine`，不含原始照片。读取时校验版本、指纹和数据结构，文件上限 16 KiB。换待修照片后仍需「开始追色」：会重新估计该照片的映射，强度和明暗开关也可另选。

[推理与合成](match.py)先用原片自己的风格向量预测归一化 LUT，再对归一化后的照片用参考向量预测着色 LUT。两级各为 17³，按顺序作用于同一 RGB 网格，合成一张全局表。

**相对光谱细调**是窗口默认尝试的实验步骤。在神经结果上，[spectral.py](spectral.py) 用[引擎的 Mallett 基](../../engine/src/main/cpp/reference_stock.hpp)将暗部、中间调和高光代表色各展开为 81 个相对值（380–780 nm，步长 5 nm，各区峰值归一化）。最多迭代三轮，只调三区的 R/G、B/G 六个对数增益，限制幅度并平滑相邻区。明暗分离不足或目标函数未改善时沿用神经结果；看 `match.json` 的 `spectral_refinement` 和 `warnings` 确认是否生效。

**保留原片明暗**在细调之后把颜色映回原片的线性 sRGB 亮度 `Y`，超出色域时收缩色度。关闭后允许神经结果改变明暗。**强度**在线性光下混合原片与处理结果：0% 为原片，100% 为完整效果。桌面导出的表已包含这两项选择；用同一输入重放应先设 LUT 强度为 100%，不要把 60% 再乘一次。

## 命令行与导出文件

以下示例复现窗口的三参考设置，`--out` 必须指向**尚不存在**的目录。单参考只在 `--refs` 后写一个路径。复用风格时用 `--style build/color-match/demo/style.json` 替换整个 `--refs` 参数组，换 `--source` 和 `--out`，不要同时传 `--refs` 和 `--style`。

```powershell
$examples = 'dist/ColorMatch/examples'
python -B -X utf8 tools/color_match/match.py `
  --repo dist/ColorMatch/CanonCGT --engine dist/ColorMatch/verify_lut.exe `
  --source "$examples/fresh/xiaomi-mi8-dng.png" `
  --refs "$examples/validation/blue-xiaomi-redminote7-dng.png" `
         "$examples/validation/blue-apple-iphone12pro-dng.png" `
         "$examples/validation/blue-apple-iphonexs-dng.png" `
  --size 33 --max-edge 960 --refine --keep-light --strength 0.6 --full `
  --out build/color-match/demo
```

**命令行和窗口的默认值不同**：不加开关时不细调、不锁明暗、强度为 `1`、不另存原尺寸。`--engine` 对命令行可选，但 `--refine`、`--full` 都依赖它。`--size` 可选 33（默认）或 65；`--max-edge` 控制分析代理图长边上限（224–2048，默认 960），不限制 `full.png` 的长边。`--device` 可选 `auto`、`cpu` 或 `cuda`。

| 文件 | 看什么 |
| --- | --- |
| `result.png` | 当前设置下直接计算的代理图，**不是原尺寸成片**。 |
| `match.cube` | 针对本次输入的静态 SDR sRGB → sRGB 3D LUT，红通道变化最快。 |
| `style.json` | 可对新照片重新推理的参考风格，不能直接当 LUT 导入。 |
| `match.json` | 模型版本、权重与原片代理指纹、参数、警告和可用的校验指标。 |
| `network.png` | 细调实际生效、保留明暗或强度不为 100% 时，另存未经上述处理的网络输出以便对照。 |
| `engine.png`、`relative.csv` | 传入 `--engine` 时，分别为 C++ 从导出的表重放的代理图，以及参考、原片、网络、最终结果的三区相对曲线。 |
| `full.png` | 开启「另存原尺寸 PNG」或 `--full` 时，用导出的表处理原尺寸图片，写入 sRGB ICC；不在全尺寸上重跑网络。 |

`match.json` 的 `engine_srgb_error_x255` 比较**引擎重放与直接计算**的代理图（MAE、P95、最大值）。网格重采样和[引擎四面体插值](../../engine/src/main/cpp/lut_stock.hpp)会带来差异。这个数衡量 LUT 重放误差，不是追色准确率。

## 跨场景 benchmark

[benchmark.py](benchmark.py) 对每张照片分别施加 `amber`、`blue`、`cross`、`faded`、`bleach` 五种已知全局调色，后三种来自 [make_look_luts.py](../lut/make_look_luts.py)。每次取同组循环顺序中接下来的三张**其他场景、同一调色**的成片作参考。待修照片自己的调色版只用于评分，不参与风格提取或细调。单参考列是把这三张分别单独运行后的误差均值，不是挑最好的单张。

### 复现

原图未提交。开发组需要 `build/testmedia/` 下的[五张 QA JPEG](../../docs/media/intro-production.md)：`nikon-z6.jpg`、`canon-6d.jpg`、`sony-a7m3.jpg`、`fuji-xt4.jpg`、`olympus-em1m2.jpg`。

验证组的九张 CC0 原图按 `../raw-samples/<不含扩展名的文件名>/<文件名>` 存放，例如 `../raw-samples/xiaomi-mi8-dng/xiaomi-mi8-dng.dng`。[prepare_photos.py](prepare_photos.py) 的 `PHOTOS` 列出 raw.pixls.us 编号、文件名和 SHA-256。脚本不下载原图，校验通过后用相机白平衡显影，生成长边不超过 960 像素的 8 位 sRGB PNG。`--png` 按文件名排序读取目录中的所有 PNG，不要混入别的照片或用窗口的四张样张代替。每次运行选新的输出目录。

```powershell
# 开发组：5 个场景 × 5 种调色
python -B -X utf8 tools/color_match/benchmark.py `
  --repo dist/ColorMatch/CanonCGT --engine dist/ColorMatch/verify_lut.exe `
  --photos build/testmedia --out build/color-match/dev25

# 验证组：9 个新场景 × 相同的 5 种调色
python -m pip install rawpy==0.28.0
python -B -X utf8 tools/color_match/prepare_photos.py --raw ../raw-samples --out build/color-match/fresh9
python -B -X utf8 tools/color_match/benchmark.py `
  --repo dist/ColorMatch/CanonCGT --engine dist/ColorMatch/verify_lut.exe `
  --photos build/color-match/fresh9 --png --out build/color-match/validation45
```

每次运行写出调色参考图和一份 `holdout.csv`。仓库中的[逐项结果](holdout.csv)用 `dataset` 区分 `development` 和 `validation`；对应本机日志分别是 `build/next/match/baselines5.log` 和 `build/next/match/baselines.log`。

### 结果与解读

每例先计算代理图与目标成片之间的 **sRGB 三通道平均绝对误差**（MAE，0–255，越低越好），再按案例等权平均。末列为默认混合 `hybrid60` 的误差严格低于该行方法的案例数，按未舍入值统计。

| 方法（CSV 列） | 开发 25 例 | 验证 45 例 | 默认混合胜出：开发 / 验证 |
| --- | ---: | ---: | ---: |
| 未调原片 `unedited` | 10.930 | 10.600 | 20/25 · 37/45 |
| 单参考神经，无锁 100% `single_mean` | 18.463 | 19.377 | 24/25 · 44/45 |
| 三参考神经，无锁 100% `three` | 16.471 | 17.045 | 21/25 · 40/45 |
| 三参考神经＋细调，无锁 100% `refined` | 16.110 | 16.132 | 20/25 · 35/45 |
| 三参考神经，锁明暗 100% `light` | 10.662 | 10.360 | 17/25 · 35/45 |
| 三参考神经，锁明暗 60% `light60` | 10.585 | 10.362 | 18/25 · 36/45 |
| 纯相对谱，原片直接细调、锁明暗 60% `spectral_only60` | 10.331 | 9.708 | 18/25 · 30/45 |
| 单参考混合，锁明暗 60% `single_hybrid60_mean` | 10.279 | 9.707 | 17/25 · 28/45 |
| **三参考神经＋细调，锁明暗 60% `hybrid60`（窗口默认）** | **10.131** | **9.485** | — |

验证组中，无锁三参考神经只在 **7/45** 例优于未调原片。默认混合比未调平均少 **1.115** 个码值，但比同强度纯相对谱仅少 **0.223**。要单看细调的贡献，应比较 `hybrid60` 与 `light60`，两者的参考、明暗约束和强度相同。默认混合仍有 8 例不如未调，例如 `cross / google-pixel7pro-dng` 从 8.52 升至 9.45。

**验证只换了场景，没有换调色方法。** 45 例来自 9 张新图，不是 45 张独立照片；各例还会复用参考。这里测的是桌面代理图对已知合成目标的逼近，不是作者论文指标、主观审美、真实胶片还原或 Android 真机结果。`spectral_only60` 是桌面对照组，不代表 Android 路径逐像素相同。

## Android 端侧 45 例复测

### 旧版固定 60%（保留为基线）

[逐例结果](holdout_android.csv)来自 API 36 x86_64 模拟器，**不是**桌面的 `spectral_only60`，也不是 ARM 真机性能数据。按验证组的相同顺序选择三张参考，在 `:core` 测试包中调用 `ReferencePhotos.forMatch`、`ReferenceMatch.fit`、保存 33³ 表，再将 LUT 强度设为 60% 用 `FilmEngine.develop` 冲印。最终 RGB8 码值的 MAE 从未调的 **10.600** 降到 **9.707**，36/45 例误差下降、9 例上升。45 例都拟合出表；若未拟合，以未调原片计入结果，不删除难例。桌面的 `hybrid60` 为浮点代理直接计算，Android 为保存后重放并量化的输出，不能将约 0.22 的均值差完全归因于网络。

| 预设（各 9 场） | 未调 | Android 轻量 | 桌面混合 | Android 优于未调 |
| --- | ---: | ---: | ---: | ---: |
| `amber` | 12.829 | 11.497 | 11.048 | 8/9 |
| `blue` | 12.783 | 10.721 | 10.797 | 9/9 |
| `cross` | 9.255 | 8.960 | 8.832 | 6/9 |
| `faded` | 7.235 | 6.702 | 6.419 | 7/9 |
| `bleach` | 10.896 | 10.655 | 10.329 | 6/9 |

复现时先按上节准备 `fresh9` 和 `validation45`。使用**一次性模拟器**，不要选日常设备：测试会在 `com.spektra.latent.test` 私有空间注册自定义 LUT。脚本会回读核对 54 个输入文件，检查测试是否实际执行，最后只移除本轮的临时输入和 CSV，不卸载包或清空其数据。

```powershell
$serial = 'emulator-5582'  # 替换为 adb devices 列出的测试模拟器
.\gradlew.bat :core:assembleDebugAndroidTest -PfilinWithoutRuntime=true
adb -s $serial install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
python -B -X utf8 tools/color_match/benchmark_android.py --serial $serial `
  --photos build/color-match/fresh9 --graded build/color-match/validation45 `
  --out build/color-match/holdout_android.csv
```

### 新版自适应强度与 AI（2026-12-16）

[新版逐例 CSV](holdout_android_next.csv)沿用上述 54 个输入。每次提取另外三个场景的同风格特征，当前照片自己的目标版仅在冲印后用于评分。各列是量化后成片的 RGB8 平均绝对差（0–255，越小越好），不是 ΔE、相似百分比或审美评分。

| 预设 | 未调 | 轻量默认 | AI 默认 | AI 优于未调 |
| --- | ---: | ---: | ---: | ---: |
| `amber` | 12.829 | 11.404 | 11.251 | 8/9 |
| `blue` | 12.783 | 10.627 | 10.929 | 9/9 |
| `cross` | 9.255 | 8.944 | 8.673 | 7/9 |
| `faded` | 7.235 | 6.691 | 6.418 | 7/9 |
| `bleach` | 10.896 | 10.647 | 10.242 | 9/9 |
| 全部 | **10.600** | **9.662** | **9.503** | **40/45** |

- `android60` 是固定 60%；`auto` 是自适应但不护肤；`protected` 是强制保护近肤色（9.754，37/45 优于未调）；`default` 是轻量、自动保护和自适应强度（36/45 优于未调）。`ai` 是 AI 加相同策略。轻量 `strength` 为 59–70%，`aiStrength` 为 58–68%。`face` 表示采到人脸色样，本组全部为 false，不能评价人像表现。强制保护会削弱部分暖色场景，故采用自动。
- AI 在 30/45 例优于轻量。蓝调组轻量均值更低。`cross / google-pixel7pro-dng` 的未调、轻量、AI 分别为 8.52、9.35、9.33，两种都不如保留原片。45 例来自反复测试的 9 张图，不能当作新的盲测集。两种默认强度也不同，差异不能全归于网络。

先准备[ONNX 和夹具](ONNX.zh-CN.md)、`fresh9` 与 `validation45`。`--proof` 可重复指定，保存本次真正参与评分的 PNG 到同名 `.prints/`，可省略。不要覆盖之前的输出。

```powershell
.\gradlew.bat :core:assembleDebugAndroidTest -PcanonMatch=true -PfilinWithoutRuntime=true
adb -s $serial install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
python -B -X utf8 tools/color_match/benchmark_android.py --ai --serial $serial `
  --photos build/color-match/fresh9 --graded build/color-match/validation45 `
  --out build/color-match/holdout_android_next.csv --proof blue-xiaomi-mi8-dng
```

## Android 互操作与真图测试（可选）

[ReferenceMatchTest](../../core/src/androidTest/java/com/spektra/latent/engine/ReferenceMatchTest.kt) 的两项可选测试都读测试包的私有目录 `context.filesDir/color-match`，即 `adb shell run-as com.spektra.latent.test` 下的 `files/color-match/`。它们验证的是两条不同的路径：

- `desktopLutsThroughAndroidPrint` 导入 `33.cube`、`65.cube`，对 `source.png` 以 100% 重放，分别与 `33.png`、`65.png` 比较。按 0–255 的 RGB 码值计算，要求单通道最大绝对误差 ≤ 1、平均绝对误差 < 0.01。对照图要用同尺寸的引擎重放图 `engine.png`，不是 `result.png`。
- `referencePhotosThroughAndroidPrint` 用 `ref1.png` 至 `ref3.png` 在端侧独立拟合，保存 33³ 表并以 60% 冲印 `source.png`。它检查三张参考均有效、成片尺寸不变且像素有变化，在同目录写出 `android.png`，不要求与桌面神经结果一致。

先安装可调试的 `:core` 测试 APK，确保 `adb` 已连接目标设备。运行上面的[样张命令](#命令行与导出文件)生成 `demo`；再将同一命令的 `--size` 改为 `65`、`--out` 改为 `build/color-match/demo65`，其余参数不变。以下 PowerShell 示例用 Base64 传输并逐个回读校验，避免二进制文件被文本管道改写。它会替换测试目录中的同名样张。

```powershell
adb shell run-as com.spektra.latent.test mkdir -p files/color-match
@'
from base64 import b64encode
from pathlib import Path
from subprocess import run, check_output
app = 'com.spektra.latent.test'
examples = Path('dist/ColorMatch/examples')
files = {'source.png': examples / 'fresh/xiaomi-mi8-dng.png'}
for i, name in enumerate(['xiaomi-redminote7', 'apple-iphone12pro', 'apple-iphonexs'], 1):
    files[f'ref{i}.png'] = examples / f'validation/blue-{name}-dng.png'
for size, folder in [(33, 'demo'), (65, 'demo65')]:
    out = Path('build/color-match') / folder
    files[f'{size}.cube'] = out / 'match.cube'
    files[f'{size}.png'] = out / 'engine.png'
for name, path in files.items():
    data = path.read_bytes()
    dst = f'files/color-match/{name}'
    run(['adb', 'shell', '-T', f"run-as {app} sh -c 'base64 -d > {dst}'"], input=b64encode(data), check=True)
    if check_output(['adb', 'exec-out', 'run-as', app, 'cat', dst]) != data:
        raise ValueError(name)
'@ | python -B -X utf8 -
if ($LASTEXITCODE) { throw '样张传输或校验失败' }
adb shell am instrument -w -e class com.spektra.latent.engine.ReferenceMatchTest `
  com.spektra.latent.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s MatchImport:I
```

缺少 `source.png` 会跳过桌面重放测试，缺少 `ref1.png` 会跳过真图测试；触发后必须备齐对应文件。核对本次 `MatchImport` 日志，不要把跳过当作通过。本机已有记录 `build/next/match/import-phone.log` 中，这张 960 × 540 样张的 33³ / 65³ 重放 MAE 分别约为 0.000035 / 0.000010，最大误差均为 1；端侧独立拟合使用了 3 张参考。这些数值只反映重放一致性，不是跨场景追色得分。

### 覆盖安装后的重放

在同一隔离模拟器、同一个签名的测试包中使用上面的三张参考与 `source.png`。先装 AI 测试包，生成照片、表和 JSON；再覆盖安装不带 `-PcanonMatch=true` 的测试包。不要卸载或清数据。按顺序运行下列命令，两次指定测试均须返回状态码 0。本次 960 × 540 的 61% 配方在 Lite 进程重读并冲印后，与 AI 包输出的 PNG 解码位图逐像素一致。

```powershell
$case = 'com.spektra.latent.engine.ReferenceMatchTest#aiMatchReplaysInLite'
$runner = 'com.spektra.latent.test/androidx.test.runner.AndroidJUnitRunner'
adb -s $serial shell am instrument -w -r -e class $case -e matchReplay create $runner
.\gradlew.bat :core:assembleDebugAndroidTest -PfilinWithoutRuntime=true
adb -s $serial install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
adb -s $serial shell am instrument -w -r -e class $case -e matchReplay replay $runner
```

## 适用边界

- **RGB 不是实测光谱。** 同色异谱意味着不同光谱可以产生相同 RGB。相对曲线只是给定基底下的一种估计，不能唯一反推原光源、物体反射率或胶片感光曲线，也不能用各区归一化后的峰值比较曝光。
- **仅面向 SDR sRGB。** 工具按 EXIF 转正，能按有效 ICC 转入 sRGB。RAW、Log、HDR、增益图或透明图请先显影、映射到 SDR 并铺平透明度；未标记的非 sRGB 图片可能被误读。输出照片不复制源文件 EXIF/GPS。
- **全局 LUT 看颜色，不看位置。** 同一个输入 RGB 只得到同一个输出，无法把天空和同色衣服分开处理，也不能复现局部蒙版、光照方向、颗粒或光晕。换场景时优先用风格重新分析；想制作可编辑的胶片型号，见[自定义型号与参考光谱](../../docs/自定义型号与参考光谱.zh-CN.md)。
