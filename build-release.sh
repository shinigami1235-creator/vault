#!/bin/bash
# Builds a signed release APK into release/ and bumps release/version.txt.
# Usage: VAULT_KEYSTORE=/path/vault-release.jks VAULT_KS_PASS=... ./build-release.sh "What changed"
set -euo pipefail
cd "$(dirname "$0")"
: "${VAULT_KEYSTORE:?set VAULT_KEYSTORE}" "${VAULT_KS_PASS:?set VAULT_KS_PASS}"
OLD=$(tr -dc '0-9' < release/version.txt 2>/dev/null || echo 0)
CODE=$((OLD + 1))
export VAULT_VERSION_CODE=$CODE
gradle -q --no-daemon :app:testDebugUnitTest :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk release/vault.apk
echo "$CODE" > release/version.txt
echo "${1:-Version 1.$CODE}" > release/notes.txt
echo "Built version 1.$CODE"
