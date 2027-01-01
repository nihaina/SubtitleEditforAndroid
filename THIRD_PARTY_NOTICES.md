# Third-Party Notices

SubtitleEdit for Android includes the following third-party components.
Their licenses apply to those components independently of the project's
GPL-3.0 license.

## Speech features

The bundled [Silero VAD v5.0 ONNX model](https://github.com/snakers4/silero-vad/blob/v5.0/files/silero_vad.onnx)
is distributed under the [MIT license](app/src/main/assets/licenses/silero-vad-LICENSE.txt),
Copyright (c) 2020-present Silero Team.

SenseVoice uses an [Apache-2.0 licensed](app/src/main/cpp/third_party/asr/kaldi-native-fbank/LICENSE)
subset of [kaldi-native-fbank 1.23.1](https://github.com/csukuangfj/kaldi-native-fbank).
Its real FFT and Qwen audio features use [Kiss FFT](https://github.com/mborgerding/kissfft/tree/febd4caeed32e33ad8b2e0bb5ea77542c40f18ec),
Copyright 2003–2010 Mark Borgerding, under the [BSD 3-clause license](app/src/main/cpp/third_party/asr/kissfft/LICENSES/BSD-3-Clause).
The notices ship in the APK license assets.

## ONNX Runtime

The native speech recognition modules use [ONNX Runtime](https://github.com/microsoft/onnxruntime)
with the [MIT-licensed C and C++ headers](app/src/main/cpp/third_party/onnxruntime/LICENSE)
from Microsoft. The APK includes the license in `assets/licenses/onnxruntime-LICENSE.txt`.

## Google ML Kit Language Identification 17.0.6

Automatic directory-name language detection uses the [bundled ML Kit Android SDK and model](https://developers.google.com/ml-kit/language/identification/android), subject to the [ML Kit terms](https://developers.google.com/ml-kit/terms). Language detection runs on device. When previewing translations, the app sends file names or text to the selected online translation service. The SDK may collect identified language codes and other diagnostics as described in [Google's data disclosure](https://developers.google.com/ml-kit/android-data-disclosure).

## chardet4j 78.1.0

Automatic subtitle charset detection uses [chardet4j](https://github.com/sigpwned/chardet4j),
copyright 2022 Andy Boothe, under the Apache License 2.0. The dependency is
resolved from Maven Central (`com.sigpwned:chardet4j:78.1.0`).

## TagLib and utfcpp

Audio tag editing uses [TagLib](https://github.com/taglib/taglib), pinned to
commit `a27dca557e85db1e23de33d2118cde87c8f32770`. TagLib is copyright its
contributors and is dual-licensed under LGPL-2.1 and MPL-1.1. Its complete
source and both license texts are retained in
`app/src/main/cpp/third_party/taglib/`. The APK includes the notices as
`assets/licenses/TagLib-COPYING.LGPL.txt` and
`assets/licenses/TagLib-COPYING.MPL.txt`.

TagLib's UTF conversion uses [utfcpp](https://github.com/nemtrif/utfcpp),
copyright 2006 Nemanja Trifunovic, under the Boost Software License 1.0,
pinned to commit `63d64de49fd6b829f7c8694df5ab2ee625cb7134`. Its source and
license are retained in TagLib's `3rdparty/utfcpp/` directory. The APK includes
the license as `assets/licenses/utfcpp-LICENSE.txt`. Source provenance and
the Android integration are documented in the vendored `UPSTREAM.md`.

## LiteRT-LM and LiteRT

The Android app uses [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM)
0.21.0 and the [LiteRT](https://github.com/google-ai-edge/LiteRT) 2.5.0
Android libraries. The APK includes the license and third-party notices from
their published AARs in `assets/licenses/litertlm/` and `assets/licenses/litert/`.
The multimodal input and response channel handling follow the
[Google AI Edge Gallery](https://github.com/google-ai-edge/gallery) example.

Gemma 4 model weights are downloaded separately or selected by the user.

## Nagisa 0.3.0

The Japanese word-segmentation model and vocabulary are from Nagisa 0.3.0,
copyright 2018 taishi-i, under the MIT License. The model's inference path is
ported to Rust; the original Python and DyNet runtimes are not included. The
license is distributed in `native/qwen-tokenizer/assets/NAGISA_LICENSE.txt`
and in the APK at `assets/licenses/NAGISA_LICENSE.txt`.

## 7-Zip 26.02

Copyright (C) 1999-2026 Igor Pavlov.

Most 7-Zip source files are licensed under LGPL-2.1-or-later. The RAR decoder
files additionally carry the unRAR restriction. LZFSE and Zstandard decoder
files use the BSD 3-Clause License, and XXH64 uses the BSD 2-Clause License.
The complete upstream notice and all applicable license terms are distributed
in `app/src/main/cpp/third_party/7zip/7zip-LICENSE.txt` and in the APK at
`assets/licenses/7zip-LICENSE.txt`.

The unRAR-derived sources must not be used to develop a RAR-compatible
archiver. This application only exposes RAR extraction.

## mpv 0.41.0

mpv is copyright its contributors and is distributed under
GPL-2.0-or-later. This application combines libmpv with GPLv3 application
code and distributes the resulting work under GPLv3. The corresponding build
configuration and pinned source revisions are documented in `native/mpv/`.

## mpv-android JNI wrapper

The minimal Android Surface and JNI integration is derived from mpv-android,
commit `20a3fa526fac6d3fe267aee0d4c349893fee65a3`, under the MIT License. The
license text is distributed at `assets/licenses/mpv-android-LICENSE.txt`.

## libusb 1.0.29

The Android direct USB audio output links [libusb 1.0.29](https://github.com/libusb/libusb/tree/v1.0.29)
statically into libmpv. libusb is copyright its contributors and is licensed
under LGPL-2.1-or-later. The license text is included in the runtime AAR at
`assets/licenses/libusb-COPYING.txt`. The build uses the pinned upstream source
archive and Android configuration described in `native/mpv/README.md`.

## FFmpegKit Next and FFmpeg

FFmpegKit Next 8.1.0 is used to build FFmpeg n8.1.2 and the Java/JNI command
API. libmpv is linked against the same FFmpeg shared libraries packaged by
FFmpegKit Next. The local build enables libmp3lame, libx264, libvpx, libvorbis,
libopus, x265 4.2, Xvid 1.3.7, libaom 3.12.1, Theora 1.1.1, Speex 1.2.1,
OpenCORE AMR 0.1.6, VisualOn AMR-WB 0.1.3 and GSM 1.0.16. x264, x265
and Xvid are GPL-licensed, so this FFmpegKit build and the combined
application are distributed under GPLv3. The reproducible build options are
documented in `app/libs/README.md`, `native/mpv/README.md` and
`native/ffmpeg/README.md`. The additional upstream license texts and libaom
patent notice are included as `res/raw/license_x265.txt`,
`res/raw/license_xvidcore.txt`, `res/raw/license_libaom.txt`,
`res/raw/patents_libaom.txt` and `res/raw/license_libtheora.txt` in the AAR.
libaom is distributed under its BSD 2-Clause license and patent grant;
GSM uses the permissive TU Berlin license (bundled as `license_gsm`).
Theora and Speex use BSD-style licenses. OpenCORE AMR and VisualOn AMR-WB
use Apache License 2.0. Their complete notices are included in the AAR as
`res/raw/license_speex.txt`, `res/raw/license_opencore_amr.txt` and
`res/raw/license_vo_amrwbenc.txt`.

FFmpeg subtitle burn-in additionally links libass 0.17.4 (ISC), FreeType 2.14.3
(FreeType License), FriBidi 1.0.16 (LGPL), HarfBuzz 14.2.1 (MIT), Fontconfig
2.18.1 (MIT-style), Expat 2.8.1 (MIT) and libpng 1.6.58 (libpng license).
Their complete notices are bundled in the AAR as `res/raw/license_libass.txt`,
`res/raw/license_freetype.txt`, `res/raw/license_fribidi.txt`,
`res/raw/license_harfbuzz.txt`, `res/raw/license_fontconfig.txt`,
`res/raw/license_expat.txt` and `res/raw/license_libpng.txt`.
Fontconfig also uses libuuid 1.0.3 (BSD-style); its license is bundled as
`res/raw/license_libuuid.txt`.

## libass and libplacebo

libass 0.17.4 provides subtitle rendering and libplacebo 6.338.2 provides the
GPU rendering pipeline used by libmpv. Their upstream license notices and
source revisions are retained by the reproducible native build described in
`native/mpv/README.md`.

## Qualcomm QNN Runtime 2.53.0.261127 and LiteRT Qualcomm Dispatch 2.5.0

The optional arm64 QNN build uses Qualcomm's
[QNN runtime](https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/)
for speech recognition and LiteRT-LM inference on Snapdragon devices. The
Qualcomm license and notices are included in `assets/licenses/qnn/`. Google's
`com.google.ai.edge.litert:litert-npu-runtime-qualcomm:2.5.0` supplies Dispatch
with notices in `assets/licenses/litert-qualcomm/`. The standard build omits
these libraries. The community-compiled Gemma 4 models are downloaded separately.
