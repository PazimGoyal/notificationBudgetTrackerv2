#!/usr/bin/env bash
# Test-only key, never upload or distribute this APK.
set -euo pipefail
umask 077
export BUDGET_SIGNING_KEYSTORE="$RUNNER_TEMP/budget-test-only.p12"
trap 'rm -f "$BUDGET_SIGNING_KEYSTORE" app/build/outputs/apk/release/app-release.apk' EXIT
export BUDGET_SIGNING_PASSWORD="$(openssl rand -hex 32)"
echo "::add-mask::$BUDGET_SIGNING_PASSWORD"
keytool -genkeypair -storetype PKCS12 -keystore "$BUDGET_SIGNING_KEYSTORE" -alias personal-budget \
  -keyalg RSA -keysize 3072 -validity 2 -dname "CN=Test-only signing verification" \
  -storepass:env BUDGET_SIGNING_PASSWORD -keypass:env BUDGET_SIGNING_PASSWORD
expected="$(keytool -exportcert -storetype PKCS12 -keystore "$BUDGET_SIGNING_KEYSTORE" -alias personal-budget -storepass:env BUDGET_SIGNING_PASSWORD | sha256sum | cut -d' ' -f1)"
./gradlew --no-daemon :app:assembleRelease --stacktrace
bash scripts/verify-apk-signer.sh app/build/outputs/apk/release/app-release.apk "$expected"
echo "Synthetic release signing verified; test APK will not be uploaded." >> "$GITHUB_STEP_SUMMARY"
