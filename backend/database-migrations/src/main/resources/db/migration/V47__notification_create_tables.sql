-- Public notification owns durable intent snapshots and per-recipient inbox rows.
-- Course and feedback references stay logical UUIDs without cross-module foreign keys.

CREATE TABLE public.notification_outbox (
    id uuid PRIMARY KEY,
    subject_type text NOT NULL,
    subject_id uuid NOT NULL,
    event_key text NOT NULL CHECK (btrim(event_key) <> ''),
    event_type text NOT NULL,
    occurred_at timestamptz NOT NULL,
    recipient_ids uuid[] NOT NULL CHECK (
        cardinality(recipient_ids) > 0
        AND array_lower(recipient_ids, 1) = 1
        AND array_upper(recipient_ids, 1) = cardinality(recipient_ids)),
    transfer_id uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    delivery_state text NOT NULL DEFAULT 'PENDING'
        CHECK (delivery_state IN ('PENDING', 'SENT', 'FAILED')),
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no >= 1),
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count BETWEEN 0 AND 4),
    delivered_at timestamptz,
    last_error_code text CHECK (last_error_code IS NULL OR btrim(last_error_code) <> ''),
    CONSTRAINT notification_outbox_source_key UNIQUE (subject_type, subject_id, event_key),
    CONSTRAINT notification_outbox_subject_type_check CHECK (subject_type IN (
        'COURSE_MAINTENANCE_ITEM', 'COURSE_REVIEW_REQUEST', 'FEEDBACK')),
    CONSTRAINT notification_outbox_event_type_check CHECK (event_type IN (
        'COURSE_REVIEW_SUBMITTED',
        'COURSE_POOL_AVAILABLE', 'COURSE_ADMIN_FALLBACK', 'COURSE_TRANSFER_REQUESTED', 'COURSE_ASSIGNED',
        'COURSE_CLAIMED', 'COURSE_TRANSFER_RESOLVED', 'COURSE_PROGRESS_UPDATED', 'COURSE_COMPLETED',
        'FEEDBACK_ADMIN_FALLBACK', 'FEEDBACK_DISPUTED', 'FEEDBACK_TRANSFER_REQUESTED', 'FEEDBACK_ASSIGNED',
        'FEEDBACK_REPLIED')),
    CONSTRAINT notification_outbox_subject_event_check CHECK (
        (subject_type = 'COURSE_REVIEW_REQUEST' AND event_type = 'COURSE_REVIEW_SUBMITTED')
        OR (subject_type = 'COURSE_MAINTENANCE_ITEM' AND event_type IN (
            'COURSE_POOL_AVAILABLE', 'COURSE_ADMIN_FALLBACK', 'COURSE_TRANSFER_REQUESTED', 'COURSE_ASSIGNED',
            'COURSE_CLAIMED', 'COURSE_TRANSFER_RESOLVED', 'COURSE_PROGRESS_UPDATED', 'COURSE_COMPLETED'))
        OR (subject_type = 'FEEDBACK' AND event_type IN (
            'FEEDBACK_ADMIN_FALLBACK', 'FEEDBACK_DISPUTED', 'FEEDBACK_TRANSFER_REQUESTED', 'FEEDBACK_ASSIGNED',
            'FEEDBACK_REPLIED'))),
    CONSTRAINT notification_outbox_transfer_check CHECK (
        (event_type = 'COURSE_TRANSFER_REQUESTED'
            AND subject_type = 'COURSE_MAINTENANCE_ITEM'
            AND transfer_id IS NOT NULL)
        OR (event_type <> 'COURSE_TRANSFER_REQUESTED' AND transfer_id IS NULL)),
    CONSTRAINT notification_outbox_delivered_check CHECK (
        (delivery_state = 'SENT') = (delivered_at IS NOT NULL))
);

CREATE TABLE public.notification (
    id uuid PRIMARY KEY,
    outbox_id uuid NOT NULL REFERENCES public.notification_outbox (id),
    recipient_id uuid NOT NULL,
    summary text NOT NULL CHECK (btrim(summary) <> ''),
    created_at timestamptz NOT NULL,
    read_at timestamptz,
    CONSTRAINT notification_outbox_recipient_key UNIQUE (outbox_id, recipient_id),
    CONSTRAINT notification_read_after_created CHECK (read_at IS NULL OR read_at >= created_at)
);

CREATE INDEX notification_recipient_timeline
    ON public.notification (recipient_id, created_at DESC, id DESC);
CREATE INDEX notification_recipient_unread
    ON public.notification (recipient_id, created_at DESC, id DESC)
    WHERE read_at IS NULL;
