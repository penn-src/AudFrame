---
design_system: AudFrame Atmospheric Glass
version: "1.0"
platform: Android Jetpack Compose + Material 3 + Haze 1.3.1
min_sdk: 26
real_blur_min_sdk: 31

palette:
  light:
    background: "#F3F4F6"
    surface: "#FFFFFF"
    primary: "#0A6BE8"
    on_primary: "#FFFFFF"
    primary_container: "#E6F0FF"
    on_primary_container: "#002152"
    secondary: "#475569"
    secondary_container: "#EEF1F6"
    on_surface: "#14161A"
    on_background: "#14161A"
    muted: "#5D6370"
    outline: "#8C929E"
    outline_variant: "#E2E5EB"
    recording_pulse_red: "#C6283D"
    vad_speech_green: "#087A52"
    semantic_warning: "#D97706"
    semantic_error: "#BA1A1A"
    semantic_error_sheet: "#D9383A"
    glass_surface_fallback: "#FAFFFFFF"
    glass_card_tint: "#FFFFFF"
    glass_chrome_tint: "#C2FFFFFF"
    glass_highlight_border: "#FFFFFF"
    glass_edge_glow: "#14000000"
    glass_bottom_border: "#1A000000"
    ambient_aurora_glows: []
  dark:
    background: "#0C0E12"
    surface: "#161920"
    primary: "#AEC7FF"
    on_primary: "#002D68"
    primary_container: "#004299"
    on_primary_container: "#D9E6FF"
    secondary: "#AFC5F5"
    secondary_container: "#2E4672"
    on_surface: "#ECEEF2"
    on_background: "#ECEEF2"
    muted: "#9EA5B2"
    outline: "#7B8291"
    outline_variant: "#2E3340"
    recording_pulse_red: "#FF6B7C"
    vad_speech_green: "#62D9AA"
    semantic_warning: "#FFB74D"
    semantic_error: "#FFB4AB"
    semantic_error_sheet: "#FF7A70"
    glass_surface_fallback: "#F2161920"
    glass_card_tint: "#161920"
    glass_chrome_tint: "#BA14171E"
    glass_highlight_border: "#2EFFFFFF"
    glass_edge_glow: "#16FFFFFF"
    glass_bottom_border: "#40000000"
    ambient_aurora_glows: []
  oled_shield:
    background: "#000000"
    dim_text: "#55555B"
    pulse_red: "#4A151B"

glass_elevation:
  level_1_standard_card:
    component: LiquidGlassCard
    blur_radius: 0dp
    elevation_light: 6dp
    elevation_dark: 0dp
    corner_radius: 24dp
    border_width_light: 0.75dp
    border_width_dark: 1dp
    fill_light: "#FFFFFF"
    fill_dark: "#161920"
  level_2_floating_chrome:
    component: LiquidGlassChromeSurface
    blur_radius: 26dp
    noise_factor: 0.03
    elevation_light: 10dp
    elevation_dark: 4dp
    top_bar_radius: 20dp
    mini_player_radius: 24dp
    nav_pill_radius: 999dp
    border_width: 1dp
    source: chromeHazeState
  level_3_modal_sheet:
    component: ModalBottomSheet
    top_corner_radius: 28dp
    backdrop: local_sibling_AudFrameAmbientBackdrop
    haze_state: independent_per_window_HazeState
    sheets:
      - ImportSessionSheet
      - PreFlightCostSheet
      - AppFeedbackBottomSheet

spacing:
  unit: 8dp
  screen_horizontal: 16dp
  card_padding: 20dp
  card_gap: 14dp
  section_gap: 24dp
  hairline_divider: 0.5dp

shapes:
  card: 24dp
  panel: 16dp
  top_bar: 20dp
  modal_sheet_top: 28dp
  capsule: 999dp

typography:
  font_family: System Sans-Serif (FontFamily.SansSerif / FontFamily.Default)
  tabular_numerals: 'fontFeatureSettings = "tnum"'
  hero_timer:
    token: AudFrameMonoTimerStyle
    size: 38sp
    line_height: 46sp
    weight: Medium
    letter_spacing: -0.5sp
    feature_settings: tnum
  tabular_data:
    token: AudFrameTabularStyle
    size: 14sp
    line_height: 20sp
    weight: Medium
    feature_settings: tnum
  body_scale_tiers:
    heading: 21sp / 28sp (titleLarge, SemiBold)
    body: 16sp / 25sp (bodyLarge, Normal) & 14sp / 21sp (bodyMedium, Normal)
    supporting: 14sp / 20sp (titleSmall & labelLarge, SemiBold) & 12.5sp / 18sp (labelMedium, SemiBold)
  contrast_floor_wcag_aa: 4.5
  motion_ms:
    exit: 160
    standard: 200
    enter_max: 220
---

# DESIGN.md — AudFrame Atmospheric Glass 设计真相源

> 本文件是 **AudFrame** Android 客户端 UI 视觉、材质、排版、交互与文案的 **Single Source of Truth**。所有页面重构、新功能界面与组件精修必须严格对齐本文件与 `AudFrameTheme.kt` / `LiquidGlassComponents.kt` 中的全局 Token。

---

## 1. 品牌气质与视觉隐喻（Overview & Aesthetic Intent）

AudFrame 的设计语言被定义为 **「冷静、通透、高可读性的声学与视觉工作台（Calm Precision Optical Workbench）」**：

- **声学仪器的克制精准**：界面服务于长达数小时的课堂、会议与访谈现场，需要让用户在专注听讲的同时，仅凭余光就能确认录制状态、人声能量与拍照打点。主色采用清澈现代品牌蓝（Light `#0A6BE8` / Dark `#AEC7FF`），状态色严格收束为录制脉冲红、VAD 人声绿、警示琥珀与错误珊瑚红四组语义色。
- **极简中性画布 + 纯白微浮雕卡 + 悬浮液态毛玻璃**：采用「纯净浅灰白画布（`#F3F4F6`）/ 纯净深炭画布（`#0C0E12`） + 纯白浮雕卡片（`#FFFFFF` + 柔影）/ 深炭卡片（`#161920`） + 真实 Liquid Glass 毛玻璃悬浮栏」四层视觉栈。彻底去除蓝紫极光背景染色，让内容阅读干净通透，同时在悬浮顶栏、底部胶囊导航栏与迷你播放器保留晶莹的实时毛玻璃折射。
- **明确拒绝三类视觉污染**：
  1. **拒绝廉价霓虹**：不使用高饱和荧光紫/青发光阴影、重度渐变按钮或无节制的呼吸灯效；
  2. **拒绝塑料纯色卡片**：不使用生硬的纯灰实心圆角块与多层套娃描边；
  3. **拒绝开发者调试界面残余**：普通用户界面严禁暴露原始技术枚举、内部切片文件名、UUID 或调试术语。

---

## 2. 四层大气玻璃栈（The Atmospheric Glass Stack）

在 Android Jetpack Compose + Material 3 + `dev.chrisbanes.haze:haze:1.3.1` 架构下，AudFrame 将所有视觉层级严格划分为四层。任意组件不得跨层乱用材质。

```text
Layer 3  ModalBottomSheet（独立 Window，28dp 顶圆角，内置纯净画布背景与独立 HazeState）
  ▲
Layer 2  LiquidGlassChromeSurface（悬浮顶栏 / 三等分底栏胶囊 / 迷你播放器，blur 26dp + 柔和悬浮投影）
  ▲
Layer 1  LiquidGlassCard（纯白浮雕内容卡片 `#FFFFFF` + 柔影 / 深色 `#161920`，零长列表实时模糊）
  ▲
Layer 0  AudFrameAmbientBackdrop（100% 不透明纯净画布 `#F3F4F6` / `#0C0E12`，零极光染色、零多余渐变开销）
```

### Layer 0 — 纯净中性画布（`AudFrameAmbientBackdrop`）
- 绘制 `100%` 不透明纯净中性底色 `MaterialTheme.colorScheme.background`（浅色 `#F3F4F6` / 深色 `#0C0E12`），`ambientGlows = emptyList()`，彻底去除蓝/青/紫极光色块，确保任何页面过渡或覆盖层都不会透出下层残影且零多余径向渐变开销。
- 若未来需要自定义光晕，仍保持在 `Modifier.drawWithCache` 中缓存绘制、零每帧分配。

### Layer 1 — 纯白微浮雕卡片（`LiquidGlassCard`）
- **材质与投影**：浅色模式为纯净 `#FFFFFF` 表面，在 `.clip(shape)` 之前施加轻盈环境投影（`6.dp`, `ambientColor = #14000000`, `spotColor = #12000000`）与克制的 `0.75.dp` 中性高光微边（无顶部反光条，避免纯白卡片发灰）；深色模式为纯净中性深炭 `#161920` 与 `1.dp` 细腻描边。支持可选轻量语义染色 `tintOverlay`。
- **零长列表模糊开销**：卡片不再对背景走实时 `hazeEffect`，既杜绝白卡发灰发雾，也严格遵守“毛玻璃仅用于悬浮控制栏与抽屉”的性能红线。
- **投影、裁剪与点击波纹顺序**：
  - `.shadow(...)` 置于 `.clip(shape)` 之前，保证柔影自然扩散；`.clip(shape)` 将卡片填充与水波纹严格裁剪在 `24.dp` 圆角内。
  - 点击交互显式声明 `Modifier.combinedClickable(interactionSource = remember { MutableInteractionSource() }, indication = ripple(bounded = true), enabled = enabled, onClick = ..., onLongClick = ...)`，置于 `.clip(shape)` 之后、`.liquidGlassBorder(shape = shape, isChrome = false)` 之前。

### Layer 2 — 悬浮控制层（`LiquidGlassChromeSurface`）
- **适用范围**：悬浮顶栏（`LiquidGlassTopBar`，`20.dp` 圆角）、底部三等分胶囊导航栏（`LiquidGlassBottomNavBar`，`999.dp` 胶囊圆角）、悬浮迷你播放器宿主（`MiniPlayerHostSlot` + `FloatingMiniPlayer`，`24.dp` 圆角）、全局搜索悬浮栏。
- **光学参数**：`blurRadius = 26.dp`、`noiseFactor = 0.03f`，叠加约 76% 纯白半透磨砂（`#C2FFFFFF`）/ 深炭半透磨砂（`#BA14171E`）、轻柔顶部反光（`alpha = 0.18f`）与细腻悬浮投影（浅色 `10.dp` / 深色 `4.dp`），让下方纯白卡片与文字柔和透出折射。
- **采样与防穿透规则**：
  - 采样包裹整个滚动内容区的 `chromeHazeState`，使列表内容滑过顶栏与底栏时呈现真实的动态折射。
  - 内置无波纹 `.clickable(interactionSource = ..., indication = null, onClick = {})` 拦截空白区触控，防止点击悬浮栏缝隙穿透误触下层列表项。

### Layer 3 — 独立 Window 模态抽屉（`ModalBottomSheet`）
- **适用组件**：`ImportSessionSheet`（外部音频与相册导入）、`PreFlightCostSheet`（AI 处理前成本预估确认）、`AppFeedbackBottomSheet`（校验拦截与异常引导）。
- **独立 Window 规则**：Material 3 `ModalBottomSheet` 运行在独立 Android Window 中，无法共享宿主 Activity 的 `HazeState`。每个抽屉必须：
  1. 使用顶圆角 `28.dp`（Material 3 默认 `ExtraLarge` 顶圆角规范）、`containerColor = MaterialTheme.colorScheme.background`、`dragHandle = null`（在极光背景之上自绘 `BottomSheetDefaults.DragHandle()`）；
  2. 在根 `Box` 内自建局部兄弟 `AudFrameAmbientBackdrop` + 局部 `remember { HazeState() }`，挂载 `.hazeSource(sheetBackdropHazeState, zIndex = 0f)`；
  3. 通过 `CompositionLocalProvider(LocalBackdropHazeState provides sheetBackdropHazeState, LocalContentColor provides MaterialTheme.colorScheme.onBackground)` 驱动抽屉内部所有 `LiquidGlassCard` 实现真实玻璃折射。

### 不可妥协的工程性能红线
1. **唯一模糊调用点**：全仓库 `.hazeEffect(` **严格仅允许出现 1 处**，即 `LiquidGlassComponents.kt` 中的 `Modifier.applyLiquidGlassBlur(...)`。所有卡片与悬浮栏必须经由该统一入口调度模糊。
2. **高频波形零模糊**：`RecordingWaveformCanvas` 采用纯 `Canvas` + `drawWithCache` 渲染，严禁对其挂载 `hazeEffect` 或在绘制回调中每帧分配 `Path` / `Brush`。
3. **OLED 黑屏防误触盾零模糊**：进入 `OledBlackoutShield` 时，宿主必须将 `LocalGlassBlurEnabled` 置为 `false` 并卸载常规内容、迷你播放器与声波 `Canvas`，仅保留纯黑 `#000000` 底面与极低功耗暗红计时指示。
4. **严禁手势初筛劫持**：全仓禁止使用 `PointerEventPass.Initial` 拦截滑动或点击事件，避免与 `ModalBottomSheet` 拖拽关闭、列表嵌套滚动或边缘返回手势冲突。
5. **API 26–30 平滑降级**：`Build.VERSION.SDK_INT < Build.VERSION_CODES.S` 或 `LocalGlassBlurEnabled == false` 时，`applyLiquidGlassBlur` 自动降级为高质感半透明垂直渐变玻璃（`glassSurface`），配合 `1.dp` 镜面切边保持一致的视觉识别度与对比度。

---

## 3. 排版、间距标尺与数字规范（Typography, Grid & Tabular Numerals）

### 3.1 8dp 空间网格（`AudFrameSpacing`）
所有屏幕与组件间距统一引用 `AudFrameTheme.kt` 中的 `AudFrameSpacing` Token，拒绝拍脑袋写死零散 dp 值：
- **基础步进 `unit`**：`8.dp`（元素内部紧凑间距采用 `8.dp` / `12.dp` / `16.dp`）
- **页面左右安全边距 `screenHorizontal`**：`16.dp`
- **玻璃卡片内边距 `cardPadding`**：`20.dp`
- **相邻卡片间距 `cardGap`**：`14.dp`
- **区块/章节间距 `sectionGap`**：`24.dp`
- **卡片内轻量分隔线**：`0.5.dp`，使用 `outlineVariant.copy(alpha = 0.45f)`

### 3.2 字体家族与 3 级正文字阶
- **单一字体族纪律**：全应用仅使用系统无衬线字体族（`FontFamily.SansSerif` / `FontFamily.Default`），**绝不为计时器、价格或计数额外引入等宽字体**，统一通过 OpenType `fontFeatureSettings = "tnum"` 实现表格等宽数字对齐。
- **Hero 计时器样式（`AudFrameMonoTimerStyle`）**：`38.sp / 46.sp`、`FontWeight.Medium`、紧字距 `-0.5.sp`（约 `-0.02em`）、`fontFeatureSettings = "tnum"`，彻底消除秒表跳动抖动，并在磨砂玻璃背景上保持扎实笔画。
- **数据/时间/费用数字样式（`AudFrameTabularStyle`）**：系统无衬线 `14.sp / 20.sp`、`FontWeight.Medium`、`fontFeatureSettings = "tnum"`，供录音时长、时间戳、USD 费用估算、Token/切片计数复用。
- **3 级正文与界面字阶**（卡片正文与列表保持统一字号，依靠字重与色彩拉出层次，并在玻璃表面将小字号字重提半档至 `SemiBold` 抵抗模糊噪点）：
  - **标题级**：`titleLarge`（`21.sp / 28.sp`, `SemiBold`）用于顶栏/抽屉主标题；`titleMedium`（`16.sp / 23.sp`, `SemiBold`）用于卡片主标题。
  - **正文级**：`bodyLarge`（`16.sp / 25.sp`, `Normal`）用于纪要与逐字稿阅读正文；`bodyMedium`（`14.sp / 21.sp`, `Normal`）用于摘要、说明与列表副文。
  - **辅助与控制级**：`titleSmall` / `labelLarge`（`14.sp / 20.sp`, `SemiBold`）用于按钮、选项卡与卡片副标题；`labelMedium`（`12.5.sp / 18.sp`, `SemiBold`）用于状态文案、时间副标与辅助元信息。

### 3.3 磨砂玻璃表面可读性红线
- **WCAG AA >= 4.5:1**：所有核心前景色（`onSurface`、`recordingPulseRed`、`vadSpeechGreen`）在浅/深色 `glassSurface` 上必须满足 `>= 4.5:1` 对比度，由单元测试 `AudFrameThemeContrastTest` 持续守护，任何色板改动必须过测。
- **卡片外裸文本内容色**：凡位于 `AudFrameAmbientBackdrop` 之上、`LiquidGlassCard` 之外的裸文本与图标（如分组标题、空态说明、抽屉拖把下方的裸标题），宿主必须提供 `LocalContentColor provides MaterialTheme.colorScheme.onBackground`，严禁直接依赖默认黑色导致深色模式文字隐身。

---

## 4. 反“AI 塑料感”UI 与文案纪律（UI & Copy Anti-Patterns）

吸收 `gemini-frontend-design` 核心审美纪律并结合移动声学工具场景，所有界面代码审查执行以下一票否决条款：

1. **禁止裸露技术枚举与内部文件名**：
   - 严禁向普通用户展示 `COMPLETED`、`RECORDED`、`PENDING`、`FAILED`、`STEREO_ENERGY_DIARIZATION` 等原始枚举名，也禁止展示 `chunk_0000.m4a`、`photo_001420_a1b2.jpg` 等内部路径。全部转换为自然中文业务状态（如“已完成纪要”、“待生成纪要”、“双声道分轨”）。
2. **禁止“卡片内再套带框卡片”**：
   - 一个 `LiquidGlassCard` 内部严禁再嵌套带边框的次级卡片或实心套娃盒子。子分区一律通过 `AudFrameSpacing` 留白、`0.5.dp` 极细分隔线或极轻表面色调（如 `surfaceVariant.copy(alpha = 0.28f)` 无描边块）表达层级。
3. **禁止折行按钮墙（每区至多 1 个主 CTA）**：
   - 严禁在单张卡片底部横排或折行堆砌 3~4 个同等权重的实心/描边大按钮。每个内容区块至多保留 **1 个明确主 CTA**；模式切换、场景选择、筛选项必须使用分段胶囊（Segmented Toggle）、单选行、开关（Switch）或水平轻型选项卡，而不是按钮群。
4. **禁止装饰性无意义微标签墙**：
   - 严禁在标题上方堆砌 `ALL CAPS` 眉标（eyebrow）、无交互功能的装饰性徽章/胶囊标签墙、或 `01 / 02` 装饰序号。胶囊形态仅保留给**可点击控件**或**真实语义状态指示**（如“录制中”、“离线演示 / 实时 BYOK”）。
5. **分级交互反馈契约**：
   - **轻量成功提示**（已复制、已打点、已保存、导出完成）：使用底部悬浮 `Snackbar`，短句不打断操作流。
   - **漏填校验、受阻操作与运行时错误**（缺少 API Key、录音权限被拒、删音受阻、导入校验失败、网络鉴权异常）：一律弹出 Layer 3 统一毛玻璃抽屉 `AppFeedbackBottomSheet`，用人话讲清原因并给出唯一清晰的主恢复动作。
6. **克制动效与严格有界波纹**：
   - 所有状态过渡与显隐动画控制在 `160ms–220ms`，采用平滑缓出曲线（Exit `160ms` / Enter `200ms–220ms`）；禁止空闲状态无意义的持续浮动/弹跳循环。
   - 任何可点击玻璃容器与胶囊 Tab 的水波纹必须显式有界（`ripple(bounded = true)`）并位于 `.clip(shape)` 裁剪域内，绝不允许矩形波纹溢出圆角边界。

---

## 5. 屏幕设计蓝图（Screen Blueprints）

以下蓝图直接指导后续 Batch 2 / Batch 3 的页面打磨，每个页面须在“即时可用、少即是多、呼吸感充足”的原则下落地：

### 5.1 录制主页（`RecordingDebugScreen` 面向用户的录制工作台）
- **开屏即工作台**：无营销横幅，首屏核心聚焦于「主计时器（`AudFrameMonoTimerStyle`）+ 实时声波画布（`RecordingWaveformCanvas`，零模糊）+ 单一主录/停控制中心」。
- **状态精炼传达**：仅展示真实的录制/人声检测状态与外接麦路由提示，收起或后置非日常诊断细节，避免把主工作台做成密密麻麻的工程指标表。
- **单手抓拍与打点动线**：录制进行时，将“一键无声拍照”与“语音/文字快速打点”作为高频次要操作放在大拇指热区，已拍锚点以简洁横向时间轴缩略预览呈现。
- **OLED 防误触直达**：录制期提供清晰但不抢戏的“进入黑屏省电盾”入口；触发后彻底卸除模糊与波形重绘，仅保留纯黑底与滑动解锁轨。
- **收尾自然衔接**：停止录制后以单条主 CTA 引导进入会话详情或发起 AI 纪要生成，前置经过 `PreFlightCostSheet` 成本确认。

### 5.2 录音库（`RecordingLibraryDebugTab`）
- **清爽可扫描列表**：每条会话卡片严格遵守“标题 + 1 行等宽数字元信息（日期 · 时长 · 照片数）+ 1 个真实语义状态提示”，彻底杜绝原始状态枚举与多行杂乱微标签。
- **卡片即入口，动作克制**：整张 `LiquidGlassCard` 可点击进入详情；仅在“待处理”等需要明确推进的状态下提供至多 1 个轻量化主动作，次要操作（导出/删音/删除）收敛至详情页或轻量菜单，不把列表卡片塞成按钮墙。
- **悬浮工具协作**：顶部悬浮栏整合全局全文检索入口（`GlobalSearchOverlay`）与外部音画导入入口（触发 `ImportSessionSheet`），列表滚动时丝滑穿行于 Layer 2 玻璃顶栏与底部胶囊导航之下。
- **空态与搜索态温度**：无录音时以克制留白 + 一句明确价值引导 + 单一“开始录制 / 导入音频”动作呈现，不堆砌占位卡片。

### 5.3 会话详情（`SessionDetailScreen`：纪要 / 逐字稿 / 照片墙 / 问答）
- **沉浸阅读与三维溯源**：顶部 `LiquidGlassTopBar` 提供返回、单行截断标题与精简操作（导出 / 更多）；下方用单行紧凑分段导航在「纪要 / 逐字稿 / 照片 / 问答」间切换，主体阅读区享有充裕垂直空间。
- **纪要与逐字稿统一排版**：正文统一采用 `bodyLarge`（`16.sp / 25.sp`）保证长文舒适度；内联时间戳引用使用 `AudFrameTabularStyle` 轻胶囊呈现，点击直接驱动底部 `FloatingMiniPlayer` 精准回退跳转（正文回退 `3s`，照片回退 `12s`）。
- **照片墙与图文联动**：按时间轴顺序展示高清缩略图与结构化视觉解析要点，卡片内用留白与 `0.5.dp` 分隔线区分图片与识别文本，不套二层边框卡片；点击照片进入全屏 `PhotoDetailViewerDialog`。
- **Ask the Audio 问答区**：消息流气泡采用温和玻璃质感，每条回答的可溯源时间戳引用清晰可点；底部输入框与发送主 CTA 单行紧凑贴合键盘与安全区。

### 5.4 设置目录与服务商页（`SettingsScreen` & `ProviderPickerScreen`）
- **清晰的分组目录感**：设置首页按「AI 模型与模式」「场景预设」「费用账单」「存储管理（删音保文）」「外观与可靠性」分区；每组使用 1 张 `LiquidGlassCard` 承托若干设置行，行间以 `0.5.dp` 细分隔线隔开，严禁卡片内再套卡片。
- **无痛 BYOK 配置体验**：服务商选择页（`ProviderPickerScreen`）将常用预设与自定义兼容端点以清晰单选列表呈现；API Key 输入、连通性测试与保存遵守单主 CTA 原则，漏填或鉴权失败通过 `AppFeedbackBottomSheet` 给出明确修复步骤，成功保存用 `Snackbar` 轻提示。
- **数据透明度**：费用账单与存储空间卡片内所有金额、Token 与 MB/GB 数值统一采用 `AudFrameTabularStyle` 对齐展示；删音保文等不可逆操作始终经过明确二次确认弹窗。
