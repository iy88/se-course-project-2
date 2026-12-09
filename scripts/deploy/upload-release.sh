#!/usr/bin/env bash
set -euo pipefail
set +x
sha=${1:?release SHA}
mode=${2:?init or migrate}
[[ $sha =~ ^[0-9a-f]{40}$ && ( $mode == init || $mode == migrate ) ]]
[[ ${PROJECT2_DEPLOY_HOST:-} =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*$ ]]
[[ ${PROJECT2_DEPLOY_USER:-} =~ ^[a-z_][a-z0-9_-]*$ ]]
target="$PROJECT2_DEPLOY_USER@$PROJECT2_DEPLOY_HOST"
opts=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=10)
archive="release-artifacts/$sha.tar.gz"
digest=$(sha256sum "$archive" | cut -d ' ' -f 1)
upload=$(ssh "${opts[@]}" "$target" 'mktemp /var/lib/project2-upload/release.XXXXXXXX')
[[ $upload =~ ^/var/lib/project2-upload/release\.[a-zA-Z0-9]{8}$ ]]
trap 'ssh "${opts[@]}" "$target" "rm -f -- $upload"' EXIT
scp "${opts[@]}" "$archive" "$target:$upload"
if [[ $mode == init ]]; then
    : "${POSTGRES_INIT_ADMIN_PASSWORD:?Supply the bootstrap credential for init}"
    [[ $POSTGRES_INIT_ADMIN_PASSWORD != *$'\n'* && $POSTGRES_INIT_ADMIN_PASSWORD != *$'\r'* ]]
    printf '%s\n' "$POSTGRES_INIT_ADMIN_PASSWORD" |
        ssh -T "${opts[@]}" "$target" "sudo -n /usr/local/sbin/project2-release $sha $digest $mode $upload"
else
    ssh -T -n "${opts[@]}" "$target" "sudo -n /usr/local/sbin/project2-release $sha $digest $mode $upload"
fi
