# 实拍色卡与配对扫描：离线测量

[calibration.py](calibration.py) 只测量已准备好的图，不拟合、重扫、渲染、自动配准、白平衡或补曝光。**要回答“与某次真实胶片扫描差多少”，只能用 `film_scan` 和那次授权的同场扫描。** [photo_scene](photo_scene.md) 比较的是预览 LUT 与引擎逐点响应；真实 RAW 输入不会使引擎输出变成实拍参考。

## 复跑（从 Spektramat 根目录）

Python 3.11+，NumPy、SciPy、scikit-image、tifffile。只有下方两份 RAW 示例用 rawpy，无需设备、引擎或网络。本机验证：Python 3.12.1、NumPy 2.2.6、SciPy 1.18.0、scikit-image 0.26.0、tifffile 2026.6.1、rawpy 0.28.0 / LibRaw 0.22.2。推荐无压缩 TIFF；某些压缩方式还需要本机 imagecodecs。不会自动安装或下载。

```powershell
python -B tools/host/test_calibration.py -v
$d = 'build/next/calibration/' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
# 单独的数字夹具，演练两种对照格式和两个分组
python -B tools/host/calibration_examples.py synthetic --out "$d/synthetic"
python -B tools/host/calibration.py "$d/synthetic/paired.json" --out "$d/mock-paired"
python -B tools/host/calibration.py "$d/synthetic/chart.json"  --out "$d/mock-chart"
# 仅当本地有对应 RAW 与 _catalog 时运行；无参照、无 ΔE00
foreach ($name in 'olympus','fuji') {
    python -B tools/host/calibration_examples.py $name --out "$d/$name"
    if ($LASTEXITCODE) { throw "Cannot prepare $name" }
    python -B tools/host/calibration.py "$d/$name/capture.json" --out "$d/$name-qc"
    if ($LASTEXITCODE) { throw "Check $name" }
}
Import-Csv "$d/mock-paired/summary.csv" | Where-Object scope -eq illuminant |
    Format-Table key,group,patches,trusted,de00_median,de00_p95,delta_a_mean,delta_b_mean
```

所有 `--out` 必须是**新目录**。清单校验失败非零退出，不输出部分评分；已存在的结果不覆盖。图像不是输入清单的一部分，示例会在指定目录生成 TIFF 与清单；分析器只写 CSV、JSON。测试在 `build/next/calibration` 下用独立临时目录；缺 rawpy 或对应 RAW 时两项实拍测试分别跳过，缺失不等于验证通过。

## 2026-12-15 本地素材核查

按工作树文件、目录索引、说明与授权记录核查，未找到**可核验的真实胶片扫描和同场数字/模拟图配对**，也没有对应到下列实物卡、照明与曝光基准的独立测量表。这是本地可用证据的边界，不是说其他地方没有数据。

- `../raw-samples/_catalog/manifest.json` 的 15 份相机 RAW 均重算 SHA-256，按摘要和 URL 在同目录 `repository.json` 各匹配到一条 CC0 1.0 记录。看过 15 张缩略图；缩略图只用于发现卡，不用于测量。Olympus E-M1 II #1993 的下半卡、Fuji X-T4 #3918 的 Classic 24 可取样。Panasonic GH5 #1517 拍的是 ColorChecker **Video**，格位不同，不能按 Classic 编号；Canon 6D #799 有 SpyderCube。没有把各相机照片当作同场、同卡或已知光源。示例只读取前两份，核对固定 SHA、目录许可、解码尺寸，记录原始 URL、摘要及显影设置。详见 [calibration_examples.py](calibration_examples.py) 与 [已有 QA 素材说明](../../docs/media/intro-production.md)。
- 仓库的精度夹具、QA JPEG、宣传截图、`tools/reference_net` 的合成实验、`tools/parity` 和 `build` 下的引擎对照不作实拍参考。`../upstream/SpektraLab` 的配置、截图及 `spektrafilm/tests/baselines` 中灰坡等是模型或算法资料。`../upstream/spektrafilm/img/targets` 的 `cc07.png`、`cc11.tiff`、`cc_halation.png`、`it87_test_chart_2.jpg` 没有匹配的同场拍摄、独立标定与逐件授权记录，不复制、不计分。
- `../upstream/spektrafilm/SPEKTRAFILM_LICENSE.txt` 与[仓库 NOTICE](../../engine/src/main/assets/licenses/spektrafilm/NOTICE.txt) 标明 profiles、LUT 和直接派生物为 CC BY-SA 4.0；不能从它或项目 GPL 推出所有照片、色块测量表也有同样授权。上游 README 对样片有一般来源说明，不替代逐件核验。RapidRAW / RapidRAW-DngLab 的功能、相机测试摘要和 RawTherapee 的色卡算法/常量也不是配对采集证据。未引入厂商色值、外部样片或上游测试图。

## 接入自己的数据

**先选证据类型，再选 ROI。** 每个清单固定一套工艺、渲染设置和一种证据。相同底片、连拍、同帧重编码应归为同一来源；校准集和留出验证集用独立清单，人工按来源去重。工具拒绝同批相同 TIFF 摘要、重复 case ID、角色冲突、图表混算、手选和网格混算；无法鉴定伪造来源、许可或跨批复用。

| `evidence` | `sample.role` | `reference.role` | 结论 |
|---|---|---|---|
| `capture_only` | `capture` | 不得提供 | 单张 Classic 24，仅显影后块值与质量检查。允许 `illuminant: "unknown"`，无 `exposure`。 |
| `measured_chart` | `capture` | `measured_chart` | 对照该卡在该光源下独立测量并转到 D65/2° 的 Lab 表；不是胶片拟真度。 |
| `film_scan` | `render` | `film_scan` | 同景同光已配准的数字模拟输出与实际冲洗、扫描成片。只针对这套链路。 |
| `simulation` | `render` | `simulation` | 对照另一套模拟/渲染输出，即使原片实拍也只报告模型间差异。 |
| `synthetic` | `synthetic` | `synthetic` | 自造数字图或表，仅回归。示例 TIFF 有类型标记，不能靠修改清单改成实拍。 |

### 配对 TIFF

在有使用权的目录放入清单及输入。下例仅展示结构，**空字符串、空数组和 null 故意不可运行**。按采集日志填写，不能用示例数字冒充真值。`simulation` 不带顶层 `film`，对应更换 `evidence` 和 `reference.role`。完整可跑的结构见上述生成的 `synthetic/paired.json`，不要改标夹具。

```json
{
  "version": 1, "evidence": "film_scan", "protocol": "",
  "film": {"stock":"", "process":"", "paper":"", "scanner":""},
  "cases": [{
    "id": "frame-01", "illuminant": "", "setup": "",
    "sample": {"role":"render", "file":"render.tif", "space":"srgb", "sha256":"", "source":"", "license":""},
    "reference": {"role":"film_scan", "file":"scan.tif", "space":"linear-srgb", "sha256":"", "source":"", "license":""},
    "exposure": {"basis":"", "sample_ev":null, "reference_ev":null, "anchor":"p22"},
    "chart": [], "checkpoints": []
  }]
}
```

- `protocol` 写明渲染器/版本、配方、输出处理、分组与留出策略。`film` 写明片种/批次、冲洗、相纸（直扫写 `direct-scan`）、扫描器/软件及反相、ICC、自动校色和曝光开关。换工艺另跑。`setup` 记录帧号、相机、光源/测量方式、源显色、WB、光圈快门和 EI、稳定性、配准与裁切。`source` 填出处、原始帧标识和转换链，`license` 填许可或自摄授权依据；含人像要确认使用范围。**不是**仅凭非空字符串认证授权。
- 一对一组 case。`illuminant` 填实际记录的光源 ID，按字符串精确分组，不由画面猜色温；多光源应分别实拍，多 case 逐一列出。ID 和光源用 1–80 位 ASCII 字母数字、点、横线或下划线，首位字母数字。JSON 为 UTF-8，不允许多余字段或重复键。文件只能是清单所在目录内相对路径；摘要是**最终输入文件**的 64 位小写 SHA-256。
- `exposure.basis` 说明共同测光/灰卡基准。两侧 EV 为相对该基准的有符号偏移（不是绝对 EV100，也不是要工具补偿的档数）。只接受有限数 [-12,12] 且相差 ≤0.10 EV。没有基准不能填两个 0。预先选可信中灰 `anchor`，不得事后挑最接近的块；两侧 Y 在 [0.04,0.65]、C*ab ≤15，且 `|log2(Y_sample / Y_ref)| ≤ 0.5`。锚点差记录在 `audit`，不做亮度对齐。门限也可能拒绝真实的强偏色/反差差异，应保留失败记录，不能只报通过者。
- 两侧均为同尺寸、方向已烘焙的单页、交错三通道 RGB TIFF，优先无压缩 uint16；也支持 uint8 和有限 [0,1] float32。整数按完整码域除以 255 / 65535，不按图像最大值。`srgb` 是 sRGB 编码；`linear-srgb` 是同原色、D65、同相对亮度尺度上的线性值。允许一侧编码一侧线性。只承认与声明匹配的仓库 `srgb-encoded.icc` 或 `srgb-linear.icc` 精确摘要；无标签须由制作者明确保证，报告 `icc_sha256` 为 null。其他 ICC、额外原色/传递/Exif 声明、alpha、多页、非正向、DNG、负值、超白、NaN 等拒绝。先在有色彩管理的流程中完成转换、必要的 SDR 映射并记录，**不能只删 ICC 或改标签**。不支持直接用扫描仪 RGB、密度、负片、Log、HDR、D50 Lab 或线性场景 RAW 对照显示输出。

```powershell
(Get-FileHash -Algorithm SHA256 -LiteralPath 'D:/authorized/scan.tif').Hash.ToLowerInvariant()
python -B tools/host/calibration.py D:/authorized/session.json --out "$d/session"
```

### 色卡、手选块与配准

- 所有坐标为定向后的左上原点、零基整数像素。`chart: [x,y,w,h]` 框住横 6 竖 4 个**完整格距**，不是卡套边缘；第一格中心距左上各半格。每格取中间约 50% 宽高。行优先 `p01..p24`，左上两个肤色色块，底行 `p19..p24` 白到黑。先校正透视并逐块核对位置；不自动找卡。灰排至少 4 块保留、两侧 L* 严格递减且跨度 ≥20。
- 有独立测量时按 `synthetic/chart.json` 的结构另建 `measured_chart` 清单，case 加 `chart_id`，不用 `checkpoints`。参考 `space` 为 `lab-d65-2`，指向 UTF-8 JSON，结构同生成的 `mock-A-lab.json`：`role` 为 `measured_chart`，`chart_id`、`illuminant` 与 case 一致，`lab_d65_2` 包含完整且唯一的 `p01..p24 → [L*,a*,b*]`。L* 为 0–100、a*/b* 在 ±160 内，禁止负 XYZ。记录测色仪、几何、实物编号、白点/适应及参考授权，按实际光源分别建立表。没有独立测值则用 `capture_only`，不要将同一照片的读数回填。
- 成对图也可用 `regions` **代替** `chart`，如 `[{"id":"mid","group":"gray","box":[120,200,32,32]}, {"id":"cheek","group":"skin","box":[300,80,24,24]}, {"id":"wall","group":"other","box":[80,90,40,28]}]`，此时 `anchor` 可选 `mid`。使用 3–256 个不重叠、有唯一 ID 的均匀块，宽高均 12–1024 像素，`box` 为 `[x,y,w,h]`，不含右、下边界。肤色需人工标注，避开反光、边缘、运动、灰尘和阴影。缺组报计数 0、无分数。
- **两张 TIFF 时**必须给 `checkpoints: [[x,y], ...]`。在测量区四周选 3–16 个分散、非共线、有纹理的静止角点，距边至少 17 px，不能只点均匀块内部。用 L* 的 25×25 模板在另一侧 ±5 px 搜索；标准差不足 2、峰相关 <0.8、与 5×5 峰邻域外次峰差 <0.03 或最佳位移长度 >1 px 均拒绝。报告保留每点位移和相关。这里只做局部整数抽查，不校正，也不能证明所有 ROI 都配准、主体静止或两张照片同源。

## 读报告与复核

- `patches.csv`：逐块坐标、分母、两侧各自任一通道触底/触顶像素数、交集、状态及块值。低/高计数可重叠；这是**显影或导出后**的端点，不等于传感器剪裁。只取两侧各通道均严格在 (0,1) 的共同位置；交集不足 95% 为 `clipped`。按通道取线性中位数后转 XYZ → Lab D65/2°。任一侧像素到块中心的 Lab 欧氏距离 P95 >12，或任一象限中位色偏离块中心 >3，标 `nonuniform`。这些是操作性筛查阈值，不是行业验收标准。每图至少保留 75% 且不少于 3 块；剔除块不打分，不因 ΔE00 大小删点。
- `summary.csv`：按 case、光源和全批分别列 `all/gray/skin/other`，保留总块、可信块、剪裁率和剔除原因计数。ΔE00 用 scikit-image CIEDE2000，权重 1:1:1，按可信块等权重新计算均值、中位数、P95、最大值，不按像素数加权，也不平均分位数。`delta_L/a/b` 为样本减参考；`delta_ab` 是 a*b* 差向量长度，不含亮度；灰阶另报样本平均 C*ab 和 Y 比的 EV 差中位数（参考 Y=0 不计）。`capture_only` 无参考或差值列。跨光源比较要看相同块集和分母，不能把同一张卡的 24 块当作 24 个独立场景。
- `report.json`：证据类型、清单原文解析结果、输入/清单/工具 SHA-256、环境、门限、尺寸、ICC、配准、锚点和汇总。含输入来源与工艺记录，按许可保管。成功退出表示数据满足检查而非胶片通过验收。不能从这些数字推出光谱、颗粒、空间效果、跨设备泛化或人像主观偏好。

### 本机复核结果（2026-12-15）

实拍为 rawpy 的传感器半尺寸显影，相机 WB，禁用自动提亮，`adjust_maximum_thr=0`、`gamma=(1,1)`，输出线性 sRGB uint16。Fuji 在本机默认多线程下复跑哈希不稳定，示例在载入 rawpy 前固定 `OMP_NUM_THREADS=1`；请在新进程运行。这里不是 `photo_scene` 的 RAW 解码路径。两份 TIFF 已目视核对网格，光源均未知，没有独立参考，**不算实拍 ΔE00**。

| 实拍 | 可信 | 灰阶 / 肤色色块 | 拒绝原因 |
|---|---:|---:|---|
| Olympus #1993 | 22/24 | 6/6、2/2 | p13、p18 分别 3528、6688 / 6724 像素有通道触底 |
| Fuji #3918，顺时针 90° | 22/24 | 5/6、2/2 | p13 触底 4270 / 5476；p19 触顶 1492 / 5476 |

**仅合成**：种子 20261215，两套任意 RGB 增益，非标准卡色值、非真实灯谱、非产品成绩。每条路径 48/48 块。两表使用相同合成样本，不能相加为独立样本。

| 路径 | mock-A 中位 / P95 | mock-B 中位 / P95 | 全部中位 / P95 |
|---|---:|---:|---:|
| TIFF 对 TIFF | 1.0124 / 2.0433 | 1.1053 / 1.9006 | 1.0551 / 2.0274 |
| TIFF 对 Lab 表 | 1.0126 / 2.0433 | 1.1046 / 1.9001 | 1.0551 / 2.0272 |

合成配对路径灰阶 12 块、肤色 4 块的中位 ΔE00 分别为 1.4848、1.4890。参考 TIFF 经 uint16 量化，Lab 表来自未量化 RGB，两路逐块 ΔE00 最大差约 0.00169。另以本机 `colour-science` 0.4.7 的 `colour.delta_E(ref_lab, sample_lab, method="CIE 2000")` 核算这两份 CSV，最大绝对差 <4×10⁻¹⁴，仅交叉检查色差公式。
