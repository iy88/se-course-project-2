CREATE TABLE public.async_runtime_state (
    singleton boolean PRIMARY KEY CHECK (singleton),
    gate_state text NOT NULL CHECK (gate_state IN ('OPEN', 'FENCED')),
    recovery_epoch uuid NOT NULL,
    topology_version text NOT NULL CHECK (btrim(topology_version) <> '')
);

CREATE TABLE public.async_outbox (
    message_id uuid PRIMARY KEY,
    recovery_epoch uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('TASK', 'EVENT')),
    schema_version text NOT NULL CHECK (btrim(schema_version) <> ''),
    producer text NOT NULL CHECK (btrim(producer) <> ''),
    source_type text NOT NULL CHECK (btrim(source_type) <> ''),
    source_id uuid NOT NULL,
    source_version bigint NOT NULL CHECK (source_version >= 0),
    event_or_task_id uuid NOT NULL,
    destination text NOT NULL CHECK (btrim(destination) <> ''),
    routing_key text NOT NULL CHECK (btrim(routing_key) <> ''),
    dispatch_no integer NOT NULL CHECK (dispatch_no > 0),
    payload_ref text NOT NULL CHECK (btrim(payload_ref) <> ''),
    dedupe_digest text NOT NULL CHECK (btrim(dedupe_digest) <> ''),
    correlation_id uuid,
    causation_id uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    available_at timestamptz NOT NULL,
    publish_state text NOT NULL DEFAULT 'PENDING'
        CHECK (publish_state IN ('PENDING', 'CONFIRMED', 'SUPERSEDED')),
    publish_attempts integer NOT NULL DEFAULT 0 CHECK (publish_attempts >= 0),
    next_publish_at timestamptz NOT NULL,
    confirmed_at timestamptz,
    last_error_code text,
    CONSTRAINT async_outbox_unique_dispatch
        UNIQUE (recovery_epoch, kind, event_or_task_id, destination, dispatch_no),
    CONSTRAINT async_outbox_next_after_available CHECK (next_publish_at >= available_at)
);

CREATE INDEX async_outbox_due
    ON public.async_outbox (recovery_epoch, next_publish_at, message_id)
    WHERE publish_state = 'PENDING';

-- Per-route polling must not scan another route's pending backlog.
CREATE INDEX async_outbox_route_due
    ON public.async_outbox (recovery_epoch, destination, routing_key, next_publish_at, message_id)
    WHERE publish_state = 'PENDING';

CREATE TABLE public.event_consumer_receipt (
    event_or_task_id uuid NOT NULL,
    consumer_name text NOT NULL CHECK (btrim(consumer_name) <> ''),
    scope_key text NOT NULL CHECK (btrim(scope_key) <> ''),
    receipt_state text NOT NULL CHECK (receipt_state IN ('PROCESSING', 'COMPLETED')),
    claimed_at timestamptz NOT NULL,
    completed_at timestamptz,
    PRIMARY KEY (event_or_task_id, consumer_name, scope_key),
    CHECK ((receipt_state = 'PROCESSING' AND completed_at IS NULL)
        OR (receipt_state = 'COMPLETED' AND completed_at IS NOT NULL))
);

CREATE TABLE public.async_dead_letter_receipt (
    recovery_epoch uuid NOT NULL,
    message_id uuid,
    dedupe_key text NOT NULL CHECK (btrim(dedupe_key) <> ''),
    failure_origin text NOT NULL CHECK (btrim(failure_origin) <> ''),
    diagnostic_digest text NOT NULL CHECK (btrim(diagnostic_digest) <> ''),
    destination text NOT NULL CHECK (btrim(destination) <> ''),
    routing_key text NOT NULL CHECK (btrim(routing_key) <> ''),
    reason_code text NOT NULL CHECK (btrim(reason_code) <> ''),
    discovered_at timestamptz NOT NULL,
    reconciliation_state text NOT NULL DEFAULT 'PENDING'
        CHECK (reconciliation_state IN ('PENDING', 'CLOSED')),
    PRIMARY KEY (recovery_epoch, dedupe_key, failure_origin)
);
