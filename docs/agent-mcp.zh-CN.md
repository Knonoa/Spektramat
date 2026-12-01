# Spektramat 插件、小菲与 MCP

## 使用

- 点击悬浮在页面上的女仆「菲林」，进入对话。长按女仆可以把她拖到窗口里的任何位置（系统栏之外、应用顶栏之下），松手即记住，换方向或换窗口大小后仍停在同一个角落的同一距离；想让她回到原来的位置，用「设置 → 小菲与 MCP → 女仆回到右下角」。女仆按状态播放不同动画：引擎启动（升起、点亮、伸展）、后台工作（扫描胶片、记事本、检查成片、赶工）、对话与回答（说话、招手、点头）、思考与等待确认、任务完成与失败；待机时在呼吸、眨眼、张望、哼歌之间轮换，静置一分钟会打盹。开启系统的「减弱动效」后只显示静止帧。
- 在「服务商」填入模型 ID 和 API Key。填好 API Key 后点「拉取模型」，应用会向服务商询问这个密钥可用的模型（OpenAI 格式为 `<地址>/models`，Anthropic 为 `/v1/models`），列出来点一个即填入模型 ID（预设的默认模型排在最前；列表很多时可滚动，不截断）；列表是密钥被允许使用的模型，不是厂商的全部型号。OpenAI 支持 Responses / Chat Completions，Claude 支持 Messages，OpenCode Go 使用其 Go 订阅地址（每次启动引擎生成一个会话名，随请求带上 OpenCode 要求的 `x-opencode-session` 头），两者都可选另一种协议；OpenCode Go 能用哪些模型随账号而定，所以不预填模型 ID，先拉取再选；阿里云百炼、智谱、火山引擎三个预设各用其中国内地的 Chat Completions 地址，默认模型依次为 `qwen-plus`、`glm-5.3`、`doubao-seed-2-1-lite-260915`（各厂商文档列出的默认或现行型号），模型 ID 可改。「自定义」是标准的 OpenAI 接入格式：填 HTTPS Base URL，可选 Chat Completions / Responses / Messages，可用于这三家其他地区的地址或别的网关；本机地址（`127.0.0.1`、`localhost`）也接受 HTTP，用来接这台手机上运行的模型服务（密钥和对话只在本机明文传输）。Anthropic 的客户端会在给定地址后自行接上 `/v1/messages`，所以 Messages 协议的 Base URL 写到 `/v1` 之前或之后都一样，请求都发到 `<地址>/v1/messages`。百炼默认不思考；智谱与火山引擎默认保持思考但取最浅一档。自己填模型的四家（OpenAI、Claude、OpenCode Go、自定义）无法知道型号，输出上限与上下文长度取该厂商现行型号都能接受的值（OpenAI 16K / 128K，Claude 64K / 200K，OpenCode Go 64K / 256K，自定义 8K / 128K）——引擎默认会要 128K 输出，Claude 4.5、GPT-4o 等型号会直接拒绝；自定义与 OpenCode Go 的 Chat Completions 用各家的服务都认的 `max_tokens`，自定义的 Responses 不指明上限、交给服务自己定。选择支持工具调用的模型。App 使用 Android Keystore 加密保存 API Key；对话、最近一次任务与步骤保存在设备上（可用「新对话」清除）。只有点「拉取模型」或发送对话时才会联系服务商。
- 菲林看到的工具名由引擎加上前缀，形如 `mcp__spektramat__library__projects`；外部客户端仍用 `library__projects`。对话、项目名和照片参数等工具返回的文字会发给用户指定的模型服务。小菲可按需请求队列拼图、原图代理和当前效果预览，并把这些小尺寸图像发送给用户配置的模型服务商，原始照片文件保留在本机。选择支持工具调用与图像输入的模型，并在服务商中开启“图像输入”；纯文本模型应关闭该选项，只能读取文字与参数。拍摄、删除、清除记录、分享等操作需要手机确认；相册权限和分享对象仍由 Android 的系统界面负责。
- 在「设置 → 小菲与 MCP」打开「MCP 服务」，在「MCP 连接详情」查看令牌。手机内只监听 `127.0.0.1:8765`，用本机界面显示的令牌鉴权。电脑通过 USB 操作时执行 `adb forward tcp:8765 tcp:8765`；然后把 MCP 客户端指向 `http://127.0.0.1:8765/mcp`，设置 `Authorization: Bearer <令牌>`。调试完成可用 `adb forward --remove tcp:8765` 移除转发。这个令牌可读取设备上的片库元数据与调色参数；手机每次确认外部写操作，确认超时或退出前台即拒绝。关闭 MCP 后不会开启局域网监听；轮换令牌会使旧连接失效。
- 外部客户端可用 Streamable HTTP POST，使用 `initialize` 兼容协议或 `server/discover` 模式。服务通过 JSON 响应，不提供 GET SSE。用 `tools/list` 发现参数；照片 ID、冲印任务 ID、台面摆放 ID 分别由相应的查询工具返回。只读工具直接执行，其余每一个都要在手机上确认（30 秒内）。`library__preview` 返回默认长边 960 像素（可设 256–1280）的 JPEG 代理，支持当前效果、原图、基础调整和完整胶片效果；它同样需要手机确认，原图不会被发送。`library__import` 可按手机共享存储里的路径（如 `/sdcard/Download/a.jpg`）或 `content://` 地址导入，需要 App 有存储读取权限。MCP 可以独立开启，不必启动小菲。开启小菲时 MCP 自动开启；关闭助手会保留 MCP，关闭 MCP 则会同时关闭助手。

## 后台任务

- 发送消息后，菲林的模型与工具循环由 Android 前台服务负责。关闭对话、切换页面或按 Home 不会主动停止任务。重新点开菲林可以看到当前步骤、已经执行的操作和回复，也可以主动停止。
- 任务没有完成时，对话里除了引擎给出的错误代码，还会跟着显示模型服务返回的原话（例如密钥无效、模型不存在、地址找不到），API Key 本身会被略去；这句话也保存在设备的任务记录里，方便对照服务商的控制台。
- 可以在「设置 → 小菲与 MCP」开启任务通知，通知可直接返回对话或停止任务。无任务时停止服务并释放唤醒锁。每次运行最多 10 分钟，模型和工具调用次数仍受原有预算限制。
- 相机、系统选择器、分享界面以及需要本机确认的操作，会等 App 回到前台。开始新的冲印服务如果需要前台，也会等回来；已入队的冲印由独立的冲印服务负责，「加入队列」不等于「成片已保存」。
- 如果 Android 重建服务，菲林可以从最近一个安全节点继续。若系统没有重建服务，打开对话后可点「继续任务」。如果中断时工具可能已经生效，则显示上次进度并停在该处，不自动重做。系统的强制停止或厂商后台限制仍可中断运行。

## 开发和安装扩展

内置插件使用 `plugin-api` 的 `SpektraPlugin` / `PluginScope`，可注册页面、浮层、设置段、工具、资源和提示词。`Integrations` 持有注册表与审批，内外两种入口通过 `McpServer` 调用相同的工具；页面仍由现有 Compose 界面和相机、片库、冲印服务渲染与执行。

第三方插件有两种形式：

- **声明式 JSON**：可添加页面，把允许的宿主只读操作封装成自己的工具。[工作室速览](plugins/example-studio.json) 可直接导入。
- **独立 Android 应用 + JSON 清单**：可以新增处理逻辑。开发者将功能实现为一个 Android Service，在用户安装 APK 后，通过「菲林 → 插件 → 导入插件 JSON」启用。工具会出现在应用侧栏、菲林和外部 MCP 中。每次运行前，手机显示工具名及参数摘要并要求确认；插件以自己的 Android 应用身份执行，不继承 Spektramat 的相册、相机或密钥权限。参数由宿主按清单校验，调用结果为 JSON。宿主不自动转交照片、文件或内容 URI 的读取权限。

[摄影曝光插件示例](../samples/exposure-plugin) 不需要相册、相机或网络权限，输入 EV100、光圈、ISO，输出快门秒数：

1. 用 `gradlew.bat :samples:exposure-plugin:assembleDebug` 构建插件，安装生成的 `exposure-plugin-debug.apk`。
2. 用 Android SDK 中的 `apksigner verify --print-certs <插件 APK>` 读取 `certificate SHA-256 digest`，填入 [插件清单模板](plugins/exposure-service.template.json) 的 `service.sha256`，将 JSON 传到手机，打开菲林的插件页面导入。签名必须与实际安装的 APK 匹配。
3. 在侧栏打开「摄影曝光计算」，输入参数运行。也可以让菲林计算，或通过 MCP 调用 `ext-exposure__shutter`，例如 `{"aperture":8,"iso":100,"ev100":12}` 返回 `0.015625` 秒。

清单通用字段为 `api: 1`、`id`（`ext-` 开头，最长 24 字符）、`name`、`version`、`description`、`actions`（最多 12 条）。每条动作声明 `name` 和 `label`。只读别名用 `target` 指定宿主工具，支持 `app__pages`、`library__projects`、`library__photos`、`library__photo`、`library__prints`、`library__import_status`、`darkroom__catalog`、`darkroom__look`、`recipes__list`、`prints__queue`、`tether__status`、`settings__get`、`updates__status`。

APK 清单额外指定 `service.package`、`service.class`（完整类名）、`service.sha256`（单签名证书的 64 位十六进制 SHA-256），动作则使用 `description`、`inputs`（参数名映射 `string`、`integer`、`number` 或 `boolean`）和 `required`（必填参数名列表）。Android Manifest 声明导出的服务和 `com.spektra.latent.plugin.TOOL_SERVICE_V1` Intent action；按下面的 Messenger 约定实现 `onBind`：

| 方向 | `Message.what` | `Bundle` |
| --- | --- | --- |
| 宿主 → 插件 | `1` | `api` = int 1、`tool` = 动作名、`json` = 参数对象文本；用 `Message.replyTo` 回包 |
| 插件 → 宿主 | `2` | `json` = `{"result":{...}}` 或 `{"error":"可读说明"}` |

请求及响应最多各 16,384 个字符，每个插件同时只运行一个请求，最长等待 15 秒。宿主在每次调用前检查 Android 组件和签名，并校验回复进程的 UID。服务断开或未响应时返回错误；超时无法保证插件已停止，因此宿主不会自动重试。导出的插件服务也可能被其他 Android 应用绑定；如果开发的是有副作用的插件，插件自身必须验证调用者。示例是公开、无副作用的纯计算。插件页面由清单生成；独立插件暂不能嵌入自定义 Compose 界面或直接访问 Spektramat 的渲染引擎。

## 参考与取舍

- DSH Go（本地参考快照 `d73c679`）：使用 PRoot Ubuntu 环境启动 Node/Harness，通过前台服务保持运行，手机功能经 MCP 桥接。Spektramat 沿用服务持有任务、界面订阅状态的生命周期设计，并加入安全节点恢复；运行内核使用 APK 内置 Ubuntu / PRoot 中的 Node 与 DSH，模型能力由用户的服务商配置声明。
- DSH Desktop（本地参考快照 `bca6991`，另对照 DataElement 版本 `bbc7494`）：Electron 负责界面，通过独立宿主及经过身份校验的本机连接与运行时沟通。Spektramat 借鉴同一个能力宿主对接多入口的方式，内置助手与外部客户端通过各自鉴权的回环 HTTP 入口访问同一套能力宿主。

## 首版边界

内置工具覆盖：片库与工作台导入（系统选择器或按路径导入）、项目管理、照片的完整信息与预览小图、删除照片、每张照片的成片列表、调色与多重曝光、批量配方、后台冲印及分享、整卷和普通观片台、手机相机（模式、曝光、对焦、白平衡、镜头档位、录像画质、片幅）、联机拍摄、设置和更新。小菲在视觉能力开启时可调用图像工具；实际工具以 tools/list 为准。界面上的手势都有对应的工具参数，只是表达方式不同：拖动曲线图控制点对应 `darkroom__edit` 的 `patch.curve`（`curveR/G/B`）里的控制点坐标，双指缩放取景器对应 `camera__settings` 的 `zoom_factor`，点按取景器对焦对应 `focus_at`，长按对比对应 `darkroom__configure_display`，观片台上的拖动/缩放/旋转对应 `table__transform`。仍由用户在系统界面完成的有：拍照权限、USB 授权、照片选择、分享对象和 APK 安装。需使用实机与用户配置的服务商验证实际模型、摄像头和联机设备。

Spektramat 内置菲林的启动、任务和构建说明：[菲林 Ubuntu 运行时](filin-ubuntu.zh-CN.md)。


## 小菲对话界面（2026-11-30）

侧栏「小菲」与悬浮对话共用紧凑的会话栏、Markdown 消息和底部输入栏。顶部可以打开历史对话、选择模型或新建对话；历史支持搜索及全部、运行中、待确认、未读筛选。新对话保留原记录，每条对话保留自己的 DSH 会话。当前任务执行或等待恢复时，需先结束任务再切换会话；关闭对话和切换 App 页面不会停止任务。

模型面板将已保存服务商、两列模型卡片和思考深度集中显示。模型来自用户手动填写或服务商实际返回的列表。服务商密钥使用 AndroidKeyStore 加密存放，支持保留多个服务商配置。悬浮窗点击外部即可关闭。

像素小菲在处理中循环显示「.」「..」「...」气泡；等待确认、等待返回前台或可恢复任务显示「?」；任务完成、失败或停止后显示「!」，详情见对话。确认状态优先于处理中状态。减少动态效果时显示静态气泡；界面不可见时暂停气泡与桌宠逐帧动画。

## 小菲的看图与调参闭环

1. `library__workspace` 读取工作台队列、当前照片、尺寸、参数标识与修订号；离开工作台也可读取队列。
2. `library__queue_preview` 按顺序分页查看拼图，每页最多 6 张，标注照片 ID 与当前项。
3. `library__preview` 查看指定照片（省略 ID 则查看当前照片），`view` 可选 `current`、`original`、`adjustments`、`effect`。`current` 在调节页显示基础调整，其余情况显示完整效果。
4. `darkroom__look` 包含编辑器尚未保存的滑杆状态。`darkroom__edit` 从这个状态修改，视觉模式下直接返回新参数渲染的完整效果图；包含胶片、片边、日期及创意效果。
5. 图像附带 `id`、`look_token`、`revision`、`view`、尺寸和参数快照。渲染期间参数改变时拒绝返回旧效果；修改已保存但预览失败时返回 `preview_error`，只需重新请求图片。

预览共享工作台浮点代理，按请求生成小尺寸 sRGB JPEG，不修改原片或输出色深。完整效果预览使用 App 胶片管线，属于低分辨率视觉参考；精确高光余量与导出画质仍须通过原片和成片判断。纯文本模型不提供视觉判断；打开“图像输入”不会使纯文本模型获得识图能力。
