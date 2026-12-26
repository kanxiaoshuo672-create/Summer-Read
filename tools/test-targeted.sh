#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)

usage() {
  cat <<'EOF'
用法: tools/test-targeted.sh [--base <git-ref>] [--full] [--dry-run] [--rerun]

按当前改动选择要执行的 JVM 测试，避免无关模块参与本地/CI 回归。

- 有未提交改动（含未跟踪文件）时，从工作区选择变更文件；
- 工作区干净时，默认对比 origin/main；当前就在 origin/main 上则对比 HEAD~1；
- --base <ref> 可指定对比基线；
- DSH_TEST_FILES 可用换行分隔的文件列表覆盖 Git 检测（供 CI 复用已知变更集）；
- --full 强制执行三模块全量测试；
- --dry-run 只打印选择结果，不调用 Gradle；
- --rerun 传给 Gradle --rerun-tasks。

依赖关系：btcore 被主应用和 phone 依赖，所以改动 btcore、根构建配置或
settings 时会运行三模块测试；只改主应用只运行主应用测试；只改 phone 只运行
phone 测试。tests/androidTest 改动按 AndroidTest APK 构建验证，不混入 JVM 测试。
EOF
}

BASE=""
FULL=0
DRY_RUN=0
RERUN=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --base)
      [[ $# -ge 2 ]] || { echo "missing value for --base" >&2; exit 2; }
      BASE=$2
      shift 2
      ;;
    --full) FULL=1; shift ;;
    --dry-run) DRY_RUN=1; shift ;;
    --rerun) RERUN=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-arm64}
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
GRADLE_USER_HOME=${GRADLE_USER_HOME:-/root/workspace/.summer-read-toolchain/gradle-home}
export GRADLE_USER_HOME
ANDROID_HOME=${ANDROID_HOME:-${DSH_SDK:-/root/workspace/.summer-read-toolchain/sdk}}
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"
GRADLE=${DSH_GRADLE:-/root/workspace/.summer-read-toolchain/gradle/gradle-9.9.4/bin/gradle}
AAPT2=${DSH_AAPT2:-/root/workspace/.summer-read-toolchain/arm-bin/aapt2}
export DSH_AAPT2="$AAPT2"
export DSH_GRADLE="$GRADLE"
export DSH_SDK="$ANDROID_HOME"
GRADLE_ARGS=(--offline --console=plain "-Pandroid.aapt2FromMavenOverride=$AAPT2")
if [[ "$RERUN" -eq 1 ]]; then
  GRADLE_ARGS+=(--rerun-tasks)
fi

changed_files() {
  if [[ -n "${DSH_TEST_FILES:-}" ]]; then
    printf '%s\n' "$DSH_TEST_FILES" | sed '/^[[:space:]]*$/d'
    return
  fi

  if ! git diff --quiet HEAD -- . 2>/dev/null || [[ -n "$(git ls-files --others --exclude-standard)" ]]; then
    {
      git diff --name-only HEAD -- .
      git ls-files --others --exclude-standard
    } | sort -u
    return
  fi

  local base="$BASE"
  if [[ -z "$base" ]]; then
    base=${DSH_TEST_BASE:-}
  fi
  if [[ -z "$base" ]]; then
    if git rev-parse --verify origin/main >/dev/null 2>&1 &&
      [[ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]]; then
      base=origin/main
    elif git rev-parse --verify HEAD~1 >/dev/null 2>&1; then
      base=HEAD~1
    else
      base=HEAD
    fi
  fi
  git diff --name-only "$base"...HEAD -- .
}

mapfile -t FILES < <(changed_files)
need_main=0
need_btcore=0
need_phone=0
need_androidtest=0
unknown=()

if [[ "$FULL" -eq 1 ]]; then
  need_main=1
  need_btcore=1
  need_phone=1
fi

for file in "${FILES[@]}"; do
  [[ -n "$file" ]] || continue
  case "$file" in
    tests/lifecycle/*)
      need_main=1
      ;;
    tests/androidTest/*)
      need_androidtest=1
      ;;
    btcore/src/test/*)
      need_btcore=1
      ;;
    btcore/*)
      # btcore 生产代码是主应用和 phone 的公共依赖。
      need_btcore=1
      need_main=1
      need_phone=1
      ;;
    phone/src/test/*)
      need_phone=1
      ;;
    phone/*)
      need_phone=1
      ;;
    build.gradle.kts|settings.gradle.kts|gradle.properties|gradle/*|gradlew|gradlew.bat)
      need_btcore=1
      need_main=1
      need_phone=1
      ;;
    AndroidManifest.xml|src/*|res/*|assets/*|libs/*|proguard-rules.pro|lint-baseline.xml)
      need_main=1
      ;;
    docs/*|*.md|tools/*|.githooks/*|.github/*|.gitignore|.gitattributes)
      # 文档、工具和仓库元数据不触发 JVM 测试。
      ;;
    *)
      unknown+=("$file")
      ;;
  esac
done

if [[ ${#unknown[@]} -gt 0 ]]; then
  echo "未分类改动，按保守策略运行三模块测试：" >&2
  printf '  %s\n' "${unknown[@]}" >&2
  need_main=1
  need_btcore=1
  need_phone=1
fi

TASKS=()
[[ "$need_main" -eq 1 ]] && TASKS+=("testStandardDebugUnitTest")
[[ "$need_btcore" -eq 1 ]] && TASKS+=(":btcore:testDebugUnitTest")
[[ "$need_phone" -eq 1 ]] && TASKS+=(":phone:testDebugUnitTest")
[[ "$need_androidtest" -eq 1 ]] && TASKS+=("assembleStandardDebugAndroidTest")

echo "== targeted test scope =="
if [[ ${#FILES[@]} -eq 0 ]]; then
  echo "changed files: none"
else
  echo "changed files:"
  printf '  %s\n' "${FILES[@]}"
fi
if [[ ${#TASKS[@]} -eq 0 ]]; then
  echo "tasks: none (仅文档/工具等无测试影响改动)"
  exit 0
fi
echo "tasks: ${TASKS[*]}"

if [[ "$DRY_RUN" -eq 1 ]]; then
  echo "dry-run: ${GRADLE} ${TASKS[*]} ${GRADLE_ARGS[*]}"
  exit 0
fi

echo "== host tests =="
"$GRADLE" "${TASKS[@]}" "${GRADLE_ARGS[@]}"
