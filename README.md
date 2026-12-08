<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp" width="96" height="96" alt="AudFrame App Icon" />

# AudFrame

**Android 原生 · 本地优先 · 端侧免费离线转写 + BYOK 多模态 AI 音频知识库**

*拍照视觉对齐录音时间轴 · 视觉术语增强转写 · 图文音三维溯源*

<p>
  <strong>简体中文</strong> &nbsp;|&nbsp; <a href="README_EN.md">English</a>
</p>

<p>
  <a href="https://github.com/penn-src/AudFrame/releases"><img src="https://img.shields.io/badge/Version-v1.0.1-0A6BE8?style=flat-square" alt="Version" /></a>
  <a href="https://github.com/penn-src/AudFrame/releases"><img src="https://img.shields.io/badge/Download-GitHub_Releases-0A6BE8?style=flat-square&logo=github&logoColor=white" alt="Download APK" /></a>
  <img src="https://img.shields.io/badge/License-Apache_2.0-22C55E?style=flat-square" alt="License" />
  <img src="https://img.shields.io/badge/Platform-Android_8.0+_(API_26--35)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Platform" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/UI-Jetpack_Compose_+_Liquid_Glass-4285F4?style=flat-square" alt="Compose" />
</p>

</div>

---

## ✨ 为什么做 AudFrame？

在课堂听讲、一对一家教、深度访谈和长会议中，传统录音笔只能留下枯燥的纯文字流水账——**PPT 翻页了、板书擦掉了、黑板上的公式和错题步骤全没了**，事后回听几个小时录音无从下手。

**AudFrame** 是一款纯本地优先、开源、无订阅绑定的 Android 多模态 AI 录音纪要助手：

- 📸 **拍照视觉对齐时间轴**：录音过程中一键静默抓拍（或音量键盲拍）PPT、黑板推导、手写错题与白板，所有照片与打点精准锚定到连续录制时间轴 `sessionOffsetMs`。
- 🧠 **视觉术语窗反向增强 ASR**：先由视觉模型提取照片中的标题、公式、错因与专有名词，再按 ±5 分钟时间窗动态注入语音转写提示词，大幅降低专业词汇与人名误识别。
- 🔗 **图文音三维溯源回放**：AI 纪要内嵌可点击的 `▶ MM:SS` 时间跳转胶囊与照片卡片；点击时间戳自动预回退 **3 秒** 回听原声，点击照片自动跳至拍照 **前 12 秒** 还原讲解上下文；`问录音 (Ask the Audio)` 同样强制附带可点击证据溯源。
- 🎙️ **端侧免费离线语音转文字（默认开启）**：集成 `Sherpa-ONNX` 原生推理，支持按需下载 `SenseVoice-Small int8`（约 226 MB，中/英/粤/日/韩自带标点，HTTP Range 断点续传，不打入 APK，可随时一键删除释放空间）；同时可自由切换至云端 BYOK ASR。
- 🔑 **纯粹 BYOK + 云端实时拉取模型**：无厂商锁定、无中间服务器。内置 **DeepSeek、Kimi（月之暗面）、GLM（智谱 AI）、OpenAI、Gemini、硅基流动、AiHubMix、OpenRouter、Groq** 与自定义 OpenAI 兼容端点，支持零费用调用 `GET /models` 直接获取最新可用模型列表；支持自由创建/编辑**自定义场景模板**。
- 🛡️ **4 小时超长录音防崩内核**：原生 `AudioRecord` + 硬件 `MediaCodec`（AAC-LC + ADTS 实时落盘）+ 统一 `Sherpa-ONNX` Silero VAD 停顿切分 + 外接双声道麦克风真伪立体声检测与左右声道说话人归属 + 前台服务保活 + OLED 纯黑防误触护屏 + 强杀断点恢复。
- 📦 **100% 本地数据主权**：基于 `androidx.sqlite:sqlite-bundled` + FTS5 `trigram` 全机型毫秒级中文子串全局检索；支持导入外部音频与 EXIF 时间对齐相册照片；支持**删音保文**释放 95%+ 空间；一键导出 Obsidian / Typora 友好的标准 `Markdown + assets/` 目录或 `.zip` 分享包。

---

## 📱 真机界面预览

> 基于白玉 **Liquid Glass** 视觉体系：纯净浅灰白分组画布 + 镜面高光白玉浮雕卡片 + 实时毛玻璃悬浮导航栏 + 无回弹物理弹簧过渡动画（同时支持深色模式）。

<div align="center">

| 录制工作台（空闲态） | 录制中与一键拍照打点 | 录音库与快速管理 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/01_record_idle.png" width="240" alt="录制工作台" /> | <img src="docs/screenshots/02_recording_active.png" width="240" alt="录制控制与一键拍照打点" /> | <img src="docs/screenshots/03_library.png" width="240" alt="录音库" /> |
| 固定高度波形舞台 · 下拉场景模板 · 单/双声道切换 | 0px 跳动弹簧过渡 · 拍照/打点一体操作台 · 音量键盲拍 | 导入音频 · 一键清空 · 旋转刷新 · AI 自动命名 |

| AI 结构化纪要与溯源 | 离线转写与极简 BYOK 配置 | 9 大主流 AI 服务商 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/04_ai_note_detail.png" width="240" alt="AI 纪要详情" /> | <img src="docs/screenshots/05_api_offline_asr.png" width="240" alt="离线转写与 BYOK 配置" /> | <img src="docs/screenshots/06_providers.png" width="240" alt="服务商列表" /> |
| 动态信息密度自适应 · GFM 表格/引用/LaTeX · 点击时间回听 | 默认免费离线 ASR · 无框输入槽 · 分端独立配置 | 内置开源官方品牌图标 · 一键套用预设或自定义网关 |

</div>

---

## 🏗️ 系统架构与 AI 流水线

### 1. 多模块清晰分层（零 Hilt / 零 FFmpeg / 零本地 LLM）

```mermaid
flowchart TB
    APP[":app (Android Application)<br/>Jetpack Compose · Haze · Media3 · CameraX · WorkManager · Sherpa-ONNX"]
    DATA[":core-data (Android Library)<br/>Room · Bundled SQLite FTS5 · DataStore · Android Keystore AES-256-GCM"]
    AI[":core-ai (Pure JVM)<br/>OpenAI Compat Clients · Live /models Discovery · Offline Fixture"]
    DOMAIN[":core-domain (Pure JVM)<br/>SessionTimeMap · VAD Segmenter · Prompt Builder · Markdown Parser · Exporter"]

    APP --> DATA
    APP --> AI
    APP --> DOMAIN
    DATA --> DOMAIN
    AI --> DOMAIN
```

- **纯 JVM 领域隔离**：`:core-domain` 与 `:core-ai` 严格禁止 `import android.*`，核心时间轴算法、VAD 语音切分、双声道说话人归属、Prompt 构造、引用防越界校验与 Markdown 解析/导出可在数秒内通过纯 JVM 单元测试验证。
- **单一原生推理底座**：Silero VAD 人声检测与 SenseVoice-Small 离线转写统一复用 `Sherpa-ONNX` 内置的单一 `libonnxruntime.so`，零 native 符号冲突、零 FFmpeg 体积膨胀。

### 2. 断点续传多模态 AI 流水线（`WorkManager` + Room 事务）

```mermaid
flowchart LR
    S1["Stage 1: 视觉预解析 (并发 ≤ 3)<br/>缩图 1600px → 提取文本 / LaTeX / 专业术语"]
    S2["Stage 2: 语音转文字<br/>默认端侧免费 SenseVoice-Small<br/>或云端 ASR (注入 ±5min 视觉术语窗)"]
    S3["Stage 3: 自适应音画融合纪要<br/>短录音极简摘要 / 长录音 12min Rolling Map-Reduce<br/>引用校验 + AI 自动命名 + FTS5 索引"]

    S1 --> S2 --> S3
```

- **步骤级原子缓存与零重复扣费**：每张照片解析、每个切片转写、每版纪要结果均原子落库；切换场景模板（内置或自定义）或更换 LLM 模型重新生成纪要时，**100% 复用已落库的逐字稿与照片解析结果**。
- **智能精炼与防错机制**：无照片时自动省略一切照片提示，杜绝 `[PHOTO#...]` 占位符裸露；短录音自动进入极简模式不凑八股文；本地 `AnchorCitationValidator` 校验每一处时间戳与照片引用，彻底杜绝幻觉越界。

---

## 🚀 下载安装与 BYOK 配置

### 📦 获取安装包（APK 下载）
前往 **[GitHub Releases](https://github.com/penn-src/AudFrame/releases)** 下载最新版签名安装包（`Android 8.0+` / `API 26–35`）：

- 🔗 官方下载地址：https://github.com/penn-src/AudFrame/releases

### 方式一：零配置开箱体验（免费离线转写 + 离线模拟模式）
1. 安装 APK 后，进入 **设置 → API 接入与模式**，在「语音转文字」卡片点击下载免费离线模型 `SenseVoice-Small`（约 226 MB，支持断点续传）；
2. 若暂不配置云端 LLM Key，可在下方 **高级设置** 中开启 `Offline Fixture（零费用模拟模式）`，完整体验录制、拍照打点、离线转写、纪要排版、问答与导出流程。

### 方式二：3 步接入云端 AI（Live BYOK）
1. 进入 **设置 → API 接入与模式 → 更换**，选择任意主流厂商或「自定义 OpenAI 兼容」；
2. 粘贴你的 `API Key`（使用 **Android Keystore AES-256-GCM** 硬件主密钥加密存储于 DataStore，绝不明文打印或导出）；
3. 点击 **从云端获取模型**（通过 `GET /models` 零费用拉取当前可用模型列表）选中想用的模型，点击 **保存配置** 即可开始生成 AI 纪要与跨场问答。

| 内置服务商 | Base URL | 支持能力 | 模型获取方式 |
| :--- | :--- | :--- | :--- |
| **DeepSeek** | `https://api.deepseek.com/v1` | LLM | 云端 `GET /models` / 手动添加 |
| **Kimi（月之暗面）** | `https://api.moonshot.cn/v1` | Vision · LLM | 云端 `GET /models` / 手动添加 |
| **GLM（智谱 AI）** | `https://open.bigmodel.cn/api/paas/v4` | Vision · LLM | 云端 `GET /models` / 手动添加 |
| **OpenAI** | `https://api.openai.com/v1` | ASR · Vision · LLM | 云端 `GET /models` / 手动添加 |
| **Google Gemini** | `https://generativelanguage.googleapis.com/v1beta/openai` | Vision · LLM | 云端 `GET /models` / 手动添加 |
| **硅基流动（SiliconFlow）** | `https://api.siliconflow.cn/v1` | ASR · Vision · LLM | 云端 `GET /models` / 手动添加 |
| **AiHubMix** | `https://aihubmix.com/v1` | ASR · Vision · LLM | 云端 `GET /models` / 手动添加 |
| **OpenRouter** | `https://openrouter.ai/api/v1` | Vision · LLM | 云端 `GET /models` / 手动添加 |
| **Groq** | `https://api.groq.com/openai/v1` | ASR · LLM | 云端 `GET /models` / 手动添加 |
| **自定义 OpenAI 兼容** | 任意自建网关（NewAPI / OneAPI / LiteLLM / Ollama） | ASR · Vision · LLM | 云端 `GET /models` / 手动添加 |

> 高级用户可在 **高级设置** 中开启「分端独立配置」，分别指定不同的 ASR、Vision 与 LLM 服务商。

---

## 🛠️ 本地构建与测试

**环境要求**：JDK 17+、Android SDK（`compileSdk = 35`、`build-tools;35.0.0`），详见 [docs/ENV_SETUP.md](docs/ENV_SETUP.md)。

```powershell
# 1. 纯 JVM 核心领域与 AI 协议快测（秒级完成，无需真机，零网络费用）
.\gradlew.bat :core-domain:test :core-ai:test

# 2. 全工程单元测试 + Debug APK 构建
.\gradlew.bat testDebugUnitTest assembleDebug

# 3. Release R8 混淆与资源压缩构建（产物位于 app/build/outputs/apk/release/）
.\gradlew.bat assembleRelease
```

---

## 🙏 第三方开源致谢

**AudFrame** 离不开以下优秀开源项目的支持（详细模型归属与校验信息见 [`MODEL_ATTRIBUTION.md`](app/src/main/assets/models/MODEL_ATTRIBUTION.md)）：

- **[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx)**（Apache-2.0）：提供 Android 端统一离线语音识别与 VAD 原生推理引擎。
- **[SenseVoice-Small](https://github.com/FunAudioLLM/SenseVoice)**（Apache-2.0，由 k2-fsa 导出 int8 ONNX 模型）：按需下载的免费多语种离线语音转文字模型。
- **[Silero VAD v5.1.2](https://github.com/snakers4/silero-vad)**（MIT License）：内嵌 ~2.22 MiB ONNX 模型，驱动 16 kHz 端侧人声检测与停顿切分。
- **[@lobehub/icons](https://github.com/lobehub/lobe-icons)**（MIT License）：提供主流 AI 服务商的官方品牌图标资源。
- **[Haze](https://github.com/chrisbanes/haze)**（Apache-2.0）：驱动悬浮顶栏、底部胶囊导航栏与迷你播放器的实时 Liquid Glass 模糊效果。
- **AndroidX & Jetpack**（Apache-2.0）：Jetpack Compose (Material 3)、Room + `androidx.sqlite:sqlite-bundled`（统一 FTS5 `trigram` 中文检索）、Media3 (ExoPlayer / MediaSession)、CameraX、WorkManager、DataStore。
- **OkHttp & Kotlinx Serialization / Coroutines**（Apache-2.0）：网络协议、JSON 序列化与结构化并发。

---

## 📚 项目文档导航

- 🎨 UI 视觉与材质规范：[DESIGN.md](DESIGN.md)
- 📐 产品规格与数据契约：[SPEC.md](SPEC.md)
- 🧱 Android 架构设计：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 🤝 贡献指南：[CONTRIBUTING.md](CONTRIBUTING.md)
- 🤖 AI Coding Agent 工程门禁规范：[AGENTS.md](AGENTS.md)

## 📄 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。欢迎提交 Issue 与 Pull Request！
