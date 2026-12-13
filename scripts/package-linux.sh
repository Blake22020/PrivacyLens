#!/usr/bin/env bash
# Package the local Linux release build and the exact Python environment used to test it.
set -euo pipefail
cd "$(dirname -- "${BASH_SOURCE[0]}")/.."
tag=${1:?Usage: scripts/package-linux.sh vX.Y.Z}
[[ $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
out="$PWD/artifacts/release-$tag"
mkdir -p "$out"
stage=$(mktemp -d "$out/.package.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT

install -m 755 src-tauri/target/release/privacy-lens "$stage/privacy-lens"
cp src-tauri/icons/icon.png "$stage/"
mkdir -p "$stage"/{engine,config,licenses,models}
cp engine/*.py "$stage/engine/"
cp config/risk.json "$stage/config/"
cp docs/licenses/*.txt "$stage/licenses/"
mkdir -p "$stage/docs/media"
cp docs/media/sample-before.png "$stage/docs/media/"
cp models/yunet.onnx "$stage/models/"
for model in PP-OCRv5_mobile_det cyrillic_PP-OCRv5_mobile_rec; do
    mkdir "$stage/models/$model"
    cp "models/$model"/inference.{json,yml,pdiparams} "$stage/models/$model/"
done
uv pip freeze --python .venv/bin/python > "$stage/requirements.txt"
if grep -qEv '^[a-zA-Z0-9_.-]+==[a-zA-Z0-9_.+-]+$' "$stage/requirements.txt"; then
    echo 'Only pinned package versions are allowed in the archive.' >&2
    exit 1
fi
file=PrivacyLens-linux-x86_64.tar.gz
tar --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -czf "$out/$file" -C "$stage" .
digest=$(sha256sum "$out/$file" | cut -d' ' -f1)
sed -e "s/@RELEASE@/$tag/g" -e "s/@ARCHIVE_SHA256@/$digest/g" scripts/install-linux.sh > "$out/install-linux.sh"
bash -n "$out/install-linux.sh"
echo "$out/$file"
