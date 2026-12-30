#!/usr/bin/env bash
# Local authorized private development signing. Key and password never live in Git.
set -euo pipefail
umask 077
input="${1:?Unsigned input directory required}"
output="${2:?Destination APK path required}"
keydir="${BUDGET_DEV_SIGNING_DIR:?Set BUDGET_DEV_SIGNING_DIR to the retained private development key directory}"
root="$(cd "$(dirname "$0")/.." && pwd)"
fingerprint="$(tr -d '[:space:]' < "$root/docs/development-signing-cert.sha256")"
[[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]] || { echo "Invalid pinned developer certificate." >&2; exit 1; }
[[ -f "$keydir/budget-development.p12" && -f "$keydir/password.txt" ]] || { echo "Original development key is missing. Do not generate a replacement." >&2; exit 1; }
[[ ! -e "$output" ]] || { echo "Destination already exists; refusing to overwrite." >&2; exit 1; }
(cd "$input" && sha256sum -c SHA256SUMS)
test "$(tr -d '[:space:]' < "$input/development-signing-cert.sha256")" = "$fingerprint"
grep -Fq "name='ca.personalbudget.local'" "$input/package.txt"
export BUDGET_DEV_PASSWORD="$(cat "$keydir/password.txt")"
actual="$(keytool -exportcert -storetype PKCS12 -keystore "$keydir/budget-development.p12" -alias personal-budget -storepass:env BUDGET_DEV_PASSWORD | sha256sum | cut -d' ' -f1)"
unset BUDGET_DEV_PASSWORD
[[ "$actual" == "$fingerprint" ]] || { echo "Developer key does not match pinned certificate; refusing to sign." >&2; exit 1; }
trap 'rm -f "$output" "$output.idsig"' ERR
java -jar "$input/apksigner.jar" sign --ks "$keydir/budget-development.p12" --ks-type PKCS12 --ks-key-alias personal-budget \
    --ks-pass "file:$keydir/password.txt" --key-pass "file:$keydir/password.txt" \
    --out "$output" "$input/PersonalBudget-release-unsigned.apk"
report="$(java -jar "$input/apksigner.jar" verify --verbose --print-certs "$output")"
printf '%s\n' "$report"
signed="$(printf '%s\n' "$report" | awk '{
  line=tolower($0)
  if(line ~ /^[[:space:]]*signer #[0-9]+ certificate sha-256 digest:/){sub(/^.*digest:[[:space:]]*/,"",line);gsub(/[:[:space:]]/,"",line);print line}
}' | sort -u)"
[[ "$signed" == "$fingerprint" ]] || { echo "Signed APK identity mismatch." >&2; exit 1; }
rm -f "$output.idsig"
echo "Verified developer signing identity: $signed"
