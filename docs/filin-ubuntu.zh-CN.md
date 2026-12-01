# Spektramat 内置小菲引擎

打开 Spektramat 且小菲启用时，Android 前台服务会在后台校验并解包随 APK 分发的 Ubuntu Base 24.04.5，然后用 PRoot 启动 Node.js 24.22.1 和 DeepSeek Harness 0.2.2-rc.1。之后打开 App 会重用本机镜像。首次请预留至少 1 GiB 可用空间用于解包，此外还需要 APK 和少量临时空间。界面和胶片引擎仍在 Android 上运行，设置页显示完整引擎状态，对话只在启动或异常时显示必要提示。

小菲的模型和会话循环由本机 DSH 运行。Android 通过带认证的回环连接发送任务和读取持久会话；DSH 通过私有的回环 MCP 入口调用同一套 Spektramat 插件工具。该入口仅在当前菲林任务中接收工具调用；需要在屏幕上操作或确认的调用仍由 Android 等待用户。关闭对话或按 Home 不会停止服务。Android 强行停止应用或回收整个进程后，本次未确认的操作不会自动再执行。DSH 任务的 Android 侧工具仍有限制，避免误操作被反复提交。

内置引擎沿用 Spektramat 的包名 `com.spektra.latent`（Debug 为 `com.spektra.latent.dev`）。在「设置 → 小菲与 MCP」可关闭小菲；开关会记住，关闭会隐藏女仆并停止助手任务和引擎，保留照片、服务商配置和对话记录。已经交给冲印队列的任务仍按队列规则执行。开启时，女仆显示逐帧启动动画和实际安装进度。「小菲（Agent）」和「MCP 服务」有各自的开关。开启助手会自动开启 MCP；单独开启 MCP 不会显示女仆或启动 DSH。关闭助手后 MCP 保持开启；关闭 MCP 会同时关闭助手。外部连接与 DSH 的私有入口各自鉴权。

引擎的启动时间随设备而变：空闲时十几秒；设备正忙于应用自己的启动时（内存小或图形靠软件渲染的设备上可达一两分钟），启动会慢好几倍。只要引擎还在做事，应用就一直等下去（设备越忙等得越久），并在「设置 → 小菲与 MCP」和引擎通知里显示已等待的秒数；引擎进程退出会被立刻发现，连续两分钟没有任何动静才判定为启动失败。引擎打印出地址后到能应答握手之间也可能还在忙，握手会一直重复到成功。应用发给引擎的本机请求如果被忙碌的引擎丢掉，会自动重问（提问按请求号去重，重复没有副作用），不让一次掉线结束任务。引擎启动时读取工具列表的请求由应用在后台线程直接应答，不排在页面渲染之后；引擎起来了却没拿到工具（设备太忙、60 秒内没问成）时，应用会重新启动引擎，最多三次。

带 DSH 的 APK 沿用 dsh-go 的 PRoot 兼容目标 SDK 28。目标 SDK 29 起，Android 限制从应用可写目录直接执行文件，因此当前实现面向 APK 侧载。没有生成镜像的开发环境可显式加 `-PfilinWithoutRuntime=true` 使用 SDK 35 构建摄影功能；该构建不提供内置助手。

## 本地数据与内置修图技能

服务商页说明：App 不设自有后台，不向开发者服务器上传照片或对话；使用大模型时，对话、按需请求的图片预览和工具结果可能发送至用户配置的模型服务商，适用该服务商的隐私政策。不能将“不设自有后台”解释为“模型功能完全离线”。

「设置 → 小菲与 MCP」提供清空全部大模型对话、清空 App 缓存。两者均需确认。前者要求先结束或停止任务，等待 PRoot/Node 完全退出，再删除 Android 会话、已读状态和 DSH 会话及投影索引，重建空白会话；服务商配置、Ubuntu 镜像和内置技能保留。不会替用户删除服务商收到的数据。缓存清理仅覆盖可再生照片代理、胶片样张、预览 LUT 和内存缩略图；不删除原片、项目、调节、配方、成片、队列预览或处理中临时文件。

APK 内置三项中文技能，启动 DSH 前从 `core/src/main/assets/skills` 同步到私有 `state/bundled-skills`。小菲 preset 挂载 DSH 原生的 `skill-filesystem` 与 `tool-skill`，按需加载完整内容，其他插件不会自动获得这些技能。升级 APK 会更新内置版本，不需要重建 Ubuntu。

| 技能 | 用途 | 改写来源（MIT） |
| --- | --- | --- |
| spektramat-style-match | 参考照片的明暗、色彩与风格匹配 | [Wyyyyuu/lightroom-style](https://github.com/Wyyyyuu/lightroom-style/tree/0dfe6649c439f28a4a9a037ee80016beb292f97c) |
| spektramat-edit-loop | 参数读取、调整、预览核对、配方批量套用 | [par4987/lightroom-mcp / photo-edit-loop](https://github.com/par4987/lightroom-mcp/tree/f4f44c91e3371e7d7a03f57d8194939856d213d6/skills/photo-edit-loop) |
| spektramat-exposure-advisor | 曝光、白棚、发灰和阴影画质建议 | [par4987/lightroom-mcp / photo-edit-advisor](https://github.com/par4987/lightroom-mcp/tree/f4f44c91e3371e7d7a03f57d8194939856d213d6/skills/photo-edit-advisor) |

每项技能带固定提交来源及原始 MIT 许可。只移植适用的流程与证据判断，工具替换为 App MCP；不包含上游脚本、Lightroom 依赖、去尘与 AI 蒙版能力，也不从缩略图推断 RAW 精确高光余量。代理只用于预览，导出仍从原始文件进入完整冲印管线。

## 构建步骤

准备 Linux 或 WSL，具备 `git`、Bash、Python 3、Node/npm、`xz`、`zstd`、`curl`、`gpgv` 和 `dpkg-deb`。准备 dsh-Go 源码，检出 `d73c679c37b40466827e22a55b46f3e0c74ca7a1`：

```bash
bash tools/build-filin-ubuntu.sh ../reference-dsh/dsh-Go "$PWD/build/filin-runtime"
```

默认构建包含两种架构；也可构建较小的 ARM64 手机包或 x86_64 模拟器包。两者仍使用同一包名。分架构发布时，文件名须包含 `arm64-v8a` 或 `x86_64`，让更新器选择对应的 APK。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleDebug -PfilinRuntimeDir=build/filin-runtime -PfilinRuntimeAbi=arm64-v8a
.\gradlew.bat :app:assembleDebug -PfilinRuntimeDir=build/filin-runtime -PfilinRuntimeAbi=x86_64
```

镜像构建使用 [dsh-Go](https://github.com/ccch1mneyyy/dsh-Go/tree/d73c679c37b40466827e22a55b46f3e0c74ca7a1/runtime) 的固定版本构建流程，以及 Ubuntu Base、Termux PRoot、Node.js 和 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)。生成的许可证和来源说明随镜像保留。使用该构建前应以对应设备验证首次启动、后台保活、模型服务商和需要交互确认的摄影工具。

## 图像输入

服务商配置的“图像输入”开关会同时设置 DSH 模型的 text/image 输入能力与私有 MCP 图像工具。需选用支持图像及工具调用的模型；纯文本模型应关闭。队列拼图、原图代理及调参后的完整效果图通过 MCP image 内容进入 DSH 的附件与模型消息链路，原文件不随预览上传。详见 [看图与调参闭环](agent-mcp.zh-CN.md#小菲的看图与调参闭环)。
