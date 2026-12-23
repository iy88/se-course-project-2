CREATE TABLE public.semantic_compute_state (
    task_type text NOT NULL CHECK (task_type IN ('VECTOR', 'NETWORK', 'PERSONAL', 'CORPUS')),
    scope_key text NOT NULL CHECK (scope_key <> ''),
    recovery_epoch uuid NOT NULL,
    dirty_revision bigint NOT NULL DEFAULT 0,
    processed_revision bigint NOT NULL DEFAULT 0,
    active_batch_id uuid,
    pending_batch_id uuid,
    pending_from_revision bigint,
    pending_to_revision bigint,
    pending_first_dirty_at timestamptz,
    pending_last_dirty_at timestamptz,
    pending_due_at timestamptz,
    pending_hard_due_at timestamptz,
    desired_corpus_generation text,
    desired_corpus_revision bigint CHECK (desired_corpus_revision >= 0),
    PRIMARY KEY (task_type, scope_key),
    CHECK (processed_revision >= 0 AND processed_revision <= dirty_revision),
    CHECK (active_batch_id IS NULL OR active_batch_id <> pending_batch_id),
    CHECK (num_nonnulls(pending_batch_id, pending_from_revision, pending_to_revision,
        pending_first_dirty_at, pending_last_dirty_at, pending_due_at, pending_hard_due_at) IN (0, 7)),
    CHECK (pending_from_revision > 0 AND pending_from_revision <= pending_to_revision
        AND pending_to_revision = dirty_revision),
    CHECK (pending_first_dirty_at <= pending_last_dirty_at AND pending_due_at <= pending_hard_due_at),
    CHECK (desired_corpus_revision IS NULL OR desired_corpus_generation IS NOT NULL)
);

CREATE TABLE public.semantic_compute_batch (
    batch_id uuid PRIMARY KEY,
    task_type text NOT NULL,
    scope_key text NOT NULL,
    recovery_epoch uuid NOT NULL,
    compute_batch_status text NOT NULL CHECK (compute_batch_status IN
        ('PENDING', 'RUNNING', 'READY', 'RETRY_WAIT', 'SUCCEEDED', 'DISCARDED', 'FAILED')),
    captured_from_revision bigint CHECK (captured_from_revision > 0),
    captured_to_revision bigint,
    window_first_dirty_at timestamptz,
    window_last_dirty_at timestamptz,
    window_hard_due_at timestamptz,
    corpus_generation text,
    corpus_revision bigint CHECK (corpus_revision >= 0),
    dispatch_no integer NOT NULL CHECK (dispatch_no >= 0),
    execution_epoch bigint NOT NULL CHECK (execution_epoch >= 0),
    execution_attempt_id uuid,
    attempt_count integer NOT NULL CHECK (attempt_count >= 0),
    attempt_started_at timestamptz,
    attempt_deadline_at timestamptz,
    task_deadline_at timestamptz,
    retry_at timestamptz,
    checkpoint jsonb,
    last_error_code text,
    FOREIGN KEY (task_type, scope_key) REFERENCES public.semantic_compute_state,
    UNIQUE (task_type, scope_key, batch_id),
    CHECK (captured_from_revision <= captured_to_revision),
    CHECK (num_nonnulls(captured_from_revision, captured_to_revision, window_first_dirty_at,
        window_last_dirty_at, window_hard_due_at, task_deadline_at) IN (0, 6)),
    CHECK (compute_batch_status IN ('PENDING', 'DISCARDED') OR task_deadline_at IS NOT NULL),
    CHECK (compute_batch_status <> 'RUNNING' OR (
        execution_attempt_id IS NOT NULL AND attempt_started_at IS NOT NULL
        AND attempt_deadline_at IS NOT NULL AND attempt_deadline_at <= task_deadline_at)),
    CHECK (compute_batch_status NOT IN ('READY', 'RETRY_WAIT') OR retry_at IS NOT NULL)
);

ALTER TABLE public.semantic_compute_state
    ADD FOREIGN KEY (task_type, scope_key, active_batch_id)
        REFERENCES public.semantic_compute_batch (task_type, scope_key, batch_id)
        DEFERRABLE INITIALLY DEFERRED,
    ADD FOREIGN KEY (task_type, scope_key, pending_batch_id)
        REFERENCES public.semantic_compute_batch (task_type, scope_key, batch_id)
        DEFERRABLE INITIALLY DEFERRED;

CREATE UNIQUE INDEX semantic_compute_batch_one_active
    ON public.semantic_compute_batch (task_type, scope_key)
    WHERE compute_batch_status IN ('RUNNING', 'READY', 'RETRY_WAIT');

CREATE UNIQUE INDEX semantic_compute_batch_one_pending
    ON public.semantic_compute_batch (task_type, scope_key)
    WHERE compute_batch_status = 'PENDING';

CREATE INDEX semantic_compute_pending_due
    ON public.semantic_compute_state (pending_due_at) WHERE pending_batch_id IS NOT NULL;

CREATE TABLE public.semantic_recommend_dispatch_receipt (
    model_generation text NOT NULL,
    corpus_revision bigint NOT NULL CHECK (corpus_revision >= 0),
    account_id uuid NOT NULL,
    batch_id uuid NOT NULL REFERENCES public.semantic_compute_batch,
    registered_at timestamptz NOT NULL,
    PRIMARY KEY (model_generation, corpus_revision, account_id)
);
