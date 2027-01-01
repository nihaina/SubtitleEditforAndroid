# TsumugiSub (SubtitleEditforAndroid)

[![Android](https://img.shields.io/badge/Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/nihaina/SubtitleEditforAndroid/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Jetpack Compose](<https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white>)](https://developer.android.com/jetpack/compose)
[![API](https://img.shields.io/badge/API-27%2B-brightgreen?style=for-the-badge)](https://developer.android.com/about/versions/oreo/android-8.1)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=for-the-badge)](LICENSE)

> 一款专为 Android 端打造、功能丰富的开源字幕编辑与音视频处理工具。
> [在线项目主页](https://nihaina.github.io/SubtitleEditforAndroid/) · [Releases 下载](https://github.com/nihaina/SubtitleEditforAndroid/releases) · [问题反馈 (Issues)](https://github.com/nihaina/SubtitleEditforAndroid/issues)

由于本人在翻译音声时，不方便使用电脑，想在手机上修改发现手机上没有可用的字幕工具。于是根据个人的使用需求制作了该软件。该项目的操作逻辑主要按照我个人的使用习惯来做，需要什么功能或者有什么bug可以提，看到了会及时回应

---

## 界面预览

### 核心编辑与工具入口

| 目录浏览 | 字幕与波形编辑（波形图） |
| :------: | :----------------------: |
| <img src="docs/assets/screenshots/screen_01_current.png" alt="目录浏览" width="220"> | <img src="docs/assets/screenshots/screen_11_editor.png" alt="字幕与波形编辑（波形图）" width="220"> |

| 字幕与波形编辑（频谱图） | 工具箱 |
| :----------------------: | :----: |
| <img src="docs/assets/screenshots/screen_12_spectrogram.png" alt="字幕与波形编辑（频谱图）" width="220"> | <img src="docs/assets/screenshots/screen_02_tools.png" alt="工具箱" width="220"> |

### AI 识别、翻译与音视频处理

| 语音转字幕 | 人声分离 | AI 字幕处理 |
| :--------: | :------: | :---------: |
| <img src="docs/assets/screenshots/screen_03_asr.png" alt="语音转字幕" width="220"> | <img src="docs/assets/screenshots/screen_04_vocal_sep.png" alt="人声分离" width="220"> | <img src="docs/assets/screenshots/screen_05_ai_translate.png" alt="AI 字幕处理" width="220"> |

| 文稿匹配 | 音视频处理 | 设置中心 |
| :------: | :--------: | :------: |
| <img src="docs/assets/screenshots/screen_06_transcript_match.png" alt="文稿匹配" width="220"> | <img src="docs/assets/screenshots/screen_07_media_process.png" alt="音视频处理" width="220"> | <img src="docs/assets/screenshots/screen_08_settings.png" alt="设置中心" width="220"> |

### 音声模式与听音统计

| 媒体库 | 听音数据统计 |
| :----: | :----------: |
| <img src="docs/assets/screenshots/screen_09_media_library.png" alt="媒体库" width="220"> | <img src="docs/assets/screenshots/screen_10_stats.png" alt="听音数据统计" width="220"> |

---

## 主要功能详细说明

### 1. 字幕编辑与波形打轴

- **多格式与多编码支持**：原生支持 `SRT`、`LRC`、`WebVTT`、`TXT` 等常见字幕格式；内置自动字符集检测（支持 UTF-8、GBK、BIG5 等多种编码），避免乱码。
- **可视化与源码双视图**：支持点击条目直接编辑时间轴与正文，也可一键切换至源码视图进行纯文本级微调并同步预览差异。
- **批量编辑与撤销重做**：支持多选字幕条目进行批量复制、粘贴、删除，支持毫秒/秒/分/小时级别的批量时间偏移，以及完整的操作历史记录（Undo/Redo）。
- **波形图与频谱打轴**：支持打开 `mp3`、`wav`、`flac` 等音频或视频文件，实时渲染波形与频谱；支持在波形图上直接拖拽调整起止时间、长按快速打轴、快速拆分当前字幕、调节波形增益及倍速播放对照。
- **编辑器内快捷辅助**：支持针对选中字幕片段进行**局部快速语音转录**、**快速 AI 翻译**、**TTS 语音朗读对照**，以及 WebVTT 样式（字体、颜色、对齐、坐标）可视化编辑。
- **草稿箱**：支持手动保存编辑草稿并在草稿列表中预览或随时恢复，防止误操作丢失进度。

### 2. 语音转字幕与文稿匹配（离线 ASR）

- **本地语音识别** 支持 SenseVoice、Fun-ASR-Nano、Parakeet、Haas-ja 和 Qwen3-ASR。CPU 通过 ONNX Runtime 推理，模型管理提供 INT8 一键导入。
- **VAD 语音分段**：支持配置与更换 VAD 模型及分段参数，精准切分长音频中的有效语音段，提升识别准确率。
- **QNN NPU 硬件加速** 支持兼容骁龙设备上的 SenseVoice、Fun-ASR-Nano 和 Gemma 4 文本推理。
- **文稿匹配（强制对齐）**：提供纯文本文稿（`.txt`）与对应音频文件，基于 Qwen 强制对齐能力一键输出带精确时间戳的字幕文件。
- **批量与任务控制**：支持同时选择多个音视频文件批量处理，实时查看进度与详细运行日志，支持随时中断取消。

### 3. 本地人声分离（HTDemucs ONNX）

- **完全离线分离**：通过 ONNX Runtime 在手机本地运行 HTDemucs 模型，无需上传云端。
- **多音轨输出**：支持输出 **Vocals（人声）**、**Drums（鼓组）**、**Bass（贝斯）**、**Other（其他伴奏）** 四个独立音轨。
- **智能模型调度**：兼容通用四轨模型与 FT 单音轨模型；导出单音轨时优先调用对应 FT 模型以获得更佳质量，多音轨输出时自动使用通用模型一次生成。

### 4. AI 翻译与本地大模型

- **云端 AI 翻译**：支持自定义 AI 服务平台、API Key、模型名称与目标语言；采用顺序发送与上下文延续策略，支持在编辑器内对选中字幕进行即时翻译预览，也可在「AI 字幕处理」中对多个字幕文件一键批量翻译。
- **本地离线 LLM** 在 64 位设备上通过 LiteRT-LM 独立进程运行 Gemma 4 E2B 和 E4B，支持文字、图片和音频输入，以及离线字幕翻译与标点预测。
- **页面翻译**：在「设置 → 页面翻译」中选择谷歌翻译（默认，无需密钥）或百度翻译（需填写通用翻译 API 的 APP ID 和密钥）。预览时会将待翻译的名称或文本发送给所选服务，原文件和文件名保持不变。

### 5. 音视频处理与格式转换

- **音视频转换与混流**：基于 `FFmpegKitNext`，支持常见音频、视频格式互转（含硬件编解码器选择）、从视频中提取音频、音视频流合并（Mux）以及音量、声道、码率、分辨率调节。
- **音频标签与封面编辑**：基于 `TagLib`，支持查看和修改音频文件的元数据标签（标题、艺术家、专辑等）、内嵌歌词及专辑封面导出/替换。
- **字幕批量转换与格式整理**：支持批量转换 `SRT / LRC / WebVTT` 格式，并提供「格式编辑器」用于批量处理全角/半角转换、空格替换、符号规范化等操作。

### 6. 音声模式（内置播放器与媒体库）

- **目录直连与媒体库分类**：开启「音声模式」后，既可从目录直接点播本地音视频，也可添加常听文件夹至媒体库，自动按**专辑、歌手/艺术家、文件夹、收藏**整理曲目。
- **同步字幕与多形态显示**：基于 `mpv-android` 播放内核，播放时自动加载并高亮同步字幕/LRC 歌词，支持点击字幕跳转进度；支持**桌面悬浮窗字幕**、**状态栏歌词**及**画中画（PiP**模式。
- **丰富播放控制**：支持倍速播放、自定义均衡器、响度控制、定时关闭、USB 音频设备输出支持，以及可自定义的视频滑动手势（亮度记忆/自动亮度、音量、进度调节）。
- **听音数据统计**：自动记录播放历史与时长，以热力图及排行形式展示每日听音统计与常听曲目。

### 7. 文件管理与压缩包支持

- **内置文件浏览器**：支持多路径快速切换、收藏常用目录、目录内搜索、批量重命名（含历史记录与冲突处理）及文件详细属性查看。
- **原生 7-Zip 支持**：内置 `7zip` 原生库，支持直接预览压缩包内目录结构、输入密码解压以及本地打包压缩，无需频繁切换外部解压软件。

---

## 版本选择与安装

应用最低支持 **Android 8.1（API 27）**，可在 [Releases 页面](https://github.com/nihaina/SubtitleEditforAndroid/releases) 下载对应 APK。

- **普通版（Standard）**：适合绝大多数设备。现代手机通常选择 `arm64-v8a`；若不确定设备架构，可选择 `universal` 通用包。
- **QNN 版（QNN）** 仅提供 `arm64-v8a` 架构。语音识别与 Gemma 4 共用一套 QNN 2.53 运行库，升级后如提示旧版语音模型 BIN 失效，请重新导入生成本机缓存。

两个版本的 Android 应用 ID 均为 `com.TusmugiSub`（区分大小写）。原包 `com.subtitleedit` 可以与新包共存。安装新包不会自动继承旧应用的设置、模型和私有文件。迁移时请先保留旧应用，导出设置并备份需要的文件，在新应用中导入和核对后再决定是否卸载旧版。

---

### 离线 Gemma 4

在「模型管理 → Gemma 4 模型」中选择 CPU 或 NPU。两种模式分别记住模型，切换后到「AI 设置」重新加载。

- **CPU** 使用通用多模态模型，可在「LLM 配置」中优先使用 GPU。可下载 E2B（约 2.59 GB）或 E4B（约 3.66 GB），也可手动选择对应的 `.litertlm` 文件。
- **NPU** 需要 arm64 QNN 版。点击下载按钮，选择标有「本机」的社区编译包，也可手动导入同一文件。当前支持文字聊天和字幕处理，隐藏 GPU 和 MTP 设置。模型与芯片不兼容时会提示错误。切回 CPU 可继续使用原通用模型和 GPU 偏好。详见[各芯片的可用模型与实测结果](docs/performance/2026-12-30-gemma4-npu.md)。

系统文档选择器导入的文件会优先通过文件描述符读取。若文档提供方不支持直读，首次加载时需要额外的模型副本空间。引擎还会生成可再生的加速缓存。

在「AI 设置」中选择本地服务并加载模型。上下文默认为 4000 tokens，温度为 1.0，Top-K 为 64，Top-P 为 0.95，与 [Gallery 的 Gemma 4 配置](https://github.com/google-ai-edge/gallery/blob/1.0.25/model_allowlists/1_0_25.json)一致。已保存的参数会保留，可在 LLM 配置中点击「恢复 Gemma 4 默认参数」。思考模式默认关闭，开启后沿用可调整的思考预算。

「LLM 配置 → 自动压缩上下文」默认开启。聊天、字幕翻译和标点预测时，如果加上本次输入后预计超过窗口的 75%，本地模型会先总结此前对话，尽量保留任务约束、人名和固定译名。空间不足或摘要失败时，按剩余空间保留最近的完整对话轮次。摘要只用于后续推理，不会改写聊天记录或写入译文。关闭后只裁剪历史，不再生成摘要。

GPU 自适应多 token 预测（MTP）默认关闭，可在「LLM 配置」中手动开启。MTP 会占用额外内存。模型加载后，AI 设置中的「GPU + MTP」表示预测器已加载，运行时根据实际速度决定何时使用。初始化失败时依次尝试普通 GPU 和 CPU。修改加速方式、MTP 或上下文大小后需重新加载。

在聊天输入框旁点击「+」可添加图片或最长 30 秒的音频。聊天记录只保存附件名称和对话文字，重新打开记录后需要重新添加原始附件才能再次分析。新回复分别显示首个 token 的等待时间和后续解码速度。只有一个输出片段时不显示解码速度，旧记录仍显示包含首个 token 等待时间的平均速度。

使用本地模型的字幕文件按队列顺序逐个处理，云端文件仍遵循「同时处理文件数」。32 位 APK 保留其他功能，不提供本地 Gemma 4 推理。

## 本地构建

[项目文档索引](docs/README.md) 汇总了功能说明、原生库构建方法和历次性能记录。常规构建直接使用仓库中的[预编译依赖](app/libs/README.md)，无需另行下载旧版 AAR。可在 Git Bash、WSL 或 Linux 运行 `bash native/verify-prebuilt.sh` 核对文件清单和 SHA-256。

### 环境要求

- **JDK**: 17
- **Android SDK**: Platform 37，Build Tools 36.0.0（`minSdk = 27`，`targetSdk = 34`）
- **NDK & CMake**: NDK `28.2.13676358`，CMake `3.22.1`

### 构建命令

```bash
# 1. 克隆仓库
git clone --depth 1 https://github.com/nihaina/SubtitleEditforAndroid.git
cd SubtitleEditforAndroid

# 2. 构建 Debug APK
bash ./gradlew :app:assembleStandardDebug   # 普通版
bash ./gradlew :app:assembleQnnDebug        # arm64 QNN 版

# 3. 构建 Release APK
bash ./gradlew :app:assembleStandardRelease # 普通版
bash ./gradlew :app:assembleQnnRelease      # arm64 QNN 版
```

`--depth 1` 只下载当前版本。需要完整历史时可省略该参数，或在浅克隆中运行 `git fetch --unshallow`。在 Windows PowerShell 中请将 `bash ./gradlew` 换成 `.\gradlew.bat`。

构建完成后，导出的 APK 位于 `app/build/outputs/apk/<flavor>/<buildType>/export/` 目录（命名格式如 `TsumugiSub-release-<version>-<abi>[-qnn].apk`）。

### 持续集成与设备回归

[Android CI](.github/workflows/android-ci.yml) 在推送到 `main`、向 `main` 提交 PR 或手动触发时并行执行三组检查。

- 运行 Standard 单元测试，构建 Standard 和 QNN Debug APK。
- 校验本地原生依赖和 Maven 元数据，构建两个 Release 版本，检查 R8 映射、应用 ID、启动入口、调试标志和原生 ABI。CI 无需正式签名密钥，也不发布 Release APK。
- 在 API 35 x86_64 模拟器上运行 [关键设备测试](tools/ci_device_tests.py)，覆盖文件操作、重建恢复、编辑器增量同步、波形、媒体转换和设置。失败、跳过或缺少预期测试都会使检查失败。模拟器日志与测试记录保留 7 天。QNN 硬件推理仍需在兼容的高通设备上验证。

本地复测使用独立的 `com.TusmugiSub.ci` 和 `com.TusmugiSub.ci.test`。以下命令适用于 ARM64 设备，x86_64 模拟器请将两处 `arm64-v8a` 改成 `x86_64`。将 `SERIAL` 换成 `adb devices` 显示的序列号。安装后请在系统设置中为测试应用授予文件管理权限，再运行最后一条命令。

```bash
bash ./gradlew -PciDeviceTests=true -Pandroid.injected.build.abi=arm64-v8a :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest -x :app:exportStandardDebugApks
adb -s SERIAL install -t app/build/intermediates/apk/standard/debug/app-standard-arm64-v8a-debug.apk
adb -s SERIAL install -t app/build/intermediates/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk
python3 tools/ci_device_tests.py --serial SERIAL
```

常规构建不传 `-PciDeviceTests=true`。Kotlin、JNI 和测试类名继续使用 `com.subtitleedit` 命名空间，手动运行常规测试包时使用 `com.TusmugiSub.test/androidx.test.runner.AndroidJUnitRunner`。

### Windows 音视频集成测试

在 Windows x64 上使用 Python 3.9+ 运行 `python native/ffmpeg/test-host.py`。脚本会下载并校验与 Android 端 FFmpeg 版本一致的 FFmpeg 和 FFprobe，然后运行媒体转换、封面及标签集成测试。工具和临时文件保存在项目的 `.cache/ffmpeg-host/`，无需修改系统 PATH。

仅准备和检查环境可加 `--check`。工具包和 Gradle 依赖已缓存时可加 `--offline`。

Windows 包与 Android 包内的 libtheora 版本不同。已准备好 FFmpegKit 源码的机器可在 WSL 中运行 `bash native/ffmpeg/test-reference.sh`，用 Android 所用版本的源码对照检查 Theora 解码和 AAC 7.0 声道布局。详见 [FFmpeg 测试环境说明](native/ffmpeg/README.md#windows-host-tests)。

## 快速使用指南

1. **编辑字幕与波形打轴**：在「目录」页点击字幕或音视频文件进入编辑器。点击条目可修改时间轴与文本；长按条目可唤出更多菜单；勾选多条后点击「对勾选字幕操作」可进行批量处理。打开关联音频后，可在上方波形图拖动字幕边界或长按快速打轴按钮进行打轴，建议随时使用「草稿箱」保存进度。
2. **使用语音转字幕** 在「设置 → 模型管理」中选择语音识别模型并一键导入，然后在「工具 → 语音转字幕」选择模型、分段方式和输出格式。升级后，已停用的旧模型文件保留在「其他模型文件」，请重新导入[当前支持的模型](app/libs/README.md#语音识别模型)。
3. **配置 AI 翻译**：在「设置」中配置 AI 服务地址、API Key 与模型后，即可在编辑器中长按字幕进行单条/多选翻译，或在「工具 → AI 字幕处理」中批量翻译整个字幕文件。
4. **开启音声模式**：在「目录」页右上角点击音声模式图标（或在「设置」中开启），底部导航栏将切换为「媒体库」与「数据统计」，在「媒体库 → 文件」中添加本地文件夹即可自动扫描归类并播放。

## 开源协议与鸣谢

本项目采用 [GPL-3.0](LICENSE) 开源协议授权。第三方组件的版权与许可信息请参阅[第三方声明](THIRD_PARTY_NOTICES.md)。

## 鸣谢

本项目在开发过程中，部分核心功能基于以下项目实现，感谢大佬的开源！

语音转字幕使用 [ONNX Runtime](https://github.com/microsoft/onnxruntime)、[Kaldi Native Fbank](https://github.com/csukuangfj/kaldi-native-fbank) 和 [KissFFT](https://github.com/mborgerding/kissfft)。[模型和导出脚本](app/libs/README.md#语音识别模型)

人声分离：[github.com/demixr/demixr-app](https://github.com/demixr/demixr-app)

本地推理使用 [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM)，模型配置与多模态聊天参考 [Google AI Edge Gallery](https://github.com/google-ai-edge/gallery)。

页面翻译参考：[沙拉查词](https://github.com/crimx/ext-saladict)

## ~~画饼~~后续更新规划

在线模式，可以在软件里在线搜索音声并下载

添加音频无损切割，无损合并

视频字幕的相关工作流程适配

更多字幕格式适配

声音方向识别

部分功能使用悬浮窗进行快捷操作

......

欢迎提交 Issue 反馈问题或建议，也欢迎提交 Pull Request 共同完善！
