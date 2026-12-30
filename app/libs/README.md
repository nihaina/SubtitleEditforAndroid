# Android 预编译依赖

[返回文档索引](../../docs/README.md) · [Gradle 依赖](../build.gradle.kts) · [本地 Maven 仓库](../../settings.gradle.kts) · [SHA-256 清单](../../native/prebuilt.sha256)

常规构建直接使用下表中的文件。应用最低支持 Android 8.1（API 27）。Standard 提供 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 和通用 APK。QNN 仅发布 `arm64-v8a` APK。

| 依赖 | 仓库中的位置和用途 | 来源与重建 |
| --- | --- | --- |
| FFmpegKit Next `8.1.0-mpv5` | `app/libs/ffmpeg-kit-next-maven/` 中的 AAR 和 POM，包含 FFmpeg n8.1.2、编解码器与字幕渲染 | [构建、打包和测试](../../native/ffmpeg/README.md) |
| mpv `0.41.0-ffmpeg8.1.2-9` | `app/libs/mpv-runtime-maven/` 中的 AAR 和 POM，播放与媒体探测复用上述 FFmpeg 库 | [构建、USB 输出与验证](../../native/mpv/README.md) |
| ONNX Runtime `1.28.2` | `app/libs/onnxruntime-java-1.28.2.jar`、`libonnxruntime4j_jni.so` 和 `libonnxruntime.so`，供人声分离、对齐与识别使用 | [上游 Android 包](https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip) |
| sherpa-onnx `v2.0.4` | `libsherpa-onnx-jni.so` 和 [Kotlin API](../src/main/java/com/k2fsa/sherpa/onnx/) | [源码与补丁](#sherpa-onnx) |
| Qwen 分词器 | `libqwen_tokenizer.so` 用于文本编码和时间戳定位 | [Rust 源码与构建](../../native/qwen-tokenizer/README.md) |
| Fun-ASR-Nano QNN 适配器 | arm64 QNN 版的 libsubtitleedit_funasr_qnn.so | [源码及构建方法](../../native/funasr/README.md) |
| Qualcomm QNN `2.53.0.261127` | QNN 版通过 Gradle 引入 System、HTP、Prepare 和七组 Stub/Skel | [Qualcomm Maven AAR](https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/) |
| LiteRT Qualcomm Dispatch `2.5.0` | QNN 版的 `libLiteRtDispatch_Qualcomm.so` | [Google Maven AAR](https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert-npu-runtime-qualcomm/2.5.0/litert-npu-runtime-qualcomm-2.5.0.aar) |

通用 JNI 库按架构放在 [app/src/main/jniLibs](../src/main/jniLibs/)。每个 ABI 只保留 ONNX Runtime 的两个库、sherpa JNI 和 Qwen 分词器。应用通过 JNI 调用 sherpa，四个架构均不依赖独立的 C 或 C++ API 库。QNN 版支持 V68、V69、V73、V75、V79、V81 和 V85，Standard 不打包这些库。

QNN 版由系统在安装时解出原生库，LiteRT-LM 从 `nativeLibraryDir` 发现 Dispatch，语音识别使用同一目录内的 HTP。生成的模型缓存按 QNN 版本隔离。更新运行库时同步检查 `QnnRuntimeAvailability.VERSION`、各芯片库、语音 BIN 的编译与复用，以及 Gemma 4 的预填充和解码。现有 sherpa 与 Fun-ASR 适配器的编译头文件版本可见下文及各自的构建说明。

ONNX Runtime 的上游 ZIP 的 SHA-256 为 `01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d`。仓库中各文件的摘要单独记录在清单中。本地 Gemma 4 推理通过 Gradle 引入 LiteRT-LM。7-Zip、TagLib 和 mpv 探测模块由 [CMake](../src/main/cpp/CMakeLists.txt) 构建。组件许可见[第三方声明](../../THIRD_PARTY_NOTICES.md)。

## 检查和升级

在项目根目录用 Git Bash、WSL 或 Linux 运行以下命令。第一条检查文件增减和摘要差异，Release CI 也会执行。第二条需要 Linux 或 WSL 的 `readelf` 和 `unzip`，检查 mpv 与 FFmpeg 的依赖、USB 输出、许可和 ELF 对齐。

```bash
bash native/verify-prebuilt.sh
VERIFY_APKS=0 bash native/mpv/verify-runtime.sh
```

1. 更新二进制时先核对来源和对应 ABI。FFmpegKit 与 mpv 各保留一套 AAR 和 POM。升级坐标时同步修改 Gradle、mpv 的传递依赖及相关重建和验证脚本。
2. 重建 FFmpegKit 时，打包脚本以仓库中的现用 AAR 为模板，先验证再替换。保留模板和 POM，直到新产物验证完成。mpv 只生成自己的 AAR 和 POM。
3. 构建 Standard 与 QNN 的 Debug 和 Release 版本，再运行 `bash native/mpv/verify-runtime.sh` 检查 Standard 通用 APK。涉及编解码、ASR 或 NPU 的改动还需在目标设备上验证。
4. 确认变更符合预期后执行 `bash native/verify-prebuilt.sh --update`，检查 `git diff -- native/prebuilt.sha256`，把清单和依赖一起提交。遇到未预期的差异时先查明原因。

## 查找旧版本

清理前的提交 `cce791f7` 保存了 FFmpegKit `8.1.0`、`8.1.0-mpv1` 至 `mpv4`、mpv 运行库修订号 1 至 8，以及 sherpa 独立 C/C++ 库。需要对照时，可将指定目录导出到当前构建目录之外。以下命令从项目根目录执行，浅克隆需先获取相应历史。

```bash
git archive --format=zip -o ../ffmpeg-mpv4.zip cce791f7 -- app/libs/ffmpeg-kit-next-maven/com/arthenica/ffmpeg-kit-next/8.1.0-mpv4
```

## Fun-ASR-Nano

`subtitleedit_funasr` 通过 CMake 从源码构建。它使用 [ONNX Runtime API 26 头文件](../src/main/cpp/third_party/onnxruntime/)
和上表中随 APK 打包的 `libonnxruntime.so`。升级时一并核对 `OrtGetApiBase`、四种 ABI 和
内存加载模型时外部参数文件的路径。详见[计算图补丁与验证](../../native/funasr/)。

## sherpa-onnx

使用 [sherpa-onnx v2.0.4](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4)，源码提交 `4d40f91e0ddedf4bc7937aee5a2ca5862785a745`。在上游源码根目录按以下顺序应用补丁。

```bash
patches=/path/to/SubtitleEditforAndroid/app/libs
git apply "$patches/sherpa-onnx-v2.0.4-sensevoice-ctc-durations.patch"
git apply "$patches/sherpa-onnx-v2.0.4-qwen3-asr-detected-language.patch"
git apply "$patches/sherpa-onnx-v2.0.4-qwen3-asr-hotword-cache.patch"
git apply "$patches/sherpa-onnx-v2.0.4-vad-pcm16.patch"
```

构建使用 Android API 26、NDK `28.2.13676358`、静态 libc++ 和共享 ONNX Runtime 1.28.2，启用 JNI、TTS 和说话人分离。新版 kaldifst 用到了 `LINK_LIBRARY:WHOLE_ARCHIVE`，需要 CMake 3.24 或更高版本。仅 arm64-v8a 启用 `SHERPA_ONNX_ENABLE_QNN=ON`，使用 QAIRT 2.40.0.251030 的头文件。Haas TDT 兼容修复已由上游 [#4310](https://github.com/k2-fsa/sherpa-onnx/pull/4310) 合入。每个 ABI 只复制去除调试符号后的 `libsherpa-onnx-jni.so`。

同步上游 Kotlin API 时需保留本地 `Vad.kt` 的 PCM16 接口和 `Qwen3HotwordTokenizer.kt`。v2.0.4 的 JNI 会读取 `OfflineModelConfig.w2vBertCtc` 以及离线、在线配置中的 `kaldi`，需同时更新 `OfflineRecognizer.kt`、`OnlineRecognizer.kt` 和 `KaldiModelConfig.kt`。

核对版本时，`VersionInfo.version` 返回 `2.0.4`，`VersionInfo.gitSha1` 返回[上游 version.cc](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.4/sherpa-onnx/csrc/version.cc) 写入的父提交 `a6201488`。构建源码以发布标签指向的 `4d40f91e` 为准。

补丁统计 CTC greedy search 中连续相同非 blank token 的帧数，并由通用 CTC 结果转换器输出秒单位的
`durations`；SenseVoice、QNN/Ascend CTC 路径也复用这套转换。它不是基于指定文本的强制对齐，
而是 CTC 贪心解码中每个 token 连续占用的输出帧数，因此 Parakeet CTC 也会返回对应的 `durations`。

`vad-pcm16` 补丁和 Kotlin `Vad` 接口需一同更新。Android 直接传入交错的小端 PCM16 缓冲区，每块最多 16 帧。原生层按原顺序每 512 个采样点调用一次 Silero。固定分段只计算完整帧的概率，流式检测保留尾帧并在区间末尾刷新。仅需语音边界时，`popBounds` 返回起点与采样数。

### Qwen3-ASR 热词

Qwen3-ASR 和 Fun-ASR-Nano 共用词表界面和 JSON 格式 `{"hotwords":["USB DAC","采样率"]}`，开关与词表分别保存。
Qwen3-ASR 使用 sherpa-onnx 的 `hotwords` 流选项。原生层将英文逗号分隔的词条用空格连接，放入 system 消息。
`Qwen3HotwordTokenizer.measureNative` 使用同一分词器计算相对空提示的增量，返回可用的连续完整词条数和实际 Token 数。
识别时按解码器 KV 长度保留音频和文本生成空间，热词最多占用 128 Token。超长旧词表只取能放下的前缀，保留原设置。
每个识别器缓存空提示和最近一次非空热词的提示头。热词预算和推理使用相同的系统提示构造逻辑，包括上游对 Rumble-2-Flash 默认控制标记的处理。各段仍独立处理语言、音频和 KV 状态。

### Qwen3-ForcedAligner 实验接口

Qwen3-ASR 的生成式解码不会返回 token 时间。项目现在包含一个独立的 ONNX 对齐推理内核：
`com.subtitleedit.util.Qwen3ForcedAlignerOnnx`。它对应 Qwen 官方
`Qwen3-ForcedAligner-0.6B` 的 token-classification 结构，输入为：

- `input_ids`：`int64[1, sequence]`
- `input_features`：`float[1, mel_bins, frames]`
- `attention_mask`：`int64[1, sequence]`
- `feature_attention_mask`：`int64[1, frames]`（与官方 `Qwen3ASRProcessor` 输出一致）

输出 `logits` 的每一行是一个 timestamp 类别，官方模型的类别步长为 80 ms。调用方将文本单元
编码成两个 timestamp placeholder 位置（开始、结束），推理结果会转换为
`ForcedAlignmentUnit`，再由 `ForcedAlignmentSegmenter` 按静音间隔生成字幕段。

模型管理中的一键下载会从项目 Release 安装 ONNX、外部权重和官方 tokenizer。只做文稿对齐时，
可直接使用这一组文件；先转录再对齐的流程仍需要配置 Qwen3-ASR 模型。模型未配置时，
现有 Qwen3-ASR 仍按语音段生成字幕。

仓库中的 `tools/export_qwen3_forced_aligner_onnx.py` 使用官方 `qwen-asr` 和 PyTorch
导出动态音频/文本长度模型，桌面参考校验见 [ForcedAligner 导出和验证说明](../../tools/README_qwen3_forced_aligner.md)。
FP32 产物为 `.onnx` 与同名 `.onnx.data` 两个文件，需在模型管理的 Qwen3-ASR 区域
同时多选导入，保留原文件名。应用会在同一暂存目录中校验后整组安装，并显示导入进度。

JNI 文本编码之后，Kotlin 按 log-mel 有效帧数展开 `<|audio_pad|>`，同步平移
timestamp positions，并用新序列长度构造 attention mask。模型和外部权重缺一时
不会视为已配置。当前桌面数值验证和单元测试不代表已经完成真机内存/性能验证。

Qwen 官方当前仓库通常提供 `vocab.json`、`merges.txt`、`tokenizer_config.json` 等六个
tokenizer 配置文件而不提供 `tokenizer.json`。Android JNI 会从这些官方文件重建 ByteLevel
BPE；如果用户提供了转换得到的 `tokenizer.json`，也会优先使用它。
