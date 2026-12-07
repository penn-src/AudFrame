# Milestone 4：成本透明账单、Markdown 导出、外部导入与开源发版打磨

> **目标**：补全 BYOK 透明估价与账单仪表盘、开箱即用的 Obsidian/Typora/Notion Markdown 文件夹导出、仅删音频释放空间、外部音频+相册照片导入，并完成开源发版级质量打磨。
> **阅读前先核对**：`SPEC.md` 第 3.6 & 5 节。

---

## 任务拆解与完成标准（Completion Criteria）

### M4.1 处理前成本预估与真实账单仪表盘
- [x] 完善 `:core-domain` `CostEstimator`：基于 `pending` 有效音频秒数、`pending` 照片张数、预估文本 Token 数与用户可编辑单价表，输出按阶段拆分的预估费用区间。
- [x] 在“开始 AI 整理”前弹出 Liquid Glass 确认 Sheet 展示预估花费与模型组合（支持跳过已缓存步骤的 0 元提示）。
- [x] 在“设置与账单”Tab 实现月度/单场花费统计页：展示按 ASR / Vision / LLM 拆分的历史实际 Token、音频时长与美元/人民币换算统计。
- **Completion Criteria**：
  - `CostEstimatorTest` 覆盖单价覆盖、已缓存步骤不重复计费、长录音 Map-Reduce 系数估算等全部场景。

### M4.2 标准 Markdown + `assets/` 完整导出（SAF + ZIP 分享）
- [x] 完善 `:core-domain` `MarkdownExporter`：生成带标准 YAML Frontmatter、LaTeX 公式、相对路径图片 `![](assets/photo_XXXXXX.jpg)` 与规范时间标记的 `note.md` 及可选 `transcript.md`。
- [x] 实现 Android SAF 目录写入导出（直接导出到用户手机 Obsidian Vault 目录）与一键打包 `.zip` 系统分享。
- **Completion Criteria**：
  - `MarkdownExporterTest` 使用快照断言验证 Frontmatter 转义、特殊标题清洗、照片相对路径与多语言内容无损坏。
  - 导出目录拖入 Obsidian / Typora 能够直接正确渲染 YAML、图片与 LaTeX 公式。

### M4.3 “仅删除原始音频”归档释放空间
- [x] 在会话详情与存储管理页提供“归档清理（仅删音频，保留纪要与照片）”操作，删除前明确显示可释放的精确 MB 数并需二次确认。
- [x] 清理后物理删除 `chunks/` 下 `.m4a`/`.aac`/`.energy`，置 `isAudioDeleted = true`，保留照片、逐字稿、纪要、问答与 FTS5 搜索能力。
- **Completion Criteria**：
  - 单测与真机验证：清理后磁盘空间实际释放、FTS5 仍可搜出内容、详情页图文浏览正常且点击时间戳给出温和提示。

### M4.4 外部音频 + 相册照片导入（含 EXIF 时间自动对齐）
- [x] 通过 SAF 导入 `.m4a` / `.mp3` / `.wav` / `.aac` / `.ogg` 音频，读取准确时长并创建 `IMPORTED_AUDIO` 会话（大文件按 VAD 静音边界分段标记以复用同一套 AI 流水线）。
- [x] 支持导入多张相册照片：读取 `ExifInterface.TAG_DATETIME_ORIGINAL`，若照片拍摄时间落在音频时间窗口内则自动计算 `offsetMs` 对齐，并允许用户在时间轴滑块微调偏移。
- **Completion Criteria**：
  - 导入一段 5 分钟外部音频 + 2 张测试照片，可在 `Offline Fixture` 与真实 API 下完整跑通视觉解析、ASR 与纪要导出。

### M4.5 开源发版与工程质量收尾
- [x] 补全中/英双语 `strings.xml`、应用图标、Release R8/ProGuard 混淆规则（保护 Kotlinx Serialization、Room、ONNX Runtime、Media3）。
- [x] 完善 `README.md`（产品截图占位、架构图、BYOK 配置教程、Silero VAD 开源归属声明、贡献指南 `CONTRIBUTING.md`）。
- [x] 跑通完整校验门禁：`.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease`（本地签名配置可选）。
- **Completion Criteria**：
  - 无未解决的编译警告或崩溃缺陷，Release 混淆包启动与全流程正常，具备公开发布 GitHub v1.0.0 条件。
