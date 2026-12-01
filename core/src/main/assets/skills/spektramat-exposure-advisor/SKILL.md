---
name: spektramat-exposure-advisor
description: 分析偏暗、发灰、白棚变暗、曝光过亮或阴影噪点，给出保守的曝光、高光阴影和色调调整建议。
---

# 曝光与画质建议


## Spektramat 工具约定
- 通过 MCP 工具操作 App；工具在 DSH 中可能带服务名前缀，以实际工具列表为准。禁止用 shell、外部渲染器或直接写文件代替 App 冲印。
- 用 library__projects / library__photos 确定用户指定的项目和照片 ID，必要时 library__open_photo。在用户已明确指定照片时不要重复询问。
- 先调用 darkroom__look 读取完整当前参数，darkroom__catalog 查询可用胶片、相纸与片幅 ID。不得编造型号、ID 或参数。
- darkroom__edit 的 patch 是 JSON 对象的字符串，只提交需要改变的字段。exposure 是绝对 EV 值，不是增量；加 0.3 EV 时先读取旧值再相加。App 的 edit 工具会像曝光滑杆一样关闭印相曝光补偿，保持曝光调整可见。model 是版本化序列化对象，不得猜测或改写其内部数组。
- exposure 范围 -5..5；contrast / highlights / shadows / whites / blacks / temperature / tint / vibrance / saturation 为 App 的相对调节值，先查询实际参数。temperature 不是开尔文；不把其他软件数值直接照搬。曲线、mixer、grading 的数组结构必须以 look 返回值为准。
- 先用 library__workspace 获取工作台队列和 current_photo；library__queue_preview 按队列顺序返回带照片 ID 的拼图（每页最多 6 张）。不要凭名字或顺序猜 ID。
- library__preview 省略 id 时查看当前图片，view=current 跟随工作台，original 为原图，adjustments 为基础调整，effect 为完整胶片、片边与日期效果。返回按当前参数重新渲染的低分辨率 JPEG，按需发送给模型服务商，不读取旧缩略图。
- 视觉能力开启时，darkroom__edit 成功后直接附带本次参数的 effect 图片。核对图像旁的 id、look_token、revision、view，再判断变化；无需等待异步缩略图。preview_error 表示参数已保存但图片未生成，应调用 library__preview 重试，不能重复调参。用户同时手动改动导致 token 变化时，重新读取 look 和预览。
- 服务商需选择支持工具和图像输入的模型并开启“图像输入”。纯文本模式没有图片工具；没有实际收到可用图片时明确说明，不能假装完成视觉验证。
- 照片代理只用于查看；原片不覆盖、不改位深、不自动重新测光。导出使用 App 完整管线和原始文件，不能把 JPEG 预览作为导出源。
- 用户要求调整即可在范围内执行；只问分析时先给建议。批量套用、重置、分享等确认遵循 App 的确认界面，不绕过。不要自动重置已有修改。
- 只有用户要求交付文件时调用 prints__export（ids、format: JPEG/PNG/DNG，long_edge: 0 表示原尺寸），然后查询 prints__queue；排队成功不等于导出完成，以 Done 和 saved_in_gallery 为准。不要在状态不明时重复提交。

## 工作流程
1. 读取 library__photo、darkroom__look 和当前预览，确认问题发生在原片、预览还是导出。已调色 JPEG 的零滑杆不代表原始未调色；RAW 也不保证任何曝光增量都不会输出溢出。
2. 对白棚、雪景、逆光、夜景分别判断主体与背景；大块白色是场景的一部分，不能为了让平均亮度变成中灰而压暗整张。不要开启导入自动曝光。
3. 同时核对曝光、印相补偿、胶片/相纸、白位模式、曲线与黑白端点。发灰可能来自曲线/阴影抬升，也可能是白位与对比，不能不看参数就归因于同一个问题。
4. 建议从相对当前曝光 +0.2 至 +0.4 EV 的小步试调开始，保留明亮端与黑色锚点；大量抬阴影会放大噪点。只请求分析时不修改，明确要求修复时再用 edit。
5. App 的低分辨率预览不能测定 RAW 精确高光余量、传感器位深、去尘位置或定量噪声阈值。不要虚构 headroom_stops、百分比或直方图统计。可用 darkroom__configure_display 开启工作台直方图供用户查看，不能声称已从图标读取数据。
6. 若仍异常，报告看见的现象与已读参数，并区分文件解码、调色曲线和输出显示问题；不通过裁切高光/阴影、8 位代理替代原片来掩盖问题。
