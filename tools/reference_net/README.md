# 参考图初值网络 v1

本页记录首个 Portra 400 网络及早期配对实验。另见 [Ektar 100 和 Gold 200 独立训练](extra-v1.zh-CN.md)与[当前三片基配对拟合的输入检查、回退和回归结果](../../docs/配对拟合可靠性.zh-CN.md)。

这是一个本机运行的**风格估计器**，不是光谱仪。它不从 RGB 唯一反演光源、乳剂或物体的真实光谱。仅针对 `kodak_portra_400` / `kodak_portra_endura` 的默认印相条件训练，使用的是引擎生成的色彩场景，不含用户照片。Android 端不需要 Python、PyTorch 或联网。实际操作见[使用指南](../../docs/自定义型号与参考光谱.zh-CN.md)。

## 两种使用方法

- **只有目标成片**：每张图等距抽取 512 个不透明度合格的 sRGB 像素，从五个等样本亮度区间提取 75 维统计量。MLP `75 → 64 → 32 → 9`，隐藏层 ReLU，共 7,241 个参数。先对每张图独立预测，再对九个参数等权平均。标准统计法的草稿保留，可以切换。
- **有对齐的原图与目标**：最多 6 组。每幅图分为 16×16 个色块，约 1/5 位置留出，网络取样先排除这些位置。每个原图色块按亮度分为 8 层，送入 C++ 引擎后才求均值。默认零初值；打开实验开关后，分别从零和网络预测值出发，最多各迭代 3 轮，以拟合区的稳健损失决定采用哪组参数。留出误差只用于报告，不参与挑选。这里的留出色块不是新场景。

前六个输出是三个明暗区的 `log(R/G)` 和 `log(B/G)`；后面是反差、分色、感光偏移的增量。由原生代码将三个代表色展开成每条 81 个波段的相对曲线。模型没有独立预测 243 个波段。最终强度和用户改动由制片模块处理，不是网络额外输出。详见 [Kotlin 推理](../../engine/src/main/java/com/spektra/latent/engine/ReferenceNet.kt)、[配对优化](../../engine/src/main/java/com/spektra/latent/engine/PairedFit.kt)、[材料变换](../../engine/src/main/cpp/reference_stock.hpp)。

## 复现

在仓库根目录使用 Windows x64 PowerShell、带 C++ 组件的 Visual Studio 和 x64 Python。验证环境为 Python 3.12.1、NumPy 2.2.6、PyTorch 2.6.0+cu124，训练仅用 CPU。需要本仓库的 `engine/src/main/assets/engine/engine.bin`。不要用 `python -O`，脚本用断言执行一致性检查。

```powershell
.\tools\reference_net\compile.ps1
python tools/reference_net/synth.py
python tools/reference_net/learn.py
# 先只核对，不改动 APK 中的源资源
python tools/reference_net/export.py --check
# 仅有意替换模型时才执行 python tools/reference_net/export.py（不加 --check）
Get-FileHash engine/src/main/assets/engine/reference-v1.bin -Algorithm SHA256
```

1. `compile.ps1` 构建 `bridge.dll`，与 Android 共用 C++ 负片、相纸和非空间色彩响应。`python tools/reference_net/bench.py` 可检查桥接。所有 DLL、训练数据和中间产物均留在此目录，不打入应用。
2. `synth.py`（种子 4121401）按**风格**隔离为训练 512、验证 64、测试 24；每个风格 6 个模拟场景，每个场景 512 个 RGB 样本。模拟场景不是相机照片。
3. `learn.py`（种子 1472）用训练集归一化，单线程 AdamW，80 轮中取验证集归一化参数 MSE 最小的检查点。本次选中第 24 轮，输出 `model.npz`。`joint.npz` 供离线对照实验复用；若已存在，会核对数组而不是覆盖。更换实验配置时请先另存旧产物。这里的误差基于单张预测的独立探针，**不含**配对优化。
4. `export.py [weights.npz]` 按顺序写入大端 `SPN1`、75 个均值、75 个标准差、9 个输出尺度、各层权重和偏置、末尾 CRC32。总计 29,608 字节。部署时只需 [reference-v1.bin](../../engine/src/main/assets/engine/reference-v1.bin)。模型变更后应重新生成并核对 [Android 金标准测试](../../core/src/androidTest/java/com/spektra/latent/engine/StockLabRenderTest.kt)，不要只放宽容差。

| 2026-12-14 复现指纹 | SHA-256 |
| --- | --- |
| `engine.bin` | `793208861abbf022e02f2fb09e7b3a5a36a41a1e7f379b0dadd46f4d7a26a46d` |
| `reference-v1.bin` | `ba4ff2094030ac984b91bf2b8b514338111e3fed4a703cf7f1b434ff07ea12a0` |

相同环境重训与研究权重最大绝对差为 0。PyTorch 和 NumPy 在验证集上的最大前向绝对差约 `2.38e-7`。编译器、依赖或硬件变化可能改变浮点结果，不能保证跨平台逐字节一致。

## 如何解读实验

误差均为输出 sRGB 的平均绝对码值误差（MAE × 255，越低越好），不是 ΔE，也不是光谱误差。24 个新合成风格的单图独立探针上，原厂负片 6.167、传统无配对估计 6.844、网络草稿 4.477；仍有 7/24 不如原厂。完整的[单图与多图实验](../../docs/小模型光谱拟合研究.zh-CN.md)和[配对优化实验](../../docs/现有光谱拟合算法研究.zh-CN.md)是集成前的主机研究，部分附属脚本仅在原研究目录里，以上四条命令不复现全部研究表格。

同一研究的配对实验中，单轮传统 / 神经初值为 1.675 / 1.252，三轮为 0.482 / 0.531。它比较的是**各自独立运行**，不是本版双路线选择器的成绩。引擎产生的训练目标与验证目标同源；真实照片上的泛化、不同材料和 ARM 手机性能仍需独立检验，不能由这些合成数字推出。

### v1 双路线选择器（主机补测）

对 24 个合成测试风格各取第一场景的 512 对颜色，量化为 8 位，拼成 64×64 的原图与目标图（每个 4×4 色块内两种颜色各重复 8 次）。使用应用的 Kotlin 采样、网络预测和配对优化代码，通过主机 JNI 调用 C++ 引擎。每组留出 52 个色块，再用 576 个独立 RGB 探针评估选出的配方。输入量化和分块方式与早期浮点实验不同，不能直接横比。此补测不在上面的训练命令内。

与仅用传统初值相比，双路线选中 10 组神经初值、14 组传统初值。平均留出误差从 0.3721 降至 0.3644，独立探针误差从 0.6143 降至 0.6041（7 组改善、14 组不变、3 组变差）。[逐组数据](hybrid-v1.csv)中 `used_neural_start=1` 表示按拟合区损失选中神经路线，不保证留出或独立探针上的表现也更好。

### 2026-12-15：保持 v1 网络不变，改进配对精修

使用上面同一批 24 组量化色块与 576 个独立探针，旧版 24 个 `selected_probe` 均已复现。新版按色块内亮度／色度变化选择分层，先渲染后求均值；连续相同的输入只渲染一次，聚合仍保留原权重。仅在大多数训练色块已贴合时收窄 Huber 阈值，且只有训练数据能约束各方向时才减弱正则化。精修仍是每条路线最多三轮，留出色块不参加优化或路线选择。

| 双路线选择器 | 选用神经初值 | 留出 MAE × 255 | 独立探针 MAE × 255 |
|---|---:|---:|---:|
| 之前 | 10/24 | 0.3644 | 0.6041 |
| 本次 | 7/24 | 0.2884 | 0.3282 |

[逐组对照](paired-refinement.csv)是主机复测记录，不是重新训练的结果。按 0.0001 码值的差异阈值，21 组改善，2 组近乎不变，1 组退步约 0.0022。重复使用同一合成测试集进行开发，不能把降幅当作新场景泛化能力；错位和高噪声对照未见同等改善。该实验没有更换基础材料，也没有评估真实胶片光谱。分层、验证区隔离及精修的回归用例见 [PairedFitQualityTest](../../core/src/test/java/com/spektra/latent/engine/PairedFitQualityTest.kt)。

## 来源

脚本与应用代码使用本仓库的 [GPL v3](../../LICENSE)。合成色彩由 Spektramat 的引擎基于 Andrea Volpato 的 spektrafilm 配置生成；派生权重与归一化数据按 CC BY-SA 4.0 提供。见[署名](../../engine/src/main/assets/licenses/spektrafilm/NOTICE.txt)、[变更说明](../../engine/src/main/assets/licenses/spektrafilm/CHANGELOG.txt)和[许可文本](../../engine/src/main/assets/licenses/spektrafilm/CC-BY-SA-4.0.txt)。
