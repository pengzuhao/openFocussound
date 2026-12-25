# FocusSound（专注之声）

零膨胀、纯离线的原生 Android 环境音实时合成器、双耳节拍引擎、番茄专注钟与助眠淡出应用——基于纯 Kotlin 程序化音频合成（Procedural DSP），无内置音频包、无广告、无联网权限。

[English](README.md) | 简体中文

![Android](https://img.shields.io/badge/Android-API%2026%E2%80%9336-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin + Compose](https://img.shields.io/badge/Kotlin%202.1-Jetpack%20Compose%20%2B%20M3-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Audio Assets](https://img.shields.io/badge/Bundled%20Audio-Zero%20(Procedural%20DSP)-0A84FF?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

## 为什么选择 FocusSound？

市面上的专注与助眠白噪声应用（如潮汐、Sleep as Android 扩展包等）往往捆绑数百 MB 的循环 `.mp3`/`.wav` 音频文件，把基础白噪声锁进会员订阅，并附带后台统计与广告追踪。**FocusSound** 用数学算法替代静态循环录音，在设备本地以 44.1 kHz 立体声 16-bit PCM 实时合成永不重复的自然环境声场。

- **7 种实时立体声程序化 DSP 音源**：白噪声、粉红噪声、布朗噪声、带随机水滴谐振的雨声、双 LFO 海浪、噼啪作响的篝火、以及相位精确的双耳节拍——全部在独立音频线程实时生成，**零内置音频文件**。
- **零联网权限、零广告、零遥测**：`AndroidManifest.xml` 不申请 `INTERNET` 权限，关闭云端备份（`android:allowBackup="false"`），自定义预设与专注历史全部保存在 `MODE_PRIVATE` 本地 `SharedPreferences`。
- **无咔嗒声多轨混音器与软限幅器**：分轨独立音量与静音控制、15 ms 指数平滑增益插值（拖动滑块无拉链噪声）、采样级精确余弦淡入淡出包络，以及 `tanh` 软削波限幅器（严格保证输出位于 `[-1.0, 1.0]` 且无 `NaN`/`Inf`）。
- **番茄钟与睡眠余弦淡出**：支持 `25/5`、`50/10`、`15/3`、`90/15` 工作/休息循环，助眠倒计时按余弦曲线平滑衰减音量并在归零后自动释放 `AudioTrack`，内置本地 7 天统计柱状图与连续打卡天数。
- **可靠的 Android 后台播放保障**：`mediaPlayback` 前台服务（`AmbientPlaybackService`）完整接入 `AudioFocusRequest`（支持 0.25x 平滑压低音量、短暂失焦暂停/恢复与拔耳机防外放 `ACTION_AUDIO_BECOMING_NOISY`）、系统 `MediaSession` 与 `MediaStyle` 锁屏控制、下拉快捷磁贴（Quick Settings Tile），以及仅在睡眠淡出阶段持有的有界 `PARTIAL_WAKE_LOCK`。
- **纯 Kotlin/JVM 核心库（`:core-dsp`）**：所有 DSP 算法、混音器、计时状态机与 RFC 8259 JSON 编解码均零 Android 依赖，可直接在 JVM 上秒级运行确定性单元测试。

## 系统架构

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/focussound-architecture.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/focussound-architecture.light.png">
  <img alt="FocusSound 系统架构图" src="docs/architecture/focussound-architecture.light.png">
</picture>

交互与矢量视图：[交互式 HTML](docs/architecture/focussound-architecture.html) · [亮色 SVG](docs/architecture/focussound-architecture.light.svg) · [暗色 SVG](docs/architecture/focussound-architecture.dark.svg)

**一眼看懂：**
- **纯 Kotlin/JVM 音频与状态内核（`:core-dsp`）**：`ProceduralSoundEngine`、`SoundscapeMixer`、`FocusTimerEngine` 与 `ScenePresetStore` 不依赖任何 Android SDK，借助 `SplitMix64` 确定性随机种子，通过 `./gradlew :core-dsp:test` 即可验证全部波形、限幅与计时逻辑。
- **进程级共享运行时（`:app`）**：`FocusSoundRuntime` 维护单例 `FocusSoundController`，同步服务于 Jetpack Compose（`FocusSoundViewModel`）、`AmbientPlaybackService` 与 `FocusSoundTileService`，熄屏或重建 Activity 时状态绝不脱节。
- **独立实时音频管线**：`AmbientAudioPlayer` 在 `THREAD_PRIORITY_AUDIO` 守护线程中以 1024 帧（约 23.2 ms）预分配缓冲持续拉取立体声 PCM-16 数据写入 `AndroidAudioTrackSink`（`MODE_STREAM`），并通过 `PcmAudioSink` 接口解耦硬件，便于 JVM 单测全覆盖。

## 核心工作流

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/focussound-workflow.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/focussound-workflow.light.png">
  <img alt="FocusSound 核心工作流" src="docs/architecture/focussound-workflow.light.png">
</picture>

交互与矢量视图：[交互式 HTML](docs/architecture/focussound-workflow.html) · [亮色 SVG](docs/architecture/focussound-workflow.light.svg) · [暗色 SVG](docs/architecture/focussound-workflow.dark.svg)

1. **选择与启动**：在 Compose 界面选择内置/自定义场景预设、调节分轨混音或启动番茄钟/睡眠倒计时；也可通过系统下拉快捷磁贴（`FocusSoundTileService`）或锁屏 `MediaSession` 媒体卡片一键启停。
2. **提升前台服务并申请音频焦点**：`AmbientPlaybackService` 立即提升为 `mediaPlayback` 前台服务（满足 Android API 26+ 5 秒启动契约），并通过 `AudioFocusController` 请求 `AUDIOFOCUS_GAIN`。
3. **实时合成、混音与软限幅**：在 `FocusSound-AudioThread` 音频线程中，`ProceduralSoundEngine` 实时合成激活的立体声通道，`SoundscapeMixer` 叠加 15 ms 增益平滑、余弦淡入/睡眠/压低倍率与 `tanh` 软限幅，输出交错 16-bit PCM 帧。
4. **流式写入与焦点中断保护**：`AndroidAudioTrackSink` 以 44.1 kHz 立体声阻塞写入音频流；遇到导航提示等 `LOSS_TRANSIENT_CAN_DUCK` 时平滑压低至 `0.25x`，来电或拔出耳机（`ACTION_AUDIO_BECOMING_NOISY`）时自动暂停，焦点恢复时继续播放。
5. **睡眠余弦淡出、落盘与安全回收**：进入睡眠淡出窗口后，`TimedWakeLockManager` 仅在淡出期间持有有界 `PARTIAL_WAKE_LOCK`（10 秒–65 分钟上限），避免 Doze 休眠卡住衰减曲线；倒计时归零后自动停止 `AudioTrack`，完成的番茄钟以 JSON 写入 `MODE_PRIVATE` `SharedPreferences`，并彻底释放音频焦点、唤醒锁与前台通知。

## 核心能力

### 7 种立体声程序化 DSP 音源（`:core-dsp`）

所有噪声类音源均基于零堆分配、确定性的 64 位 `SplitMix64` 伪随机数生成器（`DeterministicPrng`），左右声道采用独立种子以获得自然宽广的立体声场。

| 声道 | 生成器类 | 合成算法与听感特征 |
| --- | --- | --- |
| **白噪声（White Noise）** | `WhiteNoiseGenerator` | 左右去相关均匀分布宽带掩蔽声（`[-1, 1]` 缩放 `0.35`），一阶自相关接近 `0.0`。 |
| **粉红噪声（Pink Noise）** | `PinkNoiseGenerator` | Paul Kellet 改良七阶 IIR 滤波器（`b0..b6`），双声道独立逼近 `-3 dB/倍频程`（`1/f`）功率谱。 |
| **布朗/红噪声（Brown Noise）** | `BrownNoiseGenerator` | 泄漏积分器（`0.992 * y[n-1] + step * x[n]`）串联单极点直流阻断高通滤波器（`alpha = 0.9985`），呈现 `-6 dB/倍频程`（`1/f²`）低频暖声。 |
| **雨声（Rain）** | `RainGenerator` | 粉红噪声经 350 Hz 高通 + 4800 Hz 低通塑形为雨幕底噪，叠加 8 声部泊松触发（约 18 滴/秒）立体声等功率声像谐振水滴脉冲（1.1–4.5 kHz）。 |
| **海浪（Ocean Waves）** | `OceanWavesGenerator` | 双慢速 LFO（`0.11 Hz` 浪涌 + `0.043 Hz` 潮汐，左右声道 `0.35 rad` 相位差）联动调制包络幅度与动态低通截止频率（`220–2200 Hz`），融合粉红浪花与布朗暗流。 |
| **篝火（Campfire）** | `CampfireGenerator` | 约 `160 Hz` 低通布朗噪声壁炉暖底（带 `0.7 Hz` 火焰摇曳调制）叠加 6 声部瞬态池（约 11 次/秒），混合高频火花噼啪声与阻尼木炭爆裂谐振（`650 Hz–5.4 kHz`）。 |
| **双耳节拍（Binaural Beats）** | `BinauralBeatsGenerator` | 双精度 `2π` 环绕立体声正弦相位累加器（载波 `60..800 Hz`，拍频 `0.5..60 Hz`），内置 25 ms 指数平滑变频防咔嗒声。 |

### 内置双耳节拍档位与场景预设

| 双耳节拍档位 | 左 / 右声道频率 | 拍频 | 适用场景 |
| --- | --- | --- | --- |
| **40Hz Focus** | `200 Hz` / `240 Hz` | `40 Hz`（Gamma） | 深度专注与高强度编码 |
| **10Hz Calm** | `200 Hz` / `210 Hz` | `10 Hz`（Alpha） | 放松平静与阅读思考 |
| **6Hz Sleep** | `200 Hz` / `206 Hz` | `6 Hz`（Theta） | 睡前冥想与入睡过渡 |
| **2Hz Deep Sleep** | `180 Hz` / `182 Hz` | `2 Hz`（Delta） | 深度助眠 |

- **内置场景预设（`ScenePresetStore`）**：内置 **Deep Code**（布朗噪声 + 雨声 + 40Hz Gamma）、**Rainy Cabin**（雨声 + 篝火 + 布朗噪声）、**Ocean Night**（海浪 + 粉红噪声 + 6Hz Theta）与 **40Hz Flow**（粉红噪声 + 40Hz Gamma），支持保存任意自定义混音，并通过零依赖 RFC 8259 JSON 编解码器持久化。
- **多轨混音与软限幅（`SoundscapeMixer`）**：独立分轨增益/静音、主音量、睡眠衰减与焦点压低倍率均采用 15 ms 指数平滑插值；配合 `FadeEnvelope` 余弦淡入淡出及 `tanh` 软限幅（显式 `isFinite()` 清洗），杜绝破音、咔嗒声与数值溢出。
- **番茄钟、睡眠淡出与本地统计（`FocusTimerEngine`）**：预设 `25/5`、`50/10`、`15/3`、`90/15` 循环，支持暂停/继续/跳过/重置与圆形进度环；睡眠定时支持 `1–240 分钟` 倒计时与 `5–3600 秒` 淡出窗口；统计页展示今日专注分钟数、累计时长、完成番茄数、UTC 连续打卡天数、近 7 天柱状图与历史记录。

## 快速开始

### 环境要求

- **OpenJDK 17+**
- **Android SDK**（`compileSdk = 36`，`minSdk = 26`，`targetSdk = 36`）
- 如本地 SDK 不在默认路径（`Makefile` 在 macOS 下默认使用 `$(HOME)/Library/Android/sdk`），可通过 `ANDROID_HOME=/path/to/android-sdk` 覆盖。

### 构建与测试命令

```bash
# 运行全部 :core-dsp JVM 单测与 :app Debug 单元测试
make test

# 构建 Debug APK（app/build/outputs/apk/debug/app-debug.apk）
make build

# 运行全套单测并构建 Debug APK
make check

# 清理全部 Gradle 构建产物
make clean
```

或直接调用 Gradle Wrapper：

```bash
./gradlew :core-dsp:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

### Android 权限与系统组件说明

FocusSound 严格遵循最小权限原则——**绝不申请 `INTERNET`、存储、相机、麦克风、定位、VpnService、NotificationListener 或 Shizuku 权限**：

| 权限 / 系统组件 | 用途与安全边界 |
| --- | --- |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 保障 `AmbientPlaybackService`（`android:exported="false"`）在锁屏及 Android 14+ 后台正常合成音频与计时。 |
| `POST_NOTIFICATIONS` | Android 13+（API 33+）可选运行时权限，用于展示 `MediaStyle` 通知栏播控；即使拒绝仍可正常播放声音。 |
| `WAKE_LOCK` | 仅由 `TimedWakeLockManager` 在睡眠淡出窗口期间持有非引用计数的有界 `PARTIAL_WAKE_LOCK`（上限 10 秒–65 分钟），暂停、停止、完成或服务销毁时在 `finally` 中必然释放。 |
| `BIND_QUICK_SETTINGS_TILE` | 保护 `FocusSoundTileService`，仅允许 Android 系统界面绑定并在快捷设置面板一键启停环境音。 |

## 项目结构

```text
openFocussound/
├── core-dsp/                               # 纯 Kotlin/JVM 核心库（JDK 17，零 Android 依赖）
│   ├── build.gradle.kts
│   └── src/
│       ├── main/kotlin/io/focussound/dsp/
│       │   ├── ProceduralSoundEngine.kt    # SplitMix64 伪随机数 + 7 种立体声 DSP 音源
│       │   ├── SoundscapeMixer.kt          # 多轨混音器、15 ms 平滑插值、余弦包络、tanh 限幅器
│       │   ├── FocusTimerEngine.kt         # 番茄钟/睡眠状态机与 7 天专注统计
│       │   └── ScenePresetStore.kt         # 内置/自定义预设与零依赖 RFC 8259 JSON 编解码
│       └── test/kotlin/io/focussound/dsp/  # 确定性 JUnit 4 单元测试
├── app/                                    # 原生 Android 应用（Compose + Material 3，API 26–36）
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml         # 零 INTERNET 权限；mediaPlayback 前台服务与快捷磁贴
│       │   ├── java/io/focussound/app/
│       │   │   ├── MainActivity.kt         # Edge-to-Edge Compose 入口与四栏导航
│       │   │   ├── FocusSoundRuntime.kt    # 进程级单例运行时，桥接 UI、前台服务与磁贴
│       │   │   ├── FocusSoundViewModel.kt  # FocusSoundController、PlaybackServiceBridge 与 StateFlow
│       │   │   ├── audio/                  # AmbientAudioPlayer、PcmAudioSink、AndroidAudioTrackSink
│       │   │   ├── data/                   # FocusPersistence、SharedPrefsFocusPersistence
│       │   │   ├── service/                # AmbientPlaybackService、AudioFocusController、
│       │   │   │                           # TimedWakeLockManager、FocusSoundTileService、
│       │   │   │                           # PlaybackNotificationModel
│       │   │   └── ui/                     # FocusScreen、MixerScreen、SleepScreen、StatsScreen、Theme
│       │   └── res/                        # 矢量图标、文案与云端备份排除规则
│       └── test/java/io/focussound/app/    # Controller、AudioFocus、通知/磁贴与 WakeLock 单测
├── docs/
│   ├── SPEC.md                             # 完整 DSP 数学模型、线程模型与状态机技术规格
│   └── architecture/                       # Archify 交互式 HTML、SVG 与 PNG 架构图
├── .github/
│   ├── ISSUE_TEMPLATE/                     # Bug 报告、功能建议与 Issue 配置
│   └── PULL_REQUEST_TEMPLATE.md
├── CONTRIBUTING.md
├── SECURITY.md
├── Makefile
├── settings.gradle.kts
└── LICENSE
```

## 文档、贡献与安全

- **技术规格说明**：[docs/SPEC.md](docs/SPEC.md)
- **贡献指南**：[CONTRIBUTING.md](CONTRIBUTING.md)
- **安全与隐私策略**：[SECURITY.md](SECURITY.md)
- **开源协议**：MIT License — 详见 [LICENSE](LICENSE)
