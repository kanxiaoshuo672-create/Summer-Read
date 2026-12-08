#!/usr/bin/env bash
# 免 Gradle 的 APK 构建脚本：aapt(打包) + javac + d8 + apksigner
set -euo pipefail
cd "$(dirname "$0")"

# The manifest owns the APK identity and minimum runtime API.
manifest_values=$(python3 - <<'META'
import xml.etree.ElementTree as ET
manifest = ET.parse('AndroidManifest.xml').getroot()
android = '{http://schemas.android.com/apk/res/android}'
print(manifest.attrib[android+'versionName'], manifest.find('uses-sdk').attrib[android+'minSdkVersion'])
META
)
read -r VERSION MIN_API <<< "$manifest_values"

# --hua: same app, launcher icon overridden by the private overlay outside this repo.
# --all: build the normal and hua APKs one after another.
HUA=0
PRINT_APK=0
BUILD_ALL=0
for arg in "$@"; do
  case "$arg" in
    --hua) HUA=1 ;;
    --all) BUILD_ALL=1 ;;
    --print-apk) PRINT_APK=1 ;;
    *) echo "未知参数: $arg（支持 --hua / --all / --print-apk）" >&2; exit 2 ;;
  esac
done
if (( BUILD_ALL )); then
  bash "$0"
  bash "$0" --hua
  exit 0
fi
VARIANT=""
(( HUA )) && VARIANT="-hua"
APK="summerread-$VERSION$VARIANT.apk"
if (( PRINT_APK )); then printf '%s\n' "$APK"; exit 0; fi

# The custom icon lives in a private directory so it never enters git history.
HUA_RES=${DSH_HUA_RES:-$HOME/.local/share/summer-read/hua/res}
AAPT_RES=(-S res)
if (( HUA )); then
  [[ -f $HUA_RES/drawable/ic_launcher.png ]] || {
    echo "缺少 hua 图标: $HUA_RES/drawable/ic_launcher.png" >&2; exit 1; }
  case "$(realpath -m "$HUA_RES")" in
    "$PWD"/*) echo "hua 图标必须放在仓库外，不能进入提交历史。" >&2; exit 1 ;;
  esac
  AAPT_RES=(-S "$HUA_RES" -S res)
fi
SDK=${DSH_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$PWD/../sdk}}}
PLATFORM=${DSH_COMPILE_API:-35}
ANDROID_JAR=${DSH_ANDROID_JAR:-$SDK/platforms/android-$PLATFORM/android.jar}
if [[ -z ${DSH_ANDROID_JAR:-} && ! -f $ANDROID_JAR ]]; then ANDROID_JAR="$SDK/android-$PLATFORM/android.jar"; fi
# The legacy aapt used on the phone needs its compatible resource platform.
ANDROID_JAR_AAPT=${DSH_AAPT_JAR:-$ANDROID_JAR}
if [[ -z ${DSH_AAPT_JAR:-} && -f $SDK/android-9/android.jar ]]; then ANDROID_JAR_AAPT="$SDK/android-9/android.jar"; fi
D8_JAR=${DSH_D8_JAR:-}
if [[ -z $D8_JAR ]]; then
  shopt -s nullglob
  candidates=("$SDK"/build-tools/*/lib/d8.jar "$SDK"/bt/*/lib/d8.jar)
  if (( ${#candidates[@]} )); then D8_JAR=$(printf '%s\n' "${candidates[@]}" | sort -V | tail -1); fi
fi
ZXING=$PWD/libs/zxing-core.jar
OUT=build
KS=${DSH_KEYSTORE:-$PWD/signing/release.jks}
PASS_FILE=${DSH_SIGNING_PASS_FILE:-$PWD/signing/release.pass}
for required in "$ANDROID_JAR" "$ANDROID_JAR_AAPT" "$D8_JAR" "$ZXING"; do
  [[ -f $required ]] || { echo 'Missing SDK input; check DSH_SDK, DSH_ANDROID_JAR, DSH_AAPT_JAR and DSH_D8_JAR.' >&2; exit 1; }
done
if [[ ! -f $KS && -n ${DSH_KEYSTORE:-} ]]; then echo 'Configured keystore does not exist.' >&2; exit 1; fi
if [[ -z ${DSH_STOREPASS:-} && ! -f $KS && ! -f $PASS_FILE ]]; then
  mkdir -p "$(dirname "$PASS_FILE")"
  (umask 077; set -C; python3 -c 'import secrets; print(secrets.token_urlsafe(32))' > "$PASS_FILE")
fi
if [[ -z ${DSH_STOREPASS:-} ]]; then
  [[ -r $PASS_FILE ]] || { echo 'Set DSH_STOREPASS or DSH_SIGNING_PASS_FILE for the existing key.' >&2; exit 1; }
  DSH_STOREPASS=$(<"$PASS_FILE")
fi
export DSH_STOREPASS DSH_KEYPASS=${DSH_KEYPASS:-$DSH_STOREPASS}

BUILD_TARGET=$(realpath -m "$OUT")
[ "$BUILD_TARGET" = "$PWD/build" ] || exit 1
rm -rf -- "$BUILD_TARGET"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$(dirname "$KS")"

echo "[1/6] aapt: 清单与资源"
aapt package -f -J "$OUT/gen" -M AndroidManifest.xml "${AAPT_RES[@]}" -I "$ANDROID_JAR_AAPT" -A assets -F "$OUT/unsigned.apk"

echo "[2/6] javac"
javac -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -classpath "$ZXING" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

echo "[3/6] d8: 生成 classes.dex"
java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api "$MIN_API" \
  --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class') "$ZXING"

echo "[4/6] 打包 dex"
python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile, shutil
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + ".tmp"
shutil.copy(apk, tmp)
with zipfile.ZipFile(tmp, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
shutil.move(tmp, apk)
print("  ok", apk)
PY

echo "[5/6] zipalign"
zipalign -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] 签名"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass:env DSH_STOREPASS -keypass:env DSH_KEYPASS \
    -alias watch -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=DSH Watch Reader, O=DSH, C=CN" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass env:DSH_STOREPASS --key-pass env:DSH_KEYPASS \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$APK" "$OUT/aligned.apk"

echo
echo "== 结果 =="
ls -lh "$APK"
apksigner verify --verbose --print-certs "$APK" | head -12
echo
aapt dump badging "$APK" | grep -E "^(package|launchable-activity|sdkVersion|targetSdkVersion|application-label)"
