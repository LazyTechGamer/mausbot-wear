#!/usr/bin/env bash
# Creates your own signing key in signing/ (git-ignored). Run once and keep the folder safe:
# every update must be signed with the same key, and the watch app and phone helper must share it,
# because the watch only talks to a helper with the same package name and signing key.
set -euo pipefail
R=$(cd "$(dirname "$0")/.." && pwd); S=$R/signing
[ -f "$S/release.p12" ] && { echo "signing/release.p12 already exists; not overwriting it."; exit 0; }
command -v keytool >/dev/null || { echo "keytool not found: install JDK 17 and put it on PATH (or set JAVA_HOME)." >&2; exit 1; }
mkdir -p "$S"; chmod 700 "$S"
( umask 077; head -c 24 /dev/urandom | base64 | tr -d '/+=\n' > "$S/.storepass" )
keytool -genkeypair -storetype PKCS12 -keystore "$S/release.p12" -storepass:file "$S/.storepass" \
  -alias mausbot -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=${KEY_CN:-MausBot Wear}" >/dev/null 2>&1
chmod 600 "$S/release.p12"
echo "Created signing/release.p12 (password in signing/.storepass). Back up the signing/ folder privately."
