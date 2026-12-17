# mpv Android runtime

The media-processing subtitle page also uses this runtime to read source
subtitle tracks and embedded lyric metadata. The app builds `subtitleedit_mpv_probe` from
`app/src/main/cpp/mpv_subtitle_probe.cpp`; it opens a separate paused, headless
libmpv handle so probing cannot replace the editor's playback session. It maps
`track-list` entries using `ff-index`, not mpv's per-type track IDs. Automatic
external-file loading is disabled, matching the editor's playback options.
Lyric tags come from the `metadata` node map and are returned separately from
stream indices. MP3/AAC/WAV USLT and SYLT frames are also read directly without
modifying the source, since the demuxer does not expose SYLT as metadata.
The media-information probe also supplies container and audio-stream lyric tags
when player metadata is missing. Direct ID3 detection uses the file header rather
than its suffix, and the WAVE reader handles RIFF/RF64/BW64 size tables.
The client header is pinned to mpv v0.41.0 at
`app/src/main/cpp/third_party/mpv/client.h` and retains its ISC notice.

The runtime links against the four Android FFmpeg prefixes produced by
FFmpegKit Next. For a fresh native build, first follow the
[codec build instructions](../ffmpeg/README.md) to populate those prefixes.
Keep the FFmpegKit AAR and POM in the local Maven repository. From the project
root, run the mpv build in the same checkout's Android Nix shell.

```bash
export FFMPEG_KIT_DIR="${HOME}/src/subtitleedit-ffmpeg-kit-next"
subtitleedit_root="$(pwd)"
cd "${FFMPEG_KIT_DIR}"
nix develop .#android-r27d -c bash \
  "${subtitleedit_root}/native/mpv/build-runtime.sh"
```

Set `FFMPEG_KIT_DIR` to your checkout if it is elsewhere. The script uses
`${HOME}/src/subtitleedit-ffmpeg-kit-next` by default.

Pinned inputs:

- FFmpegKit Next 8.1.0 / FFmpeg n8.1.2
- mpv v0.41.0
- mpv-android wrapper commit `20a3fa526fac6d3fe267aee0d4c349893fee65a3`
- libass 0.17.4
- libplacebo v6.338.2
- libusb 1.0.29, linked statically from the upstream Android source files. The
  source archive is checked against the SHA-256 in `build-runtime.sh`.

The script publishes `mpv-android-runtime:0.41.0-ffmpeg8.1.2-9` locally.
Its POM depends on `ffmpeg-kit-next:8.1.0-mpv5`, matching the app's direct
dependency. Only the FFmpegKit AAR supplies `libav*.so` and `libsw*.so`.
Rebuilding mpv leaves the FFmpegKit package untouched.

The runtime build applies `patches/mpv-0.41.0-audiotrack-pause.patch`. This
adds a real pause callback to mpv's Android `audiotrack` output: user pause and
resume call `AudioTrack.pause()`/`play()` without flushing queued PCM. The
existing reset path still flushes during seek and output reconfiguration.
Interrupted writes retain their unwritten PCM tail and retry it before reading
more samples. Resume rejects AudioTrack timestamps captured before playback
restarted, so paused time cannot be extrapolated into the playback position.

`patches/mpv-0.41.0-android-usb.patch` registers the `android-usb` audio output
compiled from `usb/`. The application must explicitly select it with a device
file descriptor authorized by Android USB Host. Audio output autodetection
continues to use the platform outputs. The runtime AAR includes the libusb
license in `assets/licenses/libusb-COPYING.txt`.

The USB worker keeps up to sixteen 4 ms isochronous transfers in flight. At
high speed, the Shanling UA2 Plus uses up to thirty-two 2 ms transfers with
the same nominal 64 ms of scheduling headroom. The worker requests Android
audio thread priority and continues at the priority granted by the system.
The bundled libusb patch preserves the first failed packet's raw usbfs status
for diagnostics.

`patches/mpv-0.41.0-android-usb-source-bits.patch` passes the source PCM
precision to the USB output, so decoded 24-bit PCM held in a 32-bit sample
container can still prefer a 24-bit DAC format. USB Feature Unit volume is
handled by `usb/usb_volume.c` for compatible playback interfaces.

`build-runtime.sh` invalidates old per-ABI mpv outputs when a patch, the USB
sources, or the libusb source digest changes.

Build both standard APK variants, then verify the AARs and APKs with `readelf`:

```bash
bash ./gradlew :app:assembleStandardDebug :app:assembleStandardRelease
bash native/mpv/verify-runtime.sh
```
