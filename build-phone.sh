#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

version=$(python3 - <<'PY'
import re
text = open('phone/build.gradle.kts', encoding='utf-8').read()
match = re.search(r'versionName\s*=\s*"([^"]+)"', text)
print(match.group(1) if match else '1.0')
PY
)
apk="summerlink-$version.apk"
if [[ ${1:-} == "--print-apk" ]]; then
  printf '%s\n' "$apk"
  exit 0
fi

sdk=${DSH_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
if [[ -n $sdk ]]; then export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"; fi
gradle=(./gradlew)
if [[ -n ${DSH_GRADLE:-} ]]; then gradle=("$DSH_GRADLE"); fi
if [[ -n ${DSH_AAPT2:-} ]]; then gradle+=("-Pandroid.aapt2FromMavenOverride=$DSH_AAPT2"); fi
gradle_args=()
if [[ ${DSH_GRADLE_OFFLINE:-0} == 1 ]]; then gradle_args+=(--offline); fi

ks=${DSH_KEYSTORE:-$PWD/signing/release.jks}
pass_file=${DSH_SIGNING_PASS_FILE:-$PWD/signing/release.pass}
[[ -f $ks ]] || { echo "缺少签名文件：$ks" >&2; exit 1; }
if [[ -z ${DSH_STOREPASS:-} ]]; then
  [[ -r $pass_file ]] || { echo 'Set DSH_STOREPASS or DSH_SIGNING_PASS_FILE.' >&2; exit 1; }
  DSH_STOREPASS=$(<"$pass_file")
fi
export DSH_STOREPASS DSH_KEYPASS=${DSH_KEYPASS:-$DSH_STOREPASS}

"${gradle[@]}" ":phone:assembleRelease" "${gradle_args[@]}"

signer=${DSH_APKSIGNER:-}
if [[ -z $signer && -n $sdk && -x $sdk/build-tools/35.0.0/apksigner ]]; then
  signer="$sdk/build-tools/35.0.0/apksigner"
fi
signer=${signer:-apksigner}
unsigned=(phone/build/outputs/apk/release/*-unsigned.apk)
if (( ${#unsigned[@]} != 1 )); then
  echo "预期一个未签名手机 APK，实际 ${#unsigned[@]} 个。" >&2
  exit 1
fi
"$signer" sign --ks "$ks" --ks-key-alias "${DSH_KEY_ALIAS:-watch}" \
  --ks-pass env:DSH_STOREPASS --key-pass env:DSH_KEYPASS \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$apk" "${unsigned[0]}"
"$signer" verify --verbose "$apk" >/dev/null
printf 'APK: %s\n' "$apk"
