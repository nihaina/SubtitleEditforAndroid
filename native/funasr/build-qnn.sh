#!/usr/bin/env bash
# QAIRT headers are needed only to rebuild the optional arm64 QNN adapter.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 28.2.13676358}"
: "${QNN_SDK_ROOT:?Set QNN_SDK_ROOT to QAIRT 2.40.0.251030}"
case "$(uname -s)" in
    Linux*) host=linux-x86_64 ;;
    Darwin*) host=darwin-x86_64 ;;
    MINGW*|MSYS*) host=windows-x86_64 ;;
    *) exit 1 ;;
esac
"$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin/clang++" \
    --target=aarch64-linux-android26 -std=c++17 -fPIC -O3 -shared -fvisibility=hidden \
    -static-libstdc++ -I"$QNN_SDK_ROOT/include/QNN" -I"$QNN_SDK_ROOT/share/QNN/converter/jni" \
    native/funasr/qnn_encoder.cpp -ldl \
    -Wl,--gc-sections,-z,defs,-z,max-page-size=16384,--strip-all,-soname,libsubtitleedit_funasr_qnn.so \
    -o app/src/qnn/jniLibs/arm64-v8a/libsubtitleedit_funasr_qnn.so
