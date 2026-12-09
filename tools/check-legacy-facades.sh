#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

# Prefs/Bookmarks 只保留历史兼容委托。源码内任何新调用都必须改为
# ReaderRepository / Store，否则 CI 直接失败。
if grep -RIn --include='*.kt' --include='*.java' -E '\b(Prefs|Bookmarks)\.' src \
  | grep -v 'src/com/dsh/watchreader/Prefs.kt' \
  | grep -v 'src/com/dsh/watchreader/Bookmarks.kt'; then
  echo 'legacy facade usage found; migrate to ReaderRepository/Store' >&2
  exit 1
fi
echo 'legacy facades: no production callers'
