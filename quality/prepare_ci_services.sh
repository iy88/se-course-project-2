#!/usr/bin/env bash
set -euo pipefail

# All credentials belong to containers created for this job.
docker exec -i "$POSTGRES_CONTAINER" psql -v ON_ERROR_STOP=1 -U postgres -d project2_ci <<'SQL'
CREATE ROLE ci_owner LOGIN PASSWORD 'ci-owner';
CREATE ROLE ci_app LOGIN PASSWORD 'ci-app';
ALTER DATABASE project2_ci OWNER TO ci_owner;
CREATE EXTENSION vector;
CREATE DATABASE issue81_scope_it;
CREATE DATABASE issue81_generation_it;
SQL

if [[ -n "${RABBITMQ_CONTAINER:-}" ]]; then
    rabbitctl() {
        docker exec "$RABBITMQ_CONTAINER" rabbitmqctl -q "$@"
    }
    docker exec "$POSTGRES_CONTAINER" psql -v ON_ERROR_STOP=1 -U postgres -d postgres \
        -c 'CREATE DATABASE issue81_wake_it'
    rabbitctl add_vhost "$I02_SEARCH_RABBIT_WAKE_RABBIT_VHOST"
    rabbitctl set_permissions -p "$I02_SEARCH_RABBIT_WAKE_RABBIT_VHOST" ci-admin '.*' '.*' '.*'
    rabbitctl add_vhost sk03-ci
    rabbitctl add_user ci-publisher ci-publisher
    rabbitctl add_user ci-consumer ci-consumer
    rabbitctl set_permissions -p sk03-ci ci-admin '.*' '.*' '.*'
    rabbitctl set_permissions -p sk03-ci ci-publisher '^$' '^project2\.(task|event)$' '^$'
    rabbitctl set_permissions -p sk03-ci ci-consumer '^$' '^$' '^project2\.(task|event|dead)\..+$'
    curl --fail --silent --show-error --retry 8 --retry-all-errors --retry-max-time 30 \
        --user ci-admin:ci-admin --header 'Content-Type: application/json' \
        --request PUT --data '{"type":"direct","durable":true,"auto_delete":false}' \
        http://127.0.0.1:15672/api/exchanges/sk03-ci/project2.event
fi

cat > "$RUNNER_TEMP/project2-test.env" <<'ENV'
APP_ENV=dev
DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/project2_ci
DATABASE_USERNAME=ci_app
DATABASE_PASSWORD=ci-app
DATABASE_OWNER_USERNAME=ci_owner
DATABASE_OWNER_PASSWORD=ci-owner
REDIS_URL=redis://127.0.0.1:6379/0
REDIS_NAMESPACE=project2-ci
RABBITMQ_HOST=127.0.0.1
RABBITMQ_PORT=5672
RABBITMQ_VHOST=sk03-ci
RABBITMQ_TOPOLOGY_VERSION=sk-03
RABBITMQ_ADMIN_USERNAME=ci-admin
RABBITMQ_ADMIN_PASSWORD=ci-admin
RABBITMQ_PUBLISHER_USERNAME=ci-publisher
RABBITMQ_PUBLISHER_PASSWORD=ci-publisher
RABBITMQ_CONSUMER_USERNAME=ci-consumer
RABBITMQ_CONSUMER_PASSWORD=ci-consumer
ENV
cat > "$RUNNER_TEMP/project2-admin.env" <<'ENV'
APP_ENV=dev
DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/postgres
DATABASE_USERNAME=postgres
DATABASE_PASSWORD=ci-postgres
ENV
