#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if [[ ${1:-} == "--print-apk" ]]; then
  version=$(python3 tools/next-version.py phone --peek)
  printf 'summerlink-%s.apk\n' "$version"
  exit 0
fi

# 每次真正构建分配一个新版本号；失败时恢复 Gradle 配置，下次仍用同一个序号。
version_backup=$(mktemp)
cp phone/build.gradle.kts "$version_backup"
restore_version() {
  cp "$version_backup" phone/build.gradle.kts
  rm -f "$version_backup"
}
trap restore_version ERR
trap 'restore_version; exit 130' INT
version=$(python3 tools/next-version.py phone)
apk="summerlink-$version.apk"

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
# 构建和签名都成功，保留新版本号。
trap - ERR INT
rm -f "$version_backup"
printf 'APK: %s\n' "$apk"
