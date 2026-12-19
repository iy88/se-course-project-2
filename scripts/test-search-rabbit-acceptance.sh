#!/usr/bin/env bash
set -euo pipefail
umask 077

repo_root=$(cd "$(dirname "$0")/.." && pwd)
env_file=${PROJECT2_ENV_FILE:-$repo_root/backend/.env.dev}
acceptance_dir=${I0203_ACCEPTANCE_DIR:-$repo_root/../issue-81-search-acceptance}
management_url=${RABBITMQ_ACCEPTANCE_MANAGEMENT_URL:-http://127.0.0.1:15672}
publisher_user=${RABBITMQ_ACCEPTANCE_PUBLISHER_USERNAME:-kejian_mq_publisher}
consumer_user=${RABBITMQ_ACCEPTANCE_CONSUMER_USERNAME:-kejian_mq_consumer}

if [[ ! ${DATABASE_URL:-} =~ ^jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_rabbit_it[a-z0-9_]*$ ]]; then
  echo "Set DATABASE_URL to a fresh local issue81_rabbit_it database with migrations and fixture tables." >&2
  exit 1
fi
if [[ ! $management_url =~ ^http://127[.]0[.]0[.]1:[0-9]+$ ]]; then
  echo "RabbitMQ management must use a local loopback port." >&2
  exit 1
fi
if [[ ! -d $acceptance_dir/extracted ]]; then
  echo "The acceptance directory must contain extracted test documents." >&2
  exit 1
fi

suffix=$(uuidgen | tr '[:upper:]' '[:lower:]' | tr -d '-')
vhost="sk03-search-it-${suffix:0:16}"
admin_user="sk03_search_admin_${suffix:0:16}"
admin_password=$(openssl rand -hex 24)

cleanup() {
  rabbitmqctl delete_vhost "$vhost" >/dev/null 2>&1 || true
  rabbitmqctl delete_user "$admin_user" >/dev/null 2>&1 || true
}
trap cleanup EXIT INT TERM

rabbitmqctl add_vhost "$vhost" >/dev/null
rabbitmqctl add_user "$admin_user" "$admin_password" >/dev/null
rabbitmqctl set_user_tags "$admin_user" administrator >/dev/null
rabbitmqctl set_permissions -p "$vhost" "$admin_user" '.*' '.*' '.*' >/dev/null
rabbitmqctl set_permissions -p "$vhost" "$publisher_user" \
  '^$' '^(project2\.task|project2\.event)$' '^$' >/dev/null
rabbitmqctl set_permissions -p "$vhost" "$consumer_user" \
  '^$' '^$' '^project2\.(task|event|dead)\..+$' >/dev/null

rabbit_api() {
  local method=$1
  local path=$2
  local body=${3:-}
  if [[ -n "$body" ]]; then
    curl --fail --silent --show-error --user "$admin_user:$admin_password" \
      -H 'Content-Type: application/json' -X "$method" \
      --data "$body" "${management_url%/}${path}" >/dev/null
  else
    curl --fail --silent --show-error --user "$admin_user:$admin_password" \
      -X "$method" "${management_url%/}${path}" >/dev/null
  fi
}

rabbit_api PUT "/api/exchanges/${vhost}/project2.task" \
  '{"type":"direct","durable":true,"auto_delete":false,"internal":false,"arguments":{}}'
rabbit_api PUT "/api/exchanges/${vhost}/project2.event" \
  '{"type":"topic","durable":true,"auto_delete":false,"internal":false,"arguments":{}}'
rabbit_api PUT "/api/exchanges/${vhost}/project2.dead" \
  '{"type":"direct","durable":true,"auto_delete":false,"internal":false,"arguments":{}}'
rabbit_api PUT "/api/queues/${vhost}/project2.dead.quarantine" \
  '{"durable":true,"auto_delete":false,"arguments":{"x-queue-type":"quorum","x-quorum-initial-group-size":1}}'

for queue in \
  project2.task.account.email-verification \
  project2.task.course.search \
  project2.task.qa.index.write \
  project2.task.qa.index.cleanup
do
  rabbit_api PUT "/api/queues/${vhost}/${queue}" \
    '{"durable":true,"auto_delete":false,"arguments":{"x-queue-type":"quorum","x-quorum-initial-group-size":1}}'
done

rabbit_api POST "/api/bindings/${vhost}/e/project2.task/q/project2.task.account.email-verification" \
  '{"routing_key":"account.email-verification","arguments":{}}'
rabbit_api POST "/api/bindings/${vhost}/e/project2.task/q/project2.task.course.search" \
  '{"routing_key":"course.search","arguments":{}}'
rabbit_api POST "/api/bindings/${vhost}/e/project2.task/q/project2.task.qa.index.write" \
  '{"routing_key":"qa.index.write","arguments":{}}'
rabbit_api POST "/api/bindings/${vhost}/e/project2.task/q/project2.task.qa.index.cleanup" \
  '{"routing_key":"qa.index.cleanup","arguments":{}}'

mkdir -p "$acceptance_dir/results"
RABBITMQ_ACCEPTANCE_ADMIN_USERNAME="$admin_user" \
RABBITMQ_ACCEPTANCE_ADMIN_PASSWORD="$admin_password" \
RABBITMQ_ACCEPTANCE_MANAGEMENT_URL="$management_url" \
RABBITMQ_VHOST="$vhost" \
I0203_ACCEPTANCE_DIR="$acceptance_dir" \
I0203_ACCEPTANCE_NAMESPACE=i0203-search-acceptance \
  "$repo_root/backend/mvnw" -q -f "$repo_root/backend/pom.xml" \
    -pl backend-app -am \
    -Dtest=SearchRabbitDeliveryIT \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dit.searchRabbitEnvFile="$env_file" \
    -Dit.searchRabbitVhost="$vhost" \
    -Dit.searchRabbitAcceptanceDir="$acceptance_dir" \
    -DRABBITMQ_VHOST="$vhost" \
    test | tee "$acceptance_dir/results/rabbitmq-e2e.log"
