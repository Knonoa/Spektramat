# Spektramat 产品宣传片

30 秒、24 fps、1080p 横竖双版，真实 App 页面与代码动画合成。小菲的写实造型已按用户要求替换最初的 Q 版。

## 复现

需要 Python、Pillow、NumPy、OpenCV、imageio-ffmpeg，以及 Windows 微软雅黑。命令在仓库根目录运行：

```powershell
python tools/promo/prepare_assets.py
python tools/promo/posters.py
python tools/promo/render.py --proof
python tools/promo/render.py --orientation both
python tools/promo/verify.py
```

`prepare_assets.py` 需要本地原始截图和早期管线素材，不会从网络重建它们。已经整理好的静态输入位于 `docs/media/v0.1.0`。渲染还需在 `build/promo-20261201` 放置 LibTV 交付的 `01-lightbox.mp4`、`02-spectrum.mp4`、`03-capture.mp4`；下载信息及实测哈希见媒体交付记录。代码不自动提交付费生成。

`capture.py` 仅操作明确指定的 `emulator-5554`。截图保留完整 App 内容，只移除 Android 顶部状态栏并按比例缩小。

第二版音轨增加八段中文女声介绍，BGM 改为 LibTV 生成的分段器乐配乐，混音加入平滑人声避让。`render.py` 优先读取归档的 `docs/media/v0.1.0/spektramat-soundtrack-v2.m4a`。单独替换音轨可执行 `python tools/promo/replace_audio.py`，需要制作计划对应的已交付 MP3 放在 `build/promo-20261201/audio-v2`，以及原交付清单 `audio-v2-delivery.json`；脚本保留旧版备份，以视频流复制方式更新横竖版。付费生成任务与口述文案记录在 [audio-v2-plan.json](audio-v2-plan.json)。

完整脚本见 [storyboard.zh-CN.md](storyboard.zh-CN.md)，MAGI-2 提示词见 [magi2-prompts.json](magi2-prompts.json)，小菲提示词见 [xiaofei-prompts.json](xiaofei-prompts.json) 和 [写实替换版](xiaofei-realistic-prompt.json)。原始 Q 版仅记作弃用方案，最终视频不用它。

验证覆盖视频完整解码、720 帧、30 秒、分辨率、AAC 音轨、采样画面和本机链接。实际 App 能力与演示边界见 [制作记录](../../docs/media/v0.1.0/production.md)。
