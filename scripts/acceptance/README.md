# I02-05 opt-in real-backend browser acceptance

This folder contains the test-only fixture for the I02-05 (PR #106) eligibility browser acceptance. It is not part of default CI or regression tests.

## Files

- `../test-i0205-eligibility-browser.sh` — starts the real candidate Jar and both
  SPA dev same-origin proxies on loopback, applies the seed fixture and runs Playwright.
- `i0205_eligibility_seed.py` — generates narrowly scoped SQL for the four synthetic accounts
  and one minimal published course/section/material. Passwords are caller-supplied and only
  PBKDF2-SHA-256 hashes are written to the generated SQL outside the repository.
- `../../frontend/e2e/eligibility/eligibility-real-acceptance.spec.mjs` — Playwright spec
  with independent real-session browser contexts for student, teachers A/B and admin, using
  only the real dev same-origin proxies (no route mocking).
- `../../frontend/playwright.eligibility.config.mjs` — opt-in Playwright config; regression
  configs and CI entry points are unchanged.

## Run

The caller prepares an isolated empty PostgreSQL database migrated from the candidate, an
isolated Redis namespace, an initialized RabbitMQ vhost/topology for the candidate, an
authorized dev environment file, and installed frontend dependencies including Chromium.
Then from the repository root:

```sh
I0205_ENV_FILE=/path/to/isolated/dev.env \
I0205_BACKEND_JAR=/path/to/backend-app-0.0.1-SNAPSHOT.jar \
I0205_SYNTHETIC_PASSWORD='<caller-supplied-synthetic-password>' \
PGHOST=127.0.0.1 PGPORT=15432 PGDATABASE=i0205_acceptance \
PGUSER=postgres PGPASSWORD='<isolated-db-password>' \
./scripts/test-i0205-eligibility-browser.sh
```

Optional variables: `I0205_ACCEPTANCE_DIR` (must resolve outside the repository; defaults to a
new mktemp directory), `I0205_RUN_TAG`, `I0205_BACKEND_PORT`, `I0205_USER_WEB_PORT`,
`I0205_ADMIN_WEB_PORT`, and `I0205_NOTIFICATION_SCAN_INTERVAL_MS` (defaults to one hour so
committed notification wake-ups prove asynchronous delivery; set it only if the caller needs
to vary the recovery scan).

The script never reads or logs the environment file; it only passes its path to the application.
The SQL fixture is generated and applied outside source. Screenshots and logs are written under
`I0205_ACCEPTANCE_DIR` (outside the repository).

## Narrow dependency scope

The tested paths use only the candidate backend, its isolated PostgreSQL, Redis sessions and
RabbitMQ notification queue, and the two real SPA dev proxies. External OSS, SMTP, Elasticsearch
and embedding services may be configured so the candidate starts, but the browser/API paths
under test do not request them: the published course/content/material baseline is seeded in SQL
instead of uploading to OSS or indexing through Elasticsearch/embeddings, and no mail, search,
index-publication, material-open or upload endpoint is called.
