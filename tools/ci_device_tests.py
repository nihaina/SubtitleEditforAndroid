"""Run the offline Android smoke suite on an explicitly selected test device."""

import argparse
from pathlib import Path
import re
import subprocess
import sys


APP = "com.TusmugiSub.ci"
RUNNER = f"{APP}.test/androidx.test.runner.AndroidJUnitRunner"
CLASSES = (
    "com.subtitleedit.ActivityBusinessControllersTest",
    "com.subtitleedit.EditorIncrementalEditingTest",
    "com.subtitleedit.EditorListConflictRefreshTest",
    "com.subtitleedit.LrcEditorWaveformTest",
    "com.subtitleedit.ArchiveCancellationUiTest",
    "com.subtitleedit.MediaConvertSubtitlesNativeTest",
    "com.subtitleedit.MediaConvertSubtitleWorkflowTest",
    "com.subtitleedit.filepicker.FilePickerContractTest",
    "com.subtitleedit.ui.MediaSelectionShareTest",
    "com.subtitleedit.util.settings.SettingsModulesTest",
    "com.subtitleedit.work.LocalModelImportDeviceTest",
)


def verify_report(report: str) -> int:
    # adb may exit successfully even when the runner crashes, skips or fails tests.
    statuses = re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)$", report, re.M)
    failures = [code for code in statuses if int(code) < 0]
    if failures:
        raise SystemExit(f"Failed or skipped tests: {len(failures)}. See the instrumentation log.")
    seen = set(re.findall(r"^INSTRUMENTATION_STATUS: class=(\S+)$", report, re.M))
    missing = set(CLASSES) - seen
    if missing:
        raise SystemExit("Missing device tests: " + ", ".join(sorted(missing)))
    total = statuses.count("0")
    if (
        total == 0
        or statuses.count("1") != total
        or set(re.findall(r"^INSTRUMENTATION_STATUS: numtests=(\d+)$", report, re.M)) != {str(total)}
        or not re.search(rf"^OK \({total} tests?\)$", report, re.M)
        or not report.rstrip().endswith("INSTRUMENTATION_CODE: -1")
    ):
        raise SystemExit("Incomplete device test run. See the instrumentation log.")
    return total


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb serial for the isolated test installation")
    parser.add_argument("--report", type=Path, default=Path("build/device-tests/instrumentation.txt"))
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial, "shell"]
    runners = subprocess.check_output([*adb, "pm", "list", "instrumentation"], text=True)
    if f"instrumentation:{RUNNER} (target={APP})" not in runners.splitlines():
        raise SystemExit(f"Install the isolated {APP} app and its matching test APK first.")
    args.report.parent.mkdir(parents=True, exist_ok=True)
    with args.report.open("wb") as log:
        result = subprocess.run(
            [*adb, "am", "instrument", "-w", "-r", "-e", "class", ",".join(CLASSES), RUNNER],
            stdout=log, stderr=subprocess.STDOUT, timeout=900,
        )
    report = args.report.read_text(encoding="utf-8", errors="replace")
    try:
        result.check_returncode()
        count = verify_report(report)
    except (subprocess.CalledProcessError, SystemExit):
        sys.stderr.write(report)
        raise
    print(f"Passed {count} tests across {len(CLASSES)} classes. Log: {args.report}")


if __name__ == "__main__":
    main()
