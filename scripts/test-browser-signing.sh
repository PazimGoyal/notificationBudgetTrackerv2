#!/usr/bin/env bash
# Self-contained interoperability test. Only temporary synthetic signing material is used.
set -euo pipefail
umask 077
testdir="$(mktemp -d)"
trap 'rm -rf "$testdir"' EXIT
export TESTDIR="$testdir"
python3 - <<'PY'
from pathlib import Path
import os
html=Path("scripts/browser-signing-setup.html").read_text()
code=html.split("<script>",1)[1].split("</script>",1)[0]
Path(os.environ["TESTDIR"],"test.cjs").write_text("const crypto=require('node:crypto').webcrypto;const fs=require('node:fs');\n"+code+"""
(async()=>{const v=await generateSigningValues();const dest=process.env.TESTDIR;fs.writeFileSync(dest+'/bundle.pem',v.bundle,{mode:0o600});fs.writeFileSync(dest+'/password',v.password,{mode:0o600});fs.writeFileSync(dest+'/fingerprint',v.fingerprint);})().catch(e=>{console.error('Browser signing generation failed');process.exit(1);});
""")
PY
node "$testdir/test.cjs"
export BUDGET_SIGNING_PASSWORD="$(cat "$testdir/password")"
openssl pkcs12 -export -in "$testdir/bundle.pem" -inkey "$testdir/bundle.pem" -name personal-budget \
    -passin env:BUDGET_SIGNING_PASSWORD -passout env:BUDGET_SIGNING_PASSWORD -out "$testdir/test.p12"
actual="$(keytool -exportcert -storetype PKCS12 -keystore "$testdir/test.p12" -alias personal-budget \
    -storepass:env BUDGET_SIGNING_PASSWORD | sha256sum | cut -d' ' -f1)"
test "$actual" = "$(cat "$testdir/fingerprint")"
unset BUDGET_SIGNING_PASSWORD
echo "Browser signing generator: OpenSSL PKCS12 conversion and Java certificate fingerprint verified."
