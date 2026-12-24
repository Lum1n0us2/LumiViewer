#!/usr/bin/env bash
set -euo pipefail
tag=${1:?Usage: scripts/stage-preview.sh vX.Y.Z}
scripts/verify-preview.sh "$tag"
apk="LumiViewer-${tag#v}.apk"
repo="Lum1n0us2/LumiViewer"

# Stage only the public, signed binary. Do not commit APKs or signing material.
blob=$(python3 - "$apk" <<'PY' | gh api --method POST "repos/$repo/git/blobs" --input - --jq .sha
import base64
import json
import sys
from pathlib import Path

payload = base64.b64encode(Path(sys.argv[1]).read_bytes()).decode("ascii")
print(json.dumps({"content": payload, "encoding": "base64"}))
PY
)
[[ "$blob" == "$(git hash-object "$apk")" ]] || exit 1
echo "tag=$tag"
echo "apk_blob=$blob"
echo "checksum=$(cut -d' ' -f1 "$apk.sha256")"
