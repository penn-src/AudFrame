# AGENTS.md — AudFrame Coding Agent 作战手册

本文件是驱动 AI 编程 Agent（如 GPT Coding Agent）在 `AudFrame` 仓库中协作的顶层规范。**开工前必读，每次改动必过门禁。**

## 1. 项目一句话定位
**AudFrame**（包名 `com.audframe.app`，Apache-2.0）：Android 原生、纯本地优先、纯云端 BYOK 的超长录音多模态 AI 纪要助手。核心壁垒是 **“拍照视觉对齐录音时间轴 + 视觉术语窗注入 ASR + 图文音三维溯源”**。

## 2. 按需查阅的权威文档（Context Pointers）
不要靠猜，遇到对应分支时立刻读取对应文档（每份文档是其领域的 Single Source of Truth）：
- **产品需求、数据模型、AI 流水线契约、场景预设、导出格式、UI/UX 交互** → 读 [SPEC.md](SPEC.md)
- **UI 视觉规范、Atmospheric Glass 材质栈、排版字阶、间距标尺与反塑料感纪律** → 读 [DESIGN.md](DESIGN.md)
- **Android 架构、多模块边界、音频编码/TimeMap/双声道门控、SQLite FTS5、Keystore、Haze 性能红线** → 读 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- **本机 JDK / Android SDK / Gradle 环境排查** → 读 [docs/ENV_SETUP.md](docs/ENV_SETUP.md)
- **当前阶段原子任务与验收标准**：
  - 音频采集、ADTS/M4A、Silero VAD、双声道分轨、前台保活与崩溃恢复 → 读 [docs/milestones/M1-audio-core.md](docs/milestones/M1-audio-core.md)
  - Room+FTS5、拍照打点、场景预设、WorkManager 断点续传 AI 流水线 → 读 [docs/milestones/M2-data-and-pipeline.md](docs/milestones/M2-data-and-pipeline.md)
  - Liquid Glass UI 精修、Media3 跨切片联动回放、Ask the Audio、全局搜索 → 读 [docs/milestones/M3-ui-playback-qa.md](docs/milestones/M3-ui-playback-qa.md)
  - 成本估价与账单、Markdown+assets 导出、删音保文、外部导入、发版打磨 → 读 [docs/milestones/M4-polish-release.md](docs/milestones/M4-polish-release.md)

## 3. 架构硬边界（不可妥协）
1. **保持轻量依赖栈**：音频编码使用原生 `AudioRecord` + `MediaCodec` + `MediaMuxer`，端侧人声检测仅用 `Silero VAD (~2MB ONNX)`，端侧离线 ASR 采用 `Sherpa-ONNX` + 按需下载 `SenseVoice-Small int8` 模型（不打入 APK，存放于私有目录，支持断点续传与手动删除释放空间），依赖注入使用 `AppContainer` 手动构造；坚持零 FFmpeg、零 Whisper.cpp、零本地 LLM、零 Hilt/Dagger。
2. **保护 API 密钥安全**：使用 Jetpack DataStore + Android Keystore（AES-256-GCM）存储密钥；不要使用已废弃的 `EncryptedSharedPreferences`，严禁在日志、崩溃堆栈、单元测试快照或导出文件中打印明文 API Key。
3. **单一权威时间轴**：全局锚点（照片、打点、逐字稿、纪要引用）全部锚定在连续录制坐标系 `sessionOffsetMs`。本地音频切片保持时间连续，静音跳过仅在 ASR 上传阶段与播放期（ExoPlayer `SilenceSkippingAudioProcessor`）执行。
4. **纯 JVM 领域层隔离**：`:core-domain` 与 `:core-ai` 必须零 Android Framework 依赖（不得 `import android.*`），确保所有算法、状态机、Prompt 构造、TimeMap、Markdown 导出可在 2 秒内通过纯 JVM 单元测试验证。
5. **零费用默认开发模式**：开发 UI、联调数据库、运行自动化测试时，一律走 `:core-ai` 内的 `FixtureAiClients`（离线录像带模式）。**严禁在自动化测试或日常编码验证中请求真实付费 API**，真实 API 仅由用户在显式联调时手动开启。
6. **步骤级断点续传与幂等**：照片视觉解析、切片 ASR 转写、纪要生成必须原子落库缓存；切换场景模板或更换 LLM 重生成纪要时，100% 复用已落库的视觉与逐字稿数据。
7. **中文全文检索**：Room 数据库统一通过 `androidx.sqlite:sqlite-bundled` 驱动，FTS5 表使用 `tokenize='trigram'`，确保 `minSdk = 26` 全机型中文子串检索一致。
8. **毛玻璃性能约束**：`dev.chrisbanes.haze` 仅应用于悬浮顶栏、底部胶囊导航栏、迷你播放器与弹窗/抽屉；严禁对长列表主体或高帧率波形做全屏实时模糊；OLED 黑屏防误触模式下完全暂停模糊与波形动画重绘。

## 4. 标准工作循环（Tight Loop）
执行每一个 Milestone 子任务时，严格按以下顺序推进：
1. **读任务与真相源**：读取对应 `docs/milestones/M*.md` 中当前任务的输入、约束与 **Completion Criteria**，对照 `SPEC.md` / `docs/ARCHITECTURE.md` 确认模型与接口契约。
2. **先写纯逻辑单测（Red → Green）**：涉及时间轴、VAD 切分、双声道归属、Prompt 窗、Map-Reduce、引用校验、成本计算、Markdown 导出、JSON 解析的变更，先在 `:core-domain` 或 `:core-ai` 补齐确定性单元测试。
3. **增量实现，严控改动半径**：按任务清单逐项实现，不顺手重构无关模块；保持 MVI 单向数据流（`UiState` / `UiEvent` / `UiEffect`）。
4. **验证门禁（每次提交前必须全绿）**：
   - 纯 JVM 核心快测（几秒内完成）：
     ```powershell
     .\gradlew.bat :core-domain:test :core-ai:test
     ```
   - 完整单测 + Debug APK 编译检查：
     ```powershell
     .\gradlew.bat testDebugUnitTest assembleDebug
     ```
5. **回写状态**：仅在全部 Completion Criteria 被实测验证通过后，才勾选对应 Milestone 文档中的复选框，并用清晰简短的 Conventional Commits 风格提交（如 `feat(audio): add ADTS header parser for crash recovery`）。

## 5. 代码与提交规范
- **语言**：代码标识符、KDoc、测试名使用清晰英文；面向用户的 UI 文案抽离至 `res/values/strings.xml`（默认简体中文，并同步预留英文字符串结构）。
- **Kotlin 风格**：遵循官方 Kotlin Coding Conventions；使用 `kotlinx.serialization` 处理 JSON；协程取消协作良好（禁止吞掉 `CancellationException`）；公开 API 拒绝使用 `!!` 和裸 `GlobalScope`。
- **错误处理**：所有网络与硬件 I/O 返回显式密封结果（`Result` / `sealed interface`），区分可重试错误（429 / 5xx / 网络超时）与不可重试错误（401 / 403 / 400），UI 展示人话提示与明确恢复动作。
