-- Course-owned durable receipts for C-17 maintenance commands. The receipt key binds the
-- command to one item and actor, while the fingerprint binds operation and full payload.

CREATE TABLE public.course_maintenance_command_receipt (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL REFERENCES public.course_maintenance_item(id) ON DELETE CASCADE,
    actor_id uuid NOT NULL,
    idempotency_key varchar(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    operation text NOT NULL CHECK (btrim(operation) <> ''),
    payload_fingerprint varchar(71) NOT NULL
        CHECK (payload_fingerprint ~ '^sha256:[a-f0-9]{64}$'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT course_maintenance_command_receipt_key
        UNIQUE (item_id, actor_id, idempotency_key)
);
