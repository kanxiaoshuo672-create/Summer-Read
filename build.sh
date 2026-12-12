#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

version=$(python3 - <<'PY'
import xml.etree.ElementTree as ET
manifest = ET.parse('AndroidManifest.xml').getroot()
print(manifest.attrib['{http://schemas.android.com/apk/res/android}versionName'])
PY
)
flavor=standard
print_apk=false
for arg in "$@"; do
  case "$arg" in
    --print-apk) print_apk=true ;;
    *) echo "未知参数: $arg（仅支持 --print-apk）" >&2; exit 2 ;;
  esac
done
apk="summerread-$version.apk"
if $print_apk; then
  printf '%s\n' "$apk"
  exit 0
fi

sdk=${DSH_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
if [[ -n $sdk ]]; then export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"; fi
gradle=(./gradlew)
if [[ -n ${DSH_GRADLE:-} ]]; then gradle=("$DSH_GRADLE"); fi
if [[ -n ${DSH_AAPT2:-} ]]; then gradle+=("-Pandroid.aapt2FromMavenOverride=$DSH_AAPT2"); fi

ks=${DSH_KEYSTORE:-$PWD/signing/release.jks}
pass_file=${DSH_SIGNING_PASS_FILE:-$PWD/signing/release.pass}
if [[ ! -f $ks && -n ${DSH_KEYSTORE:-} ]]; then
  echo 'Configured keystore does not exist.' >&2
  exit 1
fi
if [[ -z ${DSH_STOREPASS:-} && ! -f $ks && ! -f $pass_file ]]; then
  mkdir -p "$(dirname "$pass_file")"
  (umask 077; set -C; python3 -c 'import secrets; print(secrets.token_urlsafe(32))' > "$pass_file")
fi
if [[ -z ${DSH_STOREPASS:-} ]]; then
  [[ -r $pass_file ]] || { echo 'Set DSH_STOREPASS or DSH_SIGNING_PASS_FILE for the existing key.' >&2; exit 1; }
  DSH_STOREPASS=$(<"$pass_file")
fi
export DSH_STOREPASS DSH_KEYPASS=${DSH_KEYPASS:-$DSH_STOREPASS}

gradle_args=()
if [[ ${DSH_GRADLE_OFFLINE:-0} == 1 ]]; then gradle_args+=(--offline); fi
"${gradle[@]}" "assemble${flavor^}Release" "${gradle_args[@]}"

if [[ ! -f $ks ]]; then
  mkdir -p "$(dirname "$ks")"
  keytool -genkeypair -keystore "$ks" -storepass:env DSH_STOREPASS -keypass:env DSH_KEYPASS \
    -alias watch -keyalg RSA -keysize 2048 -validity 10000 \
    -dname 'CN=DSH Watch Reader, O=DSH, C=CN'
fi
signer=${DSH_APKSIGNER:-}
if [[ -z $signer && -n $sdk && -x $sdk/build-tools/35.0.0/apksigner ]]; then
  signer="$sdk/build-tools/35.0.0/apksigner"
fi
signer=${signer:-apksigner}
shopt -s nullglob
unsigned=("build/outputs/apk/$flavor/release/"*-unsigned.apk)
if (( ${#unsigned[@]} != 1 )); then
  echo "预期找到一个未签名的 $flavor APK，实际找到 ${#unsigned[@]} 个。" >&2
  exit 1
fi
# minSdk 30 起系统只认 v2/v3 签名，关掉 v1 可省去约 70 KiB 的 JAR 签名清单。
"$signer" sign --ks "$ks" --ks-pass env:DSH_STOREPASS --key-pass env:DSH_KEYPASS \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$apk" "${unsigned[0]}"
"$signer" verify --verbose "$apk"
printf 'APK: %s\n' "$apk"
