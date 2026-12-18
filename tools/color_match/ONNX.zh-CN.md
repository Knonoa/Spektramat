# CanonCGT SSL → Android ONNX

本目录的 [export_onnx.py](export_onnx.py) 和 [verify_onnx.py](verify_onnx.py) 只处理神经网络、缩放和两次 LUT 采样。**不含**锁亮、强度、光谱拟合、肤色保护或最终写片。先用这里的原始输出验收，再单独验证应用的后处理。

## 在 Android 上启用

`-PcanonMatch=true` 启用 [CanonRuntime](../../core/src/canonMatch/java/com/spektra/latent/data/CanonRuntime.kt)，打包三张图、清单、许可和 ONNX Runtime Android 1.23.2。推理在设备 CPU 上进行，模型加载时检查长度与固定 SHA-256，按图创建和关闭会话。默认构建不含权重、ORT 或它的原生库。此开关独立于小菲运行环境，也不影响已保存 33³ 表的重放。

先按[复现与核验](#复现与核验)生成 `dist/ColorMatchNext/onnx` 及 PyTorch 对照夹具；两者都是生成物，不随普通源码检出提供。下列命令只构建摄影功能，测试 APK 额外读取夹具（可用 `-PcanonFixtures=路径` 改目录）。

```powershell
.\gradlew.bat :app:assembleDebug :core:assembleDebugAndroidTest -PcanonMatch=true -PfilinWithoutRuntime=true
$serial = 'emulator-5582'  # 替换为测试模拟器
adb -s $serial install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
adb -s $serial shell am instrument -w -r -e class com.spektra.latent.data.CanonMatchTest `
  com.spektra.latent.test/androidx.test.runner.AndroidJUnitRunner
```

[CanonMatchTest](../../core/src/androidTest/java/com/spektra/latent/data/CanonMatchTest.kt) 在 API 36 x86_64 模拟器上通过封装、CPU 数值对齐和多参考测试。检查 `cpuMatchesPyTorchAcrossBothGraphsAndMixedReferences` 状态码为 0；无夹具或轻量构建的跳过不是数值通过。夹具不进入应用 APK。实际代理尺寸、双分屏、肤色保护与烘表流程见[端侧设计](../../docs/参考图追色端侧设计.zh-CN.md)。

## 接口 v1

`dist/ColorMatchNext/onnx/` 下三个自包含 ONNX，均为 FP32、固定 batch 1、opset 17、IR 8。没有 `GridSample`、`Resize`、外置张量或自定义算子。估计器内部仍有 3D 卷积、注意力、归一化和 GELU 的标准算子；基线用完整 ORT CPU，不假设裁剪版运行时或某个硬件后端支持全部算子。

| 文件 | 输入 | 输出 | 字节 |
| --- | --- | --- | ---: |
| `embedding.onnx` | `image [1,3,224,224]` | `embedding [1,64]`，已 L2 归一化 | 9,218,482 |
| `canonicalizer.onnx` | `image [1,3,224,224]`、`style [1,64]`（源图） | `lut [1,4913,3]` | 5,819,360 |
| `restyler.onnx` | `image [1,3,224,224]`（第一段处理后）、`style [1,64]`（目标风格） | `lut [1,4913,3]` | 5,819,355 |

三图合计 **20,857,197 字节（19.89 MiB）**，不含运行时。`manifest.json` 中 `format=spektramat/canoncgt-ssl/onnx-v1`，`models.<图名>` 给出 `file / bytes / sha256 / inputs / outputs`。发布时核对**受信任**的摘要，不要只信与模型同一路径的可替换清单。下列指纹对应本次转换；更换导出工具链时重新验证再更新绑定，不要只改哈希绕过检查。

```text
4d75c323cea652742dd30a93855b83d155440564777ce4e1b986019ff0179559  embedding.onnx
1d0aade0734d6f0f0d15b81bae11f7d850d433d1a3448d92c14dc5525634c34d  canonicalizer.onnx
fd3c7d84028427f10752f806fc4afe8a4fc88713f4ca441dab0d9f888e459b20  restyler.onnx
```

### 图像与 LUT 的两种插值不能混用

1. 输入为方向已校正、已转为不透明 8 位 SDR sRGB 的**分析代理图**。桌面基线用 `match.read_rgb(path, 960)`：长边超限时先等比缩小，之后才是神经网络的固定尺寸。要逐值对齐必须从同一份解码后的代理像素开始。不要让 Android 资源密度自动缩放测试图。RGB 按原显示编码除以 `255f`，不转线性、不交换通道、不做 ImageNet 标准化。
2. `resize224` 在浮点域把整图拉伸到 224×224，不裁切、不补边、不抗锯齿。按每个轴独立计算 `p = clamp((i + 0.5f) * (srcSize / 224f) - 0.5f, 0, srcSize-1)`，取左右相邻点做双线性插值，即 half-pixel、`align_corners=false`、边缘复制。`image` 按 NCHW 连续存放，偏移 `(c*224+y)*224+x`。中途不可借 8 位 Bitmap 量化。
3. `sample17(L, p)` 读取**绝对** RGB（已加 identity，非残差），每段 14,739 个浮点数。内存顺序 `[B,G,R,C]`，B 是蓝色轴，R 最快；`offset = ((b*17+g)*17+r)*3+c`，`c=0/1/2` 分别为 R/G/B。各轴 `t=clamp(p,0,1)*16`，`lo=min(floor(t),15)`，`hi=lo+1`，权重 `f=t-lo`；对 8 个节点三线性插值。对应原始 5D `grid_sample` 的 `border`、`align_corners=true`。**只夹采样坐标，不夹 LUT 节点、不夹插值结果**。不要改成四面体插值。

```text
x = resize224(source)
sourceStyle = embedding(x)
L1 = canonicalizer(x, sourceStyle)
mid = sample17(L1, source)                 # 先对原代理像素变换，保留负值和 >1 的值
L2 = restyler(resize224(mid), targetStyle) # 再缩放中间图；不能把 resize224 提到第一段前
rawResult(p) = sample17(L2, sample17(L1, p))
```

- 每张参考图分别 `embedding(resize224(ref))`。按代理像素去重，1–12 张；一张直接用，多张按稳定顺序等权平均，再做一次 L2 归一化。均值范数 `<0.1` 时拒绝。`style` 无额外变换。复用同一版本的参考向量可跳过参考图推理；更换源图仍需重算两段 LUT。
- 节省内存时，可以只为 `resize224(mid)` 的每个目标像素查找原图的 4 个邻点，对四点**分别**应用第一段再双线性组合。不要对已缩放的源图做第一段。生成最终 33³ 网格时，对每个 RGB 身份节点串联两次采样，不是把两张 LUT 相加或相乘。

## 复现与核验

从 Spektramat 根目录运行。只用可信的 `dist/ColorMatch/CanonCGT`，包含 `LICENSE`、[match.py](match.py) 校验的五个源码文件和 `pretrained/SSL_updated_251111.pth`。原始检查点 SHA-256 为 `5630c6dd5ceefa0d36d69ad298a5b87f1260dd02620a60af84cb4e259b4ad362`。本地加载不额外下载 ImageNet 权重。

本次为 Windows x64、Python 3.12.1、torch 2.6.0+cu124、torchvision 0.21.0+cu124、NumPy 2.2.6、Pillow 12.3.0、ONNX 1.20.1、ONNX Runtime 1.19.2 / 1.23.2。仅用 CPU。旧版 Miniconda 自带的 `msvcp140.dll` 可能导致 checker 崩溃；脚本只在当前进程优先加载 Windows 系统版，不替换任何 DLL。已有基础包及 `protobuf`、`ml_dtypes`、`typing_extensions` 的本机环境可以这样补依赖：

```powershell
# 仅在相应目录尚不存在时安装；不写入全局 Python。
python -B -m pip install --target build/next/phase2/onnx-py120 --no-deps --only-binary=:all: onnx==1.20.1
python -B -m pip install --target build/next/phase2/onnx-ort123 --no-deps --only-binary=:all: onnxruntime==1.23.2
$env:PYTHONPATH = 'build/next/phase2/onnx-py120;build/next/phase2/onnx-ort123'

# 已有三图时直接验证。无本地样张时去掉 --examples，仍会验证合成夹具。
python -B tools/color_match/verify_onnx.py --examples dist/ColorMatch/examples --threads 3 --runs 12
# 复核 Android CPU 线程和内存池选项（仍在主机执行）
python -B tools/color_match/verify_onnx.py --examples dist/ColorMatch/examples --threads 2 --no-arena --runs 5

# 从零导出时运行以下两条；现有非空目录或已有报告不会被覆盖。
python -B tools/color_match/export_onnx.py --out dist/ColorMatchNext/onnx
python -B tools/color_match/verify_onnx.py --models dist/ColorMatchNext/onnx --fixtures build/next/phase2/onnx-fixtures --examples dist/ColorMatch/examples --runs 12 --report build/next/phase2/onnx-ort123-report.json
```

`--repo` 可指定另一份相同校验版本的可信源码。测试不同构建时用新目录及新报告名。`--runs 0` 跳过计时。导出在内存中检查三图后才落盘；输出不包含 Python、`.pth` 或照片。`dist/` 和 `build/` 均为本地生成目录，不随 Git 自动分发。

### Android 数值夹具

`build/next/phase2/onnx-fixtures/` 只含合成测试图、PyTorch CPU 原始网络的期望值和 `fixtures.json`（形状、文件摘要与模型摘要）。不是用待测 ONNX 自己生成期望值。原图是 `source.png`（379×257），参考是 `reference.png`（199×311）；无 EXIF、无 ICC。所有 `.f32` 均是无头、小端、C 连续的 float32，可用 `ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()` 读取，先核对文件长度和有限值。夹具只用于测试，不放入发行包。

| 文件 | 排列 / 验收点 |
| --- | --- |
| `source.f32`、`reference.f32` | `[1,3,224,224]`，在图像解码后检查缩放与通道 |
| `source_embedding.f32`、`reference_embedding.f32` | `[1,64]`，对照两个风格向量 |
| `canonicalizer.f32`、`restyler.f32` | `[1,4913,3]`，两次原始 LUT；可分别喂入下文对应的精确输入隔离误差 |
| `canonical_image.f32` | `[1,3,224,224]`，第一段三线性后再缩放，供第二段输入 |
| `result.f32` | `[257,379,3]`，未截断原始两段结果，HWC，不是 NCHW |
| `cube33.f32` | `[35937,3]`，串联采样 33³ 身份格，红快、RGB 交错 |

先用 `source.f32` + `source_embedding.f32` 直接测第一图，用 `canonical_image.f32` + `reference_embedding.f32` 测第二图。再从两张 PNG 出发，**不喂任何中间期望值**，逐级对比。主机检查缩放绝对误差 ≤2e-6、其余各阶段 ≤1e-4；Android CPU FP32 建议从最大绝对误差 1e-4、平均绝对误差 1e-5 开始核验，不要求逐字节相同。异常时先查缩放顺序、通道、读盘字节序及是否误截断。

### 2026-12-16 主机结果

[验证脚本](verify_onnx.py) 用独立 NumPy 插值串接 ORT，与上游 PyTorch 自带缩放和 `grid_sample` 的结果比较。合成图、真实竖图配单参考、真实横图配三参考并重复其中一张共三组。在 3 个计算线程、默认 CPU 内存池下，两个 ORT 版本测得的最大绝对误差一致（表中向上取整）：

| 预处理 | 向量 | 第一段 LUT | 第二段输入 | 第二段 LUT | 最终 RGB | 33³ 网格 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1.20e-7 | 2.74e-6 | 4.67e-6 | 1.79e-6 | 4.74e-6 | 1.50e-6 | 6.50e-6 |

这些是相同代理像素上的实现误差，不代表追色质量。合成图中间值约为 −0.0134 至 1.177。如果先缩放再应用第一段，第二段输入最大偏差约 0.0439，最终最大偏差 9.16e-4；另用 ORT 1.23.2 仅把中间图提前截断到 `[0,1]`，最终最大偏差就达到 0.0486。

Intel Core Ultra 9 185H，3 个计算线程，逐图预热后各 12 次。以下是各自运行时对照的图内中位数（毫秒），不含创建会话、解码、图外缩放与 LUT 插值。两次测试的主机负载不一致，不能据此给运行时版本排名。

| 图 | PyTorch 等价子图 GMAC（卷积 + 矩阵乘） | PyTorch / ORT 1.19.2 | PyTorch / ORT 1.23.2 |
| --- | ---: | ---: | ---: |
| embedding | 0.300 | 27.4 / 4.5 | 46.0 / 7.0 |
| canonicalizer | 6.470 | 208.2 / 117.1 | 272.2 / 176.2 |
| restyler | 6.470 | 204.5 / 109.8 | 278.3 / 172.1 |

报告在 `build/next/phase2/onnx-report.json` 和 `onnx-ort123-report.json`。已有目标向量时每张源图需一次 embedding 和两次估计，共约 13.24 GMAC；每张新参考另加约 0.30 GMAC。单份 `4913×784` FP32 注意力矩阵约 14.69 MiB。另在 Windows ORT 1.19.2 独立进程中，以加载夹具后的 RSS 为基准，三会话保留并各跑一次的峰值增量约 170 MiB，串行用完即关闭约 120 MiB。建议分析时串行运行、按需释放，交互预览复用两段 LUT。**这些不是 Android 的耗时或内存数据**，设备仍需另测实际 AAR、ABI、峰值和冷启动。

另按 Android 后端的参数复测（Windows ORT 1.23.2、2 个计算线程、关闭 CPU arena 和线程空转）：三组中两段 LUT 最大绝对误差 4.98e-6，原始成片 1.50e-6 以内。预热后 5 次中位数依次为 5.65、119.14、121.17 ms，详见 `build/next/phase2/onnx-mobile-settings.json`。单独进程以相同参数串行创建、运行、关闭会话，夹具加载后 RSS 54.65 MiB，峰值 122.12 MiB（增加 67.47 MiB）；这是一次主机观测，不是内存上限。逐次创建会话的成本不计入上面的图内计时。

## 来源与再分发

- 模型：Jinwon Ko、Keunsoo Ko、Chang-Su Kim，*CanonCGT: Reference-Based Color Grading via Canonical Pivot Representation*，CVPR 2026。Copyright 2026 Jinwon Ko. [固定提交的许可声明](https://github.com/Jinwon-Ko/CanonCGT/blob/229a7d3ec24af19ea5d97bb136f0317762bb9261/README.md#license) 明确包含**源码与预训练权重**；同一 README 的 [Pretrained models](https://github.com/Jinwon-Ko/CanonCGT/blob/229a7d3ec24af19ea5d97bb136f0317762bb9261/README.md#2-pretrained-models) 给出官方权重下载。这里的摘要是项目对本地 SSL 文件的固定校验值，不是上游签名。
- **可按 Apache-2.0 条件随 App 再分发转换后的权重，包括商业用途。** [作者 2026-06-20 的明确答复](https://github.com/Jinwon-Ko/CanonCGT/issues/1#issuecomment-4757777678) 也确认可将代码和权重集成到工具作本地推理。按 [Apache-2.0 第 2、4、6 条](https://www.apache.org/licenses/LICENSE-2.0) 分发时向接收者提供许可全文、显著说明改动、保留适用的归属和通知，不暗示上游背书。导出会校验并携带 `LICENSE.txt`，另生成 `NOTICE.txt` 写明来源、版权与转换内容，每个 ONNX 的 `doc_string` 也标记了改动。随模型一起打包这两个文本，保留 `manifest.json` 便于追溯。
- 不包含、不据此授权训练集、Lightroom 预设、配对数据、真实样张或其他独立组件。Android AI 包已在 `assets/licenses/onnxruntime/` 附带对应版本的 [MIT 许可](https://github.com/microsoft/onnxruntime/blob/v1.23.2/LICENSE) 和 [第三方通知](https://github.com/microsoft/onnxruntime/blob/v1.23.2/ThirdPartyNotices.txt)；模型目录的许可证不是整个 App 的授权。
