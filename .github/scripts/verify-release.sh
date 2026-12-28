#!/usr/bin/env bash
set -euo pipefail
shopt -s nullglob

aapt="${ANDROID_HOME:?}/build-tools/36.0.0/aapt"
for flavor in standard qnn; do
  directory="app/build/outputs/apk/$flavor/release"
  mapping="app/build/outputs/mapping/${flavor}Release/mapping.txt"
  [[ -s "$mapping" ]] || { echo "Missing R8 mapping: $mapping" >&2; exit 1; }
  abis=(arm64-v8a)
  if [[ "$flavor" == standard ]]; then
    abis+=(armeabi-v7a x86 x86_64 universal)
  fi
  outputs=("$directory"/*.apk)
  if [[ ${#outputs[@]} != ${#abis[@]} ]]; then
    echo "Unexpected $flavor Release outputs: ${outputs[*]}" >&2
    exit 1
  fi

  for abi in "${abis[@]}"; do
    apks=("$directory/app-$flavor-$abi-release"*.apk)
    if [[ ${#apks[@]} != 1 ]]; then
      echo "Expected one $flavor Release APK for $abi in $directory" >&2
      exit 1
    fi
    echo "Verifying ${apks[0]}"
    manifest=$("$aapt" dump badging "${apks[0]}" | tr -d '\r')
    grep -Fq "package: name='com.TusmugiSub' " <<<"$manifest"
    grep -Fq "launchable-activity: name='com.subtitleedit.MainActivity'" <<<"$manifest"
    xml=$("$aapt" dump xmltree "${apks[0]}" AndroidManifest.xml)
    grep -Fq '="com.TusmugiSub.provider"' <<<"$xml"
    if grep -q '^application-debuggable' <<<"$manifest"; then
      echo "Unexpected debuggable Release APK" >&2
      exit 1
    fi
    native=$(grep '^native-code:' <<<"$manifest")
    libs=$(unzip -Z1 "${apks[0]}" | grep '^lib/')
    for arch in arm64-v8a x86_64; do
      if [[ "$abi" == universal || "$abi" == "$arch" ]]; then
        grep -Fxq "lib/$arch/liblitertlm_jni.so" <<<"$libs"
        grep -Fxq "lib/$arch/libLiteRtClGlAccelerator.so" <<<"$libs"
      fi
    done
    if grep -Eiq '^lib/(armeabi-v7a|x86)/liblitert' <<<"$libs"; then
      echo "Unexpected 32-bit LiteRT libraries in ${apks[0]}" >&2
      exit 1
    fi
    if [[ "$abi" == universal ]]; then
      for arch in arm64-v8a armeabi-v7a x86 x86_64; do
        [[ "$native" == *"'$arch'"* ]]
      done
    else
      [[ "$native" == "native-code: '$abi'" ]]
    fi
  done
done
