# Milestone 3：Liquid Glass UI 精修、Media3 联动回放、Ask the Audio 与全局秒搜

> **目标**：把底层能力打磨成令人惊艳的日常主力产品——通透浅/暗双主题 Liquid Glass 视觉体系、Media3 跨切片无缝联动回放（点字/点图/点纪要即播）、带强制证据引用的“问录音”，以及毫秒级 FTS5 全局检索。
> **阅读前先核对**：`SPEC.md` 第 6 节、`docs/ARCHITECTURE.md` 第 3 & 5 节。

---

## 任务拆解与完成标准（Completion Criteria）

### M3.1 Liquid Glass 视觉系统与核心导航（`:app`）
- [x] 精修浅色/深色双主题（`AudFrameTheme`）：统一圆角 `24dp` 卡片、0.5dp 高光折射描边、语义色彩与克制的触觉反馈（Haptics）。
- [x] 使用 `dev.chrisbanes.haze` 实现底部悬浮胶囊导航栏（`录音库` / 中央 `录制` / `设置`）与悬浮顶栏、悬浮迷你播放器；严格遵守性能红线（列表主体不加模糊）。
- [x] 全面适配 Android 15 Edge-to-Edge（`enableEdgeToEdge()` 与 `WindowInsets` 避让）。
- [x] 实现录制页 **OLED 防误触黑屏模式**（纯黑背景 + 微弱状态指示 + 滑动解锁，进入后停止 Haze 与波形渲染）。
- **Completion Criteria**：
  - 浅色/深色主题切换无文字对比度缺陷；长逐字稿滚动帧率平稳无明显掉帧；黑屏模式可稳定锁定防误触并可靠解锁。

### M3.2 Media3 (ExoPlayer) 跨切片无缝联动回放
- [x] 实现 `SessionPlaybackController`：基于 `ConcatenatingMediaSource2` 与 `SessionTimeMap` 拼接所有 `.m4a` 切片，对外仅暴露单一连续进度 `currentSessionMs` 与 `totalDurationMs`。
- [x] 支持倍速播放（`0.75x` / `1.0x` / `1.25x` / `1.5x` / `2.0x` / `2.5x`）、**跳过静音开关**（`skipSilenceEnabled`）、耳机线控/锁屏媒体通知控制（MediaSession）。
- [x] 实现三维点击跳转：
  - [x] 点击逐字稿任意句 / 纪要 `[MM:SS]` 胶囊 → 跳转至 `max(0, targetMs - rewindBufferMs)`（默认提前 3 秒）；
  - [x] 点击纪要内嵌照片卡片播放按钮 → 跳转至 `max(0, photoOffsetMs - 12_000)`；
  - [x] 播放期间逐字稿支持可选“自动滚动跟随高亮当前句”。
- **Completion Criteria**：
  - 跨切片边界连续播放无卡顿、无跳秒；任意点击跳转的误差 `< 250ms`；当 `isAudioDeleted == true` 时点击播放友好提示而非崩溃。

### M3.3 会话详情页（图文音三维阅读体验）
- [x] 顶部分段胶囊切换：`AI 纪要` | `逐字稿` | `照片墙` | `问录音`。
- [x] **AI 纪要 Tab**：渲染 Markdown + LaTeX 公式 + 内嵌可点击照片缩略卡片（点击全屏看高清原图 + 叠层一键切换查看/复制 AI 识别的 OCR 与 LaTeX 公式）；顶部支持切换已生成的多个纪要版本或选新场景模板重新生成。
- [x] **逐字稿 Tab**：按说话人区分样式标签，交错展示对应时刻拍摄的照片与打点标记，支持单句编辑修正错别字并同步更新 FTS5。
- [x] **照片墙 Tab**：按时间轴网格/列表查看所有照片、连拍组与视觉解析结果，支持补拍或从相册补插照片并单独触发单张视觉解析。
- **Completion Criteria**：
  - 在 `Offline Fixture` 模式下完整展示含 LaTeX 公式、照片缩略卡片与时间戳胶囊的富文本纪要，所有交互链路顺畅无闪退。

### M3.4 Ask the Audio（强制证据引用问答）与 FTS5 全局秒搜
- [x] 实现 `AskAudioUseCase`（接口签名接收 `sessionIds: List<String>`，MVP 传入单场 `[sessionId]`）：从目标会话检索相关逐字稿与视觉解析作为上下文，强制 LLM 回答附带 `[MM:SS]` / `[PHOTO#id]` 证据胶囊，经 `AnchorCitationValidator` 校验后渲染可点击跳转。
- [x] 实现首页全局玻璃搜索页：输入即搜（debounce 150ms），命中标题/逐字稿/照片 OCR/纪要/备注均展示高亮上下文摘要与所属会话，点击直接进入会话并定位到目标时间点。
- **Completion Criteria**：
  - 单元测试验证问答 Prompt 构造与引用校验逻辑；全局搜索同时验证 1–2 字中文（如“错题”）与 3+ 字中文（如“微积分”）均可命中并精确跳转。

