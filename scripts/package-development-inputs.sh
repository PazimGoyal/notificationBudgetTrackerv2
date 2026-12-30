#!/usr/bin/env bash
# Package only unsigned signing inputs and the official Android signer.
set -euo pipefail
apk=app/build/outputs/apk/release/app-release-unsigned.apk
[[ -s "$apk" ]] || { echo "::error::Expected unsigned APK missing."; exit 1; }
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
if [[ ! -x "$tools/apksigner" ]]; then sdkmanager "build-tools;35.0.0"; fi
# Refuse to package an APK which already verifies as signed.
if "$tools/apksigner" verify "$apk" >/dev/null 2>&1; then
  echo "::error::Expected unsigned APK; refusing to upload an installable test APK."
  exit 1
fi
out="${RUNNER_TEMP:?}/budget-development-inputs"
mkdir -p "$out"
badging="$("$tools/aapt" dump badging "$apk")"
package_line="$(printf '%s\n' "$badging" | awk '/^package: name=/{ print }')"
[[ "$package_line" == *"name='ca.personalbudget.local'"* ]] || { echo "::error::Unexpected application package."; exit 1; }
printf '%s\n' "$package_line" > "$out/package.txt"
cp "$apk" "$out/PersonalBudget-release-unsigned.apk"
cp "$tools/lib/apksigner.jar" "$out/apksigner.jar"
cp docs/development-signing-cert.sha256 "$out/development-signing-cert.sha256"
(cd "$out" && sha256sum PersonalBudget-release-unsigned.apk apksigner.jar package.txt development-signing-cert.sha256 > SHA256SUMS)
echo "Unsigned developer signing inputs only. An installable APK must be signed with the retained pinned developer identity."
