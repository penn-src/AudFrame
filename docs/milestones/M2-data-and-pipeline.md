# Milestone 2：持久化、多模态拍照打点、场景预设与断点续传 AI 流水线

> **目标**：建成完整的数据中枢（Room + `sqlite-bundled` FTS5 `trigram` + DataStore/Keystore）、录音期 0 打断 CameraX 拍照/打点、一键场景预设系统，以及基于 WorkManager 的四阶段断点续传 BYOK 音画融合流水线。
> **阅读前先核对**：`SPEC.md` 第 2–4 节、`docs/ARCHITECTURE.md` 第 4–5 节。

---

## 任务拆解与完成标准（Completion Criteria）

### M2.1 Room + `sqlite-bundled` FTS5 与 Keystore 加密存储（`:core-data`）
- [x] 在 `AudFrameDatabase` 挂载 `BundledSQLiteDriver()`，实现全部核心表：`sessions`、`audio_chunks`、`media_anchors`、`transcript_segments`、`note_documents`、`scene_presets`、`cost_ledger_entries`、`qa_messages` 以及 FTS5 `trigram` 虚拟表 `search_index_fts`。
- [x] 实现统一索引更新器 `SearchIndexSynchronizer`：任何标题修改、视觉解析完成、转写完成、纪要生成、打点备注更新时同步写入 `search_index_fts`；查询时 `len >= 3` 走 FTS5 `MATCH`，`len 1..2` 回退 `LIKE`。
- [x] 完善 `SecureApiKeyStore`（Jetpack DataStore + Android Keystore AES-256-GCM），实现密钥损坏安全恢复机制且绝不写日志。
- **Completion Criteria**：
  - `.\gradlew.bat :core-data:testDebugUnitTest` 通过（覆盖 DAO CRUD、外键级联、索引同步与 1–2 字 / 3+ 字中文检索逻辑）。

### M2.2 录音期 0 打断极速抓拍与打点锚点（`:app`）
- [x] 集成内嵌 CameraX 取景器覆盖层：顶部保持细长实时声波光带表示录音未中断，支持屏幕快门与音量键盲拍，无系统快门音、不抢占音频焦点。
- [x] 拍完瞬间记录权威 `sessionOffsetMs`，自动在后台压缩保存高清原图与缩略图；30 秒内连拍自动归入同一 `burstGroupId`；顶部弹出 3 秒轻气泡允许一键打标（`错题` / `板书` / `考点` / `重点`）或补短注、撤销。
- [x] 支持无拍照的“一键纯打点（Bookmark）”并在录制时间轴实时展示缩略图与标记点。
- **Completion Criteria**：
  - 真机验证录音过程中连拍 5 张照片不导致 `AudioRecord` 丢帧或断流，且 `MediaAnchorEntity.offsetMs` 与对应说话时间严格对齐。

### M2.3 一键场景预设与 BYOK 配置中心
- [x] 预置 4 个内置场景（`tutoring`、`lecture`、`meeting`、`interview`）及“新建/编辑/复制自定义场景”功能。
- [x] 实现 BYOK 配置页：支持 ASR / Vision / LLM 三端独立配置（Base URL、API Key、Model、Max Context、自定义单价），内置 OpenAI / OpenRouter / Groq / DeepSeek / 硅基流动 / Gemini 兼容端点一键预设与 **`Offline Fixture (零费用模拟模式)`** 开关。
- [x] 提供一键“测试连通性”按钮（仅发最轻请求并展示人话错误原因，如 Key 无效/Base URL 缺 `/v1`/模型不存在）。
- **Completion Criteria**：
  - 切换 `Offline Fixture` 模式可零网络、零费用跑通全流程；切换真实配置时 API Key 仅密文落盘。

### M2.4 四阶段原子 DAG 音画融合流水线（`:core-domain` + `:core-ai` + WorkManager）
- [x] 完善 `:core-domain` 核心规划与校验算法：
  - `TimeWindowedPromptBuilder`（$\pm 5$ 分钟视觉术语提取 + 上片尾句 + 硬控 `<= 180` tokens）；
  - `AdaptiveSummaryPlanner`（短/中录音 Single-Pass 直出；超长录音 12 分钟切块 + 90 秒文本 Overlap + 跨块照片上下文透传）；
  - `AnchorCitationValidator`（校验并修正 `[MM:SS]` 与 `[PHOTO#id]` 引用）。
- [x] 完善 `:core-ai` OpenAI 兼容实现（OkHttp + Kotlinx Serialization + 指数退避重试 + Whisper 静音幻觉过滤 + `verbose_json` 能力降级）与 `MockWebServer` 协议级单测。
- [x] 实现 `ProcessSessionWorker`（WorkManager `CoroutineWorker` + Foreground 进度通知）：
  - Stage 1 视觉解析并发池（上限 3），每完成 1 张立刻落库缓存；
  - Stage 2 ASR 并发池（上限 2），跳过 `hasSpeech == false` 与已完成切片，双声道模式执行本地能量差说话人归属；
  - Stage 3 自适应总结，保存为新的 `NoteDocument` 并允许后续切换场景模板直接仅重跑 Stage 3（零重复扣费）。
- **Completion Criteria**：
  - `.\gradlew.bat :core-domain:test :core-ai:test` 全绿（含 `MockWebServer` 模拟 429/500/超时重试、无时间戳 ASR 降级、引用防越界校验）。
  - 在 `Offline Fixture` 模式下完整跑通 Stage 1→2→3，并在中途取消后重启 Worker 验证已完成节点 100% 被跳过不重复执行。
