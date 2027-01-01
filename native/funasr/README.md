# Fun-ASR-Nano INT8 CPU 解码

`subtitleedit_funasr` 与应用共用 ONNX Runtime 动态库。模块使用 C++ 头文件中的 RAII 包装和 `OrtGetApiBase`，无需安装额外推理库。Kotlin 负责特征、提示词、分词、异常重试、数字恢复、毫秒时间轴与字幕合并。

每个任务持有一组只读模型会话。每路各有两组交替使用的 KV 缓冲区，按 16 个位置扩容。每段通过独立的句柄持有编码结果和音频向量，重试期间保留原段数据。模型有 56 个 KV 输出，每个位置每组占 224 KiB。启用双路后，内存需求会随热词长度和实际输出增长。

## 可选的 QNN 编码器

arm64 QNN 版一键导入 [8 秒 INT8 权重编码器](https://github.com/nihaina/funasr-nano-with-ctc/releases/tag/qnn-int8-v1.0.0)。设备需要支持 HTP FP16。手动导入使用同一份 `libfunasr_encoder_int8.so`。旧版 BIN 需要重新导入生成。

模型库将权重按 64 个一组量化为有符号 INT8，构图时展开，HTP 使用 FP16 计算。导入器只加载应用私有目录中与发布版 SHA-256 一致的只读模型库。QNN 根据设备选择 SoC、HTP 架构和 VTCM 容量，图优化等级为 3。生成 BIN 后重新加载并试跑，成功后才发布到 `files/models/funasr-qnn`。缓存按 QNN 版本、模型摘要和设备区分。后续识别校验 BIN 摘要，加载失败可使用 CPU。换机或运行库升级后请重新导入。

应用复用 v1.1.0 INT8 目录。只替换音频编码器，按实际帧数传入注意力和卷积掩码，裁掉填充行后交给适配器和 CTC。固定分段使用 8 秒上限，VAD 和打轴模式下过长的输入也会切分。

CPU 和 NPU 模式共用 Fun-ASR-Nano 的「实验功能 → 双路并行」开关，默认关闭。NPU 模式始终使用一个 HTP 上下文。关闭时提前编码下一段，CPU 顺序解码。开启后，两个 CPU 解码通道共享 3 线程的模型会话，各自最多预取一段。调用线程按原顺序提交结果，遇到异常重复时在发起请求的通道上重试。第二个通道初始化失败时继续单路解码。

在模型管理中点击本机 INT8 权重编码器旁的“导出”，可将 BIN 备份到软件目录下的 `models/funasr-nano-npu-int8-8s-bin-<QNN 版本>/`。导出保留内部模型和当前选择，完整 INT8 组件目录需另行保留。恢复时请手动选择自己导出的 BIN 并保留原文件名。应用会检查机型、QNN 版本、模型版本和文件摘要，恢复前还会在本机试跑。换机或版本不匹配时请重新导入模型库。

同一适配器也负责 [SenseVoice 5、8 和 10 秒模型](https://github.com/nihaina/SenseVoiceSmall-ONNX/releases/tag/qnn-v1.0.0)。每种时长分别编译。导出的目录包含 `model.bin`、`context.txt`、`tokens.txt` 和 `frontend.bin`，缺少任一项时需要重新导入。长期保存应同时保留发布的原始 ZIP，以便在其他设备上编译。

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
- `FunAsrNpuImportTest` 接受 `-e funAsrQnnLibrary <模型库路径>`，在独立的 QNN 调试包内验证本机编译、导出、离线恢复和损坏检测。
- `FunAsrNativeTest` 接受 instrumentation 参数 `-e funAsrFixture <目录>`。目录应含应用可读的 `model/` 完整 v1.1.0 模型，以及 Fun-ASR-Nano 测试集的 `far_2.wav`、`lyrics.wav`、`vietnamese.wav` 三个 16 kHz WAV 文件。未传入时跳过此大模型用例。

[真机测量条件及结果](../../docs/performance/2026-12-17-funasr.md)
