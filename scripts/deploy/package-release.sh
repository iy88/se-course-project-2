#!/usr/bin/env bash
set -euo pipefail
revision=$(git rev-parse HEAD)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/backend" release-artifacts
test -s scripts/deploy/orchestrate.py
cp scripts/deploy/orchestrate.py "$work/orchestrate.py"
test -s scripts/deploy/release-contract.json
cp scripts/deploy/release-contract.json "$work/backend/release-contract.json"
for module in backend-app maintenance; do
    jars=(backend/"$module"/target/"$module"-*.jar)
    [[ ${#jars[@]} == 1 && -s ${jars[0]} ]]
    cp "${jars[0]}" "$work/backend/$module.jar"
done
for app in user-web admin-web; do
    dist=frontend/apps/"$app"/dist
    test -s "$dist/index.html"
    cp -R "$dist" "$work/$app"
done
printf '%s\n' "$revision" > "$work/revision"
archive="release-artifacts/$revision.tar.gz"
COPYFILE_DISABLE=1 tar -C "$work" -czf "$archive" revision orchestrate.py backend user-web admin-web
sha256sum "$archive"
printf 'Packaged validated source %s\n' "$revision"
