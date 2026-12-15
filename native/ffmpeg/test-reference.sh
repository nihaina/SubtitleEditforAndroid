#!/usr/bin/env bash
# Reproduce the AAC and Theora cases with the Android source tags on Linux/WSL.
set -euo pipefail

project="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
output="$project/.cache/ffmpeg-host/reference-linux"
jobs="${JOBS:-8}"
work="$(mktemp -d /tmp/tsumugisub-reference.XXXXXXXX)"
trap 'rm -rf -- "$work"' EXIT

build_reference() {
    local prefix="$work/prefix" src name tag
    local -a options
    src="$(cd "${FFMPEG_KIT_DIR:-$HOME/src/subtitleedit-ffmpeg-kit-next}/src" && pwd)"
    export PKG_CONFIG_PATH="$prefix/lib/pkgconfig"
    mkdir -p "$prefix"
    for name in libogg libtheora; do
        tag=v1.3.6
        if [[ "$name" == libtheora ]]; then
            tag=v1.1.1
        fi
        git -C "$src/$name" describe --exact-match --tags HEAD | grep -Fx "$tag"
        mkdir "$work/$name"
        git -C "$src/$name" archive "$tag" | tar -xf - -C "$work/$name"
        # Reuse only the generated Autotools inputs from the existing kit build.
        # Configure and compile in isolation from the Android objects and libraries.
        (
            cd "$src/$name"
            test -x configure
            find . \( -name Makefile.in -o -name config.h.in -o -name configure \
                -o -name config.guess -o -name config.sub -o -name install-sh \
                -o -name ltmain.sh -o -name missing -o -name compile -o -name aclocal.m4 \
                -o -name test-driver -o -name depcomp \) -print0 |
                tar --null -T - -cf - | tar -xf - -C "$work/$name"
        )
        cd "$work/$name"
        options=()
        if [[ "$name" == libtheora ]]; then
            options=(--with-ogg="$prefix" --disable-examples --disable-sdltest --disable-telemetry
                     --disable-valgrind-testing --enable-asm)
        fi
        ./configure --prefix="$prefix" --disable-shared "${options[@]}"
        make -j"$jobs" install ACLOCAL=true AUTOMAKE=true AUTOCONF=true AUTOHEADER=true
    done

    mkdir "$work/ffmpeg"
    cd "$work/ffmpeg"
    git -C "$src/ffmpeg" archive n8.1.2 | tar -xf -
    ./configure --prefix="$prefix" --disable-autodetect --disable-doc --disable-x86asm \
        --disable-debug --disable-network --disable-everything --disable-ffplay \
        --enable-gpl --enable-version3 --enable-small --enable-libtheora \
        --enable-protocol=file,pipe --enable-indev=lavfi --enable-demuxer=matroska,ogg \
        --enable-muxer=matroska,ogg,null --enable-filter=scale,testsrc2,aresample,anullsrc,format,anull,null,aformat \
        --enable-decoder=ffv1,aac,pcm_s16le,theora,wrapped_avframe --enable-parser=aac,vorbis \
        --enable-encoder=libtheora,aac,wrapped_avframe,pcm_s16le,ffv1 \
        --extra-cflags="-I$prefix/include" --extra-ldflags="-L$prefix/lib"
    make -j"$jobs" ffmpeg ffprobe
    cp ffmpeg ffprobe "$output/"
}

mkdir -p "$output"
if [[ ! -x "$output/ffmpeg" || ! -x "$output/ffprobe" || "${1:-}" == --rebuild ]]; then
    echo "Building FFmpeg 8.1.2 with libtheora 1.1.1. Build log in $output/build.log"
    (build_reference) > "$output/build.log" 2>&1
fi
cd "$work"
ffmpeg="$output/ffmpeg"
ffprobe="$output/ffprobe"
"$ffmpeg" -version | grep '^ffmpeg version 8\.1\.2 '
"$ffmpeg" -v error -f lavfi -i 'anullsrc=r=48000:cl=7.1,aformat=sample_fmts=s16' \
    -t 1.2 -c:a aac -ac 7 -channel_layout:a 7.0 aac.mkv
"$ffmpeg" -v error -xerror -i aac.mkv -f null -
echo 'AAC 7.0 probe result'
audio="$("$ffprobe" -v error -show_entries stream=codec_name,channels,channel_layout -of default=nw=1 aac.mkv)"
echo "$audio"
grep -qx 'channels=7' <<< "$audio"

"$ffmpeg" -v error -f lavfi -i 'testsrc2=size=160x96:rate=25' -t 2.4 -c:v ffv1 source.mkv
for pix in yuv420p yuv422p yuv444p; do
    "$ffmpeg" -v error -i source.mkv -c:v libtheora -pix_fmt "$pix" -r 25 -g 25 \
        -force_key_frames 'expr:gte(t,n_forced*1.0)' -f ogg "$pix.ogv"
    "$ffmpeg" -v error -xerror -i "$pix.ogv" -f null -
    "$ffprobe" -v error -count_frames -show_entries stream=nb_read_frames -of csv=p=0 "$pix.ogv" | grep -xq 60
    echo "Theora $pix decoded all 60 frames"
done
