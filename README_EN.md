<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp" width="96" height="96" alt="AudFrame App Icon" />

# AudFrame

**Local-First, Open-Source Multimodal AI Voice Notes for Android**

*Visual Timeline Alignment · On-Device Free Offline ASR · Vision-Boosted Transcription · 3D Audio-Photo-Note Traceability*

<p>
  <a href="README.md">简体中文</a> &nbsp;|&nbsp; <strong>English</strong>
</p>

<p>
  <a href="https://github.com/penn-src/AudFrame/releases"><img src="https://img.shields.io/badge/Version-v1.0.0-0A6BE8?style=flat-square" alt="Version" /></a>
  <a href="https://github.com/penn-src/AudFrame/releases"><img src="https://img.shields.io/badge/Download-GitHub_Releases-0A6BE8?style=flat-square&logo=github&logoColor=white" alt="Download APK" /></a>
  <img src="https://img.shields.io/badge/License-Apache_2.0-22C55E?style=flat-square" alt="License" />
  <img src="https://img.shields.io/badge/Platform-Android_8.0+_(API_26--35)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Platform" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/UI-Jetpack_Compose_+_Liquid_Glass-4285F4?style=flat-square" alt="Compose" />
</p>

</div>

---

## ✨ Why AudFrame?

During multi-hour lectures, tutoring sessions, interviews, and meetings, traditional voice recorders only produce flat walls of text — **slides move on, whiteboards get erased, and handwritten math derivations vanish**.

**AudFrame** is a native Android, 100% local-first, subscription-free multimodal AI audio workspace designed around visual-audio alignment:

- 📸 **Visual Timeline Alignment**: Silently snap slides, blackboards, handwritten problems, or notes during recording via embedded CameraX (or volume-key blind shutter). Every photo and bookmark is anchored onto a single authoritative continuous timeline (`sessionOffsetMs`).
- 🧠 **Vision-Window Prompt Injection**: Cloud Vision models extract headings, LaTeX formulas, error diagnoses, and domain terms from captured photos, dynamically injecting ±5 minute contextual vocabularies into ASR prompts for markedly higher technical accuracy.
- 🔗 **3D Traceability (Note ↔ Photo ↔ Audio)**: Generated Markdown notes include clickable `▶ MM:SS` timestamp capsules and inline photo cards. Tapping a timestamp seeks **3 seconds earlier** for smooth context; tapping a photo jumps **12 seconds before** capture; **Ask the Audio** Q&A answers also cite clickable evidence.
- 🎙️ **Free On-Device Offline ASR (Default)**: Powered by native `Sherpa-ONNX` with on-demand download of `SenseVoice-Small int8` (~226 MB; supports Chinese, English, Cantonese, Japanese & Korean with punctuation, HTTP Range resumable download, not bundled in the APK, and removable anytime to reclaim storage). Cloud BYOK ASR remains one tap away.
- 🔑 **True BYOK & Live `/models` Discovery**: Zero vendor lock-in and zero proxy backend. Built-in presets for **DeepSeek, Kimi (Moonshot), GLM (Zhipu AI), OpenAI, Google Gemini, SiliconFlow, AiHubMix, OpenRouter, Groq**, plus any custom OpenAI-compatible gateway. Fetch live models directly via `GET /models` with zero inference cost, and create/edit **custom scene templates** freely.
- 🛡️ **Crash-Safe 4-Hour Recording Engine**: Native `AudioRecord` + hardware `MediaCodec` (AAC-LC with continuous ADTS flushing) + unified `Sherpa-ONNX` Silero VAD segmentation + external stereo mic true/fake stereo health detection & L/R energy speaker diarization + foreground service keep-alive + pure-black OLED pocket shield + crash recovery.
- 📦 **Full Local Ownership & Open Export**: Full-text CJK substring search via `androidx.sqlite:sqlite-bundled` FTS5 (`trigram`) across API 26–35; SAF external audio & EXIF-aligned photo import; **archive-audio-only** cleanup reclaiming 95%+ storage while keeping transcripts, photos, notes, and search intact; one-tap export to Obsidian/Typora-ready `Markdown + assets/` folders or `.zip` packages.

---

## 📱 App Screenshots

> Crafted with a white porcelain **Liquid Glass** design system: pure neutral grouped canvas, specular-highlighted translucent cards, real-time frosted glass floating navigation bars, and zero-bounce spring motion (with full Dark Mode support).

<div align="center">

| Recording Stage (Idle) | Active Capture & Quick Anchors | Recording Library |
| :---: | :---: | :---: |
| <img src="docs/screenshots/01_record_idle.png" width="240" alt="Recording Stage" /> | <img src="docs/screenshots/02_recording_active.png" width="240" alt="Active Recording Controls" /> | <img src="docs/screenshots/03_library.png" width="240" alt="Recording Library" /> |
| Fixed-height waveform stage · Scene picker · Mono/Stereo toggle | Zero-jump spring transition · Photo & bookmark tiles · Blind shutter | Audio import · Bulk clear · Spin refresh · AI auto-titling |

| Structured AI Note & Traceability | Offline ASR & Streamlined BYOK | 9 Built-In AI Providers |
| :---: | :---: | :---: |
| <img src="docs/screenshots/04_ai_note_detail.png" width="240" alt="AI Note Detail" /> | <img src="docs/screenshots/05_api_offline_asr.png" width="240" alt="Offline ASR & BYOK Setup" /> | <img src="docs/screenshots/06_providers.png" width="240" alt="AI Providers" /> |
| Adaptive conciseness · GFM tables/quotes/LaTeX · Clickable seek pills | Free on-device ASR · Borderless key field · Role-independent setup | Official open-source brand icons · One-tap presets & custom gateways |

</div>

---

## 🏗️ Architecture & AI Pipeline

### 1. Clean 4-Module Gradle Topology (Zero Hilt · Zero FFmpeg · Zero Local LLM)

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

- **Pure-JVM Domain Isolation**: `:core-domain` and `:core-ai` strictly forbid `import android.*`, allowing timeline math, VAD segmentation, dual-channel diarization, prompt assembly, citation validation, and Markdown parsing/export to run deterministic JVM unit tests in seconds.
- **Unified Native Inference Runtime**: Both Silero VAD and SenseVoice-Small offline ASR share the single `libonnxruntime.so` inside `Sherpa-ONNX` — zero native symbol conflicts and zero FFmpeg binary bloat.

### 2. Step-Level Resumable AI Pipeline (`WorkManager` + Room Transactions)

```mermaid
flowchart LR
    S1["Stage 1: Vision Pre-Pass (≤ 3 concurrent)<br/>Resize 1600px → Extract text / LaTeX / domain terms"]
    S2["Stage 2: Speech-to-Text (ASR)<br/>Default free on-device SenseVoice-Small<br/>or Cloud ASR with ±5min visual term window"]
    S3["Stage 3: Adaptive Multimodal Summary<br/>Concise mode for short clips / 12min Rolling Map-Reduce<br/>Local citation validation + AI auto-title + FTS5 index"]

    S1 --> S2 --> S3
```

- **Idempotent Caching & Zero Double-Billing**: Every completed photo analysis, audio chunk transcript, and note version commits atomically to Room. Switching scene templates (built-in or custom) or regenerating with a new LLM **100% reuses cached transcripts and vision results**.
- **Adaptive Density & Citation Safety**: Photo instructions are omitted automatically when no photos exist; short recordings produce concise 1–3 sentence summaries without boilerplate; `AnchorCitationValidator` verifies every timestamp and photo link locally and strips hallucinated placeholders.

---

## 🚀 Download & BYOK Setup

### 📦 Download APK
Get the latest signed Android APK (`Android 8.0+` / `API 26–35`) directly from **[GitHub Releases](https://github.com/penn-src/AudFrame/releases)**:

- 🔗 Release Page: https://github.com/penn-src/AudFrame/releases

### Option 1: Free Out-of-the-Box Experience (Offline ASR + Offline Fixture)
1. Open **Settings → API & Mode** and download the free on-device `SenseVoice-Small` ASR model (~226 MB, resumable).
2. To explore the full app without an API key, toggle **Offline Fixture** inside **Advanced Settings** to test recording, photo anchoring, offline transcription, note layouts, Q&A, and Markdown export at zero cost.

### Option 2: 3-Step Cloud AI Setup (Live BYOK)
1. Go to **Settings → API & Mode → Change** and pick any provider (or **Custom OpenAI-Compatible**).
2. Paste your `API Key` — encrypted on-device with a non-exportable **Android Keystore AES-256-GCM** master key and stored in Jetpack DataStore (never logged or exported).
3. Tap **Fetch Models** (`GET /models`, zero inference fee) to pick any currently available model, then tap **Save**.

| Built-In Provider | Base URL | Capabilities | Model Selection |
| :--- | :--- | :--- | :--- |
| **DeepSeek** | `https://api.deepseek.com/v1` | LLM | Live `GET /models` / Manual |
| **Kimi (Moonshot)** | `https://api.moonshot.cn/v1` | Vision · LLM | Live `GET /models` / Manual |
| **GLM (Zhipu AI)** | `https://open.bigmodel.cn/api/paas/v4` | Vision · LLM | Live `GET /models` / Manual |
| **OpenAI** | `https://api.openai.com/v1` | ASR · Vision · LLM | Live `GET /models` / Manual |
| **Google Gemini** | `https://generativelanguage.googleapis.com/v1beta/openai` | Vision · LLM | Live `GET /models` / Manual |
| **SiliconFlow** | `https://api.siliconflow.cn/v1` | ASR · Vision · LLM | Live `GET /models` / Manual |
| **AiHubMix** | `https://aihubmix.com/v1` | ASR · Vision · LLM | Live `GET /models` / Manual |
| **OpenRouter** | `https://openrouter.ai/api/v1` | Vision · LLM | Live `GET /models` / Manual |
| **Groq** | `https://api.groq.com/openai/v1` | ASR · LLM | Live `GET /models` / Manual |
| **Custom OpenAI-Compatible** | Any self-hosted gateway (NewAPI / OneAPI / LiteLLM / Ollama) | ASR · Vision · LLM | Live `GET /models` / Manual |

> Power users can expand **Advanced Settings** to configure independent providers/endpoints for ASR, Vision, and LLM separately.

---

## 🛠️ Build & Test Locally

**Requirements**: JDK 17+, Android SDK (`compileSdk = 35`, `build-tools;35.0.0`). See [docs/ENV_SETUP.md](docs/ENV_SETUP.md) for environment troubleshooting.

```powershell
# 1. Fast pure-JVM domain & AI protocol unit tests (seconds, no Android device, zero API cost)
.\gradlew.bat :core-domain:test :core-ai:test

# 2. Full unit test suite + Debug APK build
.\gradlew.bat testDebugUnitTest assembleDebug

# 3. Release APK with R8 minification & resource shrinking (app/build/outputs/apk/release/)
.\gradlew.bat assembleRelease
```

---

## 🙏 Open-Source Attributions

**AudFrame** stands on the shoulders of these open-source projects (see [`MODEL_ATTRIBUTION.md`](app/src/main/assets/models/MODEL_ATTRIBUTION.md) for model checksums and tensor metadata):

- **[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx)** (Apache-2.0): Unified native on-device ASR & VAD inference runtime for Android.
- **[SenseVoice-Small](https://github.com/FunAudioLLM/SenseVoice)** (Apache-2.0, int8 ONNX export by k2-fsa): On-demand multilingual offline speech recognition model.
- **[Silero VAD v5.1.2](https://github.com/snakers4/silero-vad)** (MIT License): Embedded ~2.22 MiB ONNX model for 16 kHz voice activity detection and pause-aware chunking.
- **[@lobehub/icons](https://github.com/lobehub/lobe-icons)** (MIT License): Official brand icons for AI service providers.
- **[Haze](https://github.com/chrisbanes/haze)** (Apache-2.0): Real-time Liquid Glass blur for floating top bars, navigation capsules, and mini player.
- **AndroidX & Jetpack** (Apache-2.0): Jetpack Compose (Material 3), Room + `androidx.sqlite:sqlite-bundled` (consistent FTS5 `trigram` CJK search), Media3 (ExoPlayer / MediaSession), CameraX, WorkManager, DataStore.
- **OkHttp & Kotlinx Serialization / Coroutines** (Apache-2.0): HTTP transport, JSON serialization, and structured concurrency.

---

## 📚 Documentation

- 🎨 Visual Design System: [DESIGN.md](DESIGN.md)
- 📐 Product & Pipeline Specification: [SPEC.md](SPEC.md)
- 🧱 Android Architecture Guide: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 🤝 Contributing Guide: [CONTRIBUTING.md](CONTRIBUTING.md)
- 🤖 Coding Agent Playbook: [AGENTS.md](AGENTS.md)

## 📄 License

Licensed under the [Apache License 2.0](LICENSE). Issues and Pull Requests are welcome!
