# Ektar 100 与 Gold 200：SPN1 初值网络训练和留出评测

2026-12-15 · Spektramat · Windows x64 主机 · **仅合成数据，实拍样本 0**

两份网络各自在对应片基上从随机初值训练。在新留出的 128 个合成风格上，Ektar 100 与 Gold 200 的平均探针误差相对各自原厂片基分别下降 **32.5%**、**31.8%**。两者也都低于零初值与传统统计估计。与直接复用 Portra 网络相比，差异很小，不能据此认定专用网络稳定胜出。这里评测的是**单图初值**，不含配对迭代、人工调参或实拍样张验证。

## 接入条件与指纹

| 片基 ID | 默认相纸 ID | `scanFilm` | Android 资产名 | SPN1 尾部 CRC32 |
|---|---|---|---|---|
| `kodak_ektar_100` | `kodak_portra_endura` | `false` | [`engine/reference-kodak_ektar_100-v1.bin`](../../engine/src/main/assets/engine/reference-kodak_ektar_100-v1.bin) | `9c0f6d93` |
| `kodak_gold_200` | `kodak_portra_endura` | `false` | [`engine/reference-kodak_gold_200-v1.bin`](../../engine/src/main/assets/engine/reference-kodak_gold_200-v1.bin) | `ca49392f` |

每份文件 29,608 字节。SPN1 本身不带片基 ID，CRC 不能防止两份有效模型互换。完整文件 SHA-256：

```text
1b4256cca3cc2dfb72110e970b27bfd69ad815d18ad79d99ef53922732384872  reference-kodak_ektar_100-v1.bin
9c743673f0462181c8b4698d7a8a697fff0f721630c16cda403ac5470b90cf5f  reference-kodak_gold_200-v1.bin
793208861abbf022e02f2fb09e7b3a5a36a41a1e7f379b0dadd46f4d7a26a46d  engine.bin
ba4ff2094030ac984b91bf2b8b514338111e3fed4a703cf7f1b434ff07ea12a0  reference-v1.bin (Portra 对照)
```

选材前从 `engine.bin` 读取 `target_print`、`positive`、`bw`、`cine`，再与 [JNI 目录与 labPoints](../../engine/src/main/cpp/lt_jni.cpp)、[StockLab.points](../../engine/src/main/java/com/spektra/latent/engine/StockLab.kt) 和 [PhotoModel 默认设置](../../engine/src/main/java/com/spektra/latent/engine/PhotoModel.kt) 核对。当前目录没有国产彩负；两款均为内置非反转、非黑白、非电影片基，`stock.positive=false`，默认印相而非直扫。不要将此结果外推到替换相纸、负片直扫、扩展白位或其他片基。

每个临时桥接库启动时复查片基、相纸、扫描模式、默认白位和中性滤镜。`TH-KG3` 下查到的 CMY 分别为 `(0, 74.444382, 60.742115)`、`(0, 58.661060, 55.551853)`。原厂与派生配方均走对应片基的 [C++ 逐点响应](../../engine/src/main/cpp/stock_lab.hpp)，强度 1，不取预览 LUT，不加局部空间效果。这里的 Android 一致性检查是**源码与数据核对**，不是设备测试。

## 定量结果

每个风格只给估计器第一场景的 512 个目标 sRGB 像素，按 v1 四舍六入五成双量化到 8 位。对独立的 576 个 RGB 探针，分别渲染真实合成配方和估计配方，取三通道、全部探针的平均绝对差 × 255，再对风格等权平均。下表单位为 sRGB 码值，越小越好；不是 ΔE、物理光谱误差或拟合收敛速度。

| 片基 | 风格集 | 原厂 | 零初值 | 传统统计 | 复用 Portra | 专用网络 | 专用优于原厂 | 专用优于传统 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Ektar 100 | 原协议 24 | 6.733 | 6.733 | 7.298 | 4.953 | **4.588** | 16/24 | 21/24 |
| Gold 200 | 原协议 24 | 6.584 | 6.584 | 8.146 | 4.797 | **4.462** | 18/24 | 20/24 |
| Ektar 100 | 新留出 128 | 7.449 | 7.449 | 7.241 | 5.034 | **5.027** | 107/128 | 105/128 |
| Gold 200 | 新留出 128 | 7.295 | 7.295 | 7.971 | 5.001 | **4.976** | 109/128 | 103/128 |

`parent` 直接渲染原厂，`zero` 用全零九参数派生，舍入后很接近但路径不同。`classic_raw` 沿用 `learn.deliver()` 的传统无配对输出，未在 Python 中套用配对参数限幅；`portra_net` 只换网络，评测渲染仍用目标片基。两套测试都要求 `stock_net` 平均误差分别低于前三项才保留模型，未按测试分数选轮次。

**新留出集的差值与失败情况**：以风格为单位做配对 bootstrap，10,000 次有放回抽样，种子 `2026121501`，报告均值差的 2.5% 和 97.5% 分位。正值表示专用网络误差更低。

| 片基 | 原厂 − 专用，95% 区间 | Portra − 专用，95% 区间 | 专用优于 Portra | 专用中位数 / P95 / 最大 |
|---|---|---|---:|---:|
| Ektar 100 | 2.421 [1.989, 2.848] | 0.007 [−0.167, 0.179] | 63/128 | 4.568 / 8.719 / 12.632 |
| Gold 200 | 2.319 [1.888, 2.748] | 0.025 [−0.165, 0.218] | 62/128 | 4.862 / 8.095 / 11.533 |

专用网络有 21、19 个风格比原厂差，两者退步最大的都是 `split=3, style_index=66`：Ektar 从 5.783 升至 11.007，Gold 从 6.098 升至 10.433。建议保留原厂或冷启动回退。两个相对 Portra 的区间都跨零；这些区间只反映给定生成器和探针下的风格抽样差异，不涵盖重新选种子训练、拍摄噪声或真实胶片的不确定性。

[逐风格 CSV](extra-v1.csv) 有 304 行数据；两片基使用相同风格与输入场景，不能将 304 行视作 304 个不同风格。[JSON 报告](extra-v1.json) 含完整精度汇总、检查点/分组指纹、归一化与前向核验所需信息和 512 像素测试输入的主机预测 `host_fixture`。

## 固定训练协议

- 复制 [v1 训练脚本](learn.py)、[合成器](synth.py)、[原生桥](bridge.cpp)、[主机适配器](bench.py)、[编译](compile.ps1) 和 [导出](export.py) 到每次运行的新目录。只在副本中更换路径、指定片基、添加材料检查、重定向导出。两次训练各自获得新的模型、优化器和训练集统计量；不载入 Portra 权重或旧 NPZ。
- 合成随机流 `[4121401, split, style_index, j]`，`j=0` 生成风格，`1..6` 生成场景。每种片基训练 512 个风格、验证 64 个，每个风格 6 场景 × 512 像素。验证与测试不参与均值或标准差估计。每种片基检查了 728 个九维风格和 4,368 个完整场景数组，无完全重复；不要求所有单个像素值都不同。
- `split=2` 复用 v1 的 24 个测试风格与 `bench.probes()`（种子 `20261214` 的 512 个随机 RGB，加含两端的 64 阶灰）；这些风格过去曾用于 Portra 研究，因此单列。`split=3` 另取 128 个新风格，随机 RGB 种子 `20261215`，灰阶改为 `(i+0.5)/64`。两个测试集均只评第一场景。训练和测试同源，不是跨分布验证。
- CPU 单线程、确定性算法、种子 `1472`；75→64→32→9，隐藏层 ReLU，7,241 个可训练参数。AdamW，学习率 `0.002`、权重衰减 `0.01`、批大小 128、80 轮；只按验证集归一化参数 MSE 最小选取。网络输出三个明暗区的六个对数色比和反差、分色、曝光偏移，不是 243 个独立波段。

| 片基 | 选中轮次 | 验证 MSE | 验证 PyTorch / NumPy 最大绝对差 | 两测试集顺序累加 / NumPy 最大绝对差 |
|---|---:|---:|---:|---:|
| Ektar 100 | 24 | 0.631264 | 2.68e−7 | 4.77e−7 |
| Gold 200 | 13 | 0.630852 | 2.98e−7 | 2.98e−7 |

## 复查与重跑

在 Spektramat 根目录运行。验证环境：Windows x64、PowerShell 7（`pwsh.exe`）、VS 2022 Build Tools（MSVC 19.44.35229）、Python 3.12.1、NumPy 2.2.6、PyTorch 2.6.0+cu124（只用 CPU）。不要用 `python -O`。命令不会改写打包资产、已有 DLL、NPZ 或本报告。

```powershell
# 只查文件、CRC、SHA 和逐组统计；无需编译、训练或原始临时目录
python -B tools/reference_net/evaluate_extra.py

# 全量重跑：先复制、编译、合成、训练，再用输出的 Run 目录名复查
python -B tools/reference_net/train_extra.py
# 将下行中的 spn1-XXXXXXXX 换成上一步输出的实际目录名
python -B tools/reference_net/evaluate_extra.py spn1-XXXXXXXX --check
```

[训练入口](train_extra.py) 在 `build/next/training/spn1-*/<片基ID>/` 下生成临时库、`split0..2.npz`、`model.npz`、`joint.npz`、`train.log` 和候选 SPN1。`joint.npz` 仅含原协议 24 组第一场景，可供拟合实验使用。[评测入口](evaluate_extra.py) 从候选二进制解码权重，逐数组核对检查点、重算训练归一化、重渲染并对照 `joint.npz`，最后在新的 `eval-*` 子目录生成 CSV 和 JSON。带 `--check` 时还会逐字节比较模型并核对两份报告。不带 `--check` 可单独生成新结果检查环境差异。只传本机生成的可信运行目录，其中包含 Python 代码与原生库。

本机两次从空目录重训，模型、全部分组 NPZ、检查点、`joint.npz`、逐组 CSV 和 JSON 一致。复跑同一测试不增加样本量；换硬件、编译器或依赖并不保证逐字节相同。

SPN1 为四字节 ASCII `SPN1`、7,400 个大端 float32（75 均值、75 标准差、9 尺度、三层权重和偏置），末尾四字节保存前 29,604 字节的 CRC32，大端。`host_fixture` 对应 [StockLabRenderTest](../../core/src/androidTest/java/com/spektra/latent/engine/StockLabRenderTest.kt) 的 32×16 不透明单图，`i=0..511`，RGB 为 `(41i+13, 13i²+7i+21, 31i+floor(i/7)) mod 256`。使用 v1 NumPy 特征和按偏置起始的 float32 顺序累加近似 [ReferenceNet](../../engine/src/main/java/com/spektra/latent/engine/ReferenceNet.kt)，不是实机输出。

## 来源与变更

Spektramat 贡献者于 2026-12-15 用 Andrea Volpato 的 spektrafilm 配置在本仓库引擎中合成两套片基响应，并分别训练上述初值模型，未修改原始配置。新增权重及归一化数据沿用 CC BY-SA 4.0，见[署名说明](../../engine/src/main/assets/licenses/spektrafilm/NOTICE.txt)与[许可文本](../../engine/src/main/assets/licenses/spektrafilm/CC-BY-SA-4.0.txt)。脚本沿用本仓库的 [GPL v3](../../LICENSE)。
