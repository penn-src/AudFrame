# AudFrame 产品与技术规格说明书 (SPEC.md)

> **版本**：v1.0-draft | **包名**：`com.audframe.app` | **协议**：Apache-2.0 | **目标平台**：Android (`minSdk = 26`, `compileSdk / targetSdk = 35`)

---

## 1. 产品愿景与核心差异化

**AudFrame** 是一款开源、本地优先（Local-First）、纯云端 BYOK 的 Android 超长录音多模态 AI 纪要助手，定位为 **开源版 Plaud Note 软件平替 + 个人音频知识库**，专注解决 **2–4 小时超长录音**（家教辅导、大学课堂、深度会议、访谈）的采集稳定性、指代不明、转写失准与复盘低效四大痛点。

### 核心杀手锏：拍照视觉对齐录音时间轴
传统录音纪要工具无法解决口语中的视觉指代（“你看这里负号写反了”“套右上角这个公式”）。AudFrame 通过四步闭环彻底解决该问题：
1. **0 打断极速捕获**：录音期间通过内嵌 CameraX 静默抓拍（或音量键盲拍）拍摄白板/PPT/手写错题，照片自动绑定全局连续时间轴 `sessionOffsetMs`，并允许 3 秒内轻气泡快捷打标（如 `错题`、`板书`、`考点`）或补短注。
2. **视觉预解析（Vision Pre-Pass）**：先压缩照片并发送至云端视觉模型，提取结构化文本、LaTeX 公式、题号、批注错因与领域专有名词表（`extractedTerms`）。
3. **时间窗术语反向注入 ASR**：转写第 $k$ 个音频切片时，动态提取该切片**前后 $\pm 5$ 分钟**内照片的 `extractedTerms` + 上一个切片末尾 1~2 句上下文，严控在 **180 tokens** 内注入 ASR `prompt`，显著提升专业术语、人名、公式读法的识别准确率。
4. **图文音三维融合总结与溯源**：将视觉摘要按时间轴嵌入逐字稿（带前后块重叠透传，解决“先讲后拍 / 先拍后讲”），由 LLM 生成带可点击 `[MM:SS]` 与 `[PHOTO#N]` 证据胶囊的结构化纪要。点击照片卡片自动跳转至拍照**前 12 秒**开始回放原声。

---

## 2. 一键场景预设系统（Scene Presets）

切换场景同时联动三个维度：**录制硬件提示 → 视觉解析侧重点 → 纪要输出结构**。录完后可在**不重新转写、不重新识图**的前提下，随时切换场景模板重新生成纪要（同一场录音支持保存多个纪要版本 `NoteDocument`）。

| 场景 ID | 名称 | 录音引导与默认配置 | 视觉解析侧重点 | 纪要输出结构 |
| :--- | :--- | :--- | :--- | :--- |
| `tutoring` | **家教 / 辅导** | 推荐外接双声道麦区分师生（默认开启混音+声道能量归属说话人） | 题目原题、LaTeX 公式、学生手写步骤、红笔批注错因、易错知识点 | 1. 课堂概览 2. 逐题精讲与错因复盘（内嵌原题照） 3. 核心公式与方法清单 4. 课后作业与巩固建议 |
| `lecture` | **上课 / 听讲** | 单声道高灵敏收音 + 推荐开启 OLED 防误触黑屏模式 | PPT 标题层级、黑板推导公式、图表定义、重点标记 | 1. 课程大纲与知识树 2. 核心概念与公式推导（附板书） 3. 老师强调的考点/重难点 4. 课后拓展与待查问题 |
| `meeting` | **会议 / 讨论** | 单声道远场收音 + 推荐开启实时打点 | 白板架构图、数据表格、甘特图、待办清单 | 1. 会议结论摘要 2. 关键议题讨论脉络与分歧 3. Action Items（负责人/DDL/证据时间戳） 4. 风险与待决策项 |
| `interview` | **深度访谈 / 通用** | 双声道优先（支持一问一答分轨） | 关键人物/名片/参考材料 | 1. 核心洞察与金句摘录 2. 主题分节观点梳理 3. 关键事实与细节索引 |
| `custom_*` | **用户自定义场景** | 用户自定义推荐声道、视觉 System Prompt、纪要 Markdown 模板与标签快捷词 | 同自定义 | 同自定义 |

---

## 3. 核心领域数据模型契约（Single Source of Truth）

所有实体在 `:core-domain` 定义纯 Kotlin 模型，`:core-data` 通过 Room 持久化映射。

### 3.1 `RecordingSession`（一场录音）
- `id: String` (UUID)
- `title: String`（录制时自动按“场景+日期时间”命名，AI 总结完成后自动建议更优标题）
- `scenePresetId: String`
- `sourceType: SessionSourceType` (`NATIVE_RECORDING` | `IMPORTED_AUDIO`)
- `channelMode: ChannelMode` (`MONO` | `STEREO_ENERGY_DIARIZATION` | `STEREO_SPLIT_DUAL_ASR`)
- `status: SessionStatus` (`RECORDING` | `PAUSED` | `RECOVERING` | `RECORDED` | `PROCESSING` | `COMPLETED` | `FAILED`)
- `createdAtEpochMs: Long`
- `totalDurationMs: Long`（权威总时长，等于所有切片 `actualDurationMs` 之和）
- `speechDurationMs: Long`（VAD 判定的有效有声总时长，用于估价与统计）
- `isAudioDeleted: Boolean`（“仅删音频释放空间”归档标记；为 `true` 时保留照片、逐字稿、纪要与问答）
- `activeNoteId: String?`（当前展示的纪要版本 ID）

### 3.2 `AudioChunk`（时间连续的音频切片）
- `id: String`
- `sessionId: String`
- `chunkIndex: Int`（从 0 递增）
- `filePath: String`（相对路径，如 `chunks/chunk_0001.m4a`；未封包完成前记录临时 `rawPath = chunks/chunk_0001.aac`）
- `startSessionMs: Long`（该切片在全局 `sessionOffsetMs` 中的精确起点）
- `actualDurationMs: Long`（封包后实测精确解码时长）
- `hasSpeech: Boolean`（若为 `false`，上传 ASR 时跳过该切片以省钱）
- `channelEnergyProfilePath: String?`（双声道模式下每 100ms 的 L/R RMS 能量二进制简表，用于说话人归属）
- `asrStatus: StepStatus` (`PENDING` | `RUNNING` | `COMPLETED` | `SKIPPED_SILENCE` | `FAILED`)
- `asrError: String?`

### 3.3 `MediaAnchor`（拍照与打点多模态锚点）
- `id: String`
- `sessionId: String`
- `type: AnchorType` (`PHOTO` | `BOOKMARK`)
- `offsetMs: Long`（拍摄/打点瞬间的全局 `sessionOffsetMs`）
- `burstGroupId: String?`（30 秒内连拍聚合组 ID）
- `tag: String?`（如 `错题`、`考点`、`板书`、`重点`）
- `userNote: String?`（用户手动补充的短注）
- `photoRelativePath: String?`（如 `photos/photo_001420_a1b2.jpg`）
- `visionStatus: StepStatus` (`PENDING` | `RUNNING` | `COMPLETED` | `SKIPPED` | `FAILED`)
- `visionResult: VisionAnalysisResult?`
  - `summary: String`（画面精炼描述）
  - `extractedMarkdown: String`（含 LaTeX 公式 `$...$` / `$$...$$` 与 OCR 文本）
  - `extractedTerms: List<String>`（供 ASR `prompt` 注入的专有名词/符号读法清单）
  - `errorDiagnosis: String?`（家教场景下的错题原因/批注解析）

### 3.4 `TranscriptSegment`（逐字稿片段）
- `id: String`
- `sessionId: String`
- `chunkId: String`
- `startSessionMs: Long`
- `endSessionMs: Long`
- `speakerLabel: String?`（如 `老师` / `学生` / `左声道` / `右声道` / `null`）
- `text: String`
- `confidence: Float?`

### 3.5 `NoteDocument`（可多版本的 AI 结构化纪要）
- `id: String`
- `sessionId: String`
- `presetId: String`
- `modelUsed: String`
- `createdAtEpochMs: Long`
- `suggestedTitle: String`
- `markdownBody: String`（含规范化的 `[MM:SS](audframe://seek?ms=860000)` 与 `![照片#3](audframe://photo/{anchorId})` 内部协议链接）
- `citations: List<NoteCitation>`（经本地校验后的合法时间戳与照片引用列表）

### 3.6 `CostLedgerEntry`（真实花费账单明细）
- `id: String`
- `sessionId: String`
- `stage: PipelineStage` (`VISION` | `ASR` | `SUMMARY_MAP` | `SUMMARY_REDUCE` | `ASK_QA`)
- `providerName: String`
- `modelName: String`
- `audioSeconds: Double`
- `promptTokens: Long`
- `completionTokens: Long`
- `estimatedUsd: Double`（基于用户可编辑的单价表实时换算）
- `createdAtEpochMs: Long`

### 3.7 `QaMessage`（Ask the Audio 对话记录）
- `id: String`
- `sessionIds: List<String>`（MVP 传单元素 `[sessionId]`，预留跨多场录音联查扩展口）
- `role: QaRole` (`USER` | `ASSISTANT`)
- `contentMarkdown: String`
- `citations: List<NoteCitation>`（强制要求 AI 附带时间戳/照片引用胶囊）
- `createdAtEpochMs: Long`

---

## 4. 纯云端 BYOK AI 流水线规格

### 4.1 独立三端配置与服务商预设
用户可为 **ASR（语音转写）**、**Vision（视觉解析）**、**LLM（总结与对话）** 分别独立配置 `baseUrl`、`apiKey`、`model`、`maxContextTokens` 与自定义单价。
内置以下 OpenAI 兼容服务商一键预设（仅填默认 Base URL、推荐模型列表与参考单价，仍由用户填入自己的 API Key）：
- **OpenAI Official** (`https://api.openai.com/v1`)
- **OpenRouter** (`https://openrouter.ai/api/v1`)
- **Groq** (`https://api.groq.com/openai/v1` — 极速低价 Whisper ASR)
- **DeepSeek** (`https://api.deepseek.com/v1`)
- **SiliconFlow / 硅基流动** (`https://api.siliconflow.cn/v1`)
- **Google Gemini (OpenAI 兼容端点)** (`https://generativelanguage.googleapis.com/v1beta/openai`)
- **Custom OpenAI-Compatible**（任意自建代理 / NewAPI / LiteLLM）
- **开发调试专用：`Offline Fixture (零费用模拟模式)`**（开发与自动化测试默认模式，不发网络请求）

### 4.2 流水线 4 阶段原子 DAG（断点续传 & 零重复扣费）
由 `WorkManager` 驱动，每个原子任务完成即写 Room 事务：
1. **Stage 0 — 事前估价确认（Pre-Flight Cost Check）**
   - 统计 `pending` 照片数、`pending` 且 `hasSpeech = true` 的音频有效秒数、预估文本 Token 数，结合单价表给出清晰预估花费区间，用户确认后启动后台队列（支持勾选“自动跳过确认”）。
2. **Stage 1 — 照片压缩与视觉预解析（并发池上限 3）**
   - 将原图长边缩放至 `1600px`、JPEG 质量 `82%`（原图保留本地高清查看），传给 Vision 模型，要求返回严格 JSON（`summary`, `extractedMarkdown`, `extractedTerms`, `errorDiagnosis`）。
   - `burstGroupId` 相同的连拍照片附带相邻序号提示。
   - **已 `COMPLETED` 的照片自动跳过**。
3. **Stage 2 — 音频切片 ASR 转写（并发池上限 2，按序滑动上下文）**
   - 仅处理 `hasSpeech == true && asrStatus != COMPLETED` 的切片。
   - **时间窗术语注入**：构造 `prompt` = `[本段附近板书/画面关键词: term1, term2...]\n[前文衔接: 上片末尾句]`，由 `TimeWindowedPromptBuilder` 严格裁切在 `<= 180` 估算 tokens（按中文 1 字≈1.2 token、英文词≈1.3 token 保守估算）。
   - **能力自适应**：支持 `verbose_json` 时间戳的端点优先请求句级时间戳；若端点返回纯文本或报错不支持 `verbose_json`，自动降级为单切片整段映射（并允许后续在设置中缩短切片上限为 45s 提升锚点精度）。
   - **双声道说话人归属**：`STEREO_ENERGY_DIARIZATION` 模式下，本地把立体声混音成单声道上传，拿到每个 `TranscriptSegment(start, end)` 后，对照本地 `channelEnergyProfile` 中该区间 L/R RMS 能量差（超阈值 `> 3dB` 即判定左/右主讲人），标注 `speakerLabel`。
   - **反幻觉过滤**：过滤已知 Whisper 静音幻觉短语及高重复循环句。
4. **Stage 3 — 自适应音画融合总结**
   - 将逐字稿与所有 `MediaAnchor`（照片视觉解析 + 用户打点/短注）按 `sessionOffsetMs` 合并为统一多模态文档流。
   - **模式选择（`AdaptiveSummaryPlanner`）**：
     - 估算总输入 Token `< 32,000` 且 `< model.maxContextTokens * 0.65` → **Single-Pass 直出**（全局视野最佳）。
     - 超出阈值 → **Rolling Map-Reduce**：按 12 分钟切块，前后保留 **90 秒文本 Overlap**，并将上一块末尾最近 1~2 张照片的摘要作为 `[当前黑板/PPT延续画面]` 注入下一块；Map 输出结构化 JSON，Reduce 负责全局大纲重组、去重与交叉引用。
   - **本地引用校验（`AnchorCitationValidator`）**：扫描生成的 `[MM:SS]` 与 `[PHOTO#id]`，剔除越界（`> totalDurationMs`）或不存在的照片引用，必要时自动纠偏至最近合法时间戳，保证每一个可点胶囊 100% 有效。

---

## 5. 外部导入、本地导出与空间管理

### 5.1 导入外部音频 + 相册照片
- 支持通过 Android 系统 SAF（`ACTION_OPEN_DOCUMENT`）导入单个音频（`.m4a`, `.mp3`, `.wav`, `.aac`, `.ogg`）及多张相册照片。
- 音频经轻量 `MediaExtractor` 读取时长建立切片记录（超长单文件可在预处理或直接按 VAD 逻辑标记分片，不引 FFmpeg）。
- 若导入照片包含 EXIF `DateTimeOriginal` 且处于音频文件的录制/修改时间窗口内，自动计算初始 `offsetMs` 并允许用户手动微调时间轴位置。

### 5.2 标准本地 Markdown 文件夹导出
导出至用户通过 SAF 选择的目录（或分享 ZIP），目录结构开箱即用适配 Obsidian / Typora / Notion：
```text
AudFrame_2026-12-04_高数微积分辅导/
├── note.md              # 带 YAML Frontmatter、LaTeX、时间戳链接、内嵌 ![...](assets/...)
├── transcript.md        # 可选：带时间戳、说话人标签与照片锚点的完整逐字稿
└── assets/
    ├── photo_001420.jpg
    └── photo_003215.jpg
```
`note.md` Frontmatter 规范：
```yaml
---
title: "高数微积分错题辅导"
date: 2026-12-04T19:30:00+08:00
scene: tutoring
duration: "02:14:35"
speech_duration: "01:48:12"
models:
  vision: "gpt-4o-mini"
  asr: "whisper-1"
  llm: "gpt-4.1"
cost_usd: 0.24
tags: [AudFrame, tutoring]
---
```

### 5.3 仅删除原始音频释放空间
- 归档后一键触发“仅删除音频文件”：物理删除 `chunks/*.m4a`、`chunks/*.aac` 与能量轮廓文件，释放 95%+ 磁盘空间；
- 保留 `photos/`、逐字稿、全部多版本纪要、全文 FTS5 索引与问答记录；
- UI 自动置 `isAudioDeleted = true`，播放器与时间戳点击优雅提示“原始音频已归档清理，保留图文纪要”。

---

## 6. 视觉设计系统与核心交互体验（Liquid Glass）

### 6.1 视觉语言
- **风格**：iOS 26 风格卡片与毛玻璃质感（Liquid Glass），完整支持通透浅色（Light）与深邃暗色（Dark）双主题，强制适配 Android 15 Edge-to-Edge。
- **材质规范**：大圆角（卡片 `24dp`、按钮/胶囊 `999dp`）、半透明底层 + 0.5dp 顶部高光描边（模拟玻璃折射边缘）、克制的阴影与精致 Haptics 触觉反馈（开始录制/打点/快门/跳转）。
- **底部悬浮胶囊导航栏**：3 个主 Tab（`录音库` / 中央突出 `录制` 入口 / `设置与账单`），滚动列表时轻微收缩，使用 `Haze` 实时模糊（API 31+，低版本平滑降级为半透明高饱和度磨砂）。

### 6.2 关键页面体验要求
1. **录制控制台**：
   - 顶部实时状态条（录音时长、已切分段数、当前麦克风路由徽章、双声道分轨状态灯、电量/保活提示）。
   - 中央 60fps 实时声波画布（双声道时上下双轨对称渲染，直观看到师生谁在说话）+ 横向照片/打点缩略时间轴。
   - 底部超大易按操作区：`一键拍照`（支持音量键盲拍，呼出内嵌无打断 CameraX 取景器，拍完 3s 快标气泡）、`暂停/继续`、`一键打点`、`结束录制`。
   - **OLED 低功耗防误触黑屏模式**：一键或超时自动进入纯黑 `#000000` 界面，仅留极微弱呼吸红点、低亮度计时器与“长按/滑动解锁”，期间彻底关闭 Haze 模糊与波形重绘，显著降低 4 小时录制耗电与发烫。
2. **会话详情页（图文音三维联动）**：
   - 顶部分段胶囊切换：`AI 纪要` | `逐字稿` | `照片墙` | `问录音 (QA)`。
   - **AI 纪要页**：原生渲染 Markdown + LaTeX 公式 + 内嵌可点击照片缩略卡片（点击大图+OCR/LaTeX 叠层切换，角标播放键自动回跳拍照前 12 秒）+ 顶栏一键“切换模板重新生成”与“导出 Markdown”。
   - **悬浮迷你播放器**：跨所有 Tab 驻留，支持 `0.75x ~ 2.5x` 倍速、**跳过静音开关**、提前 3 秒缓冲回跳（点击逐字稿/纪要时间戳默认 `max(0, targetMs - 3000)`，可配置）与逐字稿自动滚动跟随高亮。
3. **全局秒搜**：
   - 首页顶栏玻璃搜索胶囊，依托 FTS5 `trigram` 毫秒级跨所有录音检索**标题、逐字稿正文、照片 OCR/LaTeX 文本、AI 纪要、用户打点备注**，搜索结果直接高亮命中片段并一键直达该秒回放。
