#!/usr/bin/env bash
set -euo pipefail
umask 077
tag=${1:?Usage: scripts/sign-preview.sh vX.Y.Z}
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
keys=${LUMI_SIGNING_DIR:-/workspace/.lumi-signing}
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
source_apk=app/build/outputs/apk/release/app-release-unsigned.apk
apk="LumiViewer-${tag#v}.apk"

if [[ ! -s "$keys/lumi.p12" || ! -s "$keys/password" ]]; then
    echo 'Restore the LumiViewer signing files from backup. A new key would break updates.' >&2
    exit 1
fi
digest=$(keytool -exportcert -keystore "$keys/lumi.p12" -alias lumi \
    -storepass:file "$keys/password" | sha256sum | cut -d' ' -f1)
[[ "$digest" == "$(cat scripts/release-cert.sha256)" ]] || {
    echo 'Signing identity does not match the pinned release certificate.' >&2
    exit 1
}
"$tools/apksigner" sign --ks "$keys/lumi.p12" --ks-key-alias lumi \
    --ks-pass "file:$keys/password" --v4-signing-enabled false --out "$apk" "$source_apk"
sha256sum "$apk" > "$apk.sha256"
scripts/verify-preview.sh "$tag"
