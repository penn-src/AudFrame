# Milestone 1：音频防崩采集、Silero VAD 切分与崩溃恢复内核

> **目标**：打通 4 小时超长录音的工业级底层引擎（原生 `AudioRecord` + 硬件 `MediaCodec` + ADTS 刷盘转 `.m4a` + Silero VAD 无损停顿切分 + 外接麦双声道能量归属 + 前台保活 + 强杀恢复），并用一个极简调试录制页真机验证连续稳定性。
> **阅读前先核对**：`docs/ARCHITECTURE.md` 第 2–3 节、`SPEC.md` 第 3.1–3.2 节。

---

## 任务拆解与完成标准（Completion Criteria）

### M1.1 权威时间轴与音频纯逻辑算法（`:core-domain`）
- [x] 实现并完善 `SessionTimeMap`（支持全局 `sessionOffsetMs` 与 `(chunkIndex, localOffsetMs)` 双向 O(log N) 换算、边界钳位与空切片防护）。
- [x] 实现 `VadSplitPolicy` 状态机：输入逐帧 VAD 语音概率与累计时长，支持软上限（默认 4 分钟 + 600ms 连续静音触发切分）与硬上限（6 分钟强制切分），并正确判定切片的 `hasSpeech` 标记。
- [x] 实现 `DualChannelSpeakerAssigner`：
  - 基于滑动相关性/能量差检测“假立体声外接麦”（左右声道高度同源时自动标记为 Mono 降级提示）；
  - 根据区间内每 100ms 的 `(leftRms, rightRms)` 轮廓与门限（默认 `3dB`）输出主讲声道归属。
- **Completion Criteria**：
  - `.\gradlew.bat :core-domain:test` 全绿，覆盖边界用例：跨 40+ 切片跳转、含纯静音切片、双声道互串压制、假立体声识别。

### M1.2 ADTS 流实时刷盘与 `.aac → .m4a` 无损封包器（`:app` / 音频引擎包）
- [x] 实现 `AdtsHeaderCodec`（纯 JVM 可测工具类）：生成 7 字节 ADTS 头、解析 ADTS 头重建 `csd-0`（AudioSpecificConfig）、逐帧扫描同步字 `0xFFF` 并安全丢弃末尾被强杀截断的残帧。
- [x] 实现 `HardwareAacChunkWriter`：通过 `MediaCodec` (`audio/mp4a-latm`, AAC-LC, 16kHz, 64kbps mono / 96kbps stereo) 编码 PCM，实时写入带 ADTS 头的 `.aac` 文件并定期 flush。
- [x] 实现 `AacToM4aRemuxer`：在切片切换或恢复时剥离 ADTS 头、通过 `MediaMuxer` 封装为标准 `.m4a`，用 `MediaExtractor` 读取真实 `actualDurationMs` 后再删除临时 `.aac`。
- **Completion Criteria**：
  - `AdtsHeaderCodecTest` 单元测试覆盖单/双声道、损坏尾部截断恢复、多帧扫描。
  - 生成的 `.m4a` 可被 Android `MediaExtractor` 和 Media3 正常解析时长并播放无爆音。

### M1.3 Silero VAD (ONNX) 端侧集成与双声道能量轮廓记录
- [x] 集成 `com.microsoft.onnxruntime:onnxruntime-android` 与内置 `silero_vad.onnx`（~2MB，放入 `app/src/main/assets/models/`，记录来源版本与 MIT 声明）。
- [x] 实现 `SileroVadDetector`：支持 16kHz 512-sample 帧推理、隐藏状态 `h/c` 跨帧维护；双声道模式下双路独立推理，仅当双路同时静音才判定静音。
- [x] 实现 `ChannelEnergyRecorder`：双声道模式下每 100ms 写入 4 字节 `(leftRmsShort, rightRmsShort)` 到 `chunk_xxxx.energy`。
- **Completion Criteria**：
  - 单测验证 Silero VAD 包装逻辑与能量轮廓文件读写对齐；真机 10 分钟录制 CPU 额外占用可控、无 GC 抖动（单测已完成，真机 10 分钟 CPU/GC 验证留待 M1.5 真机闭环验证）。

### M1.4 前台保活服务、外接麦路由、心跳与崩溃恢复
- [x] 实现 `RecordingForegroundService`（`foregroundServiceType="microphone"`，仅在前台可见时启动）与 `PARTIAL_WAKE_LOCK`（6h 超时保护，停止即释放）。
- [x] 接入 `AudioManager.registerAudioDeviceCallback`：支持 USB-C / 3.5mm / 蓝牙外接麦热插拔自动展示当前输入源徽章与双声道检测状态。
- [x] 实现每 30 秒原子落盘 `checkpoint.json`；App 启动时运行 `CrashRecoveryManager`，自动扫描未闭环 `.aac` 并无损恢复为 `.m4a` 入库。
- [x] 实现“录制可靠性体检卡片”：检测录音权限、通知权限、电池优化白名单，针对国产 ROM 给出清晰引导。
- **Completion Criteria**：
  - `.\gradlew.bat testDebugUnitTest assembleDebug` 全绿。
  - 真机测试（待 M1.5 真机闭环）：开始录制 → 熄屏 15 分钟 → 模拟强杀进程（`adb shell am force-stop com.audframe.app`）→ 重启 App 自动恢复全部已录切片，总时长与可播放性无损。

### M1.5 基础调试录制界面（验证用）
- [x] 搭建可交互的调试录制屏：场景选择、开始/暂停/结束、实时单/双轨波形、当前切片计数与 VAD 说话指示灯、麦克风路由状态与崩溃恢复提示条。
- **Completion Criteria**：
  - [x] 完整走通“启动录制 → 切分至少 2 个切片 → 结束录制 → 磁盘生成标准 `sessions/{id}/chunks/*.m4a`”闭环，并通过 force-stop 自动恢复（iQOO Neo9 / Android 16 真机实测）。
