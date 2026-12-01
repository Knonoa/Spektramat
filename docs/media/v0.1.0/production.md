# Spektramat：小菲与光谱暗房

本次宣传片为 30 秒、24 fps，横版 1920×1080 与竖版 1080×1920 独立构图。暗炭黑、暖白、琥珀与紫色构成画面配色。音轨第二版使用 LibTV / ElevenMusic V3 制作分段发展的器乐配乐，配合 MiniMax Speech 2.8 HD「淡雅学姐」中文女声旁白，替换首版代码循环节拍。中英文 README 共用这套视觉素材；视频以中文为主，配英文标题。

## 配乐与中文旁白第二版

配乐按序章、预览、小菲、持续任务、模型连接、快速走片、日期特写及品牌收束编排；音乐生成提示词指定新旋律、和声、加花和短暂留白，避免整片使用单一循环。八段旁白按实际解码的有效语音边界对齐到原镜头，保留完整句尾，片尾局部约 1.16 倍不变调压缩以适配时间。人声出现时配乐平滑降低，空隙回升。画面视频流直接复制，横竖版都保持原来的 30 秒与 720 帧。

混音文件：[第二版完整音轨](spektramat-soundtrack-v2.m4a)；旁白时间表：[中文 SRT](spektramat-narration.zh-CN.srt)。SRT 为独立交付文件，未额外烧录覆盖原画面。生成模型、提示词、任务身份见 [音频制作计划](../../../tools/promo/audio-v2-plan.json)，素材实际字节哈希、对齐时间、输出音量及视频流一致性见 [音频制作记录](audio-v2-production.json)。最终响度约 -15.4 LUFS，真峰值约 -2.1 dBFS。

## 小菲的角色设计

- **2D 全身立绘**：栗色齐颌短发、琥珀发夹、米白发箍、紫色裙、米白围裙、深色袜、棕鞋，手持 135 胶片。
- **写实全身造型**：按用户要求，以真人 Cosplay 摄影效果代替最初的 Q 版 3D 卡通渲染。成人比例、真实皮肤、布料与头发质感。两张源文件均为 1664×2496 RGBA，已检查透明通道及全身完整性。
- 写实资产是二维图像，可用于视频合成；**没有交付三维网格、骨骼绑定、可旋转人物或动作捕捉模型**。视频用代码完成入场、缩放与画面编排。
- App 内像素小菲保持原样。代码动画中的状态帧来自 App 自有的 `filin_pixel_pet.png` 与 `filin_pet_clips.xml`，不是角色生成模型臆造的界面。

角色通过 LibTV / Seedream 5.5 生成，逐张参考原像素身份和 2D 服装。提示词、模型参数、节点、任务与依赖记录见 [原角色提示词](../../../tools/promo/xiaofei-prompts.json)、[写实替换提示词](../../../tools/promo/xiaofei-realistic-prompt.json)。最初 Q 版已弃用，仅在忽略的 build 目录留档。写实 PNG 清除了 alpha 小于 16/255 的近乎不可见边缘杂点，未修改人物比例或颜色；原始与结果哈希见 [character-transform.json](character-transform.json)。

## 真实界面与流程示意

工作台胶片与创意、对话、模型与思考程度、设置语言、冲印队列、观片台来自当前合并代码对应的 Android 调试版模拟器截图。相机和 Sony USB 页来自同代码周期的现有模拟器截图。源路径、哈希和裁切方式见 [sources.json](sources.json)。照片仅裁掉 Android 顶部状态条，保留完整 App 页面。

对话指令、任务三阶段和 MCP 连线图由代码构建，标明“操作流程示意”；没有声称它们是一段实测模型对话。真实对话截图是未配置模型的新会话。队列截图中的蓝色图片是已有测试样本。镜头时长不代表 App 的运算或模型响应速度。

整卷部分将真实空观片台页面与独立代码排布示意并列，明确标注。135 示意含齿孔，120 示意不含齿孔；没有把示意合成进真实屏幕来冒充实测效果。相机来自模拟器，USB 页没有连接硬件。后台任务受 Android 和厂商电源管理约束。

## 胶片成片与日期

`01-portra.jpg` 至 `07-date.jpg` 来自既有 `build/blender-promo/processed` 的 App 引擎成片，非 MAGI-2 风格滤镜。原片为既有 grsai / nano-banana-2 生成的港口持花人物，不是真实客户照片。原片 SHA-256：`bbb50d045d53e938e088157dd3ad2982699ac7c2831fd9e5c06d9a41662a4f6c`。原始配方来源为该批次 `recipes.json` / `final-recipe.json`，已归档 [archival-recipes.json](archival-recipes.json)；此处展示存档视觉，不宣称是最新版本的逐像素一致性验证。

工作台色卡测试图来自 raw.pixls.us 的 CC0 样片，来源参见 [早期媒体说明](../intro-production.md)。走片每秒 4 张，图像中心固定，短距离纵向推进；片边随实际成片变化。日期镜头直接放大 `07-date.jpg` 内已有日期，不额外绘制日期数字。

## MAGI-2 氛围片段

使用 LibTV 的 `magi-2`，16:9、1080p，每条请求 5 秒、1 条。实际输出每条 5.2 秒、25 fps，剪辑时按最终节奏截取。三条均已下载，抽看开头、中间、结尾。画面为灯箱胶片微距、棱镜光谱、女生持手机背面拍摄；不让视频模型生成 App 文字。

| 文件 | 节点 | 任务 |
| --- | --- | --- |
| 01-lightbox.mp4 | v-u98z9e3pe92j | 20261201124303935947498 |
| 02-spectrum.mp4 | v-7a3b6psph79f | 20261201124303104557498 |
| 03-capture.mp4 | v-y9hv22xzdfst | 20261201124303771987498 |

画布 UUID `32e605c5bcab461689610e66cf5ed3a7`，spaceId `18255036`。使用账户交付策略，返回原始无水印文件，未做后期去水印。实际下载 URL 与字节哈希见 [libtv-sources.json](libtv-sources.json)。完整镜头提示词见 [magi2-prompts.json](../../../tools/promo/magi2-prompts.json)，时序见 [storyboard.zh-CN.md](../../../tools/promo/storyboard.zh-CN.md)。画布名称与文件夹中的 `20261201` 是本次创作批次标识。

## 合成、导出与检查

Pillow 构图与文字、OpenCV 读取 MAGI 帧，FFmpeg 编码 H.264 / AAC，yuv420p 与 faststart。音轨第二版使用生成音乐与语音，NumPy 完成时序、动态压低及混音。两个画幅都使用完整真实屏幕，分别布局。横竖片尾使用最新写实小菲。

执行方式见 [tools/promo/README.md](../../../tools/promo/README.md)。交付文件哈希、实际分辨率、帧数、时长、音轨与完整解码结果见 [verification.json](verification.json)。README 更新及媒体制作未自动推送 GitHub，也未发布新 APK。
