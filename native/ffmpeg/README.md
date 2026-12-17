# Media conversion codecs

`rebuild-codecs.sh` builds FFmpeg n8.1.2 using FFmpegKit Next 8.1.0 and the
existing `android-r27d` Nix environment. It preserves the codecs, zlib,
MediaCodec and SAF support used by the mpv runtime, and adds:

| Library | Source tag | Output encoder |
| --- | --- | --- |
| x265 | `arthenica/x265`, `4.2` | `libx265` |
| Xvid | `arthenica/xvidcore`, `release-1_3_7` | `libxvid` |
| libaom | `arthenica/libaom`, `v3.12.1` | `libaom-av1` |
| Theora | `arthenica/theora`, `v1.1.1` | `libtheora` |
| Speex | `arthenica/speex`, `Speex-1.2.1` | `libspeex` |
| OpenCORE AMR | `arthenica/opencore-amr`, `v0.1.6` | `libopencore_amrnb` |
| VisualOn AMR-WB | `arthenica/vo-amrwbenc`, `v0.1.3` | `libvo_amrwbenc` |
| GSM 06.10 | `timothytylee/libgsm`, `98f1708fb5e06a0dfebd58a3b40d610823db9715` (1.0.16) | `libgsm`, `libgsm_ms` |
| libass | `0.17.4` | `subtitles` and `ass` video filters |
| FreeType / FriBidi / HarfBuzz | `2.14.3` / `1.0.16` / `14.2.1` | Font rasterization, bidi and shaping |
| Fontconfig / Expat / libpng | `2.18.1` / `2.8.1` / `1.6.58` | System font discovery and FreeType dependencies |
| libuuid | `arthenica/libuuid`, `libuuid-1.0.3` | Fontconfig dependency |

FFmpegKit checkout revision: `3e223118e6e8fb6208693ecf3952e77cd096f587`.
The upstream x265 recipe builds the 10-bit encoder. FFmpeg negotiates its
supported pixel format when an 8-bit source is supplied. Software HEVC and
AV1 encoding performance depends on resolution and device CPU.

From WSL/Linux with Nix available:

```bash
export FFMPEG_KIT_DIR="$HOME/src/subtitleedit-ffmpeg-kit-next"
bash native/ffmpeg/rebuild-codecs.sh --jobs=12
```

To package an already completed build:

```bash
python3 native/ffmpeg/package-codecs.py "$FFMPEG_KIT_DIR"
```

The packager uses the checked-in `ffmpeg-kit-next:8.1.0-mpv5` AAR as the
Java and resource template and the baseline for exported symbols. Keep its
POM and AAR in place. The build must supply the configured codecs and subtitle
renderer on all four ABIs, retain the exported symbols and pass 16 KB ELF
alignment checks on the 64-bit ABIs. The packager stages the replacement
beside the AAR, validates it and replaces the file in one rename. It leaves
the POM unchanged. The mpv runtime shares these FFmpeg libraries.

After an intentional update, run [the mpv checks](../mpv/README.md) and
review the [prebuilt inventory](../../app/libs/README.md) before committing.

The AAR includes the additional upstream licenses and libaom patent notice
as Android raw resources. The combined application remains GPLv3.

## Windows host tests

From the repository root on Windows x64, use Python 3.9+, `curl.exe` and the
usual Android build environment. The first command runs the complete host
media suite. The other commands are optional.

```powershell
python native/ffmpeg/test-host.py
python native/ffmpeg/test-host.py --check
python native/ffmpeg/test-host.py --offline
```

The script reads `META-INF/subtitleedit-codecs.json` from the AAR selected by
`app/build.gradle.kts`. The current FFmpegKit artifact `8.1.0-mpv5` contains
FFmpeg `n8.1.2`. The script installs FFmpeg and FFprobe from the same
[Gyan 8.1.2 release](https://github.com/GyanD/codexffmpeg/releases/tag/8.1.2)
and verifies the ZIP against the pinned SHA-256 in the
[WinGet manifest](https://github.com/microsoft/winget-pkgs/blob/master/manifests/g/Gyan/FFmpeg/Shared/8.1.2/Gyan.FFmpeg.Shared.installer.yaml).
It checks both versions, Android external library flags, software encoders,
filters and a generated WAV file. `--check` stops after these checks.

The ZIP, tools and temporary media stay under the ignored `.cache/ffmpeg-host/`.
For a manual download, place `ffmpeg-8.1.2-full_build-shared.zip` directly in
that directory. `--offline` requires the cached ZIP and, when running tests,
cached Gradle dependencies. The launcher sets `MEDIA_CONVERT_SMOKE_FFMPEG`,
`TMP` and `TEMP` only for the Gradle invocation. It forces the selected tests
to run again and rejects skipped tests. Open
`app/build/reports/tests/testStandardDebugUnitTest/index.html` for results.

The host build exercises CPU codecs and command behavior. Android MediaCodec,
SAF, FFmpegKit callbacks and device performance require Android tests.
When changing FFmpeg versions, update the host package and checksum together.

### AAC and Theora reference checks

The pinned Windows build uses libtheora 1.2.0. The Android build uses 1.1.1.
To compare the two failing cases with the Android source versions, run the
following command in WSL or Linux from the repository root.

```bash
bash native/ffmpeg/test-reference.sh
```

The first run needs the existing FFmpegKit checkout prepared by
`rebuild-codecs.sh`, including its generated Ogg and Theora configure scripts.
Set `FFMPEG_KIT_DIR` if it lives outside `$HOME/src/subtitleedit-ffmpeg-kit-next`.
The script uses Git, GCC, GNU Make, pkg-config and tar to build a small Linux
FFmpeg/FFprobe pair from FFmpeg n8.1.2, libogg v1.3.6 and libtheora v1.1.1.
All compilation happens in a temporary directory. The binaries and build log
are cached under `.cache/ffmpeg-host/reference-linux/`. Pass `--rebuild` to
refresh them. These binaries support only the reference cases.

With the current packages, both probes report seven channels with an unknown
layout for AAC 7.0 in Matroska. The reference check prints the probe output
and checks decoding. The Windows integration test still requires an explicit
7.0 layout. Theora samples encoded by the Windows build produced
`unpack_block_qpis` errors in both decoders. Samples encoded by the reference
build decoded cleanly in both for YUV 4:2:0, 4:2:2 and 4:4:4. The Windows
launcher preserves the original test failures and Gradle exit status.

## Test coverage

`MediaConvertCommandTest` checks command rules. `MediaConvertFfmpegSmokeTest`
exercises container and video encoder combinations with generated input.

`MediaConvertAudioFfmpegTest` encodes each offered audio codec in each video
container, checks the codec ID with FFprobe, then decodes the audio back to PCM.
`MediaConvertAudioCodecsTest` covers codec discovery, per-container choices,
experimental flags and rate/channel/bitrate adaptation. Built-in FFmpeg encoders
provide DTS, TTA, WavPack, PCM, ADPCM, WMA and RealAudio; the three added libraries
supply Speex and AMR-NB/WB encoding. The pinned GSM source is built with the
`gsm.sh` custom-library recipe, including WAV49 support and position-independent code.

Audio-only output uses the same codec profiles and bitrate/sample-rate/channel
dialogs as video audio tracks. `MediaConvertAudioFormats` defines the extension,
muxer and encoder combinations. `MediaConvertAudioOutputFfmpegTest` covers each
offered combination with stereo defaults and 96 kHz surround input plus requested
settings, and checks codec identification and decoding. GSM formats appear only
when runtime encoder discovery confirms availability. Android runtime tests are
in `MediaConvertNativeTest`; compiling them does not execute them on a device.

AAC lyric output keeps the `.aac` ADTS container and enables `-write_id3v2 1`.
After FFmpeg finishes the private staging file, the shared ID3 writer adds one
USLT/SYLT pair per selected LRC document without changing the AAC audio frames.
The source probe also reads these frames directly for the existing-lyrics list.
Playback display depends on the player's support for ID3 tags in ADTS files.

## Subtitles and probing

Subtitle conversion uses libass for burn-in and the built-in `mov_text`, `ass`,
`srt` and `webvtt` encoders for switchable tracks. `MediaConvertSubtitles`
shares the container policy between the file picker and command builder.
Only video output with one source file can configure subtitles. MP4/MOV-family,
MKV and WebM containers accept text subtitle tracks; other video containers
offer burn-in. F4V does not support the MP4 text-subtitle track.

The `freetype.sh` recipe disables WOFF2/Brotli support, avoiding the upstream
libjxl build dependency; TTF/OTF/TTC fonts and PNG glyph support remain enabled.
The rebuild helper adjusts the matching dependency check in the pinned kit.
Burn-in reuses `SubtitleFontManager` for Android system fonts and imported fonts.
The AAR contains licenses for all added font libraries and their dependencies.

`MediaConvertSubtitlesTest` checks validation, mapping and two-pass rules.
With `MEDIA_CONVERT_SMOKE_FFMPEG` set, `MediaConvertSubtitlesFfmpegTest` checks
all four input formats in each supported subtitle container, decodes the tracks
back to text and checks rendered video pixels for burn-in, including escaped
paths. `MediaConvertSubtitlesNativeTest` covers the bundled Android renderer,
font setup and MP4 text tracks; it requires explicit device execution.

The bundled FFmpeg 8 FFprobe writes JSON through its stdout text writer, while
FFmpegKit's `getMediaInformation()` still collects only `AV_LOG_STDERR` messages.
Use `FfprobeMediaInformation.read(input, cacheDirectory)` instead: each probe
passes `-o` with a unique private JSON file, checks the native return code and
parses that file before deleting it. This also preserves paths with spaces and
Unicode without changing global logging. `MediaConvertSubtitleWorkflowTest`
exercises source probing and subtitle preparation through the actual ViewModel
for SRT/LRC/VTT/ASS/SSA soft tracks and burn-in, plus invalid-subtitle rejection.
