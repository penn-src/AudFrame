# Contributing to AudFrame

感谢关注并参与 **AudFrame** 的开发！在提交 Issue 或 Pull Request 之前，请先花 2 分钟阅读以下工程边界与提交流程。

---

## 1. 开发前必读文档

1. **[AGENTS.md](AGENTS.md)**：项目最高优先级工程规范与门禁规则（含架构红线、工作循环与编码约定）。
2. **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**：4 模块依赖拓扑、音频编码/TimeMap、SQLite FTS5 `trigram`、Keystore 与 Haze 性能红线。
3. **[SPEC.md](SPEC.md)**：领域数据模型契约、AI 流水线 4 阶段规格、场景预设与导入导出规范。
4. **[docs/ENV_SETUP.md](docs/ENV_SETUP.md)**：JDK 17 + Android SDK 35 本地环境配置指南。

---

## 2. 不可妥协的架构红线

- **轻量依赖栈**：音频采集与编解码使用原生 `AudioRecord` + `MediaCodec` + `MediaMuxer`；端侧人声检测仅用 `Silero VAD`；DI 使用 `AppContainer` 手动构造。**禁止**引入 FFmpeg、Whisper.cpp、本地 LLM 或 Hilt/Dagger。
- **纯 JVM 模块隔离**：`:core-domain` 与 `:core-ai` **严禁** `import android.*`；`:core-data` **严禁**依赖 `:core-ai`。核心算法与协议改动应优先在纯 JVM 模块编写确定性单元测试（Red → Green）。
- **零费用默认测试规范**：所有单元测试、UI 调试与自动化验证**必须**走 `:core-ai` 的 `FixtureAiClients`（或 `MockWebServer`），**严禁**在自动化测试中请求任何真实付费云端 API。
- **密钥安全**：API Key 一律经 Android Keystore (`AES/GCM/NoPadding`, 256-bit) 加密后存入 Preferences DataStore；禁止使用已废弃的 `EncryptedSharedPreferences`，严禁在日志、崩溃堆栈、测试快照或导出文件输出明文密钥。
- **Haze 毛玻璃性能红线**：`Modifier.hazeEffect` 仅允许应用于悬浮顶栏、底部胶囊导航栏、悬浮迷你播放器与弹窗；严禁加在 `LazyColumn` 列表项或高频重绘的声波画布上；OLED 黑屏防误触模式下必须暂停模糊与动画重绘。
- **双语资源对齐**：任何面向用户的文案均须放在 `app/src/main/res/values/strings.xml`（简体中文）并同步补全 `app/src/main/res/values-en/strings.xml`（英文），保证两者 `<string>` key 集合与 `%` 占位符严格一致。

---

## 3. 分支与提交规范

- 遵循 [Conventional Commits](https://www.conventionalcommits.org/) 规范：
  - `feat(audio): ...` / `feat(pipeline): ...` / `feat(ui): ...`
  - `fix(export): ...` / `fix(db): ...`
  - `docs: ...` / `test: ...` / `chore(release): ...`
- 代码标识符、KDoc 与单元测试命名使用清晰英文；PR 改动请保持聚焦，避免混入无关模块的大范围格式化或重构。

---

## 4. 提交 PR 前必跑门禁

在本地执行以下命令，确保全部通过后再提交 PR：

```powershell
# 1. 纯 JVM 核心模块快测
.\gradlew.bat :core-domain:test :core-ai:test

# 2. 全工程单元测试 + Debug / Release 编译（含 R8 混淆与资源压缩验证）
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease

# 3. 验证模块隔离边界（应均无输出）
rg -n "import android\." core-domain core-ai
rg -n "core-ai" core-data
```

同时确保：
- 新增或修改的协程代码正确透传 `CancellationException`，不使用裸 `GlobalScope` 或不安全的 `!!`。
- 所有网络与硬件 I/O 返回显式密封结果（`Result` / `sealed interface`），清晰区分可重试错误与不可重试错误。
