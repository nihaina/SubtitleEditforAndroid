# 项目文档

安装、版本选择和常用构建命令见[项目首页](../README.md)。维护依赖时从[预编译依赖清单](../app/libs/README.md)开始，里面列出了文件位置、来源、升级和恢复方法。

## 功能与测试

| 主题 | 说明 |
| --- | --- |
| [后台任务](background-tasks.md) | 模型下载、任务调度、失败重试与取消 |
| [音视频处理](media-mux-processing.md) | 文件配对、封装和输出冲突处理 |
| [音频标签](audio-tag-editing.md) | 标签读写、封面和兼容性 |
| [Qwen3 ForcedAligner](../tools/README_qwen3_forced_aligner.md) | 模型导出、桌面校验和 Android 端验证 |
| [Android CI](../.github/workflows/android-ci.yml) | 单测、两种构建版本和[关键设备用例](../tools/ci_device_tests.py) |
| [FFmpeg 测试环境](../native/ffmpeg/README.md#windows-host-tests) | Windows 主机测试、WSL 源码对照和已知差异 |

## 原生依赖

| 模块 | 构建与维护 |
| --- | --- |
| [FFmpegKit](../native/ffmpeg/README.md) 和 [mpv](../native/mpv/README.md) | 共享 FFmpeg 动态库、编解码器、字幕渲染与播放 |
| [Qwen 分词器](../native/qwen-tokenizer/README.md) | Rust JNI、分词资源和对齐输入测试 |
| [sherpa-onnx 与 ONNX Runtime](../app/libs/README.md#sherpa-onnx) | 识别器补丁、模型推理和 QNN 运行库 |
| [CMake 构建入口](../app/src/main/cpp/CMakeLists.txt) | 7-Zip、TagLib、Fun-ASR-Nano 与 mpv 探测模块 |
| [第三方声明](../THIRD_PARTY_NOTICES.md) | 许可证和上游来源 |

## 历史性能记录

[性能报告目录](performance/) 按测量日期保存当时的设备、构建和结果。报告中 `tmp/` 下的日志、轨迹和实验脚本来自测量机器，未随 Git 分发。复测当前版本时请记录所用提交、构建类型、设备和测试数据规模。

- [Gemma 4 E4B 的 GPU 解码与自适应 MTP](performance/2026-12-29-gemma4-e4b.md)
- [Fun-ASR-Nano 原生推理与双路并行](performance/2026-12-17-funasr.md)
- [SenseVoice 的 VAD 分帧与 PCM 读取](performance/2026-12-17-vad-pcm.md)
- [启动与切页实测](performance/2026-11-17-startup-navigation.md)、[优化结果](performance/2026-11-17-startup-navigation-optimization.md)和[冷启动复核](performance/2026-11-18-current-cold-start.md)
- [主页分页与页面保留](performance/2026-11-18-retained-home-pager.md)和[点击延迟定位](performance/2026-11-18-navigation-touch-latency.md)
- [媒体目录刷新](performance/2026-11-18-catalog-refresh-stats-trace.md)、[大索引验证](performance/2026-11-18-stats-insights-large-index.md)和[统计页与媒体库回归](performance/2026-11-18-stats-library-final-batch.md)
