-- Account identity, session security, quota policy, quota administration and consumption.
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;

CREATE TABLE public.account (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL UNIQUE CHECK (btrim(email_normalized) <> ''),
    display_name text NOT NULL CHECK (btrim(display_name) <> ''),
    password_hash text NOT NULL CHECK (btrim(password_hash) <> ''),
    email_verified_at timestamptz NOT NULL,
    avatar_object_id uuid,
    role text NOT NULL CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    teacher_qualification_status text NOT NULL CHECK (teacher_qualification_status IN ('NONE', 'PENDING', 'APPROVED', 'REJECTED')),
    account_status text NOT NULL CHECK (account_status IN ('ENABLED', 'DISABLED')),
    credential_version bigint NOT NULL DEFAULT 1 CHECK (credential_version >= 1),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX account_status_role ON public.account (account_status, role);
CREATE INDEX account_teacher_qualification_status ON public.account (teacher_qualification_status);
CREATE INDEX account_email_contains ON public.account USING gin (lower(email_normalized) public.gin_trgm_ops);
CREATE INDEX account_display_name_contains ON public.account USING gin (lower(display_name) public.gin_trgm_ops);

CREATE TABLE public.session_guard (
    session_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account(id),
    token_digest varchar(64) NOT NULL UNIQUE,
    csrf_digest varchar(64) NOT NULL,
    credential_version bigint NOT NULL CHECK (credential_version >= 1),
    issued_at timestamptz NOT NULL,
    absolute_expires_at timestamptz NOT NULL CHECK (absolute_expires_at > issued_at)
);

CREATE INDEX session_guard_account_id ON public.session_guard (account_id);

CREATE TABLE public.session_revocation (
    session_id uuid PRIMARY KEY REFERENCES public.session_guard(session_id) ON DELETE CASCADE,
    revoked_at timestamptz NOT NULL
);

CREATE TABLE public.account_invitation (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL CHECK (btrim(email_normalized) <> ''),
    role text NOT NULL CHECK (role IN ('TEACHER', 'ADMIN')),
    inviter_account_id uuid REFERENCES public.account (id),
    invitation_status text NOT NULL CHECK (invitation_status IN ('PENDING', 'ACCEPTED', 'CANCELLED', 'EXPIRED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    initial_delivery_queued_at timestamptz,
    accepted_at timestamptz,
    accepted_account_id uuid REFERENCES public.account (id),
    CHECK ((role = 'TEACHER') = (inviter_account_id IS NOT NULL)),
    CHECK ((invitation_status = 'ACCEPTED') = (accepted_at IS NOT NULL AND accepted_account_id IS NOT NULL))
);

CREATE UNIQUE INDEX account_invitation_pending_email ON public.account_invitation (email_normalized)
    WHERE invitation_status = 'PENDING';

CREATE TABLE public.teacher_qualification_application (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    source text NOT NULL CHECK (source IN ('SELF_APPLIED', 'ADMIN_CREATED')),
    application_status text NOT NULL CHECK (application_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    statement text,
    rejection_reason text,
    submitted_at timestamptz NOT NULL,
    decided_at timestamptz,
    decided_by uuid REFERENCES public.account (id),
    decided_by_role text CHECK (decided_by_role = 'ADMIN'),
    revision bigint NOT NULL CHECK (revision >= 1),
    CHECK ((source = 'SELF_APPLIED' AND nullif(btrim(statement), '') IS NOT NULL)
        OR (source = 'ADMIN_CREATED' AND statement IS NULL AND application_status = 'APPROVED')),
    CHECK ((application_status = 'REJECTED') = (nullif(btrim(rejection_reason), '') IS NOT NULL)),
    CHECK ((application_status <> 'PENDING') = (decided_at IS NOT NULL AND decided_by IS NOT NULL
        AND decided_by_role IS NOT NULL))
);
CREATE UNIQUE INDEX teacher_application_pending_account ON public.teacher_qualification_application (account_id)
    WHERE application_status = 'PENDING';
CREATE UNIQUE INDEX teacher_application_approved_account ON public.teacher_qualification_application (account_id)
    WHERE application_status = 'APPROVED';
CREATE INDEX teacher_application_order ON public.teacher_qualification_application (application_status, submitted_at, id);
CREATE INDEX teacher_application_history ON public.teacher_qualification_application (account_id, submitted_at, id);

CREATE TABLE public.account_status_change (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    from_account_status text NOT NULL CHECK (from_account_status IN ('ENABLED', 'DISABLED')),
    to_account_status text NOT NULL CHECK (to_account_status IN ('ENABLED', 'DISABLED')),
    actor_id uuid NOT NULL REFERENCES public.account (id),
    actor_role text NOT NULL CHECK (actor_role = 'ADMIN'),
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    occurred_at timestamptz NOT NULL,
    CHECK (from_account_status <> to_account_status)
);

CREATE INDEX account_status_change_timeline ON public.account_status_change (account_id, occurred_at DESC, id DESC);

CREATE TABLE public.identity_change (
    change_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    change_type text NOT NULL CHECK (change_type IN ('ACCOUNT_DISABLED', 'ACCOUNT_ENABLED',
        'QUALIFICATION_APPROVED', 'QUALIFICATION_REJECTED')),
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    occurred_at timestamptz NOT NULL
);
CREATE INDEX identity_change_timeline ON public.identity_change (occurred_at, change_id);

CREATE TABLE public.identity_change_delivery (
    change_id uuid NOT NULL REFERENCES public.identity_change (change_id),
    consumer text NOT NULL CHECK (consumer IN ('COURSE', 'FEEDBACK')),
    delivery_status text NOT NULL DEFAULT 'PENDING' CHECK (delivery_status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED')),
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL DEFAULT 0 CHECK (execution_epoch >= 0),
    execution_attempt_id uuid,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    execution_deadline timestamptz,
    completed_at timestamptz,
    last_error_code text,
    PRIMARY KEY (change_id, consumer)
);

CREATE TABLE public.account_avatar_upload (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    request_id uuid NOT NULL,
    object_size bigint NOT NULL CHECK (object_size BETWEEN 1 AND 5242880),
    media_type text NOT NULL CHECK (media_type IN ('image/jpeg', 'image/png', 'image/webp')),
    sha256 varchar(64) NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    expires_at timestamptz NOT NULL,
    confirmed_at timestamptz,
    bound_at timestamptz,
    UNIQUE (account_id, request_id),
    CHECK (bound_at IS NULL OR confirmed_at IS NOT NULL)
);

CREATE TABLE public.account_avatar_cleanup (
    id uuid PRIMARY KEY,
    object_key text NOT NULL UNIQUE CHECK (btrim(object_key) <> ''),
    available_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);
CREATE INDEX account_avatar_cleanup_due ON public.account_avatar_cleanup (available_at, id);

CREATE TABLE public.account_email_verification (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL,
    purpose text NOT NULL CHECK (purpose IN ('REGISTER', 'INVITE_TEACHER', 'INVITE_ADMIN', 'PASSWORD_RESET', 'EMAIL_CHANGE')),
    operation_scope varchar(128) NOT NULL,
    invitation_id uuid,
    account_id uuid REFERENCES public.account(id),
    credential_version bigint,
    pair_id uuid,
    side text CHECK (side IN ('OLD', 'NEW')),
    entry_digest varchar(64),
    code_digest varchar(64) NOT NULL,
    protected_code text,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    revoked_at timestamptz,
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5),
    delivery_attempts integer NOT NULL DEFAULT 0 CHECK (delivery_attempts BETWEEN 0 AND 3),
    next_delivery_at timestamptz NOT NULL,
    delivery_attempt_id uuid,
    delivery_deadline timestamptz,
    delivery_outcome text
        CHECK (delivery_outcome IN ('SENDING', 'NOT_SENT', 'REJECTED', 'UNKNOWN', 'ACCEPTED')),
    delivered_at timestamptz,
    CHECK ((purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN')) = (invitation_id IS NOT NULL)),
    CHECK ((purpose IN ('PASSWORD_RESET', 'EMAIL_CHANGE')) = (account_id IS NOT NULL)),
    CHECK ((account_id IS NULL) = (credential_version IS NULL)),
    CHECK ((purpose = 'EMAIL_CHANGE') = (pair_id IS NOT NULL AND side IS NOT NULL))
);

CREATE UNIQUE INDEX account_verification_one_open_per_side
    ON public.account_email_verification (operation_scope, coalesce(side, ''))
    WHERE consumed_at IS NULL AND revoked_at IS NULL;

CREATE INDEX account_verification_expiry
    ON public.account_email_verification (expires_at);

CREATE TABLE public.account_security_request (
    request_scope varchar(128) NOT NULL,
    operation text NOT NULL,
    key_digest varchar(64) NOT NULL,
    input_digest varchar(64) NOT NULL,
    first_id uuid,
    second_id uuid,
    verification_expires_at timestamptz,
    error_code text,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (request_scope, operation, key_digest)
);

CREATE INDEX account_security_request_expiry ON public.account_security_request (expires_at);

CREATE TABLE public.account_security_audit (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account(id),
    security_operation text NOT NULL CHECK (security_operation IN ('PASSWORD_CHANGE', 'PASSWORD_RESET', 'EMAIL_CHANGE')),
    created_at timestamptz NOT NULL
);

CREATE UNIQUE INDEX account_verification_current_invitation_digest
    ON public.account_email_verification (code_digest)
    WHERE purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN')
      AND consumed_at IS NULL AND revoked_at IS NULL;

CREATE TABLE public.llm_quota_policy (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    seven_day_cost_limit numeric(38, 12) NOT NULL CHECK (seven_day_cost_limit > 0),
    five_hour_cost_limit numeric(38, 12) NOT NULL CHECK (five_hour_cost_limit > 0),
    cost_unit text NOT NULL DEFAULT 'CREDIT' CHECK (cost_unit = 'CREDIT'),
    pricing_version text NOT NULL CHECK (btrim(pricing_version) <> ''),
    config_revision bigint NOT NULL DEFAULT 1 CHECK (config_revision >= 1),
    global_reset_epoch bigint NOT NULL DEFAULT 1 CHECK (global_reset_epoch >= 1),
    updated_by uuid,
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE public.llm_quota_policy_change (
    change_id uuid PRIMARY KEY,
    change_source text NOT NULL CHECK (change_source IN ('BOOTSTRAP_ENV', 'ADMIN_POLICY', 'RESET_ALL')),
    previous_config_revision bigint NOT NULL,
    new_config_revision bigint NOT NULL,
    previous_global_reset_epoch bigint NOT NULL,
    new_global_reset_epoch bigint NOT NULL,
    previous_seven_day_cost_limit numeric(38, 12),
    new_seven_day_cost_limit numeric(38, 12) NOT NULL CHECK (new_seven_day_cost_limit > 0),
    previous_five_hour_cost_limit numeric(38, 12),
    new_five_hour_cost_limit numeric(38, 12) NOT NULL CHECK (new_five_hour_cost_limit > 0),
    previous_pricing_version text,
    new_pricing_version text NOT NULL CHECK (btrim(new_pricing_version) <> ''),
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    actor_id uuid,
    occurred_at timestamptz NOT NULL
);

CREATE TABLE public.account_llm_quota_window (
    window_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    policy_revision bigint NOT NULL CHECK (policy_revision >= 1),
    global_reset_epoch bigint NOT NULL CHECK (global_reset_epoch >= 1),
    account_reset_epoch bigint NOT NULL CHECK (account_reset_epoch >= 1),
    window_type text NOT NULL CHECK (window_type IN ('SEVEN_DAY', 'FIVE_HOUR')),
    window_start timestamptz NOT NULL,
    window_end timestamptz NOT NULL,
    cost_limit numeric(38, 12) NOT NULL CHECK (cost_limit > 0),
    reserved_cost numeric(38, 12) NOT NULL DEFAULT 0 CHECK (reserved_cost >= 0),
    settled_cost numeric(38, 12) NOT NULL DEFAULT 0 CHECK (settled_cost >= 0),
    created_at timestamptz NOT NULL,
    CHECK (window_end = window_start
        + CASE WHEN window_type = 'SEVEN_DAY' THEN interval '168 hours' ELSE interval '5 hours' END)
);

CREATE INDEX account_llm_quota_window_account
    ON public.account_llm_quota_window (account_id, window_type, window_start DESC);

CREATE TABLE public.account_llm_quota_state (
    account_id uuid PRIMARY KEY REFERENCES public.account (id),
    policy_revision bigint NOT NULL CHECK (policy_revision >= 1),
    global_reset_epoch bigint NOT NULL CHECK (global_reset_epoch >= 1),
    account_reset_epoch bigint NOT NULL DEFAULT 1 CHECK (account_reset_epoch >= 1),
    seven_day_window_id uuid REFERENCES public.account_llm_quota_window (window_id),
    five_hour_window_id uuid REFERENCES public.account_llm_quota_window (window_id),
    last_used_at timestamptz,
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version >= 1)
);

CREATE TABLE public.account_llm_budget_reservation (
    attempt_id uuid PRIMARY KEY,
    reservation_id uuid NOT NULL UNIQUE,
    account_id uuid NOT NULL REFERENCES public.account (id),
    policy_revision bigint NOT NULL CHECK (policy_revision >= 1),
    global_reset_epoch bigint NOT NULL CHECK (global_reset_epoch >= 1),
    account_reset_epoch bigint NOT NULL CHECK (account_reset_epoch >= 1),
    pricing_version text NOT NULL CHECK (btrim(pricing_version) <> ''),
    seven_day_window_id uuid NOT NULL REFERENCES public.account_llm_quota_window (window_id),
    five_hour_window_id uuid NOT NULL REFERENCES public.account_llm_quota_window (window_id),
    budget_mode text NOT NULL CHECK (budget_mode = 'STUDENT_OR_TEACHER'),
    provider text NOT NULL CHECK (btrim(provider) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    operation text NOT NULL CHECK (operation IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    stage text NOT NULL CHECK (btrim(stage) <> ''),
    input_credit_rate numeric(18, 6) NOT NULL DEFAULT 1 CHECK (input_credit_rate >= 0),
    output_credit_rate numeric(18, 6) CHECK (output_credit_rate >= 0),
    cache_hit_credit_rate numeric(18, 6) CHECK (cache_hit_credit_rate >= 0),
    estimated_cost numeric(38, 12) NOT NULL CHECK (estimated_cost >= 0),
    reserved_cost numeric(38, 12) NOT NULL CHECK (reserved_cost >= 0),
    settled_cost numeric(38, 12) NOT NULL DEFAULT 0 CHECK (settled_cost >= 0),
    released_cost numeric(38, 12) NOT NULL DEFAULT 0 CHECK (released_cost >= 0),
    reservation_status text NOT NULL CHECK (reservation_status IN ('RESERVED', 'SETTLED', 'RELEASED')),
    authorized_at timestamptz NOT NULL,
    send_before timestamptz,
    provider_request_id text,
    usage_state text CHECK (usage_state IN ('ACTUAL', 'PARTIAL', 'UNKNOWN')),
    settled_at timestamptz,
    released_at timestamptz,
    progress_seq bigint NOT NULL DEFAULT -1,
    progress_input bigint,
    progress_output bigint,
    progress_total bigint,
    progress_image bigint,
    progress_queries bigint,
    progress_documents bigint,
    progress_cache_hit bigint,
    CHECK ((reservation_status = 'RESERVED') = (settled_at IS NULL AND released_at IS NULL)),
    CHECK (reservation_status <> 'SETTLED' OR settled_at IS NOT NULL),
    CHECK (reservation_status <> 'RELEASED' OR released_at IS NOT NULL)
);

CREATE INDEX account_llm_budget_reservation_account
    ON public.account_llm_budget_reservation (account_id, authorized_at DESC, attempt_id);
CREATE INDEX account_llm_budget_last_settlement
    ON public.account_llm_budget_reservation
        (account_id, global_reset_epoch, account_reset_epoch, policy_revision, settled_at DESC)
    WHERE settled_at IS NOT NULL;

CREATE TABLE public.account_llm_quota_usage (
    window_id uuid NOT NULL REFERENCES public.account_llm_quota_window (window_id),
    stage text NOT NULL CHECK (btrim(stage) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    pricing_version text NOT NULL CHECK (btrim(pricing_version) <> ''),
    attempts bigint NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    cost_points numeric(38, 12) NOT NULL DEFAULT 0 CHECK (cost_points >= 0),
    tokens_in bigint DEFAULT 0 CHECK (tokens_in >= 0),
    tokens_out bigint DEFAULT 0 CHECK (tokens_out >= 0),
    total_tokens bigint DEFAULT 0 CHECK (total_tokens >= 0),
    cached_input_tokens bigint NOT NULL DEFAULT 0 CHECK (cached_input_tokens >= 0),
    embedding_tokens bigint DEFAULT 0 CHECK (embedding_tokens >= 0),
    image_input_tokens bigint DEFAULT 0 CHECK (image_input_tokens >= 0),
    rerank_query_units bigint DEFAULT 0 CHECK (rerank_query_units >= 0),
    rerank_document_units bigint DEFAULT 0 CHECK (rerank_document_units >= 0),
    unknown_count bigint NOT NULL DEFAULT 0 CHECK (unknown_count >= 0),
    PRIMARY KEY (window_id, stage, model_id, pricing_version)
);

CREATE TABLE public.account_llm_quota_reset_event (
    reset_id uuid PRIMARY KEY,
    reset_scope text NOT NULL CHECK (reset_scope IN ('SELECTED', 'ALL', 'POLICY')),
    account_id uuid,
    old_global_reset_epoch bigint NOT NULL,
    new_global_reset_epoch bigint NOT NULL,
    old_account_reset_epoch bigint,
    new_account_reset_epoch bigint,
    actor_id uuid,
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    occurred_at timestamptz NOT NULL,
    batch_id uuid,
    CONSTRAINT account_llm_quota_reset_event_scope_pair CHECK (
        (reset_scope = 'SELECTED') = (account_id IS NOT NULL)
        AND (reset_scope = 'SELECTED') = (old_account_reset_epoch IS NOT NULL)
        AND (reset_scope = 'SELECTED') = (new_account_reset_epoch IS NOT NULL)
        AND (reset_scope = 'SELECTED') = (batch_id IS NOT NULL)
    ),
    CONSTRAINT account_llm_quota_reset_event_epoch_step CHECK (
        (reset_scope = 'SELECTED'
            AND new_global_reset_epoch = old_global_reset_epoch
            AND new_account_reset_epoch = old_account_reset_epoch + 1)
        OR (reset_scope IN ('ALL', 'POLICY')
            AND new_global_reset_epoch = old_global_reset_epoch + 1)
    ),
    CONSTRAINT account_llm_quota_reset_event_positive_epoch CHECK (
        old_global_reset_epoch >= 1 AND new_global_reset_epoch >= 1
        AND (old_account_reset_epoch IS NULL OR old_account_reset_epoch >= 1)
        AND (new_account_reset_epoch IS NULL OR new_account_reset_epoch >= 1)
    )
);

CREATE INDEX account_llm_quota_batch ON public.account_llm_quota_reset_event (batch_id) WHERE batch_id IS NOT NULL;
CREATE INDEX account_llm_quota_reset_history
    ON public.account_llm_quota_reset_event (account_id, occurred_at DESC, reset_id);

CREATE TABLE public.account_llm_quota_command (
    actor_id uuid NOT NULL,
    operation text NOT NULL CHECK (operation IN ('POLICY', 'RESET')),
    idempotency_key text NOT NULL,
    request_digest text NOT NULL
        CONSTRAINT account_llm_quota_command_digest_check CHECK (request_digest ~ '^[a-f0-9]{64}$'),
    response_body text NOT NULL
        CONSTRAINT account_llm_quota_command_response_check CHECK (btrim(response_body) <> ''),
    PRIMARY KEY (actor_id, operation, idempotency_key)
);

-- Use the same generation and statement clock for filtering, paging and projection.
CREATE VIEW public.account_llm_quota_consumption AS
SELECT snapshot.*,
       -- Reservations and releases update last_used_at without recording a settlement.
       (SELECT max(r.settled_at)
        FROM public.account_llm_budget_reservation r
        WHERE r.account_id = snapshot.id AND r.global_reset_epoch = snapshot.global_reset_epoch
          AND r.account_reset_epoch = snapshot.account_reset_epoch AND r.policy_revision = snapshot.config_revision
          AND r.settled_at IS NOT NULL) AS last_consumed_at,
       week_id IS NOT NULL OR short_id IS NOT NULL AS active_window,
       CASE WHEN role = 'ADMIN' THEN 'EXEMPT'
            WHEN week_id IS NULL AND short_id IS NULL THEN 'UNSTARTED'
            WHEN week_used > week_limit OR short_used > short_limit THEN 'DEBT'
            WHEN week_used >= week_limit AND short_used >= short_limit THEN 'BOTH_EXHAUSTED'
            WHEN week_used >= week_limit THEN 'SEVEN_DAY_EXHAUSTED'
            WHEN short_used >= short_limit THEN 'FIVE_HOUR_EXHAUSTED'
            ELSE 'ACTIVE' END AS quota_state
FROM (
    SELECT a.id, a.role, p.config_revision, p.global_reset_epoch,
           coalesce(s.account_reset_epoch, 1) AS account_reset_epoch,
           coalesce(s.row_version, 0) AS row_version,
           w.window_id AS week_id, w.window_start AS week_start, w.window_end AS week_end,
           p.seven_day_cost_limit AS week_limit, coalesce(w.settled_cost, 0) AS week_used,
           coalesce(w.reserved_cost, 0) AS week_reserved,
           h.window_id AS short_id, h.window_start AS short_start, h.window_end AS short_end,
           p.five_hour_cost_limit AS short_limit, coalesce(h.settled_cost, 0) AS short_used,
           coalesce(h.reserved_cost, 0) AS short_reserved
    FROM public.account a CROSS JOIN public.llm_quota_policy p
    LEFT JOIN public.account_llm_quota_state s ON s.account_id = a.id AND a.role <> 'ADMIN'
    LEFT JOIN public.account_llm_quota_window w ON w.window_id = s.seven_day_window_id
        AND w.account_id = a.id AND w.window_type = 'SEVEN_DAY'
        AND w.policy_revision = p.config_revision AND w.global_reset_epoch = p.global_reset_epoch
        AND s.policy_revision = p.config_revision AND s.global_reset_epoch = p.global_reset_epoch
        AND w.account_reset_epoch = s.account_reset_epoch
        AND w.window_start <= statement_timestamp() AND w.window_end > statement_timestamp()
    LEFT JOIN public.account_llm_quota_window h ON h.window_id = s.five_hour_window_id
        AND h.account_id = a.id AND h.window_type = 'FIVE_HOUR'
        AND h.policy_revision = p.config_revision AND h.global_reset_epoch = p.global_reset_epoch
        AND s.policy_revision = p.config_revision AND s.global_reset_epoch = p.global_reset_epoch
        AND h.account_reset_epoch = s.account_reset_epoch
        AND h.window_start <= statement_timestamp() AND h.window_end > statement_timestamp()
) snapshot;
