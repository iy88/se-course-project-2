#!/bin/bash
set -euo pipefail

if [[ $# -eq 1 && ( $1 == --help || $1 == -h ) ]]; then
  printf '%s\n' \
    '用法：bash experiments/rag-mvp/database/init.sh' \
    '连接本机 PostgreSQL（127.0.0.1，默认端口 5432，可用 PGPORT 覆盖）。' \
    '请输入有权建库并安装 vector 扩展的 PostgreSQL 管理员账号。' \
    '服务器要求密码时，由 psql 隐藏输入。' \
    '初始化 project2_rag_lucene，可以重复执行。'
  exit 0
fi

if [[ $# -ne 0 || ! -t 0 ]]; then
  printf '%s\n' '请在终端直接运行此脚本。查看用法请传入 --help。' >&2
  exit 2
fi

if ! command -v psql >/dev/null 2>&1; then
  printf '%s\n' '找不到 psql，请将 PostgreSQL 客户端加入 PATH。' >&2
  exit 1
fi

IFS= read -r -p 'PostgreSQL 管理员账号：' admin_user
if [[ -z "$admin_user" ]]; then
  printf '%s\n' '请输入 PostgreSQL 管理员账号。' >&2
  exit 2
fi

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

# Use the chosen local endpoint and let psql obtain any required password.
unset PGHOSTADDR PGSERVICE PGPASSWORD
PGPASSFILE=$(mktemp "${TMPDIR:-/tmp}/project2-rag-pgpass.XXXXXXXX")
export PGPASSFILE
trap 'rm -f -- "$PGPASSFILE"' EXIT
psql -X --host=127.0.0.1 --port="${PGPORT:-5432}" \
  --username="$admin_user" --dbname=postgres \
  --set=ON_ERROR_STOP=1 --file="$script_dir/init.sql"
