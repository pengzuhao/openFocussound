# FocusSound（专注之声）

**FocusSound** 是一款完全开源（MIT）、无广告、纯离线运行的原生 Android 应用（Kotlin + Jetpack Compose + Material 3），旨在替代潮汐（Tide）/ Sleep as Android 的环境音与专注/助眠功能。

所有环境音效均通过纯 Kotlin 实时程序化音频合成（Procedural DSP）在独立音频线程中动态生成，**不打包任何 `.mp3`/`.wav` 音频文件**，无订阅付费、无联网权限、无体积膨胀。

## 核心功能

- **7 种实时立体声程序化 DSP 音源（`:core-dsp`）**
  - **白噪声（White Noise）**：基于 SplitMix64 确定性伪随机数的立体声去相关宽带掩蔽声。
  - **粉红噪声（Pink Noise）**：Paul Kellet 七阶 IIR `-3 dB/倍频程`（`1/f`）滤波器。
  - **布朗/红噪声（Brown Noise）**：泄漏积分器 `-6 dB/倍频程`（`1/f²`）低频暖声与直流阻断保护。
  - **雨声（Rain）**：带通滤波粉红噪声雨幕 + 随机泊松触发的立体声水滴谐振脉冲。
  - **海浪（Ocean Waves）**：双低频振荡器（LFO）同步调制动态低通截止频率与浪涌包络，带左右声道海岸相位差。
  - **篝火（Campfire）**：低通布朗噪声壁炉暖底 + 稀疏高频噼啪火花与木炭爆裂瞬态。
  - **双耳节拍（Binaural Beats）**：高精度相位累加立体声正弦振荡器（`200Hz/240Hz` 40Hz 专注、`200Hz/210Hz` 10Hz 平静、`200Hz/206Hz` 6Hz 助眠、`180Hz/182Hz` 2Hz 深睡），支持无咔嗒声平滑变频。
- **多轨混音器与软限幅器**
  - 独立分轨音量与静音控制、平滑增益插值（拖动滑块无拉链噪声）、余弦淡入/淡出包络、`tanh` 软削波限幅器（严格保证输出位于 `[-1.0, 1.0]` 且无 `NaN`/`Inf`），直接输出交错立体声 16-bit PCM 供 Android `AudioTrack` 播放。
- **番茄钟与睡眠淡出引擎**
  - 可配置工作 / 短休息 / 长休息循环（`25/5`、`50/10`、`15/3`、`90/15`）、暂停/继续/跳过/重置及圆形进度环。
  - 睡眠倒计时在结束阶段按余弦曲线平滑衰减音量，归零后自动停止 `AudioTrack` 播放。
  - 本地专注统计（今日专注分钟、完成番茄数、连续打卡天数、7 天柱状图与历史记录）。
- **内置与自定义场景预设**
  - 内置 **Deep Code**、**Rainy Cabin**、**Ocean Night**、**40Hz Flow**，支持自定义混音保存与 JSON 持久化。

## 模块结构

- `core-dsp/`：纯 Kotlin/JVM 音频合成与状态机库（`ProceduralSoundEngine`、`SoundscapeMixer`、`FocusTimerEngine`、`ScenePresetStore`）及 JUnit 单元测试。
- `app/`：Android Jetpack Compose + Material 3 客户端（`AmbientAudioPlayer`、`FocusSoundViewModel` 及专注/混音/睡眠/统计 4 个界面）。
- `docs/SPEC.md`：架构设计、DSP 数学模型、混音限幅规范与音频线程模型说明。

## 构建与测试

环境要求：
- OpenJDK 17
- Android SDK（`compileSdk = 36`，`minSdk = 26`，`targetSdk = 36`）

```bash
# 运行全部 :core-dsp 与 :app 单元测试
make test

# 构建 Debug APK（app/build/outputs/apk/debug/app-debug.apk）
make build

# 运行测试并打包 Debug APK
make check

# 清理构建产物
make clean
```

## 开源协议

MIT License — 详见 [LICENSE](LICENSE)。
