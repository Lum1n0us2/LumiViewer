#!/usr/bin/env bash
set -euo pipefail
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
source_apk=app/build/outputs/apk/release/app-release-unsigned.apk
version=$("$tools/aapt" dump badging "$source_apk" | sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "v$version" == "$1" ]] || {
    echo "Tag must match the APK version ($version)" >&2
    exit 1
}
apk="LumiViewer-$version.apk"
temp=$(mktemp -d)
trap 'rm -f "$temp/signing.jks"; rmdir "$temp"' EXIT
key="$temp/signing.jks"
printf 'Android 9 이상에서 사용할 수 있습니다.\n\n[버전별 기능](https://github.com/Lum1n0us2/LumiViewer/blob/v%s/LumiViewer.md)\n' "$version" > preview-notes.md
if [[ -n "${KEYSTORE_BASE64:-}" ]]; then
    : "${KEYSTORE_PASSWORD:?}" "${KEY_PASSWORD:?}" "${KEY_ALIAS:?}"
    printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$key"
else
    export KEYSTORE_PASSWORD=$(openssl rand -hex 32)
    export KEY_PASSWORD="$KEYSTORE_PASSWORD"
    KEY_ALIAS=preview
    keytool -genkeypair -keystore "$key" -storepass:env KEYSTORE_PASSWORD \
        -keypass:env KEY_PASSWORD -alias "$KEY_ALIAS" -keyalg RSA -keysize 3072 \
        -validity 3650 -dname 'CN=LumiViewer Preview'
    printf '\n테스트용 일회성 키로 서명했습니다. 다음 버전의 키가 다르면 기존 앱을 삭제한 뒤 설치해야 하며 읽기 기록이 지워집니다.\n' >> preview-notes.md
fi
"$tools/apksigner" sign --ks "$key" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --v4-signing-enabled false --out "$apk" "$source_apk"
"$tools/apksigner" verify --verbose --print-certs "$apk"
sha256sum "$apk" > "$apk.sha256"
