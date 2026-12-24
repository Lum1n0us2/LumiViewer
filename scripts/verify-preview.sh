#!/usr/bin/env bash
set -euo pipefail
tag=${1:?Usage: scripts/verify-preview.sh vX.Y.Z}
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
apk="LumiViewer-${tag#v}.apk"
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
[[ "$(sha256sum "$apk")" == "$(cat "$apk.sha256")" ]] || {
    echo 'Checksum mismatch.' >&2
    exit 1
}
certs=$("$tools/apksigner" verify --verbose --print-certs "$apk")
digest=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<< "$certs")
[[ "$certs" == *'Number of signers: 1'* && "$digest" =~ ^[0-9a-f]{64}$ &&
   "$digest" == "$(cat scripts/release-cert.sha256)" ]] || {
    echo 'Unexpected APK signer.' >&2
    exit 1
}
info=$("$tools/aapt" dump badging "$apk")
[[ "$info" == *"package: name='io.github.lumi.viewer' "* && "$info" == *"versionName='${tag#v}'"* ]] || {
    echo 'Package or version mismatch.' >&2
    exit 1
}
echo "Verified $apk with certificate $digest"
