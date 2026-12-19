# Fun-ASR-Nano INT8 CPU 解码

`subtitleedit_funasr` 与应用共用 ONNX Runtime 动态库。模块使用 C++ 头文件中的 RAII 包装和 `OrtGetApiBase`，无需安装额外推理库。Kotlin 负责特征、提示词、分词、异常重试、数字恢复、毫秒时间轴与字幕合并。

每个任务持有一组只读模型会话。每路各有两组交替使用的 KV 缓冲区，按 16 个位置扩容。每段通过独立的句柄持有编码结果和音频向量，重试期间保留原段数据。模型有 56 个 KV 输出，每个位置每组占 224 KiB。启用双路后，内存需求会随热词长度和实际输出增长。

## 可选的 QNN 编码器

arm64 QNN 版在 SM8650 上可选择 [8 秒 FP16 或 W8A16 模型](https://github.com/nihaina/funasr-nano-with-ctc/releases/tag/qnn-sm8650-v1.0.0)。应用复用 v1.1.0 INT8 目录。只替换音频编码器，按实际帧数传入注意力和卷积掩码，裁掉填充行后交给适配器和 CTC。固定分段使用 8 秒上限，VAD 和打轴模式下过长的输入也会切分。单个 HTP 上下文预取下一段，CPU 顺序生成。CPU 双路设置单独保留。

[适配器源码](qnn_encoder.cpp) 使用 QAIRT 2.40.0.251030 头文件。常规 Gradle 构建直接使用 QNN 目录的预编译库。需要更新适配器时，设置 ANDROID_NDK_HOME 和 QNN_SDK_ROOT，运行以下命令并检查校验清单差异。

```sh
bash native/funasr/build-qnn.sh
bash native/verify-prebuilt.sh --update
bash native/verify-prebuilt.sh
```

## Prefill 补丁

在安装了 `onnx` 的 Python 环境中运行以下命令即可重新生成 [FunAsrPrefill.kt](../../app/src/main/java/com/subtitleedit/util/FunAsrPrefill.kt) 的差异数据。脚本只读取原始图并在终端输出摘要及 Base64。

```powershell
python native/funasr/prefill.py <模型目录>/models/qwen3_prefill.int8.onnx
```

保留全序列的动态量化，将最后一个位置的 Gather 前移到词表 MatMulInteger 之前。应用校验原始图和改写图两份 SHA-256，在内存中用原始目录解析外部参数。图不匹配或优化图初始化失败时加载原始图。KV 输出绑定失败时交由运行库分配，原生模块初始化失败时使用 Kotlin 单路。

## 复测

单元测试覆盖按序输出、同窗拆分、两个通道同时发起扩展选区重试、失败和取消。使用独立的 `-PciDeviceTests=true` 调试应用及匹配的测试 APK，运行以下设备用例。

- `AsrSettingsPresentationTest#funAsrParallelSwitchIsIndependentOfTimelineAndSenseVoice` 检查开关及其显示范围。
- `SettingsBackupManagerTest#funAsrParallelDefaultAndBackupAreIndependentOfSenseVoice` 检查旧备份和开关恢复。
- `FunAsrNativeTest` 接受 instrumentation 参数 `-e funAsrFixture <目录>`。目录应含应用可读的 `model/` 完整 v1.1.0 模型，以及 Fun-ASR-Nano 测试集的 `far_2.wav`、`lyrics.wav`、`vietnamese.wav` 三个 16 kHz WAV 文件。未传入时跳过此大模型用例。

[真机测量条件及结果](../../docs/performance/2026-12-17-funasr.md)
