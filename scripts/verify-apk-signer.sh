#!/usr/bin/env bash
# Verify the installed APK identity with the same pinned apksigner version as TVPro.
# Inputs are the APK path and public certificate SHA-256, never the private key.
set -euo pipefail
apk="${1:?APK path required}"
expected="$(printf '%s' "${2:?Certificate fingerprint required}" | tr '[:upper:]' '[:lower:]' | tr -d ':[:space:]')"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || { echo "::error::Invalid expected signer fingerprint."; exit 1; }
signer="${ANDROID_HOME:?}/build-tools/35.0.0/apksigner"
if [[ ! -x "$signer" ]]; then
  sdkmanager "build-tools;35.0.0"
fi
# Print public cert metadata and signature results, not the key or password.
if ! report="$("$signer" verify --verbose --print-certs "$apk" 2>&1)"; then
  printf '%s\n' "$report"
  echo "::error::APK signature validation failed."
  exit 1
fi
printf '%s\n' "$report"
actual="$(printf '%s\n' "$report" | awk '{
  line=tolower($0)
  if(line ~ /^[[:space:]]*signer #[0-9]+ certificate sha-256 digest:/){
    sub(/^.*digest:[[:space:]]*/, "", line)
    gsub(/[:[:space:]]/, "", line)
    print line
  }
}' | sort -u)"
if [[ "$actual" != "$expected" ]]; then
  echo "::error::APK signer fingerprint did not match the pinned certificate."
  printf 'Expected public digest: %s\nReported public digest(s): %s\n' "$expected" "$actual"
  exit 1
fi
echo "Verified pinned APK signer SHA-256: $actual"
