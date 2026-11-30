#!/usr/bin/env bash
# CI-only upgrade smoke: real package replacement and app-data retention, never physical devices.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == "true" ]] || { echo 'Refusing: this test is for disposable GitHub Actions runners only.' >&2; exit 2; }
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
package='com.cloudata.niduvia.debug'
baseline='6f38ba650f041a55e368cb414a6abc4a609d6ad3'
mapfile -t devices < <(adb devices | awk '$1 ~ /^emulator-[0-9]+$/ && $2 == "device" {print $1}')
[[ ${#devices[@]} == 1 ]] || { echo 'Exactly one running emulator is required.' >&2; exit 2; }
serial="${devices[0]}"
[[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == '1' ]] || { echo 'Refusing non-emulator device.' >&2; exit 2; }
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" && -x "$sdk/build-tools/35.0.0/apksigner" ]] || { echo 'Android Build Tools 35.0.0 required.' >&2; exit 2; }
work="$(mktemp -d "${RUNNER_TEMP:-/tmp}/niduvia-upgrade.XXXXXX")"
mkdir -p "$work/baseline" "$HOME/.android"
if [[ ! -f "$HOME/.android/debug.keystore" ]]; then
  keytool -genkeypair -keystore "$HOME/.android/debug.keystore" -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US' >/dev/null 2>&1
fi
if ! git -C "$root" cat-file -e "$baseline^{commit}" 2>/dev/null; then git -C "$root" fetch --no-tags origin "$baseline"; fi
git -C "$root" archive "$baseline" clients/android | tar -x -C "$work/baseline"
(cd "$work/baseline/clients/android" && bash gradlew --no-daemon --console=plain assembleDebug)
(cd "$root/clients/android" && bash gradlew --no-daemon --console=plain assembleDebug)
old="$work/baseline/clients/android/app/build/outputs/apk/debug/app-debug.apk"
new="$root/clients/android/app/build/outputs/apk/debug/app-debug.apk"
old_signature="$("$sdk/build-tools/35.0.0/apksigner" verify --print-certs "$old")"
new_signature="$("$sdk/build-tools/35.0.0/apksigner" verify --print-certs "$new")"
old_cert="$(awk '/certificate SHA-256 digest:/ {print $NF; exit}' <<< "$old_signature")"
new_cert="$(awk '/certificate SHA-256 digest:/ {print $NF; exit}' <<< "$new_signature")"
[[ -n "$old_cert" && "$old_cert" == "$new_cert" ]] || { echo 'Signing certificates differ.' >&2; exit 1; }
old_badging="$("$sdk/build-tools/35.0.0/aapt2" dump badging "$old")"
[[ "$old_badging" == *"versionName='1.0.2'"* ]]
adb -s "$serial" install -r "$old"
marker="niduvia-upgrade-${RANDOM}-$(date +%s)"
adb -s "$serial" shell "run-as $package sh -c 'mkdir -p files; printf %s $marker > files/niduvia-upgrade-smoke'"
before="$(adb -s "$serial" shell run-as "$package" cat files/niduvia-upgrade-smoke | tr -d '\r')"
[[ "$before" == "$marker" ]]
adb -s "$serial" install -r "$new"
after="$(adb -s "$serial" shell run-as "$package" cat files/niduvia-upgrade-smoke | tr -d '\r')"
[[ "$after" == "$marker" ]] || { echo 'Application data was not preserved.' >&2; exit 1; }
new_badging="$("$sdk/build-tools/35.0.0/aapt2" dump badging "$new")"
version="$(sed -n "s/.*versionName='\([^']*\)'.*/\1/p" <<< "$new_badging")"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
installed_info="$(adb -s "$serial" shell dumpsys package "$package")"
installed_version="$(sed -n 's/^[[:space:]]*versionName=\([^[:space:]]*\).*/\1/p' <<< "$installed_info" | tr -d '\r')"
[[ "$installed_version" == "$version" ]]
mkdir -p "$root/clients/android/app/build/reports"
printf 'Baseline: 1.0.2\nUpdated: %s\nCertificate SHA256: %s\nPackage: %s\nMarker retained: yes\n' "$version" "$new_cert" "$package" | tee "$root/clients/android/app/build/reports/upgrade-smoke.txt"
