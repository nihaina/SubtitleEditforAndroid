"""Set up the Windows FFmpeg pair and run only the host media integration tests."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2]
CACHE = ROOT / ".cache/ffmpeg-host"
VERSION = "8.1.2"
BUILD = f"ffmpeg-{VERSION}-full_build-shared"
URL = f"https://github.com/GyanD/codexffmpeg/releases/download/{VERSION}/{BUILD}.zip"
# Gyan.FFmpeg.Shared 8.1.2 x64, also recorded in Microsoft's winget-pkgs manifest.
SHA256 = "274923c68904a9b76c73b908f57923dafba81155856cd742138515ded570d066"
TEST_TASK = "testStandardDebugUnitTest"
TESTS = (
    "com.subtitleedit.Media*Ffmpeg*Test",
    "com.subtitleedit.MediaTagCoverExportTest.realJpegAndPngCoversAreExportedByteForByteWithoutChangingMedia",
)


def android_libraries():
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    match = re.search(r'^\s*implementation\("com\.arthenica:ffmpeg-kit-next:([^"]+)"\)', gradle, re.M)
    if not match:
        raise SystemExit("Cannot identify the active FFmpegKit dependency in app/build.gradle.kts")
    kit = match[1]
    repo = ROOT / "app/libs/ffmpeg-kit-next-maven/com/arthenica/ffmpeg-kit-next"
    with ZipFile(repo / kit / f"ffmpeg-kit-next-{kit}.aar") as aar:
        metadata = json.loads(aar.read("META-INF/subtitleedit-codecs.json"))
    if metadata["ffmpeg"] != f"n{VERSION}":
        raise SystemExit(f"Android uses {metadata['ffmpeg']}. Update the host version and SHA-256.")
    configs = metadata["configurations"]
    print(f"FFmpegKit {kit}, FFmpeg {metadata['ffmpeg']}, Android ABIs: {', '.join(configs)}")
    # FFmpeg accepts both --enable-fontconfig and --enable-libfontconfig.
    return {flag.removeprefix("--enable-lib") for config in configs.values()
            for flag in config.split() if flag.startswith("--enable-lib")}


def digest(stream):
    sha = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        sha.update(block)
    return sha.hexdigest()


def install(offline):
    CACHE.mkdir(parents=True, exist_ok=True)
    archive = CACHE / f"{BUILD}.zip"
    download = archive.with_suffix(".zip.part")
    if not archive.exists():
        if offline:
            raise SystemExit(f"Offline mode requires {archive}")
        print(f"Downloading {URL}", flush=True)
        subprocess.run(["curl.exe", "--fail", "--location", "--continue-at", "-",
                        "--retry", "3", "--connect-timeout", "20", "--speed-limit", "1024",
                        "--speed-time", "60", "--output", str(download), URL], check=True)
    source_file = archive if archive.exists() else download
    with source_file.open("rb") as stream:
        if digest(stream) != SHA256:
            raise SystemExit(f"SHA-256 mismatch. Remove {source_file} and retry.")
    if source_file == download:
        download.replace(archive)

    # Reuse unchanged binaries and repair incomplete extractions from the verified ZIP.
    with ZipFile(archive) as package:
        for item in package.infolist():
            if not item.filename.startswith(f"{BUILD}/bin/") or not item.filename.endswith(
                    (".dll", "/ffmpeg.exe", "/ffprobe.exe")):
                continue
            target = CACHE / item.filename
            if target.is_file() and target.stat().st_size == item.file_size:
                with package.open(item) as source, target.open("rb") as existing:
                    if digest(source) == digest(existing):
                        continue
            package.extract(item, CACHE)
    return CACHE / BUILD / "bin/ffmpeg.exe"


def verify(ffmpeg, libraries, temp):
    ffprobe = ffmpeg.with_name("ffprobe.exe")

    def run(tool, *args):
        return subprocess.check_output([tool, "-hide_banner", *args], text=True,
                                       encoding="utf-8", errors="replace", timeout=30)

    for tool in (ffmpeg, ffprobe):
        info = run(tool, "-version")
        print(info.splitlines()[0])
        if not re.match(rf"{tool.stem} version n?{re.escape(VERSION)}(?:-|\s)", info):
            raise SystemExit(f"Unexpected {tool.name} version")
        enabled = set(re.findall(r"--enable-(?:lib)?([\w-]+)", info))
        if missing := libraries - enabled:
            raise SystemExit(f"{tool.name} lacks Android libraries: {sorted(missing)}")

    # The tests discover codecs dynamically. Missing encoders would silently reduce coverage.
    encoders = set(re.findall(r"^\s*[VAS][A-Z.]{5}\s+(\S+)", run(ffmpeg, "-encoders"), re.M))
    required = set("libx264 libx265 libxvid libaom-av1 libtheora libvpx libvpx-vp9 libmp3lame "
                   "libopus libvorbis libspeex libopencore_amrnb libvo_amrwbenc libgsm libgsm_ms "
                   "mov_text ass srt webvtt".split())
    if missing := required - encoders:
        raise SystemExit(f"Missing encoders: {sorted(missing)}")
    filters = set(re.findall(r"^\s*[A-Z.]{2,3}\s+(\w+)\s", run(ffmpeg, "-filters"), re.M))
    if missing := {"subtitles", "ass", "yadif", "scale", "colorchannelmixer"} - filters:
        raise SystemExit(f"Missing filters: {sorted(missing)}")
    if "reset_sar" not in run(ffmpeg, "-h", "filter=scale"):
        raise SystemExit("The scale filter lacks reset_sar")
    with tempfile.TemporaryDirectory(dir=temp) as directory:
        sample = Path(directory) / "probe sample.wav"
        run(ffmpeg, "-v", "error", "-f", "lavfi", "-i", "sine", "-t", "0.1", "-c:a", "pcm_s16le", sample)
        codec = run(ffprobe, "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0", sample)
        if codec.strip() != "pcm_s16le":
            raise SystemExit(f"Unexpected FFprobe result: {codec}")
    print(f"Verified {len(libraries)} library flags, {len(required)} encoders, filters and sample round trip.")
    print("The Windows build uses libtheora 1.2.0. Run test-reference.sh in WSL for libtheora 1.1.1.")


def verify_results():
    reports = ROOT / "app/build/test-results" / TEST_TASK
    suites = [ET.parse(path).getroot() for path in reports.glob("TEST-*.xml")]
    count = sum(int(suite.attrib["tests"]) for suite in suites)
    skipped = sum(int(suite.attrib["skipped"]) for suite in suites)
    failed = sum(int(suite.attrib["failures"]) + int(suite.attrib["errors"]) for suite in suites)
    if count < 22 or skipped or failed:
        raise SystemExit(f"Host results: {count} tests, {failed} failed, {skipped} skipped")
    print(f"Passed all {count} host media tests.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Install and verify the tools without Gradle")
    parser.add_argument("--offline", action="store_true", help="Use cached ZIP and Gradle dependencies")
    args = parser.parse_args()
    if sys.platform != "win32":
        parser.error("This host package requires Windows x64")
    libraries = android_libraries()
    ffmpeg = install(args.offline)
    temp = CACHE / "tmp"
    temp.mkdir(exist_ok=True)
    verify(ffmpeg, libraries, temp)
    print(f"MEDIA_CONVERT_SMOKE_FFMPEG={ffmpeg}", flush=True)
    if args.check:
        return

    env = dict(os.environ, MEDIA_CONVERT_SMOKE_FFMPEG=str(ffmpeg), TEMP=str(temp), TMP=str(temp))
    # A previous JVM run may have skipped these tests when the environment variable was unset.
    command = [str(ROOT / "gradlew.bat"), f":app:{TEST_TASK}", "--rerun"]
    if args.offline:
        command.append("--offline")
    for pattern in TESTS:
        command.extend(["--tests", pattern])
    result = subprocess.run(command, cwd=ROOT, env=env)
    if result.returncode:
        print(f"Gradle failed. See {ROOT / 'app/build/reports/tests' / TEST_TASK / 'index.html'}")
        raise SystemExit(result.returncode)
    verify_results()


if __name__ == "__main__":
    main()
