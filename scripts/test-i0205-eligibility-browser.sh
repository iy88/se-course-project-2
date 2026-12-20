#!/usr/bin/env bash
set -euo pipefail
umask 077

# Opt-in real-backend browser acceptance for I02-05 (PR #106).
#
# The caller prepares isolated infrastructure and an authorized development environment
# file, then starts this script. The script launches the real candidate backend Jar and
# both SPA dev servers on loopback, applies the narrow test-only seed fixture through
# psql, and runs the Playwright spec against both real same-origin dev proxies. No route
# mocking, Docker, SSH/SFTP, git remote or external network service is used by this script.
#
# Required caller input:
#   I0205_ENV_FILE=<path>              authorized isolated dev environment file (passed to
#                                      the application, never read or logged by this script)
#   I0205_BACKEND_JAR=<path>           candidate application Jar
#   I0205_SYNTHETIC_PASSWORD=<value>   synthetic password (12-256 chars) for the seeded
#                                      student/teacher-A/teacher-B/admin accounts
#   PGHOST/PGPORT/PGDATABASE/PGUSER/PGPASSWORD (or libpq defaults) for psql, pointing at
#                                      the same isolated migrated database as the env file
#
# Optional caller input:
#   PROJECT2_ENV_FILE                 fallback when I0205_ENV_FILE is unset
#   I0205_ACCEPTANCE_DIR              output root outside the repository; default is a new
#                                      mktemp directory under TMPDIR
#   I0205_RUN_TAG                     reproducible seed namespace [a-z0-9][a-z0-9-]{2,23}
#   I0205_BACKEND_PORT / I0205_USER_WEB_PORT / I0205_ADMIN_WEB_PORT
#                                      explicit loopback ports; otherwise free ports are chosen
#   I0205_NOTIFICATION_SCAN_INTERVAL_MS
#                                      recovery scan interval override (default 3600000 so
#                                      committed notification wake-ups prove async delivery)
#   I0205_SYNTHETIC_PASSWORD must not be stored in any file in the repository.
#
# Prerequisites handled by the caller: migrated empty isolated PostgreSQL database,
# initialized isolated Redis namespace, initialized RabbitMQ vhost/topology and application
# accounts, a dev environment file for the candidate, and installed frontend node_modules.
# External OSS/SMTP/Elasticsearch/embedding settings may exist in the environment file for
# application startup, but this browser path does not request those services. The seed
# fixture inserts only the synthetic accounts and minimal published course/content/material.

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

usage() {
  sed -n '5,39p' "${BASH_SOURCE[0]}" | sed 's/^# {0,1}//'
}

if [[ "${1:-}" == "--help" || "${1:-}" == "-h" ]]; then
  usage
  exit 0
fi

env_file=${I0205_ENV_FILE:-${PROJECT2_ENV_FILE:-}}
backend_jar=${I0205_BACKEND_JAR:-}
if [[ -z "$env_file" || ! -f "$env_file" || ! -r "$env_file" ]]; then
  echo "Set I0205_ENV_FILE (or PROJECT2_ENV_FILE) to the authorized isolated dev environment file." >&2
  exit 1
fi
if [[ -z "$backend_jar" || ! -f "$backend_jar" || ! -r "$backend_jar" ]]; then
  echo "Set I0205_BACKEND_JAR to the candidate backend application Jar." >&2
  exit 1
fi
if [[ -z "${I0205_SYNTHETIC_PASSWORD:-}" ]]; then
  echo "Set I0205_SYNTHETIC_PASSWORD to a synthetic password (12-256 characters)." >&2
  exit 1
fi
python3 - <<'PY'
import os
value = os.environ.get("I0205_SYNTHETIC_PASSWORD", "")
if not 12 <= len(value) <= 256:
    raise SystemExit("I0205_SYNTHETIC_PASSWORD must be 12-256 characters")
PY

for command in java node pnpm psql curl python3; do
  if ! command -v "$command" >/dev/null 2>&1; then
    echo "Required command not found: $command" >&2
    exit 1
  fi
done
if [[ ! -d "$repo_root/frontend/node_modules" ]]; then
  echo "Install frontend dependencies before running this opt-in acceptance." >&2
  exit 1
fi

if [[ -z "${I0205_ACCEPTANCE_DIR:-}" ]]; then
  acceptance_dir=$(mktemp -d "${TMPDIR:-/tmp}/project2-i0205-eligibility.XXXXXX")
else
  acceptance_dir=$I0205_ACCEPTANCE_DIR
  acceptance_dir=$(python3 - "$repo_root" "$acceptance_dir" <<'PY'
import sys
from pathlib import Path
repo = Path(sys.argv[1]).resolve()
target = Path(sys.argv[2]).resolve()
if target == repo or repo in target.parents:
    raise SystemExit("I0205_ACCEPTANCE_DIR must be outside the tracked source tree")
print(target)
PY
)
  mkdir -p "$acceptance_dir"
fi
acceptance_dir=$(python3 - "$repo_root" "$acceptance_dir" <<'PY'
import sys
from pathlib import Path
repo = Path(sys.argv[1]).resolve()
target = Path(sys.argv[2]).resolve()
if target == repo or repo in target.parents:
    raise SystemExit("I0205_ACCEPTANCE_DIR must be outside the tracked source tree")
print(target)
PY
)
mkdir -p "$acceptance_dir/screens" "$acceptance_dir/logs" "$acceptance_dir/generated"
chmod 700 "$acceptance_dir" "$acceptance_dir/screens" "$acceptance_dir/logs" "$acceptance_dir/generated"

free_port() {
  python3 - <<'PY'
import socket
sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
}

validate_port() {
  local name=$1 value=$2
  if [[ ! "$value" =~ ^[0-9]+$ ]] || (( value < 1024 || value > 65535 )); then
    echo "$name must be an integer from 1024 to 65535." >&2
    exit 1
  fi
  python3 - "$name" "$value" <<'PY'
import socket
import sys
name, port = sys.argv[1], int(sys.argv[2])
sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
try:
    sock.bind(("127.0.0.1", port))
except OSError:
    raise SystemExit(f"{name} {port} is already in use on 127.0.0.1")
finally:
    sock.close()
PY
}

backend_port=${I0205_BACKEND_PORT:-$(free_port)}
user_web_port=${I0205_USER_WEB_PORT:-$(free_port)}
admin_web_port=${I0205_ADMIN_WEB_PORT:-$(free_port)}
validate_port I0205_BACKEND_PORT "$backend_port"
validate_port I0205_USER_WEB_PORT "$user_web_port"
validate_port I0205_ADMIN_WEB_PORT "$admin_web_port"
if [[ "$backend_port" == "$user_web_port" || "$backend_port" == "$admin_web_port" || "$user_web_port" == "$admin_web_port" ]]; then
  echo "Backend and SPA ports must be distinct." >&2
  exit 1
fi

backend_pid=""
worker_pid=""
scheduler_pid=""
user_web_pid=""
admin_web_pid=""
cleanup() {
  local pid
  for pid in "$admin_web_pid" "$user_web_pid" "$backend_pid" "$scheduler_pid" "$worker_pid"; do
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
    fi
  done
  for pid in "$admin_web_pid" "$user_web_pid" "$backend_pid" "$scheduler_pid" "$worker_pid"; do
    if [[ -n "$pid" ]]; then
      wait "$pid" 2>/dev/null || true
    fi
  done
}
trap cleanup EXIT

wait_for_http() {
  local label=$1 url=$2 pid=$3 timeout=${4:-120} accepted=${5:-200}
  local deadline=$((SECONDS + timeout)) code
  while true; do
    code=$(curl --silent --max-time 2 --output /dev/null --write-out '%{http_code}' "$url" || true)
    if [[ " $accepted " == *" $code "* ]]; then
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "$label exited before becoming ready; inspect $acceptance_dir/logs" >&2
      exit 1
    fi
    if (( SECONDS >= deadline )); then
      echo "$label did not become ready within ${timeout}s; inspect $acceptance_dir/logs" >&2
      exit 1
    fi
    sleep 0.5
  done
}

start_role() {
  local role=$1 port=$2
  APP_ROLE="$role" APP_BACKEND_PORT="$port" \
  OUTBOX_RECOVERY_INTERVAL_MS="${I0205_NOTIFICATION_SCAN_INTERVAL_MS:-3600000}" \
    java -jar "$backend_jar" --env-file="$env_file" \
    >"$acceptance_dir/logs/$role.log" 2>&1 &
  role_pid=$!
}

start_role api "$backend_port"
backend_pid=$role_pid
wait_for_http "backend" "http://127.0.0.1:${backend_port}/api/v1/account/entry-context" \
  "$backend_pid" 120 "200 429"

worker_port=$(free_port)
start_role worker "$worker_port"
worker_pid=$role_pid
wait_for_http worker "http://127.0.0.1:$worker_port/actuator/health" "$worker_pid"
scheduler_port=$(free_port)
start_role scheduler "$scheduler_port"
scheduler_pid=$role_pid
wait_for_http scheduler "http://127.0.0.1:$scheduler_port/actuator/health" "$scheduler_pid"

echo "Starting user-web and admin-web dev same-origin proxies..."
(
  cd "$repo_root/frontend/apps/user-web"
  exec env APP_BACKEND_PORT="$backend_port" PROJECT2_DEV_HOST=127.0.0.1 \
    PROJECT2_DEV_PORT="$user_web_port" node ../../dev.mjs
) >"$acceptance_dir/logs/user-web.log" 2>&1 &
user_web_pid=$!
(
  cd "$repo_root/frontend/apps/admin-web"
  exec env APP_BACKEND_PORT="$backend_port" PROJECT2_DEV_HOST=127.0.0.1 \
    PROJECT2_DEV_PORT="$admin_web_port" node ../../dev.mjs
) >"$acceptance_dir/logs/admin-web.log" 2>&1 &
admin_web_pid=$!

wait_for_http "user-web" "http://127.0.0.1:${user_web_port}/" "$user_web_pid" 90
wait_for_http "admin-web" "http://127.0.0.1:${admin_web_port}/" "$admin_web_pid" 90

echo "Generating scoped seed SQL and applying it to the isolated database..."
seed_args=(--output-dir "$acceptance_dir/generated")
if [[ -n "${I0205_RUN_TAG:-}" ]]; then
  seed_args+=(--run-tag "$I0205_RUN_TAG")
fi
python3 "$repo_root/scripts/acceptance/i0205_eligibility_seed.py" "${seed_args[@]}"
seed_sql="$acceptance_dir/generated/i0205-seed.sql"
manifest="$acceptance_dir/generated/i0205-manifest.json"
if ! psql -X -q -v ON_ERROR_STOP=1 --file "$seed_sql" >"$acceptance_dir/logs/seed.log" 2>&1; then
  cat "$acceptance_dir/logs/seed.log" >&2
  exit 1
fi

echo "Running Playwright acceptance against the real backend through both dev proxies..."
user_web_url="http://127.0.0.1:${user_web_port}"
admin_web_url="http://127.0.0.1:${admin_web_port}"
if ! (
  cd "$repo_root/frontend"
  I0205_REAL_UI=1 \
  I0205_USER_WEB_URL="$user_web_url" \
  I0205_ADMIN_WEB_URL="$admin_web_url" \
  I0205_SYNTHETIC_PASSWORD="$I0205_SYNTHETIC_PASSWORD" \
  I0205_SEED_MANIFEST="$manifest" \
  I0205_SCREENSHOT_DIR="$acceptance_dir/screens" \
  I0205_ACCEPTANCE_DIR="$acceptance_dir" \
  pnpm exec playwright test --config playwright.eligibility.config.mjs --reporter=list
) 2>&1 | tee "$acceptance_dir/logs/playwright.log"; then
  echo "Real-backend browser acceptance failed; logs and screenshots are under $acceptance_dir" >&2
  exit 1
fi

echo "Real-backend browser acceptance completed."
echo "Evidence directory: $acceptance_dir"
echo "Screenshots: $acceptance_dir/screens"
