#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)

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
QUICK=${1:-}

echo "== version check =="
python3 - <<'PY'
import datetime
import re
import sys
import xml.etree.ElementTree as ET

ns = '{http://schemas.android.com/apk/res/android}'
root = ET.parse('AndroidManifest.xml').getroot()
watch_code = int(root.attrib[ns + 'versionCode'])
watch_name = root.attrib[ns + 'versionName']

phone_text = open('phone/build.gradle.kts', encoding='utf-8').read()
phone_code = int(re.search(r'versionCode\s*=\s*(\d+)', phone_text).group(1))
phone_name = re.search(r'versionName\s*=\s*"([^"]*)"', phone_text).group(1)


def is_date_name(name):
    if not re.fullmatch(r'\d{8}\d{2,}', name):
        return False
    try:
        datetime.date(int(name[:4]), int(name[4:6]), int(name[6:8]))
    except ValueError:
        return False
    return True


def check(label, code, name, legacy_ok, min_code):
    if is_date_name(name):
        if code < min_code:
            sys.exit(f'{label}: versionCode {code} is too low for {name}')
        return
    if legacy_ok:
        return
    sys.exit(f'{label}: unexpected version {name} ({code}); '
             'expected 9.x/106+ (watch), 1.x/6+ (phone), or YYYYMMDDNN')


check('watch', watch_code, watch_name, watch_code >= 106 and watch_name.startswith('9.'), 106)
check('phone', phone_code, phone_name, phone_code >= 6 and phone_name.startswith('1.'), 6)
print(f'watch {watch_name} code={watch_code}; phone {phone_name} code={phone_code}')
PY

echo "== legacy facade check =="
bash tools/check-legacy-facades.sh

echo "== architecture dependency check =="
python3 tools/check-architecture.py

echo "== style / complexity check =="
python3 tools/check-style.py

echo "== android lint =="
"$GRADLE" lintStandardDebug :btcore:lintDebug :phone:lintDebug "${GRADLE_ARGS[@]}"

echo "== host unit tests =="
if [[ "${DSH_TEST_SCOPE:-full}" == "targeted" ]]; then
  # 只跑受影响模块；CI 仍强制重新执行测试，不依赖上一次缓存结果。
  bash tools/test-targeted.sh --rerun
else
  "$GRADLE" :btcore:testDebugUnitTest :phone:testDebugUnitTest testStandardDebugUnitTest --rerun-tasks "${GRADLE_ARGS[@]}"
fi

echo "== instrumented smoke APK =="
"$GRADLE" assembleStandardDebugAndroidTest "${GRADLE_ARGS[@]}"

echo "== release =="
if [[ "$QUICK" == "--quick" ]]; then
  "$GRADLE" assembleStandardRelease "${GRADLE_ARGS[@]}"
else
  DSH_GRADLE_OFFLINE=1 bash build.sh
  version=$(python3 - <<'PY'
import xml.etree.ElementTree as ET
ns = '{http://schemas.android.com/apk/res/android}'
root = ET.parse('AndroidManifest.xml').getroot()
print(root.attrib[ns + 'versionName'])
PY
)
  signer=${DSH_APKSIGNER:-$ANDROID_HOME/build-tools/35.0.0/apksigner}
  apk="summerread-$version.apk"
  if [[ ! -f "$apk" ]]; then
    echo "missing signed APK: $apk" >&2
    exit 1
  fi
  "$signer" verify --verbose "$apk"
fi

echo "== git whitespace check =="
git diff --check
echo "CI PASS"
