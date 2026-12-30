#!/usr/bin/env bash
# One-time owner-operated signing setup. Nothing secret is written inside the repository.
set -euo pipefail
umask 077
REPO="PazimGoyal/notificationBudgetTrackerv2"
DIR="$HOME/.personal-budget-signing"
KEY="$DIR/personal-budget-signing.p12"
PASSWORD_FILE="$DIR/password.txt"
ALIAS="personal-budget"
for command in gh openssl keytool; do
  command -v "$command" >/dev/null || { echo "Missing $command. Install it before running this script." >&2; exit 1; }
done
gh auth status --hostname github.com
# Never create or replace a remote signing identity once the signing fingerprint has been pinned.
VARIABLES="$(gh variable list --repo "$REPO" --json name --jq '.[].name')"
SECRETS="$(gh secret list --repo "$REPO" --json name --jq '.[].name')"
if printf '%s\n' "$VARIABLES" | grep -qx BUDGET_SIGNING_CERT_SHA256; then
  echo "Personal Budget already has a pinned signing certificate. No changes made."
  echo "Do not create a new signing key for an existing installation."
  exit 0
fi
if printf '%s\n' "$SECRETS" | grep -Eq '^BUDGET_SIGNING_(KEY_BASE64|PASSWORD)$'; then
  if [[ "${1:-}" != "--resume" || ! -f "$KEY" || ! -f "$PASSWORD_FILE" ]]; then
    echo "Signing secrets already exist without a pinned certificate. No changes made."
    echo "If a previous run was interrupted and you have the ORIGINAL local key, rerun with --resume."
    exit 1
  fi
fi
mkdir -p "$DIR"
chmod 700 "$DIR"
if [[ -e "$KEY" || -e "$PASSWORD_FILE" ]]; then
  [[ -f "$KEY" && -f "$PASSWORD_FILE" ]] || { echo "Incomplete local signing backup; do not overwrite it." >&2; exit 1; }
  export BUDGET_SIGNING_PASSWORD="$(cat "$PASSWORD_FILE")"
else
  export BUDGET_SIGNING_PASSWORD="$(openssl rand -hex 32)"
  # The password is only read from the local environment by keytool, never passed on its command line.
  keytool -genkeypair -storetype PKCS12 -keystore "$KEY" -alias "$ALIAS" \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Personal Budget App Signing" \
    -storepass:env BUDGET_SIGNING_PASSWORD -keypass:env BUDGET_SIGNING_PASSWORD
  printf '%s\n' "$BUDGET_SIGNING_PASSWORD" > "$PASSWORD_FILE"
fi
chmod 600 "$KEY" "$PASSWORD_FILE"
FINGERPRINT="$(keytool -exportcert -storetype PKCS12 -keystore "$KEY" -alias "$ALIAS" \
  -storepass:env BUDGET_SIGNING_PASSWORD | openssl dgst -sha256 -r | awk '{print tolower($1)}')"
[[ "$FINGERPRINT" =~ ^[0-9a-f]{64}$ ]] || { echo "Could not verify the signing certificate." >&2; exit 1; }
openssl base64 -A -in "$KEY" | gh secret set BUDGET_SIGNING_KEY_BASE64 --repo "$REPO"
printf '%s' "$BUDGET_SIGNING_PASSWORD" | gh secret set BUDGET_SIGNING_PASSWORD --repo "$REPO"
gh variable set BUDGET_SIGNING_CERT_SHA256 --repo "$REPO" --body "$FINGERPRINT"
unset BUDGET_SIGNING_PASSWORD
echo "Personal Budget signing configured. Certificate SHA-256: $FINGERPRINT"
echo "Keep an encrypted offline backup of $DIR. Never upload its contents to GitHub or share them."
gh workflow run android.yml --repo "$REPO" --ref main || echo "Start Build Personal Budget APK manually from GitHub Actions."
