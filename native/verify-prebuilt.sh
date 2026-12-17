#!/usr/bin/env bash
# Compare the full inventory so that a leftover version also fails the check.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
export LC_ALL=C

manifest=native/prebuilt.sha256
actual=$(mktemp)
trap 'rm -f "$actual"' EXIT
find app/libs app/src/main/jniLibs app/src/qnn/jniLibs -type f \
  \( -name '*.aar' -o -name '*.pom' -o -name '*.jar' -o -name '*.so' \) -print0 |
  sort -z | xargs -0 -r sha256sum --binary > "$actual"

if [[ $# == 0 ]]; then
  diff -u "$manifest" "$actual"
  echo "Verified $(wc -l < "$actual") local dependency files."
elif [[ $# == 1 && $1 == --update ]]; then
  cp "$actual" "$manifest"
else
  echo "Usage: bash native/verify-prebuilt.sh [--update]" >&2
  exit 2
fi
