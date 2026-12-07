# AudFrame Android 架构与工程规范 (ARCHITECTURE.md)

本文件是 AudFrame 工程实现细节的 Single Source of Truth，涵盖模块拓扑、关键子系统机制与 Android 系统级边界对策。

---

## 1. Gradle 多模块拓扑与依赖方向

```text
                ┌─────────────────────────┐
                │          :app           │  Compose + Haze + Media3 + CameraX + WorkManager
                │  (Android Application)  │  ForegroundService + AudioRecord + MediaCodec + AppContainer
                └──────┬───────────┬──────┘
                       │           │
                       ▼           ▼
              ┌─────────────┐ ┌──────────┐
              │ :core-data  │ │ :core-ai │  (Pure JVM) OpenAI 兼容协议 + Fixture 离线模式
              │(Android Lib)│ └────┬─────┘
              └──────┬──────┘      │
                     │             │
                     ▼             ▼
              ┌───────────────────────────┐
              │       :core-domain        │  (Pure JVM) 零 Android 依赖！
              │  模型 / TimeMap / 算法 /   │  Prompt 窗 / 自适应总结 / 校验 / Markdown 导出
              │       成本估价 / 导出      │
              └───────────────────────────┘
```

### 强约束规则
- `:core-domain`：**严禁**引入任何 Android SDK、Room、OkHttp、Compose 依赖；仅依赖 Kotlin Stdlib + Coroutines + Kotlinx Serialization + JUnit5。
- `:core-ai`：**严禁**引入 Android SDK；仅依赖 `:core-domain` + OkHttp + Kotlinx Serialization + Coroutines。所有网络解析均可在本机用 `MockWebServer` 毫秒级单测。
- `:core-data`：负责 Room（搭载 `androidx.sqlite:sqlite-bundled`）、DataStore + Keystore、磁盘文件布局管理。
- `:app`：采用 **手动依赖注入 `AppContainer`**（不引 Hilt/Dagger），按 Feature 分包，每个页面遵循严格 MVI（`UiState`、`UiEvent`、`UiEffect`、`ViewModel`）。端侧离线 ASR 采用 `Sherpa-ONNX` + 按需下载 `SenseVoice-Small int8` 模型（不打入 APK），坚持零 FFmpeg、零 Whisper.cpp、零本地 LLM。

---

## 2. 音频防崩录制与双声道内核设计（Milestone 1 核心）

### 2.1 采集管线数据流
```text
AudioRecord (16kHz, 16-bit PCM, MONO or STEREO)
   │
   ├──► [主线程外独立高优线程] AudioCaptureEngine
   │       ├──► 1) 实时波形降采样 (30–60Hz UI StateFlow) + 双声道相关性检测（识别假立体声）
   │       ├──► 2) 双声道能量采样器 (每 100ms 写 2 个 Short: L_rms, R_rms 到能量轮廓文件)
   │       ├──► 3) Silero VAD (ONNX, 16kHz 512-sample frame)
   │       │         └─ 双声道时分别检测 L/R 帧，仅当双路均静音才认定为停顿
   │       └──► 4) MediaCodec (AAC-LC, 64kbps mono / 96kbps stereo)
   │                 └─ 输出帧自动加 7 字节 ADTS 头 → BufferedOutputStream 实时刷盘 (.aac)
   │
   └──► [切分边界触发] ChunkRolloverManager
           • 触发条件：切片达到软上限 (4 分钟) 且 Silero VAD 检测到 >= 600ms 静音停顿；
             或达到硬上限 (6 分钟) 强制无损切分；或用户暂停/停止。
           • 动作：无缝切换到新 chunk_N+1.aac；后台协程将已封闭的 chunk_N.aac
             剥离 ADTS 头并结合保存的 csd-0 封装为标准 chunk_N.m4a，读取精确 actualDurationMs
             写入 Room 的 AudioChunkEntity，随后删除旧 .aac 临时文件。
```

### 2.2 崩溃恢复机制（Crash Recovery）
- 录制期间每 **30 秒** 将当前活跃切片的元信息（`sessionId`、`chunkIndex`、`rawAacPath`、`sampleRate`、`channelCount`、`startSessionMs`）原子写入 `active_recording_checkpoint.json`（临时文件写完 rename）。
- App 启动时检查是否存在未闭环的 `RECORDING` 会话或残留 `.aac` 文件：
  1. 解析 `.aac` 首帧 7 字节 ADTS 头，提取 `profile / sampling_frequency_index / channel_configuration` 重建 `MediaFormat` 的 2 字节 `csd-0`（AudioSpecificConfig）。
  2. 逐帧校验 ADTS 同步字 `0xFFF`，丢弃末尾因断电/强杀截断的残帧，无损封包成标准 `.m4a`。
  3. 回填精确 `actualDurationMs` 并将状态标记为 `RECORDED`，用户重启 App 后零丢失看到已录内容。

### 2.3 前台保活与 Android 14/15 适配
- `RecordingForegroundService` 声明 `android:foregroundServiceType="microphone"`，严格在 Activity 处于前台可见状态时启动（满足 API 34+ 限制）。
- 持有 `PowerManager.PARTIAL_WAKE_LOCK`（带 6 小时安全超时，停止录制立即释放）确保熄屏 CPU 不休眠。
- 内置 **录制可靠性体检模块**：检查 `POST_NOTIFICATIONS`、`RECORD_AUDIO`、`PowerManager.isIgnoringBatteryOptimizations`，并为 MIUI/HyperOS、ColorOS、OriginOS、HarmonyOS 提供定向防杀引导文案。
- 监听 `AudioManager.registerAudioDeviceCallback` 支持 USB-C / 蓝牙 / 3.5mm 外接麦克风热插拔无缝提示与路由切换。

### 2.4 端侧离线 ASR（Sherpa-ONNX + 按需下载 SenseVoice-Small int8）
- 默认 ASR 引擎为 `LOCAL_SHERPA`（免费离线），用户可在设置中按需切换为 `CLOUD_BYOK`（云端 OpenAI 兼容 ASR API）。
- **零 APK 膨胀**：不将模型权重打入 APK `assets`，通过 `LocalAsrModelManager` 在 Wi-Fi 优先引导下按需下载 `model.int8.onnx` 与 `tokens.txt` 至应用私有目录 `filesDir/asr_models/sense-voice-int8`，支持双镜像回退、HTTP `Range` `.part` 断点续传与随时删除释放空间（删除前先关闭并释放 `LocalSherpaAsrClient` 底层识别器）。
- **轻量推理链路**：`LocalSherpaAsrClient` 复用原生 `MediaExtractor` + `MediaCodec` 将切片解码为 16 kHz 单声道 Float PCM，结合 `Silero VAD` + `VadUtteranceSegmenter` 切分短语音段后交给 `Sherpa-ONNX`（SenseVoice-Small int8）离线识别并清洗控制标签与幻觉；仍严格坚持零 FFmpeg、零 Whisper.cpp、零本地 LLM。
- **零费用估价与缺失拦截**：`LOCAL_SHERPA` 模式下 `ProcessSessionWorker` 与 `PreFlightEstimateUseCase` 将 ASR 费用记为 `$0.00`，Vision / LLM 仍按云端 BYOK 正常路由；若在 `LIVE_BYOK + LOCAL_SHERPA` 下尚未下载模型，发起转写或纪要生成时前置拦截并弹出 `AppFeedbackBottomSheet` 一键引导前往下载。

---

## 3. 单一权威时间轴 (`SessionTimeMap`) 与 Media3 跨切片播放

### 3.1 `SessionTimeMap`（位于 `:core-domain`）
- 维护按 `chunkIndex` 排序的切片列表：`chunk[i]` 覆盖区间 `[startSessionMs, startSessionMs + actualDurationMs)`。
- 提供两个纯函数（带二分查找与边界钳位）：
  - `toChunkPosition(sessionOffsetMs: Long): ChunkPosition(chunkIndex, localOffsetMs)`
  - `toSessionOffset(chunkIndex: Int, localOffsetMs: Long): Long`
- **绝对不依赖**推算时长，永远以封包后的 `actualDurationMs` 累加结果作为权威坐标，彻底消灭多切片 AAC priming delay 累积漂移。

### 3.2 Media3 (ExoPlayer) 联动播放器
- 使用 `ConcatenatingMediaSource2`（或按切片构建 `MediaItem` 列表）实现跨多 `.m4a` 文件的无缝无爆音连续播放。
- 播放器内部注入 ExoPlayer `DefaultAudioSink` 的跳过静音能力（`player.skipSilenceEnabled = true/false`）。
- 点逐字稿 / 纪要时间戳跳转时，应用可配置的回退缓冲（默认 `3000ms`）；点照片卡片播放键跳转时，默认应用 `12000ms` 回退缓冲以覆盖“先讲后拍”的讲解上下文。

---

## 4. 存储、加密与中文全文检索（`:core-data`）

### 4.1 磁盘文件规范布局（App 私有外部存储 `getExternalFilesDir("sessions")`）
```text
sessions/{sessionId}/
├── checkpoint.json                  # 录制期心跳（结束后删除）
├── chunks/
│   ├── chunk_0000.m4a
│   ├── chunk_0000.energy            # 可选：双声道 100ms RMS 能量简表
│   └── chunk_0001.m4a
└── photos/
    ├── photo_001420_a1b2.jpg        # 高清原图（本地查看与导出）
    └── photo_001420_a1b2_thumb.jpg  # 缩略图（时间轴与列表快速渲染）
```

### 4.2 Room + `androidx.sqlite:sqlite-bundled` + FTS5 `trigram`
- 在构建 `Room.databaseBuilder` 时显式挂载 `BundledSQLiteDriver()`（来自 `androidx.sqlite:sqlite-bundled`），确保 API 26–35 全机型使用同一份现代 SQLite 引擎。
- 定义虚拟全文检索表 `search_index_fts`：
  ```sql
  CREATE VIRTUAL TABLE search_index_fts USING fts5(
      session_id UNINDEXED,
      source_type UNINDEXED,   -- TITLE | TRANSCRIPT | VISION | NOTE | ANCHOR_NOTE
      target_id UNINDEXED,
      offset_ms UNINDEXED,
      content,
      tokenize = 'trigram'
  );
  ```
- **边界处理**：SQLite FTS5 `trigram` 对长度 `>= 3` 字符的查询走高速倒排索引；当用户输入 `1~2` 个字符（如“导数”、“公式”）时，仓储层自动平滑回退到带索引约束的 `LIKE '%keyword%'`，保证 1 个字也能搜到、3 个字以上毫秒级秒搜。

### 4.3 API Key 安全存储（DataStore + Android Keystore）
- 彻底弃用 `EncryptedSharedPreferences`。
- 使用 `AndroidKeyStore` 生成不可导出的 `AES/GCM/NoPadding` (256-bit) 主密钥（alias = `audframe_master_key_v1`）。
- 每个加密字段保存为 `Base64(12-byte IV || ciphertext || 16-byte GCM tag)` 存入 Jetpack Preferences DataStore。
- 若遇到极端 ROM 升级导致 Keystore 密钥失效（`AEADBadTagException` / `KeyPermanentlyInvalidatedException`），捕获异常、安全清空损坏密文并向 UI 发出明确提示引导重新填入 API Key，绝不闪退。

---

## 5. 视觉拍照与 Haze 毛玻璃性能红线

- **CameraX 内嵌抓拍**：拍照页作为覆盖层挂载在录制页面之上，不启动外部相机 Intent，不申请独占音频焦点，禁用系统快门音（`MediaActionSound` 不播放），拍照结果在 `Dispatchers.Default` 异步压缩生成缩略图并写入磁盘。
- **Haze 毛玻璃边界**：
  - 使用 `dev.chrisbanes.haze:haze` + `haze-materials`。
  - 顶层 `Scaffold` 内容区标记 `Modifier.hazeSource(hazeState)`，**仅**顶栏、底部悬浮胶囊导航栏、悬浮迷你播放器与 Modal Sheet 标记 `Modifier.hazeEffect(hazeState)`。
  - 严禁在 `LazyColumn` 的每个列表项上叠加 `hazeEffect`。
  - OLED 黑屏模式下关闭 `hazeEffect` 与声波 `Canvas` 帧调度，将录制期 GPU 占用降至接近 0%。
