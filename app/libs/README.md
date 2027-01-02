# Android 预编译依赖

[返回文档索引](../../docs/README.md) · [Gradle 依赖](../build.gradle.kts) · [本地 Maven 仓库](../../settings.gradle.kts) · [SHA-256 清单](../../native/prebuilt.sha256)

常规构建直接使用下表中的文件。应用最低支持 Android 8.1（API 27）。Standard 提供 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 和通用 APK。QNN 仅发布 `arm64-v8a` APK。

| 依赖 | 仓库中的位置和用途 | 来源与重建 |
| --- | --- | --- |
| FFmpegKit Next `8.1.0-mpv5` | `app/libs/ffmpeg-kit-next-maven/` 中的 AAR 和 POM，包含 FFmpeg n8.1.2、编解码器与字幕渲染 | [构建、打包和测试](../../native/ffmpeg/README.md) |
| mpv `0.41.0-ffmpeg8.1.2-9` | `app/libs/mpv-runtime-maven/` 中的 AAR 和 POM，播放与媒体探测复用上述 FFmpeg 库 | [构建、USB 输出与验证](../../native/mpv/README.md) |
| ONNX Runtime `1.28.2` | `app/libs/onnxruntime-java-1.28.2.jar`、`libonnxruntime4j_jni.so` 和 `libonnxruntime.so`，供人声分离、对齐与识别使用 | [上游 Android 包](https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip) |
| 语音识别 | 从源码编译 `libsubtitleedit_speech.so` 和 `libsubtitleedit_funasr.so` | [模型和导入说明](#语音识别模型) |
| Qwen 分词器 | `libqwen_tokenizer.so` 用于文本编码和时间戳定位 | [Rust 源码与构建](../../native/qwen-tokenizer/README.md) |
| SenseVoice 和 Fun-ASR-Nano QNN 适配器 | arm64 QNN 版的 libsubtitleedit_funasr_qnn.so | [源码及构建方法](../../native/funasr/README.md) |
| Qualcomm QNN `2.53.0.261127` | QNN 版通过 Gradle 引入 System、HTP、Prepare 和七组 Stub/Skel | [Qualcomm Maven AAR](https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/) |
| LiteRT Qualcomm Dispatch `2.5.0` | QNN 版的 `libLiteRtDispatch_Qualcomm.so` | [Google Maven AAR](https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert-npu-runtime-qualcomm/2.5.0/litert-npu-runtime-qualcomm-2.5.0.aar) |

通用 JNI 库按架构放在 [app/src/main/jniLibs](../src/main/jniLibs/)。这里预置 ONNX Runtime 的两个库和 Qwen 分词器。识别器通过 JNI 共享同一份 ONNX Runtime。QNN 版支持 V68、V69、V73、V75、V79、V81 和 V85，Standard 不打包这些库。

QNN 版由系统在安装时解出原生库，LiteRT-LM 从 `nativeLibraryDir` 发现 Dispatch，语音识别使用同一目录内的 HTP。生成的模型缓存按 QNN 版本隔离。更新运行库时同步检查 `QnnRuntimeAvailability.VERSION`、各芯片库、语音 BIN 的编译与复用，以及 Gemma 4 的预填充和解码。[QNN 适配器构建说明](../../native/funasr/README.md)记录了所用的 SDK 版本。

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

## 语音识别模型

“模型管理”的一键导入使用下表中的量化版本。每个发布页都提供导出代码或对应的源码提交。下载包的版本、文件大小与 SHA-256 固定在 [AsrReleases.kt](../src/main/java/com/subtitleedit/util/asr/AsrReleases.kt)、[FunAsrNanoModel.kt](../src/main/java/com/subtitleedit/util/FunAsrNanoModel.kt)、[FunAsrNpu.kt](../src/main/java/com/subtitleedit/util/FunAsrNpu.kt) 和 [对齐模型下载器](../src/main/java/com/subtitleedit/util/Qwen3ForcedAlignerReleaseDownloader.kt)。

| 模型 | 发布版本 | 识别与时间轴 |
| --- | --- | --- |
| SenseVoice Small | [CPU INT8](https://github.com/nihaina/SenseVoiceSmall-ONNX/releases/tag/v1.0.0) · [QNN 5、8、10 秒](https://github.com/nihaina/SenseVoiceSmall-ONNX/releases/tag/qnn-v1.0.0) | CTC 帧时间。实时字幕使用 CPU 单路滑窗，文件转录可选双路 |
| Fun-ASR-Nano | [完整 INT8 组件](https://github.com/nihaina/funasr-nano-with-ctc/releases/tag/v1.1.0) · [QNN 8 秒编码器](https://github.com/nihaina/funasr-nano-with-ctc/releases/tag/qnn-int8-v1.0.0) | 自回归转录和 CTC 强制对齐。NPU 与 CPU 共用完整组件 |
| Parakeet | [多语种版与日语版 INT8](https://github.com/nihaina/Parakeet-ONNX/releases/tag/v1.0.0) | v3 使用转导器帧时间。日语版可选 TDT 转录加 CTC 对齐或纯 CTC |
| Haas-ja | [Haas-ja-v1.0 INT8](https://github.com/nihaina/Haas-ja-v1.0-ONNX/releases/tag/v1.0.0) | 日语 TDT 转录和帧时间 |
| Qwen3-ASR | [0.6B 与 1.7B INT8](https://github.com/nihaina/Qwen3-ASR-ONNX/releases/tag/v1.0.0) | 可指定语言、自动识别语言和使用热词 |
| Qwen3-ForcedAligner | [0.6B INT8](https://github.com/nihaina/Qwen3-ForcedAligner-0.6B-onnx/releases/tag/v1.2.0) | 可为 Qwen3-ASR 转录或已有文稿生成时间轴 |

手动导入 SenseVoice、Parakeet、Haas-ja 或 Qwen3-ASR 时直接选择对应的完整 ZIP。保留 SenseVoice QNN 压缩包原名，以便区分时长。Fun-ASR-Nano 使用完整组件目录，QNN 编码器可以另行导入发布的模型库。安装中止或文件校验失败时保留原有模型。重置会取消选择，重新一键导入时优先复用本地有效文件。

CPU 模型的主要矩阵使用 INT8 量化，部分运算保留浮点精度。两个 QNN 系列的模型库按每 64 个权重一组保存 INT8 值，导入时在本机展开并编译为 HTP FP16 计算图。BIN 与模型版本、设备和 QNN 运行库绑定。首次编译需预留额外内存和磁盘空间。Standard 版仅提供 CPU 模型。

[识别后端](../src/main/java/com/subtitleedit/util/asr/)通过 [JNI](../src/main/cpp/speech_ort.cpp) 调用 ONNX Runtime。SenseVoice 的声学特征使用 [Kaldi Native Fbank](../src/main/cpp/third_party/asr/kaldi-native-fbank/LICENSE) 和 [KissFFT](../src/main/cpp/third_party/asr/kissfft/COPYING)。Silero VAD 通过 ONNX Runtime 直接运行。Qwen3-ASR 使用与 Fun-ASR 共用的字节级 BPE 分词器，将热词按完整词条放入提示词中。

已移除 Whisper 和 sherpa-onnx 运行库。旧格式文件保留在“其他模型文件”，不会自动转换或用于识别。已验证的 Fun-ASR-Nano v1.1.0 完整组件仍可直接使用。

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
手动导入时请使用 v1.2.0 的 `forced_aligner.int8.onnx` 与 `forced_aligner.int8.onnx.data`，
在模型管理的 Qwen3-ASR 区域同时选择这两个文件，保留原文件名。

JNI 文本编码之后，Kotlin 按 log-mel 有效帧数展开 `<|audio_pad|>`，同步平移
timestamp positions，并用新序列长度构造 attention mask。模型和外部权重缺一时
不会视为已配置。

Qwen 官方当前仓库通常提供 `vocab.json`、`merges.txt`、`tokenizer_config.json` 等六个
tokenizer 配置文件而不提供 `tokenizer.json`。Android JNI 会从这些官方文件重建 ByteLevel
BPE；如果用户提供了转换得到的 `tokenizer.json`，也会优先使用它。
