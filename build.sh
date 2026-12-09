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
variant=
print_apk=false
build_all=false
for arg in "$@"; do
  case "$arg" in
    --hua) flavor=hua; variant=-hua ;;
    --all) build_all=true ;;
    --print-apk) print_apk=true ;;
    *) echo "未知参数: $arg（支持 --hua / --all / --print-apk）" >&2; exit 2 ;;
  esac
done
apk="summerread-$version$variant.apk"
if $print_apk; then
  printf '%s\n' "$apk"
  exit 0
fi
if $build_all; then
  bash "$0"
  bash "$0" --hua
  exit 0
fi

if [[ $flavor == hua ]]; then
  DSH_HUA_RES=$(realpath -m "${DSH_HUA_RES:-$HOME/.local/share/summer-read/hua/res}")
  if [[ ! -f $DSH_HUA_RES/drawable/ic_launcher.png ]]; then
    echo "缺少 hua 图标: $DSH_HUA_RES/drawable/ic_launcher.png" >&2
    exit 1
  fi
  case "$DSH_HUA_RES" in
    "$PWD"|"$PWD"/*) echo 'hua 图标必须放在仓库外。' >&2; exit 1 ;;
  esac
  export DSH_HUA_RES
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

"${gradle[@]}" "assemble${flavor^}Release"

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
"$signer" sign --ks "$ks" --ks-pass env:DSH_STOREPASS --key-pass env:DSH_KEYPASS \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$apk" "${unsigned[0]}"
"$signer" verify --verbose "$apk"
printf 'APK: %s\n' "$apk"
