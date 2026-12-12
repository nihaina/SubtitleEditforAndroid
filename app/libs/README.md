## Foxlet Translate 0.5.0

`foxlet-v0.5.0.aar` 保留[上游发行版](https://github.com/yinvoke/foxlet-translate/releases/tag/v0.5.0)的 JVM SDK，
原生库以 Android 8.0（API 26）、ARM64 为目标重新编译。构建和打包步骤见 `native/foxlet/README.md`。
当前 AAR 的 SHA-256 为 `f0a5afe611f54251ae177a74074ae2179d810b6839d686274e6f2b9d754cabba`。
JVM SDK 使用 Kotlin 2.4 元数据。AAR 不另带 `libc++_shared.so`，复用应用已有的 C++ 运行库。
模型不随 AAR 分发，运行时由 WorkManager 调度 SDK 的应用内下载。

## FFmpegKitNext

当前应用使用 `ffmpeg-kit-next:8.1.0-mpv5`，在下述构建配置上新增 x265 4.2、
Xvid 1.3.7、libaom 3.12.1 和 Theora 1.1.1，分别提供 HEVC、Xvid、AV1 和
Theora 软件编码，并增加 Speex 1.2.1、OpenCORE AMR 0.1.6、VisualOn AMR-WB 0.1.3 和 GSM 1.0.16。
字幕烧录使用新增的 libass 0.17.4，以及 FreeType、FriBidi、HarfBuzz、Fontconfig 字体依赖。
构建、打包及兼容性检查步骤见 `native/ffmpeg/README.md`。
原有 `8.1.0` 和 `8.1.0-mpv1` 产物保留，以下校验值属于原始 `8.1.0` 产物。

FFmpegKitNext 8.1.0 的本地 Maven 产物位于：

```text
app/libs/ffmpeg-kit-next-maven/com/arthenica/ffmpeg-kit-next/8.1.0/
```

该 AAR 使用上游 `android-r27d` profile 在 API 24 上构建，包含
`armeabi-v7a`、`arm64-v8a`、`x86` 和 `x86_64`。重新生成时使用：

```bash
./nix-android.sh \
  -p android-r27d \
  --enable-android-zlib \
  --enable-android-media-codec \
  --enable-gpl \
  --enable-lame \
  --enable-libvpx \
  --enable-libvorbis \
  --enable-opus \
  --enable-x264 \
  --disable-arm-v7a-neon
```

当前本地产物按上述配置构建，启用 Android zlib 与 MediaCodec，并额外包含 `libmp3lame`、`libx264`、`libvpx`、
`libvorbis` 和 `libopus` 编码器。启用 `x264` 后，FFmpegKit 产物按 GPLv3
分发；不要将它与未启用 GPL 的旧 AAR 混用。

AAR SHA-256：

```text
CA186ABB26A43B45D1DBC526A10787544D5BF150F23C192532DF4E46D8F2733A
```

## ONNX Runtime Java

ONNX Runtime 1.28.2 的 Java API 位于：

```text
app/libs/onnxruntime-java-1.28.2.jar
```

四个 ABI 对应的 `libonnxruntime4j_jni.so` 位于 `app/src/main/jniLibs/`。
这些文件提取自 sherpa-onnx Android 构建使用的上游包：

```text
https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip
```

原始包 SHA-256：

```text
01518867F78241138B6AA25925802E843A4FA9085AF8D303D49E35BBB52AFF4D
```

## sherpa-onnx

## ✅ 集成已完成

sherpa-onnx v2.0.3 集成了 CTC duration 等项目补丁。Qwen3-ASR 热词使用 sherpa-onnx 自带的每流 `hotwords` 选项。

### 集成内容

1. **Kotlin API 源码**

   - 位置：`app/src/main/java/com/k2fsa/sherpa/onnx/`
   - 包含所有必需的 API 类（OfflineRecognizer、OfflineStream 等）
2. **Native 库文件**

   - 位置：`app/src/main/jniLibs/`
   - 四个 ABI 的 `libsherpa-onnx-jni.so`、`libsherpa-onnx-c-api.so` 和 `libsherpa-onnx-cxx-api.so` 均由 v2.0.3 应用项目补丁后重新构建，并移除调试符号
   - 使用 Android NDK `28.2.13676358`，链接项目内的 ONNX Runtime `1.28.2`
   - arm64-v8a 额外启用 `SHERPA_ONNX_ENABLE_QNN=ON`
   - 支持架构：
     - arm64-v8a (主流 64 位设备)
     - armeabi-v7a (32 位设备)
     - x86 (模拟器)
     - x86_64 (64 位模拟器)

### 使用方法

直接在代码中导入使用：

```kotlin
import com.k2fsa.sherpa.onnx.*

val recognizer = OfflineRecognizer(config)
```

### 源文件

- 发布页：https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3
- 源码提交：`38016c6e0622e90bf417c35e8b47e0eb805af417`
- CTC 补丁：`app/libs/sherpa-onnx-v2.0.3-sensevoice-ctc-durations.patch`
- Qwen3 语言补丁：`app/libs/sherpa-onnx-v2.0.3-qwen3-asr-detected-language.patch`
- Qwen3 热词计数和缓存补丁：`app/libs/sherpa-onnx-v2.0.3-qwen3-asr-hotword-cache.patch`
- Haas TDT 兼容补丁：`app/libs/sherpa-onnx-v2.0.3-haas-tdt.patch`（上游 #4310）

在 sherpa-onnx v2.0.3 源码根目录应用补丁：

```bash
git apply /path/to/SubtitleEditforAndroid/app/libs/sherpa-onnx-v2.0.3-sensevoice-ctc-durations.patch
git apply /path/to/SubtitleEditforAndroid/app/libs/sherpa-onnx-v2.0.3-qwen3-asr-detected-language.patch
git apply /path/to/SubtitleEditforAndroid/app/libs/sherpa-onnx-v2.0.3-qwen3-asr-hotword-cache.patch
git apply /path/to/SubtitleEditforAndroid/app/libs/sherpa-onnx-v2.0.3-haas-tdt.patch
```

补丁统计 CTC greedy search 中连续相同非 blank token 的帧数，并由通用 CTC 结果转换器输出秒单位的
`durations`；SenseVoice、QNN/Ascend CTC 路径也复用这套转换。它不是基于指定文本的强制对齐，
而是 CTC 贪心解码中每个 token 连续占用的输出帧数，因此 Parakeet CTC 也会返回对应的 `durations`。

### Qwen3-ASR 热词

Qwen3-ASR 和 Fun-ASR-Nano 共用词表界面和 JSON 格式 `{"hotwords":["USB DAC","采样率"]}`，开关与词表分别保存。
Qwen3-ASR 使用 sherpa-onnx 的 `hotwords` 流选项。原生层将英文逗号分隔的词条用空格连接，放入 system 消息。
`Qwen3HotwordTokenizer.measureNative` 使用同一分词器计算相对空提示的增量，返回可用的连续完整词条数和实际 Token 数。
识别时按解码器 KV 长度保留音频和文本生成空间，热词最多占用 128 Token。超长旧词表只取能放下的前缀，保留原设置。
每个识别器缓存空提示和最近一次非空热词的提示头。各段仍独立处理语言、音频和 KV 状态。

热词补丁只需重建四个 ABI 的 `libsherpa-onnx-jni.so`，无需替换独立的 C 和 C++ API 库。
使用 Android API 26、NDK r28c、静态 libc++、共享 ONNX Runtime，启用 JNI、TTS 和说话人分离。
arm64-v8a 启用 QNN，使用 QAIRT 2.40.0.251030 的头文件。其余 ABI 关闭 QNN。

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
导出动态音频/文本长度模型，桌面参考校验见 `tools/README_qwen3_forced_aligner.md`。
FP32 产物为 `.onnx` 与同名 `.onnx.data` 两个文件，需在模型管理的 Qwen3-ASR 区域
同时多选导入，保留原文件名。应用会在同一暂存目录中校验后整组安装，并显示导入进度。

JNI 文本编码之后，Kotlin 按 log-mel 有效帧数展开 `<|audio_pad|>`，同步平移
timestamp positions，并用新序列长度构造 attention mask。模型和外部权重缺一时
不会视为已配置。当前桌面数值验证和单元测试不代表已经完成真机内存/性能验证。

Qwen 官方当前仓库通常提供 `vocab.json`、`merges.txt`、`tokenizer_config.json` 等六个
tokenizer 配置文件而不提供 `tokenizer.json`。Android JNI 会从这些官方文件重建 ByteLevel
BPE；如果用户提供了转换得到的 `tokenizer.json`，也会优先使用它。

### 注意事项

- 无需额外的 AAR 依赖
- Native 库会根据设备架构自动加载
- 确保 minSdk >= 24 (Android 7.0)
