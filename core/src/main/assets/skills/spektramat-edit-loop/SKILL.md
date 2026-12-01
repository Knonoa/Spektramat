---
name: spektramat-edit-loop
description: 调整照片并核对实际预览；在代表照片确定效果后保存配方并对选定项目照片批量套用。
---

# 逐步修图与批量配方


## Spektramat 工具约定
- 通过 MCP 工具操作 App；工具在 DSH 中可能带服务名前缀，以实际工具列表为准。禁止用 shell、外部渲染器或直接写文件代替 App 冲印。
- 用 library__projects / library__photos 确定用户指定的项目和照片 ID，必要时 library__open_photo。在用户已明确指定照片时不要重复询问。
- 先调用 darkroom__look 读取完整当前参数，darkroom__catalog 查询可用胶片、相纸与片幅 ID。不得编造型号、ID 或参数。
- darkroom__edit 的 patch 是 JSON 对象的字符串，只提交需要改变的字段。exposure 是绝对 EV 值，不是增量；加 0.3 EV 时先读取旧值再相加。App 的 edit 工具会像曝光滑杆一样关闭印相曝光补偿，保持曝光调整可见。model 是版本化序列化对象，不得猜测或改写其内部数组。
- exposure 范围 -5..5；contrast / highlights / shadows / whites / blacks / temperature / tint / vibrance / saturation 为 App 的相对调节值，先查询实际参数。temperature 不是开尔文；不把其他软件数值直接照搬。曲线、mixer、grading 的数组结构必须以 look 返回值为准。
- library__preview 返回当前效果的低分辨率 JPEG，会发送给模型服务商；仅对当前任务需要的照片调用。缩略图异步更新，edit 成功只证明参数已保存；读取参数并等待预览更新，不能把旧缩略图当成新效果。无法获得可靠预览时明确说明，不宣称已完成视觉验证。
- 照片代理只用于查看；原片不覆盖、不改位深、不自动重新测光。导出使用 App 完整管线和原始文件，不能把 JPEG 预览作为导出源。
- 用户要求调整即可在范围内执行；只问分析时先给建议。批量套用、重置、分享等确认遵循 App 的确认界面，不绕过。不要自动重置已有修改。
- 只有用户要求交付文件时调用 prints__export（ids、format: JPEG/PNG/DNG，long_edge: 0 表示原尺寸），然后查询 prints__queue；排队成功不等于导出完成，以 Done 和 saved_in_gallery 为准。不要在状态不明时重复提交。

## 工作流程
1. 确定目标 ID，读取完整 look 和照片信息，查看当前预览。已有调节值作为基线，不从零猜测。
2. 描述需要改善的可见问题、拟修改的绝对参数和原因。用户要求直接修改时执行；只请求方案时不改照片。
3. 一次修改相互关联的少量参数，独立读回 look，然后查看更新后的预览。根据实际效果评价，不能把“预期更亮”当成“已经更亮”。
4. 如需纠正，只修最大的偏差；达到目标就停止。保留原片和用户其他调整，不使用 reset 代替回滚本轮修改。
5. 用户要求批量时，先完成代表图；用 recipes__save(id, name) 保存配方，recipes__list 取得配方 ID；recipes__apply(recipe, project, ids) 仅对用户选中的照片执行，并按 App 确认。源照片已包含此配方时不重复套用。
6. 每个光照分组检查一张代表图，批次后核对所有目标的参数；不能因一个成功返回就声称整批无误。导出由 App 后台队列处理。
## 能力边界
Spektramat 当前 MCP 不提供 Lightroom 的 AI 蒙版、去噪、修复画笔、去尘测量；不要调用或承诺这些功能。用户要求时说明限制并提供现有调色/创意工具能完成的部分。
