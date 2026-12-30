# Permanent Personal Budget app signing

Android upgrades require the same application ID (`ca.personalbudget.local`), compatible signing certificate, and a non-decreasing version code. The original CI debug builds used a new temporary certificate on each runner. A new permanent signer cannot update those old builds.

From v0.12.0, CI keeps unit-test/debug artifacts private to the job. Only main-branch builds whose owner signing certificate matches the pinned fingerprint can publish an installable APK. Pull requests run a synthetic test of release signing; main builds missing owner secrets publish only unsigned inputs for local development signing (not an installable APK). Partial or mismatched configuration fails closed.

## One-time browser setup (recommended; no terminal)

1. Download `scripts/browser-signing-setup.html` from the repository and open the file locally in your browser. The offline generator uses Web Crypto and cannot transmit data. **Generate once only**. Never use it to replace an already configured identity.
2. Keep the encrypted PEM file and its random password in separate protected backups. Do not put either in Git, chat, issues, shared storage, or logs.
3. In [the repository's Actions secrets settings](https://github.com/PazimGoyal/notificationBudgetTrackerv2/settings/secrets/actions), create these two repository secrets using the values shown by the offline generator:
    - `BUDGET_SIGNING_KEY_BASE64` (encrypted PEM bundle; encrypted PKCS#12 with alias `personal-budget` also works)
    - `BUDGET_SIGNING_PASSWORD`
4. In [Actions variables](https://github.com/PazimGoyal/notificationBudgetTrackerv2/settings/variables/actions), create `BUDGET_SIGNING_CERT_SHA256` with the 64-hex-character public certificate fingerprint. Clear the clipboard after setup.
5. Under [Actions](https://github.com/PazimGoyal/notificationBudgetTrackerv2/actions), select Build Personal Budget APK → Run workflow on main. Only the artifact named PersonalBudget-*-signed is an installable release. The workflow verifies the APK signer fingerprint before uploading it.

## Alternative: one-time CLI setup on your Mac

With GitHub CLI (signed in as owner), OpenSSL, and JDK installed:

```sh
gh repo clone PazimGoyal/notificationBudgetTrackerv2
cd notificationBudgetTrackerv2
bash scripts/setup-signing.sh
```

The script generates an encrypted PKCS#12 key locally under ~/.personal-budget-signing, uploads only to the repository's encrypted Actions secrets, and pins the public fingerprint. It refuses to replace a pinned signing identity or overwrite incomplete local material. Securely back up the original files and never reuse TVPro's signing key.

## One-time migration from an old debug-signed APK

- **Do not uninstall the current app until the new signed APK exists and you have verified an encrypted portable backup.**
- Settings → Full backup → Export backup; save the password separately. Check that the file was saved outside the app and retain the original bank statements.
- Private account vault contents, capture audit history, synced permissions and Google OAuth authorization are not portable. Record needed vault information directly in your own password manager before any uninstall; never send private account details to the developer. The device-bound recovery file is also not a portable backup.
- If Android reports a signing conflict when updating, uninstall only after completing the above steps, install the permanent-signed release and restore the encrypted portable backup. Re-enable required notification permissions and reconfigure Gmail Android OAuth for the **new signed APK SHA-1** (shown by apksigner after verification).
- Subsequent releases must retain the same signing key and package and increase versionCode. Install updates directly over the app; no repeated uninstall is needed.

Never commit signing material; never generate a replacement for a pinned identity. Consider Google Play App Signing before public distribution.


## Private development signing (automatic, TVPro approach)

For this user's private development builds, the authorized developer retains a separate, password-protected PKCS#12 identity outside Git. The public certificate SHA-256 is pinned in `development-signing-cert.sha256`. CI can generate unsigned APK signing inputs, including the official Android SDK apksigner JAR and checksums. It never uploads a signing key, password, or disposable signed APK.

The local signing script verifies the checksums, package ID and original key fingerprint before signing; then verifies the signed APK's signer. This private development APK uses the same application ID `ca.personalbudget.local` as the budget app and keeps the increasing versionCode. In-place updates require the **same retained development signer**. Keep the private key and password secure outside the repository. Refuse to generate a replacement if the original key is lost. Do not use this developer-controlled identity for a public release; a later transition to a different owner-controlled/Google Play identity may require another backed-up migration.

The user will not need to set GitHub secrets for private development builds. Actual owner-signed production APK uploads still require the owner configuration above.
